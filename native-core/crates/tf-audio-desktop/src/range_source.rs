use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::ops::Range;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::Duration;

use symphonia::core::io::MediaSource;
use tempfile::NamedTempFile;
use url::Url;

const READ_BYTES: usize = 64 * 1024;
const AHEAD_BYTES: u64 = 8 * 1024 * 1024;

pub(crate) fn audio_http_agent() -> ureq::Agent {
    ureq::AgentBuilder::new()
        .redirects(0)
        .timeout_connect(Duration::from_secs(3))
        .timeout_read(Duration::from_secs(3))
        .timeout_write(Duration::from_secs(3))
        .build()
}

#[derive(Default)]
pub(crate) struct ReadGeneration {
    wanted: AtomicU64,
    decoding: AtomicU64,
}

impl ReadGeneration {
    pub(crate) fn request(&self, generation: u64) {
        self.wanted.store(generation, Ordering::Release);
    }

    pub(crate) fn start(&self, generation: u64) {
        self.decoding.store(generation, Ordering::Release);
    }

    fn superseded(&self) -> bool {
        self.wanted.load(Ordering::Acquire) != self.decoding.load(Ordering::Acquire)
    }
}

#[derive(Clone)]
struct Representation {
    length: Option<u64>,
    etag: Option<String>,
    seekable: bool,
}

struct DownloadState {
    file: File,
    ranges: Vec<Range<u64>>,
    representation: Option<Representation>,
    target: u64,
    fault: Option<String>,
    closed: bool,
}

impl DownloadState {
    fn covered_to(&self, start: u64) -> u64 {
        self.ranges
            .iter()
            .find(|range| range.contains(&start))
            .map_or(start, |range| range.end)
    }

    fn record(&mut self, start: u64, end: u64) {
        let first = self.ranges.partition_point(|range| range.end < start);
        let last = first + self.ranges[first..].partition_point(|range| range.start <= end);
        let merged_start = self
            .ranges
            .get(first)
            .filter(|_| first < last)
            .map_or(start, |range| start.min(range.start));
        let merged_end = last
            .checked_sub(1)
            .filter(|_| first < last)
            .map_or(end, |index| end.max(self.ranges[index].end));
        self.ranges
            .splice(first..last, std::iter::once(merged_start..merged_end));
    }

    fn next_offset(&self) -> Option<u64> {
        let Some(rep) = &self.representation else {
            return Some(0);
        };
        let limit = rep.length.unwrap_or(u64::MAX);
        let from_start = self.covered_to(0);
        if !rep.seekable {
            return (from_start < limit.min(self.target.saturating_add(AHEAD_BYTES)))
                .then_some(from_start);
        }
        let forward = self.covered_to(self.target);
        if forward < limit.min(self.target.saturating_add(AHEAD_BYTES)) {
            return Some(forward);
        }
        (from_start < self.target.min(limit)).then_some(from_start)
    }
}

struct Download {
    state: Mutex<DownloadState>,
    ready: Condvar,
}

struct RemoteAudio {
    agent: ureq::Agent,
    uri: String,
    bearer: Option<String>,
}

struct ActiveStream {
    reader: Box<dyn Read + Send + Sync>,
    offset: u64,
    end: Option<u64>,
}

impl RemoteAudio {
    fn connect(
        &self,
        offset: u64,
        known: Option<&Representation>,
    ) -> io::Result<(Representation, ActiveStream)> {
        let response = self.request(offset, known)?;
        if response
            .header("Content-Encoding")
            .is_some_and(|coding| !coding.eq_ignore_ascii_case("identity"))
        {
            return Err(invalid_range());
        }
        let declared = response
            .header("Content-Length")
            .and_then(|value| value.parse::<u64>().ok());
        let etag = response
            .header("ETag")
            .filter(|tag| tag.starts_with('"') && tag.ends_with('"'))
            .map(str::to_owned);
        let (length, end, seekable) = match response.status() {
            206 => {
                let (start, end, length) =
                    parse_range(response.header("Content-Range")).ok_or_else(invalid_range)?;
                if start != offset
                    || end < start
                    || end >= length
                    || declared.is_some_and(|size| size != end - start + 1)
                {
                    return Err(invalid_range());
                }
                (Some(length), Some(end + 1), true)
            }
            200 if offset == 0 && known.is_none_or(|rep| !rep.seekable) => {
                (declared, declared, false)
            }
            _ => return Err(invalid_range()),
        };
        if let Some(previous) = known {
            if previous
                .length
                .zip(length)
                .is_some_and(|(before, after)| before != after)
                || previous
                    .etag
                    .as_ref()
                    .zip(etag.as_ref())
                    .is_some_and(|(before, after)| before != after)
            {
                return Err(invalid_range());
            }
        }
        let representation = Representation {
            length,
            etag,
            seekable,
        };
        Ok((
            representation,
            ActiveStream {
                reader: response.into_reader(),
                offset,
                end,
            },
        ))
    }

