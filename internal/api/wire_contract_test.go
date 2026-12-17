package api

import (
	"bytes"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"trackferry/internal/online"
	"trackferry/internal/store"

	"gopkg.in/yaml.v3"
)

func TestClientOpenAPIRegistration(t *testing.T) {
	data, err := os.ReadFile("../../docs/openapi-client-v1.yaml")
	if err != nil {
		t.Fatal(err)
	}
	var spec struct {
		Paths map[string]map[string]struct {
			Security  []map[string][]string `yaml:"security"`
			Responses map[string]any        `yaml:"responses"`
		} `yaml:"paths"`
	}
	if err := yaml.Unmarshal(data, &spec); err != nil {
		t.Fatal(err)
	}
	server := &Server{}
	server.mountClientV1(http.NewServeMux())
	registered := server.RegisteredRoutes()
	for path, methods := range spec.Paths {
		for method, operation := range methods {
			pattern := strings.ToUpper(method) + " " + strings.Replace(path, "/cover/{id}", "/cover/{id...}", 1)
			role, exists := registered[pattern]
			if !exists {
				t.Errorf("文档路由未注册 %s", pattern)
				continue
			}
			delete(registered, pattern)
			if len(operation.Responses) == 0 {
				t.Errorf("缺少响应说明 %s", pattern)
			}
			schemes := map[string]bool{}
			for _, option := range operation.Security {
				for name := range option {
					schemes[name] = true
				}
			}
			valid := map[RouteRole]bool{
				RoutePublic: len(operation.Security) == 0,
				RouteClient: schemes["DeviceBearer"] && !schemes["WebSession"] && !schemes["AdminAuth"],
				RouteAdmin:  schemes["AdminAuth"] && !schemes["WebSession"] && !schemes["DeviceBearer"],
				RouteMember: schemes["WebSession"] && schemes["DeviceBearer"],
			}
			if !valid[role] || schemes["DeviceQueryToken"] != (path == clientAPI+"/live") {
				t.Errorf("接口身份不一致 %s 服务端 %s 文档 %v", pattern, role, schemes)
			}
		}
	}
	for pattern := range registered {
		t.Errorf("缺少接口说明 %s", pattern)
	}
}

