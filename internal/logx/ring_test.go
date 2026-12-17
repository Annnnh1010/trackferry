package logx

import (
	"bytes"
	"path/filepath"
	"strings"
	"testing"
)

func TestRingSanitizeAndQuery(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "events.jsonl")
	ring := NewRing(10, path)

	var out bytes.Buffer
	log := NewWithRing(&out, "", false, ring)
	log.Info("音源　请求 Subsonic", "地址", "http://nas:4533/rest/stream?id=1&u=alice&t=deadbeef&s=salt123&p=enc:123", "token", "secret-val")
	log.Warn("接管　推流失败", "流", "http://192.168.1.2:18561/stream/abcdef1234567890.mp3")

	all := ring.Query("", "", "", 20)
	if len(all) != 2 {
		t.Fatalf("应记录 2 条日志，实际 %d", len(all))
	}
	if all[0].Level != "warn" || all[0].Topic != "接管" {
		t.Fatalf("最新条应为接管 warn，实际 %+v", all[0])
	}
	if !strings.Contains(all[0].Attrs["流"], "/stream/<redacted>") {
		t.Fatalf("取流令牌未脱敏：%q", all[0].Attrs["流"])
	}
	if all[1].Attrs["token"] != "<redacted>" {
		t.Fatalf("token 属性未脱敏：%q", all[1].Attrs["token"])
	}
	addr := all[1].Attrs["地址"]
	for _, leak := range []string{"alice", "deadbeef", "salt123", "enc:123"} {
		if strings.Contains(addr, leak) {
			t.Fatalf("Subsonic 查询参数 %q 泄露：%q", leak, addr)
		}
	}

	// 重启恢复验证
	ring2 := NewRing(10, path)
	restored := ring2.Query("", "音源", "", 10)
	if len(restored) != 1 || restored[0].Topic != "音源" {
		t.Fatalf("重启后未能从 JSONL 恢复日志：%+v", restored)
	}
}