    fn request(&self, offset: u64, known: Option<&Representation>) -> io::Result<ureq::Response> {
        let mut url = Url::parse(&self.uri).map_err(|_| invalid_redirect())?;
        let original_origin = url.origin();
        let range = format!("bytes={offset}-");
        let mut may_send_bearer = true;
        for hop in 0..=5 {
            let mut request = self
                .agent
                .get(url.as_str())
                .set("Accept-Encoding", "identity");
            if known.is_none_or(|rep| rep.seekable) {
                request = request.set("Range", &range);
            }
            if may_send_bearer {
                if let Some(token) = self.bearer.as_deref() {
                    request = request.set("Authorization", &format!("Bearer {token}"));
                }
            }
            if let Some(tag) = known.and_then(|rep| rep.etag.as_deref()) {
                request = request.set("If-Range", tag);
            }
            let response = request.call().map_err(|error| match error {
                ureq::Error::Status(status, _) => {
                    io::Error::other(format!("音频请求返回 {status}"))
                }
                ureq::Error::Transport(error) => {
                    io::Error::other(format!("音频连接失败 ({:?})", error.kind()))
                }
            })?;
            if !matches!(response.status(), 301 | 302 | 303 | 307 | 308) {
                return Ok(response);
            }
            if hop == 5 {
                return Err(invalid_redirect());
            }
            let location = response.header("Location").ok_or_else(invalid_redirect)?;
            let mut next = url.join(location).map_err(|_| invalid_redirect())?;
            if !matches!(next.scheme(), "http" | "https")
                || (url.scheme() == "https" && next.scheme() != "https")
                || !next.username().is_empty()
                || next.password().is_some()
            {
                return Err(invalid_redirect());
            }
            next.set_fragment(None);
            may_send_bearer &= next.origin() == original_origin;
            url = next;
        }
        Err(invalid_redirect())
    }
}

fn invalid_redirect() -> io::Error {
    io::Error::new(
        io::ErrorKind::InvalidData,
        "音频重定向地址无效或跳转次数过多",
    )
}

fn parse_range(header: Option<&str>) -> Option<(u64, u64, u64)> {
    let (range, total) = header?.strip_prefix("bytes ")?.split_once('/')?;
    let (start, end) = range.split_once('-')?;
    Some((start.parse().ok()?, end.parse().ok()?, total.parse().ok()?))
}

fn invalid_range() -> io::Error {
    io::Error::new(
        io::ErrorKind::InvalidData,
        "音频分段的偏移、长度或版本有变化",
    )
}

fn download(
    remote: RemoteAudio,
    shared: &Download,
    temporary: NamedTempFile,
    destination: Option<PathBuf>,
) -> io::Result<()> {
    let mut active: Option<ActiveStream> = None;
    let mut retries = 0;
    let mut buffer = vec![0; READ_BYTES];
    loop {
        let mut state = shared.state.lock().unwrap();
        let wanted = loop {
            if state
                .representation
                .as_ref()
                .and_then(|rep| rep.length)
                .is_some_and(|length| state.covered_to(0) == length)
            {
                drop(state);
                if let Some(path) = destination {
                    let _ = temporary.persist_noclobber(path);
                }
                return Ok(());
            }
            if state.closed {
                return Ok(());
            }
            if let Some(offset) = state.next_offset() {
                break offset;
            }
            state = shared.ready.wait(state).unwrap();
        };
        let known = state.representation.clone();
        let seekable = known.as_ref().is_none_or(|rep| rep.seekable);
        drop(state);

        if active.as_ref().is_none_or(|stream| {
            (seekable && stream.offset != wanted) || stream.end == Some(stream.offset)
        }) {
            active = None;
            let offset = if seekable { wanted } else { 0 };
            match remote.connect(offset, known.as_ref()) {
                Ok((representation, stream)) => {
                    let mut state = shared.state.lock().unwrap();
                    state.representation.get_or_insert(representation);
                    shared.ready.notify_all();
                    active = Some(stream);
                }
                Err(error) => {
                    wait_to_retry(error, &mut retries)?;
                    continue;
                }
            }
        }

        let stream = active.as_mut().expect("active HTTP response");
        let span = stream.end.map_or(READ_BYTES, |end| {
            (end - stream.offset).min(READ_BYTES as u64) as usize
        });
        match stream.reader.read(&mut buffer[..span]) {
            Ok(0) if stream.end.is_none() => {
                let mut state = shared.state.lock().unwrap();
                if let Some(rep) = state.representation.as_mut() {
                    rep.length = Some(stream.offset);
                }
                shared.ready.notify_all();
            }
            Ok(0) => {
                active = None;
                wait_to_retry(
                    io::Error::new(io::ErrorKind::UnexpectedEof, "音频连接提前结束"),
                    &mut retries,
                )?;
            }
            Ok(count) => {
                let start = stream.offset;
                stream.offset += count as u64;
                let mut state = shared.state.lock().unwrap();
                if stream.offset > state.covered_to(start) {
                    retries = 0;
                }
                state.file.seek(SeekFrom::Start(start))?;
                state.file.write_all(&buffer[..count])?;
                state.record(start, stream.offset);
                shared.ready.notify_all();
            }
            Err(error) => {
                active = None;
                wait_to_retry(error, &mut retries)?;
            }
        }
    }
}

