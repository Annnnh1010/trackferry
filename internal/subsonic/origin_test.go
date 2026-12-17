package subsonic

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

func TestResolveOriginAntiCorruptionBoundaries(t *testing.T) {
	// 1. 标准 path 目录层级优先（即使在标准本地曲库服务器上也符合 Subsonic Child.path 语义）
	if got := ResolveSongOrigin("navidrome", Song{ID: "9f8a12b3", Path: "QQ音乐/周杰伦/晴天.flac", IsLocal: true}); got != "qq" {
		t.Fatalf("expected path directory origin qq on standard server, got %q", got)
	}
	if got := ResolveSongOrigin("gonic", Song{ID: "tr-1024", Path: "media/汽水音乐/向云端.flac"}); got != "qishui" {
		t.Fatalf("expected second-level path directory origin qishui, got %q", got)
	}

	// 2. 标准本地曲库软件品牌与 IsLocal 条目严格遵守 Opaque ID 契约，绝不拆解 ID
	for _, brand := range []string{"navidrome", "gonic", "airsonic", "airsonic-advanced", "funkwhale", "lms", "ampache"} {
		if got := ResolveSongOrigin(brand, Song{ID: "tx_0039MnYb0qxYhV", AlbumID: "alb_wy_100"}); got != "" {
			t.Fatalf("expected opaque ID untouched on standard brand %s, got %q", brand, got)
		}
		if got := ResolveAlbumOrigin(brand, Album{ID: "alb_qishui_8899"}); got != "" {
			t.Fatalf("expected album opaque ID untouched on standard brand %s, got %q", brand, got)
		}
	}
	if got := ResolveSongOrigin("", Song{ID: "tx_0039MnYb0qxYhV", IsLocal: true}); got != "" {
		t.Fatalf("expected IsLocal song opaque ID untouched, got %q", got)
	}

	// 3. 连字符（-）或冒号形式的随机哈希/UUID 绝不误判为平台前缀
	for _, id := range []string{"bd-9f8a12b3", "qq-1024", "ne-abcd", "tx:9981", "wy_"} {
		if got := ResolveSongOrigin("", Song{ID: id}); got != "" {
			t.Fatalf("expected non-namespace ID %q not misclassified, got %q", id, got)
		}
	}

	// 4. 虚拟目录命名空间（严格下划线分隔）解析与本地前缀排除
	cases := []struct {
		song Song
		want string
	}{
		{Song{ID: "tx_0039MnYb0qxYhV"}, "qq"},
		{Song{ID: "qishui_7382910"}, "qishui"},
		{Song{ID: "wy_186016"}, "netease"},
		{Song{ID: "kw_5521"}, "kuwo"},
		{Song{ID: "kg_8821"}, "kugou"},
		{Song{ID: "mg_6610"}, "migu"},
		{Song{ID: "bili_BV1xx411c7mD"}, "bili"},
		{Song{ID: "ytm_dQw4w9WgXcQ"}, "ytm"},
		{Song{ID: "apple_1440857781"}, "apple"},
		{Song{ID: "plain", AlbumID: "alb_qishui_8899"}, "qishui"},
		{Song{ID: "plain", ArtistID: "art_tx_0025NhlN2yWrP4"}, "qq"},
		{Song{ID: "local_9981"}, ""},
		{Song{ID: "lalb_12"}, ""},
		{Song{ID: "plainid", Path: "qq/周杰伦 - 晴天.flac"}, "qq"},
	}
	for _, tc := range cases {
		if got := ResolveSongOrigin("", tc.song); got != tc.want {
			t.Fatalf("ResolveSongOrigin(%+v) = %q, want %q", tc.song, got, tc.want)
		}
	}

	if got := NeteaseSongID("wy_186016"); got != "186016" {
		t.Fatalf("NeteaseSongID(wy_186016) = %q, want 186016", got)
	}
	if got := NeteaseSongID("tx_186016"); got != "" {
		t.Fatalf("NeteaseSongID(tx_186016) = %q, want empty", got)
	}
}

func TestCleanArtistAndKnownBrand(t *testing.T) {
	got := cleanArtist("Unknown Artist", "", []ArtistRef{{Name: "周杰伦"}, {Name: "费玉清"}, {Name: "Unknown"}})
	if got != "周杰伦 / 费玉清" {
		t.Fatalf("cleanArtist got %q", got)
	}
	if cleanAlbum("Unknown Album") != "" {
		t.Fatalf("expected placeholder album stripped")
	}
	if knownBrand("Navidrome") != "navidrome" {
		t.Fatalf("expected navidrome brand preserved")
	}
	if knownBrand("custom-catalog-v2") != "" {
		t.Fatalf("expected unknown server brand normalized to empty")
	}
}

func TestBilingualStructuredLyricsAndPlaceholderFilter(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		switch r.URL.Path {
		case "/rest/getLyricsBySongId.view":
			if r.URL.Query().Get("id") == "bilingual" {
				_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[
					{"lang":"und","synced":true,"line":[{"start":-1000,"value":"[kuwo:027]"},{"start":1000,"value":"Stay with me"},{"start":5200,"value":"Second line"}]},
					{"lang":"zh","synced":true,"line":[{"start":1007,"value":"请留在我身边"},{"start":5450,"value":"第二句译文"}]}
				]}}}`))
				return
			}
			_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[]}}}`))
		case "/rest/getLyrics.view":
			_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok","version":"1.16.1","lyrics":{"value":"Lyrics not found in library. Please use getLyricsBySongId instead."}}}`))
		}
	}))
	defer srv.Close()

	u, _ := url.Parse(srv.URL)
	salt, tok := Token("pass")
	cl := TokenClient(u, "alice", salt, tok, srv.Client())

	lrc, err := cl.Lyrics(context.Background(), Song{ID: "bilingual", Title: "Stay With Me", Artist: "Miki"})
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(lrc, "kuwo:027") || strings.Contains(lrc, "-") {
		t.Fatalf("expected metadata/negative line stripped, got:\n%s", lrc)
	}
	if !strings.Contains(lrc, "[00:01.00]Stay with me\n[00:01.00]请留在我身边") {
		t.Fatalf("expected bilingual lines snapped to identical timestamp, got:\n%s", lrc)
	}
	if !strings.Contains(lrc, "[00:05.20]Second line\n[00:05.20]第二句译文") {
		t.Fatalf("expected second bilingual pair snapped within 350ms, got:\n%s", lrc)
	}

	empty, err := cl.Lyrics(context.Background(), Song{ID: "missing", Title: "None", Artist: "Nobody"})
	if err != nil || empty != "" {
		t.Fatalf("expected placeholder error string filtered out, got %q err=%v", empty, err)
	}
}
