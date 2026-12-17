package acquire_test

import (
	"bytes"
	"context"
	"crypto/md5"
	"encoding/binary"
	"encoding/hex"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"trackferry/internal/acquire"
	"trackferry/internal/audio"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/online"
	"trackferry/internal/store"
	"trackferry/internal/subsonic"
)

func testFLACBytes() []byte {
	var buf bytes.Buffer
	buf.WriteString("fLaC")
	si := make([]byte, 34)
	v := uint64(44100)<<44 | uint64(1)<<41 | uint64(15)<<36 | uint64(441000)
	binary.BigEndian.PutUint64(si[10:18], v)
	buf.Write([]byte{0x80 | 0, 0, 0, 34})
	buf.Write(si)
	buf.Write(bytes.Repeat([]byte{0xff, 0xf8, 0x69, 0x18, 0x11, 0x22, 0x33, 0x44}, 32))
	return buf.Bytes()
}

func testJPEGBytes() []byte {
	return []byte{0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0xff, 0xd9}
}

// mockLibServer 模拟对接同一下载目录的自建曲库服务器（例如飞牛音乐）：
// 收到 TriggerScan 后扫描磁盘上的新音频文件，生成带 fn: 前缀的曲目并记录收藏与歌单写入。
type mockLibServer struct {
	dir string

	mu        sync.Mutex
	scans     int
	tracks    []store.TrackRow
	favs      map[string]bool
	playlists map[string][]string
}

func newMockLibServer(dir string) *mockLibServer {
	return &mockLibServer{
		dir:       dir,
		favs:      map[string]bool{},
		playlists: map[string][]string{"pl-drive": {}},
	}
}

func (m *mockLibServer) Kind() string   { return library.KindFeiniu }
func (m *mockLibServer) Name() string   { return "飞牛音乐" }
func (m *mockLibServer) Prefix() string { return "fn:" }
func (m *mockLibServer) Linked() bool   { return true }
func (m *mockLibServer) Ready() bool    { return true }

func (m *mockLibServer) TriggerScan(_ context.Context) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.scans++
	_ = filepath.WalkDir(m.dir, func(p string, d os.DirEntry, err error) error {
		if err != nil || d.IsDir() || strings.HasPrefix(d.Name(), ".") {
			return nil
		}
		ext := strings.ToLower(filepath.Ext(p))
		if ext != ".flac" && ext != ".mp3" {
			return nil
		}
		meta, merr := audio.ReadFile(p, ext)
		if merr != nil || meta.Title == "" {
			return nil
		}
		guid := "guid-" + filepath.Base(p)
		pathKey := "fn:" + guid
		if slices.ContainsFunc(m.tracks, func(t store.TrackRow) bool { return t.Path == pathKey }) {
			return nil
		}
		fi, _ := d.Info()
		m.tracks = append(m.tracks, store.TrackRow{
			Path:       pathKey,
			GUID:       guid,
			Root:       "音乐",
			Size:       fi.Size(),
			Title:      meta.Title,
			Artist:     meta.Artist,
			Album:      meta.Album,
			DurationMS: meta.Duration.Milliseconds(),
			Format:     strings.TrimPrefix(ext, "."),
			SampleRate: meta.SampleRate,
			Bits:       meta.Bits,
			Tagged:     true,
		})
		return nil
	})
	return nil
}

func (m *mockLibServer) RecentRows(_ context.Context, _ string, _ int) ([]library.Row, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]library.Row, 0, len(m.tracks))
	for _, t := range m.tracks {
		t.Favorite = m.favs[t.GUID]
		out = append(out, library.Row{Track: t})
	}
	return out, nil
}

func (m *mockLibServer) Rows(ctx context.Context, page, _ int) ([]library.Row, int, error) {
	if page > 1 {
		return nil, 0, nil
	}
	rows, err := m.RecentRows(ctx, "", 100)
	return rows, len(rows), err
}

func (m *mockLibServer) Open(context.Context, string, string) (*http.Response, error) {
	return nil, os.ErrNotExist
}
func (m *mockLibServer) MP3(context.Context, string, int, int, io.Writer) (time.Duration, error) {
	return 0, os.ErrNotExist
}
func (m *mockLibServer) Cover(context.Context, string, string) (*http.Response, error) {
	return nil, os.ErrNotExist
}
func (m *mockLibServer) Lyrics(context.Context, string) (string, error) { return "", nil }