fn wait_to_retry(error: io::Error, attempts: &mut u32) -> io::Result<()> {
    if error.kind() == io::ErrorKind::InvalidData || *attempts == 3 {
        return Err(error);
    }
    thread::sleep(Duration::from_millis(100 * (1 << *attempts)));
    *attempts += 1;
    Ok(())
}

pub(crate) struct HttpRangeSource {
    shared: Arc<Download>,
    generation: Arc<ReadGeneration>,
    position: u64,
    seekable: bool,
}

impl HttpRangeSource {
    pub(crate) fn open(
        agent: ureq::Agent,
        uri: String,
        bearer: Option<String>,
        cache: Option<&Path>,
        generation: Arc<ReadGeneration>,
    ) -> io::Result<Self> {
        let (temporary, destination) = match cache {
            Some(path) if path.parent().is_some_and(Path::is_dir) => (
                tempfile::Builder::new()
                    .suffix(".part")
                    .tempfile_in(path.parent().unwrap())?,
                Some(path.to_owned()),
            ),
            _ => (NamedTempFile::new()?, None),
        };
        let shared = Arc::new(Download {
            state: Mutex::new(DownloadState {
                file: temporary.reopen()?,
                ranges: Vec::new(),
                representation: None,
                target: 0,
                fault: None,
                closed: false,
            }),
            ready: Condvar::new(),
        });
        let worker = shared.clone();
        let remote = RemoteAudio { agent, uri, bearer };
        thread::Builder::new()
            .name("tf-audio-download".to_owned())
            .spawn(move || {
                if let Err(error) = download(remote, &worker, temporary, destination) {
                    worker.state.lock().unwrap().fault = Some(error.to_string());
                    worker.ready.notify_all();
                }
            })?;
        let mut source = Self {
            shared,
            generation,
            position: 0,
            seekable: false,
        };
        {
            let mut state = source.shared.state.lock().unwrap();
            while state.representation.is_none() && state.fault.is_none() {
                state = source.shared.ready.wait(state).unwrap();
            }
            if let Some(error) = &state.fault {
                return Err(io::Error::other(error.clone()));
            }
            source.seekable = state
                .representation
                .as_ref()
                .is_some_and(|rep| rep.seekable);
        }
        Ok(source)
    }
}

impl Drop for HttpRangeSource {
    fn drop(&mut self) {
        self.shared.state.lock().unwrap().closed = true;
        self.shared.ready.notify_all();
    }
}

impl Read for HttpRangeSource {
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        if buffer.is_empty() {
            return Ok(0);
        }
        let mut state = self.shared.state.lock().unwrap();
        state.target = self.position;
        self.shared.ready.notify_all();
        let end = loop {
            if self.generation.superseded() {
                return Err(io::Error::other("正在切换音频位置"));
            }
            let available = state.covered_to(self.position);
            if available > self.position {
                break available;
            }
            if state
                .representation
                .as_ref()
                .and_then(|rep| rep.length)
                .is_some_and(|length| self.position >= length)
            {
                return Ok(0);
            }
            if let Some(error) = &state.fault {
                return Err(io::Error::other(error.clone()));
            }
            (state, _) = self
                .shared
                .ready
                .wait_timeout(state, Duration::from_millis(15))
                .unwrap();
        };
        let len = buffer.len().min((end - self.position) as usize);
        state.file.seek(SeekFrom::Start(self.position))?;
        let read = state.file.read(&mut buffer[..len])?;
        self.position += read as u64;
        Ok(read)
    }
}