// TestGoRustWireContractGolden 锁定 Go 服务端真实结构体 JSON 输出与 Rust tf-core 契约文件一致。
// 如服务端调整了对外字段，执行：
//
//	UPDATE_GOLDEN=1 go test ./internal/api -run TestGoRustWireContractGolden
//
// 然后同步运行 `cd native-core && cargo test -p tf-core --test go_wire_contract` 校验 Rust 反序列化。
func TestGoRustWireContractGolden(t *testing.T) {
	row := store.TrackRow{
		ID:         4201,
		Title:      "夜渡潮声",
		Artist:     "陳奕迅 / 溫嵐",
		Album:      "港湾手记",
		AlbumID:    "alb-harbor",
		DurationMS: 234500,
		Format:     "flac",
		SampleRate: 96000,
		Bits:       24,
		Size:       38400123,
		Cover:      "cov-4201",
		Favorite:   true,
		AddedMS:    1730000000000,
		TrackNo:    3,
		DiscNo:     1,
	}

	// 严格使用真实 Go 服务端响应结构序列化，全部采用虚构数据
	syncResp := map[string]any{
		"version":           128,
		"latest_version":    128,
		"full_sync":         true,
		"has_more":          false,
		"next_cursor":       0,
		"catalog_tag":       "cat-v128-abc",
		"tracks":            []clientTrack{clientTrackFrom(row)},
		"deleted_track_ids": []int64{99},
		"albums": []clientAlbumSummary{
			{
				ID:      "alb-harbor",
				Name:    "港湾手记",
				Artist:  "陳奕迅",
				Cover:   "cov-4201",
				Tracks:  1,
				AddedMS: 1730000000000,
			},
		},
		"artists": []clientArtistSummary{
			{
				Name:   "陈奕迅",
				Cover:  "cov-4201",
				Tracks: 1,
				Albums: 1,
			},
		},
		"playlists": []clientPlaylistSummary{
			{
				ID:        "feiniu~pl-10",
				Name:      "海风常听",
				Source:    "feiniu",
				Count:     12,
				Cover:     "cov-pl-10",
				ReadOnly:  false,
				CanManage: false,
				Managers:  []store.ListManager{{ID: 2, Name: "妈妈"}},
			},
		},
		"deleted_playlist_ids": []string{"local~old"},
	}

	onlineCand := online.Candidate{
		Key:        "subsonic-1:song-88",
		Source:     "subsonic-1",
		Origin:     "tx",
		Title:      "测试晴空",
		Artist:     "林渡舟",
		Album:      "晨雾",
		DurationMS: 269000,
		Cover:      "cov-online-88",
		Note:       "FLAC 无损",
		Restricted: false,
	}

	listener := userPrincipal(store.User{ID: 2, Role: store.RoleMember, DisplayName: "听众", ExperiencePolicy: store.LocalOnly, ExperienceMode: store.LocalPlayer}, "test", "")
	identity, access := (&Server{}).buildUserCapabilities(t.Context(), listener)
	golden := map[string]any{
		"client_me":        map[string]any{"user": identity, "can": access, "experience": listener.experienceView(), "server_id": "test-server"},
		"library_sync":     syncResp,
		"online_candidate": onlineCand,
		"song_tech": map[string]any{
			"known":       true,
			"format":      "flac",
			"kbps":        1024,
			"sample_rate": 44100,
			"bits":        24,
			"tier":        "hires",
			"label":       "FLAC 24bit 44.1kHz",
			"source":      "subsonic-1",
			"upstream":    "kw",
			"origin":      "server",
			"origin_name": "曲库",
			"brand":       "subsonic",
		},
		"here_list": map[string]any{
			"list":  "接着随机放",
			"songs": []clientTrack{clientTrackFrom(row)},
		},
		"playlists_envelope": map[string]any{
			"playlists": []map[string]any{
				{
					"guid":       "feiniu~pl-10",
					"name":       "海风常听",
					"trackCount": 12,
					"local":      false,
					"from":       "飞牛音乐",
					"read_only":  false,
				},
			},
			"sources": []map[string]any{
				{"id": "local", "name": "TrackFerry 本地", "can_create": true},
				{"id": "feiniu", "name": "飞牛音乐", "can_create": true},
			},
		},
		"online_shelf_page": map[string]any{
			"page":  1,
			"total": 178,
			"more":  true,
			"items": []map[string]any{
				{
					"kind":   "artist",
					"source": "subsonic-1",
					"origin": "tx",
					"id":     "art-mock-1",
					"name":   "林渡舟",
					"cover":  "cov-art-1",
					"songs":  0,
					"albums": 43,
				},
			},
		},
		"speaker_control": map[string]any{
			"volume": 52,
			"mode":   "shuffle",
			"count":  501,
			"list":   "接着随机放",
			"aside":  false,
		},
		"speaker_queue": map[string]any{
			"list":  "接着随机放",
			"mode":  "shuffle",
			"total": 501,
			"left":  441,
			"aside": false,
			"wishes": []map[string]any{
				{
					"wish":        7,
					"title":       "测试下一首",
					"artist":      "林渡舟",
					"duration_ms": 210000,
					"source":      "subsonic-1",
					"origin":      "kw",
					"online":      "subsonic-1:song-88",
				},
			},
			"songs": []map[string]any{
				{
					"id":          4201,
					"at":          1,
					"title":       "夜渡潮声",
					"artist":      "陳奕迅 / 溫嵐",
					"duration_ms": 234500,
					"automatic":   true,
				},
			},
		},
		"live_hello": map[string]any{
			"now_ms": 1730000100000,
			"flows": []map[string]any{
				{
					"id":        10,
					"kind":      "push",
					"device_id": "sp-mock-1",
					"device":    "测试书房音箱",
					"done":      false,
					"route": map[string]any{
						"decision":    "takeover",
						"title":       "测试晴空",
						"artist":      "林渡舟",
						"album":       "晨雾",
						"cover":       "cov-online-88",
						"duration_ms": 269000,
						"online":      "subsonic-1:song-88",
						"source":      "subsonic-1",
						"origin":      "kw",
					},
					"run": map[string]any{"id": 77, "outcome": "running"},
					"player": map[string]any{
						"phase":   "playing",
						"elapsed": 120000,
						"at_ms":   1730000097000,
						"volume":  52,
						"ours":    true,
					},
				},
			},
			"pulses": map[string]any{
				"sp-mock-1": map[string]any{
					"device_id": "sp-mock-1",
					"name":      "测试书房音箱",
					"state":     "listening",
				},
			},
		},
	}

	got, err := json.MarshalIndent(golden, "", "  ")
	if err != nil {
		t.Fatalf("序列化 Golden JSON 失败: %v", err)
	}
	got = append(got, '\n')

	goldenPath := filepath.Join("..", "..", "native-core", "crates", "tf-core", "testdata", "go_wire_golden.json")
	if os.Getenv("UPDATE_GOLDEN") == "1" {
		if err := os.MkdirAll(filepath.Dir(goldenPath), 0o755); err != nil {
			t.Fatalf("创建 testdata 目录失败: %v", err)
		}
		if err := os.WriteFile(goldenPath, got, 0o644); err != nil {
			t.Fatalf("写入 Golden JSON 失败: %v", err)
		}
		return
	}

	want, err := os.ReadFile(goldenPath)
	if err != nil {
		t.Fatalf("读取 Golden JSON 失败（请运行 UPDATE_GOLDEN=1 go test ./internal/api -run TestGoRustWireContractGolden）: %v", err)
	}
	if !bytes.Equal(bytes.TrimSpace(got), bytes.TrimSpace(want)) {
		t.Fatalf("Go 服务端对外 JSON 契约已变更，与 %s 不一致；请更新 Golden 并同步校验 Rust tf-core！", goldenPath)
	}
}
