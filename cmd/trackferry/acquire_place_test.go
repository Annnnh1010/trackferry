package main

import (
	"os"
	"path/filepath"
	"testing"
)

// 转存的「缓存目录」这一项指向哪里。
//
// 重点是第二个来源：飞牛把应用设置里选的目录写进数据目录旁边的 cache_dir 文件，
// 而飞牛装完之后不保证 cmd/ 还在（脚本只在安装、改设置那会儿临时跑），所以程序
// 必须自己读这个文件，不能只等 shell 的 export。
func TestAcquireCachePlace(t *testing.T) {
	// 应用数据目录的形状：<root>/data，设置文件在 <root>/cache_dir。
	root := t.TempDir()
	data := filepath.Join(root, "data")
	if err := os.MkdirAll(data, 0o755); err != nil {
		t.Fatal(err)
	}
	cache := t.TempDir()

	writeSetting := func(s string) {
		if err := os.WriteFile(filepath.Join(root, "cache_dir"), []byte(s+"\n"), 0o644); err != nil {
			t.Fatal(err)
		}
	}

	// 什么都没设、也没有 /cache：不列这一项。
	t.Setenv("TRACKFERRY_CACHE_DIR", "")
	os.Remove(filepath.Join(root, "cache_dir"))
	if got, _, _ := acquireCachePlace(data); got != "" {
		t.Fatalf("没有任何缓存目录时不该列，得到 %q", got)
	}

	// 只有 cache_dir 文件（脚本没 export）：也要认出来。
	writeSetting(cache)
	got, label, says := acquireCachePlace(data)
	if want := filepath.Join(cache, "downloads"); got != want {
		t.Fatalf("只靠 cache_dir 文件没认出来：root = %q, want %q", got, want)
	}
	if label != "缓存目录" || says == "" {
		t.Fatalf("label/says 不对：%q / %q", label, says)
	}

	// 环境变量优先于文件。
	env := t.TempDir()
	t.Setenv("TRACKFERRY_CACHE_DIR", env)
	if got, _, _ := acquireCachePlace(data); got != filepath.Join(env, "downloads") {
		t.Fatalf("环境变量该优先，得到 %q", got)
	}

	// 文件里的目录不存在（删了、或者还没授权）：当作没有。
	t.Setenv("TRACKFERRY_CACHE_DIR", "")
	writeSetting(filepath.Join(cache, "不存在"))
	if got, _, _ := acquireCachePlace(data); got != "" {
		t.Fatalf("目录不存在时不该列，得到 %q", got)
	}

	// 文件里写的就是数据目录：不重复列（下面已经有「数据目录」那一项）。
	writeSetting(data)
	if got, _, _ := acquireCachePlace(data); got != "" {
		t.Fatalf("和数据目录相同时不该重复列，得到 %q", got)
	}

	// 文件末尾多余的空行、空格、尾斜杠都要能认出来。
	writeSetting("  " + cache + "///  ")
	if got, _, _ := acquireCachePlace(data); got != filepath.Join(cache, "downloads") {
		t.Fatalf("带空白和尾斜杠时该认出来，得到 %q", got)
	}
}