impl Seek for HttpRangeSource {
    fn seek(&mut self, target: SeekFrom) -> io::Result<u64> {
        let position = match target {
            SeekFrom::Start(offset) => Some(offset),
            SeekFrom::Current(offset) => self.position.checked_add_signed(offset),
            SeekFrom::End(offset) => self
                .byte_len()
                .and_then(|length| length.checked_add_signed(offset)),
        }
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "音频定位超出有效范围"))?;
        if !self.seekable && position != self.position {
            return Err(io::Error::new(io::ErrorKind::Unsupported, "音源不支持拖动"));
        }
        self.position = position;
        Ok(position)
    }
}

impl MediaSource for HttpRangeSource {
    fn is_seekable(&self) -> bool {
        self.seekable
    }

    fn byte_len(&self) -> Option<u64> {
        self.shared
            .state
            .lock()
            .unwrap()
            .representation
            .as_ref()?
            .length
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader};
    use std::net::{TcpListener, TcpStream};
    use std::sync::atomic::AtomicBool;

    #[test]
    fn range_follows_redirects_without_forwarding_bearer_to_another_origin() {
        let origin = TcpListener::bind("127.0.0.1:0").unwrap();
        let destination = TcpListener::bind("127.0.0.1:0").unwrap();
        let origin_addr = origin.local_addr().unwrap();
        let destination_addr = destination.local_addr().unwrap();
        let worker = thread::spawn(move || {
            for location in [
                "/relay".to_owned(),
                format!("http://{destination_addr}/media"),
            ] {
                let (mut socket, _) = origin.accept().unwrap();
                let headers = request_headers(&socket);
                assert!(headers.contains("authorization: bearer fixture-token"));
                assert!(headers.contains("range: bytes=8-"));
                write!(socket, "HTTP/1.1 302 Found\r\nLocation: {location}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").unwrap();
            }
            let (mut socket, _) = destination.accept().unwrap();
            let headers = request_headers(&socket);
            assert!(!headers.contains("authorization:"));
            assert!(headers.contains("range: bytes=8-"));
            socket.write_all(b"HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 8-10/11\r\nContent-Length: 3\r\nConnection: close\r\n\r\nabc").unwrap();
        });
        let remote = RemoteAudio {
            agent: audio_http_agent(),
            uri: format!("http://{origin_addr}/track"),
            bearer: Some("fixture-token".to_owned()),
        };
        let (representation, mut stream) = remote.connect(8, None).unwrap();
        let mut body = Vec::new();
        stream.reader.read_to_end(&mut body).unwrap();
        worker.join().unwrap();
        assert_eq!(representation.length, Some(11));
        assert_eq!(body, b"abc");
    }