func (m *mockLibServer) Favorite(_ context.Context, guid string, on bool) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.favs[guid] = on
	return nil
}

func (m *mockLibServer) Favorites(_ context.Context) ([]library.RemoteSong, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	var out []library.RemoteSong
	for _, t := range m.tracks {
		if m.favs[t.GUID] {
			out = append(out, library.RemoteSong{GUID: t.GUID, Title: t.Title, Artist: t.Artist, Album: t.Album, DurationMS: t.DurationMS})
		}
	}
	return out, nil
}

func (m *mockLibServer) Playlists(_ context.Context) ([]library.RemoteList, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return []library.RemoteList{{GUID: "pl-drive", Name: "开车歌单", Tracks: len(m.playlists["pl-drive"])}}, nil
}

func (m *mockLibServer) PlaylistSongs(_ context.Context) ([]library.RemoteSong, error) {
	return nil, nil
}

func (m *mockLibServer) PutInPlaylist(_ context.Context, playlist, guid string, on bool) (bool, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	cur := m.playlists[playlist]
	has := slices.Contains(cur, guid)
	if on && !has {
		m.playlists[playlist] = append(cur, guid)
		return true, nil
	}
	return false, nil
}

// PlaylistSongs 实现 library.Server 接口签名。
func (m *mockLibServer) PlaylistSongsByID(_ context.Context, id string) ([]library.RemoteSong, error) {
	return nil, nil
}

type fullMockServer struct {
	*mockLibServer
}

func (f fullMockServer) PlaylistSongs(_ context.Context, id string) ([]library.RemoteSong, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	var out []library.RemoteSong
	for _, guid := range f.playlists[id] {
		for _, t := range f.tracks {
			if t.GUID == guid {
				out = append(out, library.RemoteSong{GUID: t.GUID, Title: t.Title, Artist: t.Artist, Album: t.Album, DurationMS: t.DurationMS})
			}
		}
	}
	return out, nil
}

