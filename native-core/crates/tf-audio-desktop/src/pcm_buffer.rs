use std::sync::mpsc::{self, Receiver, SyncSender, TrySendError};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

use crate::decoder::{AudioFormatInfo, PcmSource};
use crate::error::{AudioError, AudioResult};
use crate::range_source::ReadGeneration;

const FRAMES_PER_CHUNK: usize = 1024;

struct SeekCommand {
    generation: u64,
    target_ms: u64,
}

struct Chunk {
    generation: u64,
    data: AudioResult<Vec<f32>>,
    end_ms: u64,
}

pub(crate) struct BufferedPcm {
    format: AudioFormatInfo,
    commands: mpsc::Sender<SeekCommand>,
    chunks: Receiver<Chunk>,
    generation: u64,
    read_generation: Arc<ReadGeneration>,
    pending: Vec<f32>,
    pending_end_ms: u64,
    position_ms: u64,
    seekable: bool,
    ended: bool,
}

impl BufferedPcm {
    pub(crate) fn start(
        source: Box<dyn PcmSource>,
        seekable: bool,
        read_generation: Arc<ReadGeneration>,
    ) -> AudioResult<Self> {
        let format = source.format_info().clone();
        let capacity = (format.sample_rate as usize * 3)
            .div_ceil(FRAMES_PER_CHUNK)
            .max(1);
        let (commands, command_rx) = mpsc::channel();
        let (chunk_tx, chunks) = mpsc::sync_channel(capacity);
        let worker_generation = read_generation.clone();
        thread::Builder::new()
            .name("tf-audio-decode".to_owned())
            .spawn(move || decode(source, command_rx, chunk_tx, &worker_generation))?;
        Ok(Self {
            format,
            commands,
            chunks,
            generation: 0,
            read_generation,
            pending: Vec::new(),
            pending_end_ms: 0,
            position_ms: 0,
            seekable,
            ended: false,
        })
    }
}

fn decode(
    mut source: Box<dyn PcmSource>,
    commands: Receiver<SeekCommand>,
    chunks: SyncSender<Chunk>,
    read_generation: &ReadGeneration,
) {
    let mut generation = 0;
    let mut pending: Option<Chunk> = None;
    let mut ended = false;
    loop {
        let command = if ended && pending.is_none() {
            match commands.recv() {
                Ok(command) => Some(command),
                Err(_) => return,
            }
        } else {
            match commands.try_recv() {
                Ok(command) => Some(command),
                Err(mpsc::TryRecvError::Empty) => None,
                Err(mpsc::TryRecvError::Disconnected) => return,
            }
        };
        if let Some(mut command) = command {
            while let Ok(newer) = commands.try_recv() {
                command = newer;
            }
            generation = command.generation;
            read_generation.start(generation);
            pending = source.seek_ms(command.target_ms).err().map(|error| Chunk {
                generation,
                data: Err(error),
                end_ms: source.position_ms(),
            });
            ended = pending.is_some();
        }

        let chunk = pending.take().unwrap_or_else(|| {
            let mut pcm = Vec::new();
            let result = source.read_frames(&mut pcm, FRAMES_PER_CHUNK).map(|_| pcm);
            ended = result.as_ref().map_or(true, Vec::is_empty);
            Chunk {
                generation,
                data: result,
                end_ms: source.position_ms(),
            }
        });
        match chunks.try_send(chunk) {
            Ok(()) => {}
            Err(TrySendError::Full(chunk)) => {
                pending = Some(chunk);
                thread::sleep(Duration::from_millis(2));
            }
            Err(TrySendError::Disconnected(_)) => return,
        }
    }
}

impl PcmSource for BufferedPcm {
    fn format_info(&self) -> &AudioFormatInfo {
        &self.format
    }

    fn is_seekable(&self) -> bool {
        self.seekable
    }