    #[test]
    fn range_stream_resumes_and_persists_the_completed_file() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let length = 256 * 1024;
        let fixture: Vec<u8> = (0..length).map(|index| (index % 251) as u8).collect();
        let served = fixture.clone();
        let requested = Arc::new(Mutex::new(Vec::new()));
        let saw = requested.clone();
        let worker = thread::spawn(move || {
            for attempt in 0..2 {
                let (mut socket, _) = listener.accept().unwrap();
                let headers = request_headers(&socket);
                let offset = headers
                    .lines()
                    .find_map(|line| line.strip_prefix("range: bytes="))
                    .and_then(|value| value.strip_suffix('-'))
                    .unwrap()
                    .parse::<usize>()
                    .unwrap();
                assert!(headers.contains("authorization: bearer fixture-token"));
                if attempt == 1 {
                    assert!(headers.contains("if-range: \"fictional-a\""));
                }
                saw.lock().unwrap().push(offset);
                write!(socket, "HTTP/1.1 206 Partial Content\r\nConnection: close\r\nContent-Range: bytes {offset}-{}/{length}\r\nContent-Length: {}\r\nETag: \"fictional-a\"\r\n\r\n", length - 1, length - offset).unwrap();
                let end = if attempt == 0 { 8 * 1024 } else { length };
                socket.write_all(&served[offset..end]).unwrap();
            }
        });
        let dir = tempfile::tempdir().unwrap();
        let destination = dir.path().join("audio");
        let mut source = HttpRangeSource::open(
            audio_http_agent(),
            format!("http://{address}/fake"),
            Some("fixture-token".to_owned()),
            Some(&destination),
            Arc::default(),
        )
        .unwrap();
        let mut bytes = Vec::new();
        source.read_to_end(&mut bytes).unwrap();
        worker.join().unwrap();
        assert_eq!(*requested.lock().unwrap(), [0, 8 * 1024]);
        assert_eq!(bytes, fixture);
        for _ in 0..100 {
            if destination.exists() {
                break;
            }
            thread::sleep(Duration::from_millis(5));
        }
        assert_eq!(std::fs::read(destination).unwrap(), fixture);
    }

    #[test]
    fn normal_200_response_produces_audio_before_the_body_finishes() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let (release, waiting) = std::sync::mpsc::channel();
        let worker = thread::spawn(move || {
            let (mut socket, _) = listener.accept().unwrap();
            assert!(request_headers(&socket).contains("range: bytes=0-"));
            socket
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 6\r\nConnection: close\r\n\r\nabc")
                .unwrap();
            waiting.recv_timeout(Duration::from_secs(2)).unwrap();
            socket.write_all(b"def").unwrap();
        });
        let mut source = HttpRangeSource::open(
            audio_http_agent(),
            format!("http://{address}/fake"),
            None,
            None,
            Arc::default(),
        )
        .unwrap();
        let mut first = [0; 3];
        source.read_exact(&mut first).unwrap();
        assert_eq!(&first, b"abc");
        assert!(!source.is_seekable());
        assert!(source.seek(SeekFrom::Start(0)).is_err());
        release.send(()).unwrap();
        let mut tail = Vec::new();
        source.read_to_end(&mut tail).unwrap();
        assert_eq!(tail, b"def");
        worker.join().unwrap();
    }

    #[test]
    fn seek_requests_missing_bytes_directly_and_keeps_prior_intervals() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let needed = AHEAD_BYTES + 1_000_000;
        let total = needed + 100;
        let seen = Arc::new(AtomicBool::new(false));
        let observed = seen.clone();
        let stop = Arc::new(AtomicBool::new(false));
        let shutdown = stop.clone();
        let worker = thread::spawn(move || {
            let (mut first, _) = listener.accept().unwrap();
            request_headers(&first);
            write!(first, "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-7/{total}\r\nContent-Length: 8\r\nConnection: close\r\n\r\nabcdefgh").unwrap();
            for next in listener.incoming() {
                if shutdown.load(Ordering::Relaxed) {
                    break;
                }
                let mut socket = next.unwrap();
                let headers = request_headers(&socket);
                let offset = headers
                    .lines()
                    .find_map(|line| line.strip_prefix("range: bytes="))
                    .and_then(|range| range.strip_suffix('-'))
                    .and_then(|value| value.parse::<u64>().ok())
                    .unwrap();
                if offset == needed {
                    observed.store(true, Ordering::Relaxed);
                }
                let end = if offset == needed {
                    total - 1
                } else {
                    (offset + 4095).min(needed - 1)
                };
                let size = end - offset + 1;
                let _ = write!(socket, "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes {offset}-{end}/{total}\r\nContent-Length: {size}\r\nConnection: close\r\n\r\n");
                let _ = socket.write_all(&vec![3; size as usize]);
            }
        });
        let mut source = HttpRangeSource::open(
            audio_http_agent(),
            format!("http://{address}/fake"),
            None,
            None,
            Arc::default(),
        )
        .unwrap();
        source.seek(SeekFrom::Start(needed)).unwrap();
        let mut sample = [0; 1];
        source.read_exact(&mut sample).unwrap();
        assert_eq!(sample, [3]);
        assert!(seen.load(Ordering::Relaxed));
        source.seek(SeekFrom::Start(0)).unwrap();
        source.read_exact(&mut sample).unwrap();
        assert_eq!(sample, [b'a']);
        drop(source);
        stop.store(true, Ordering::Relaxed);
        let _ = TcpStream::connect(address);
        worker.join().unwrap();
    }

    fn request_headers(socket: &TcpStream) -> String {
        socket
            .set_read_timeout(Some(Duration::from_secs(2)))
            .unwrap();
        let mut reader = BufReader::new(socket);
        let mut headers = String::new();
        loop {
            let mut line = String::new();
            if reader.read_line(&mut line).unwrap_or(0) == 0 || line == "\r\n" {
                break;
            }
            headers.push_str(&line);
        }
        headers.to_ascii_lowercase()
    }
}