func TestAutoDownloadClosedLoopForFavoritePlaylistAndMissing(t *testing.T) {
	ctx := t.Context()
	tmp := t.TempDir()
	downloadDir := filepath.Join(tmp, "downloads")
	if err := os.MkdirAll(downloadDir, 0o755); err != nil {
		t.Fatal(err)
	}

	// 独立模拟外部音频 CDN，验证 302 跨域重定向下载
	cdn := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "" || r.Header.Get("Cookie") != "" {
			t.Errorf("redirect leaked credentials to external CDN")
		}
		w.Header().Set("Content-Type", "audio/flac")
		_, _ = w.Write(testFLACBytes())
	}))
	defer cdn.Close()
	// 在本地单元测试中放行回环 CDN 端口
	online.AllowServer(strings.TrimPrefix(cdn.URL, "http://"))
	defer online.ForgetServer(strings.TrimPrefix(cdn.URL, "http://"))

	// 模拟标准 Subsonic 服务器
	subSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		sum := md5.Sum([]byte("s3cret" + q.Get("s")))
		if q.Get("u") != "alice" || q.Get("t") != hex.EncodeToString(sum[:]) {
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"auth failed"}}}`)
			return
		}
		switch r.URL.Path {
		case "/rest/ping.view":
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","type":"custom-aggregator","serverVersion":"2.0","openSubsonic":true}}`)
		case "/rest/getScanStatus.view":
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","scanStatus":{"scanning":false,"count":10}}}`)
		case "/rest/search3.view":
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[
				{"id":"qishui_9001","title":"向云端","artist":"Unknown Artist","artists":[{"id":"art_qishui_1","name":"小霞"},{"id":"art_qishui_2","name":"海洋Bo"}],"album":"向云端","albumId":"alb_qishui_9","coverArt":"cov_9001","duration":251,"suffix":"flac","bitRate":980},
				{"id":"tx_8002","title":"夜曲","artist":"周杰伦","album":"十一月的萧邦","coverArt":"cov_8002","duration":226,"suffix":"flac","bitRate":1020}
			]}}}`)
		case "/rest/getSong.view":
			w.Header().Set("Content-Type", "application/json")
			if q.Get("id") == "tx_8002" {
				_, _ = io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","song":{"id":"tx_8002","title":"夜曲","artist":"周杰伦","album":"十一月的萧邦","coverArt":"cov_8002","duration":226,"suffix":"flac","bitRate":1020,"year":2005,"track":1}}}`)
				return
			}
			_, _ = io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","song":{"id":"qishui_9001","title":"向云端","artist":"Unknown Artist","artists":[{"id":"art_qishui_1","name":"小霞"},{"id":"art_qishui_2","name":"海洋Bo"}],"album":"向云端","albumId":"alb_qishui_9","coverArt":"cov_9001","duration":251,"suffix":"flac","bitRate":980,"year":2023}}}`)
		case "/rest/download.view", "/rest/stream.view":
			http.Redirect(w, r, cdn.URL+"/track.flac", http.StatusFound)
		case "/rest/getCoverArt.view":
			// 复现非标准 image/jpg Content-Type
			w.Header().Set("Content-Type", "image/jpg")
			_, _ = w.Write(testJPEGBytes())
		case "/rest/getLyricsBySongId.view":
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[
				{"lang":"und","synced":true,"line":[{"start":1000,"value":"向云端 山那边"}]},
				{"lang":"zh","synced":true,"line":[{"start":1005,"value":"Toward the clouds"}]}
			]}}}`)
		}
	}))
	defer subSrv.Close()

	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	st, err := store.Open(ctx, filepath.Join(tmp, "tf.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	lib := library.New(filepath.Join(tmp, "music"), st, log)
	feiniuMock := fullMockServer{newMockLibServer(downloadDir)}
	lib.Servers = []library.Server{feiniuMock}
	if err := lib.SetServer(ctx, library.KindFeiniu, true); err != nil {
		t.Fatal(err)
	}
	if err := lib.Scan(ctx); err != nil {
		t.Fatal(err)
	}

	sources := online.New(log, srvClientForTest())
	sources.Remember = func(songs map[string]online.Saved) {
		rows := map[string]string{}
		for k, v := range songs {
			b, _ := v.Source, v
			_ = b
			raw := `{"source":"` + v.Source + `","id":"` + v.ID + `","origin":"` + v.Origin + `","title":"` + v.Title + `","artist":"` + v.Artist + `","album":"` + v.Album + `","listed_ms":251000}`
			rows[k] = raw
		}
		_ = st.RememberOnline(context.Background(), rows)
	}
	subMgr, err := subsonic.Open(filepath.Join(tmp, "subsonic.json"), sources)
	if err != nil {
		t.Fatal(err)
	}
	view, _, err := subMgr.Save(ctx, "", subsonic.Draft{Name: "自建曲库服", URL: subSrv.URL, User: "alice", Password: "s3cret"})
	if err != nil {
		t.Fatalf("subMgr.Save failed: %v", err)
	}
	if view.Type != "" {
		t.Fatalf("expected non-standard server type hidden, got %q", view.Type)
	}

	// 验证在线搜索能够提取汽水音乐与 QQ 音乐原始平台以及多歌手署名
	resSongs, _ := sources.Search(ctx, "向云端")
	if len(resSongs) < 2 {
		t.Fatalf("expected >=2 songs from subsonic search, got %d", len(resSongs))
	}
	if resSongs[0].Origin != "qishui" || resSongs[0].Artist != "小霞 / 海洋Bo" {
		t.Fatalf("unexpected first song: %+v", resSongs[0])
	}
	if resSongs[1].Origin != "qq" {
		t.Fatalf("unexpected second song origin: %+v", resSongs[1])
	}

	shelf := &lists.Service{St: st, Lib: lib, Online: sources, Log: log}
	if err := shelf.Start(ctx); err != nil {
		t.Fatal(err)
	}
	acq := acquire.New(downloadDir, st, lib, sources, subMgr, log)
	acq.ScanWait = 5 * time.Second
	acq.OnImportedFavorites = func(c context.Context, trackID int64, targets []string) error {
		_, werr := shelf.WriteFavorites(c, lists.Song{Track: trackID}, true, targets)
		return werr
	}
	acq.OnImportedPlaylists = func(c context.Context, trackID int64, playlistIDs []string) error {
		shelf.WritePlaylists(c, lists.Song{Track: trackID}, playlistIDs, true)
		return nil
	}
	acq.Start(ctx)
	shelf.Acquire = acq

	// 场景 1 & 2：对在线歌曲点击收藏并同时加入飞牛远端歌单
	songKey := resSongs[0].Key
	favResults, err := shelf.WriteFavorites(ctx, lists.Song{Key: songKey}, true, nil)
	if err != nil {
		t.Fatalf("WriteFavorites failed: %v", err)
	}
	hasLocalChanged := slices.ContainsFunc(favResults, func(r lists.WriteTarget) bool { return r.ID == "local" && r.Status == "changed" })
	hasFeiniuQueued := slices.ContainsFunc(favResults, func(r lists.WriteTarget) bool { return r.ID == "feiniu" && r.Status == "queued" })
	if !hasLocalChanged || !hasFeiniuQueued {
		t.Fatalf("expected local changed + feiniu queued, got %+v", favResults)
	}

	plResults := shelf.WritePlaylists(ctx, lists.Song{Key: songKey}, []string{"feiniu~pl-drive"}, true)
	if len(plResults) != 1 || (plResults[0].Status != "queued" && plResults[0].Status != "changed") {
		t.Fatalf("expected remote playlist write queued/changed, got %+v", plResults)
	}

	// 等待后台队列完成下载、内嵌标签、触发扫描与回写收藏+歌单
	deadline := time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		ov := acq.Overview(ctx)
		if len(ov.Tasks) > 0 && ov.Tasks[0].Status == acquire.StatusDone {
			break
		}
		time.Sleep(80 * time.Millisecond)
	}
	ov := acq.Overview(ctx)
	if len(ov.Tasks) == 0 || ov.Tasks[0].Status != acquire.StatusDone {
		t.Fatalf("expected task done, got %+v", ov.Tasks)
	}

	// 验证落盘音频文件已内嵌元数据、封面、双语歌词及旁路 .lrc
	savedAudio := filepath.Join(downloadDir, ov.Tasks[0].SavedPath)
	meta, err := audio.ReadFile(savedAudio, ".flac")
	if err != nil || meta.Title != "向云端" || !meta.Picture {
		t.Fatalf("saved FLAC tag mismatch: meta=%+v err=%v", meta, err)
	}
	embeddedLRC, err := audio.Lyrics(savedAudio, ".flac")
	if err != nil || !strings.Contains(embeddedLRC, "向云端 山那边") || !strings.Contains(embeddedLRC, "Toward the clouds") {
		t.Fatalf("saved FLAC lyrics mismatch: %q err=%v", embeddedLRC, err)
	}
	lrcBytes, err := os.ReadFile(strings.TrimSuffix(savedAudio, ".flac") + ".lrc")
	if err != nil || !strings.Contains(string(lrcBytes), "向云端 山那边") {
		t.Fatalf("expected companion .lrc written, err=%v", err)
	}

	// 验证飞牛音乐收到了收藏红心与远端歌单写入
	remoteFavs, _ := feiniuMock.Favorites(ctx)
	if !slices.ContainsFunc(remoteFavs, func(s library.RemoteSong) bool { return s.Title == "向云端" }) {
		t.Fatalf("expected remote library favorite synced, got %+v", remoteFavs)
	}
	remotePLSongs, _ := feiniuMock.PlaylistSongs(ctx, "pl-drive")
	if !slices.ContainsFunc(remotePLSongs, func(s library.RemoteSong) bool { return s.Title == "向云端" }) {
		t.Fatalf("expected remote playlist synced, got %+v", remotePLSongs)
	}

	// 场景 3 & 4：切换归档目录结构（歌手/专辑/歌手 - 歌名.flac），按歌名+歌手自动从 Subsonic 匹配补齐缺歌
	if _, err := acq.SaveSettings(ctx, acquire.Settings{AutoFavorite: true, AutoPlaylist: true, Layout: acquire.LayoutNested, LRC: true}); err != nil {
		t.Fatal(err)
	}
	tasks2, err := acq.Enqueue(ctx, []acquire.SongReq{{Title: "夜曲", Artist: "周杰伦"}}, nil, nil)
	if err != nil || len(tasks2) != 1 {
		t.Fatalf("Enqueue missing song failed: %v", err)
	}
	deadline = time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		cur := acq.Overview(ctx)
		if cur.Tasks[0].ID == tasks2[0].ID && cur.Tasks[0].Status == acquire.StatusDone {
			break
		}
		time.Sleep(80 * time.Millisecond)
	}
	nestedPath := filepath.Join(downloadDir, "周杰伦", "十一月的萧邦", "周杰伦 - 夜曲.flac")
	if _, err := os.Stat(nestedPath); err != nil {
		t.Fatalf("expected nested file at %s, err=%v", nestedPath, err)
	}
}

func srvClientForTest() *http.Client {
	return online.Client()
}