    fn read_frames(&mut self, out: &mut Vec<f32>, max_frames: usize) -> AudioResult<usize> {
        out.clear();
        if self.ended || max_frames == 0 {
            return Ok(0);
        }
        while self.pending.is_empty() {
            match self.chunks.try_recv() {
                Ok(chunk) if chunk.generation == self.generation => {
                    self.pending = chunk.data?;
                    self.pending_end_ms = chunk.end_ms;
                    if self.pending.is_empty() {
                        self.ended = true;
                        return Ok(0);
                    }
                }
                Ok(_) => continue,
                Err(mpsc::TryRecvError::Empty) => return Err(AudioError::Buffering),
                Err(mpsc::TryRecvError::Disconnected) => {
                    return Err(AudioError::Internal("音频解码线程已退出".to_owned()));
                }
            }
        }
        let channels = self.format.channels.max(1) as usize;
        let count = self.pending.len().min(max_frames.saturating_mul(channels));
        if count == self.pending.len() {
            std::mem::swap(out, &mut self.pending);
        } else {
            out.extend(self.pending.drain(..count));
        }
        let remaining_ms = (self.pending.len() / channels) as u64 * 1000
            / u64::from(self.format.sample_rate.max(1));
        self.position_ms = self.pending_end_ms.saturating_sub(remaining_ms);
        Ok(count / channels)
    }

    fn seek_ms(&mut self, position_ms: u64) -> AudioResult<u64> {
        if !self.seekable {
            return Err(AudioError::UnsupportedFormat("音源暂不支持拖动".to_owned()));
        }
        self.generation = self.generation.wrapping_add(1);
        self.read_generation.request(self.generation);
        self.commands
            .send(SeekCommand {
                generation: self.generation,
                target_ms: position_ms,
            })
            .map_err(|_| AudioError::Internal("音频解码线程已退出".to_owned()))?;
        self.pending.clear();
        self.ended = false;
        Ok(self.position_ms)
    }

    fn position_ms(&self) -> u64 {
        self.position_ms
    }
}

impl Drop for BufferedPcm {
    fn drop(&mut self) {
        self.read_generation
            .request(self.generation.wrapping_add(1));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::engine::DesktopAudioEngine;

    struct WaitingSource {
        format: AudioFormatInfo,
        entered: mpsc::Sender<()>,
        resume: Receiver<()>,
    }

    impl PcmSource for WaitingSource {
        fn format_info(&self) -> &AudioFormatInfo {
            &self.format
        }
        fn read_frames(&mut self, _out: &mut Vec<f32>, _max_frames: usize) -> AudioResult<usize> {
            let _ = self.entered.send(());
            let _ = self.resume.recv_timeout(Duration::from_secs(2));
            Ok(0)
        }
        fn seek_ms(&mut self, position: u64) -> AudioResult<u64> {
            Ok(position)
        }
        fn position_ms(&self) -> u64 {
            0
        }
    }

    #[test]
    fn pause_and_seek_acknowledge_while_the_decoder_is_waiting() {
        let (entered, waiting) = mpsc::channel();
        let (release, resume) = mpsc::channel();
        let source = WaitingSource {
            format: AudioFormatInfo {
                sample_rate: 48_000,
                channels: 2,
                bit_depth: 16,
                duration_ms: 60_000,
                codec_name: "fictional".to_owned(),
            },
            entered,
            resume,
        };
        let buffered = BufferedPcm::start(Box::new(source), true, Arc::default()).unwrap();
        let engine = DesktopAudioEngine::start(true);
        engine
            .load_prepared(Box::new(buffered), None, false)
            .unwrap();
        waiting.recv_timeout(Duration::from_secs(1)).unwrap();
        let check = std::time::Instant::now();
        engine.pause_sync().unwrap();
        assert!(engine.seek_ms_with_generation(5_000).unwrap() > 0);
        assert!(check.elapsed() < Duration::from_millis(250));
        release.send(()).unwrap();
    }
}
