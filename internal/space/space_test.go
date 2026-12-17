package space

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

func put(t *testing.T, dir, name string, size int, age time.Duration) string {
	t.Helper()
	p := filepath.Join(dir, name)
	os.MkdirAll(filepath.Dir(p), 0o755)
	if err := os.WriteFile(p, make([]byte, size), 0o644); err != nil {
		t.Fatal(err)
	}
	at := time.Now().Add(-age)
	os.Chtimes(p, at, at)
	return p
}

// One limit over every part: the oldest go first, whichever part they are in, never the fresh.
func TestOneLimitForAll(t *testing.T) {
	a, c := t.TempDir(), t.TempDir()
	oldA := put(t, a, "x.mp3", 400<<10, 3*time.Hour)
	newA := put(t, a, "y.mp3", 400<<10, time.Minute)
	put(t, a, "z.part", 900<<10, 4*time.Hour) // half written: not counted, not touched
	oldC := put(t, c, "ab/1", 400<<10, 2*time.Hour)
	midC := put(t, c, "cd/2", 400<<10, time.Hour)
	b := New(1, Files{Dir: a, Top: true}, Files{Dir: c})
	b.limit.Store(900 << 10)
	if kept := b.Trim(); kept != 800<<10 {
		t.Fatal(kept)
	}
	for p, want := range map[string]bool{oldA: false, oldC: false, midC: true, newA: true} {
		if _, err := os.Stat(p); (err == nil) != want {
			t.Fatal(p, want)
		}
	}
	// Over the limit with only fresh things: they stay.
	b.limit.Store(1)
	put(t, c, "ef/3", 10, 0)
	b.Trim()
	if _, err := os.Stat(newA); err != nil {
		t.Fatal("dropped something in use")
	}
	if _, err := os.Stat(midC); err == nil {
		t.Fatal("kept an old one over the limit")
	}
}

func TestValid(t *testing.T) {
	if Valid(0) || Valid(100) || !Valid(NoLimit) || !Valid(DefaultMB) || Valid(MaxMB+1) {
		t.Fatal()
	}
}

// A folder linked elsewhere is walked where it really is.
func TestLinkedFolder(t *testing.T) {
	real, at := t.TempDir(), t.TempDir()
	put(t, real, "a.mp3", 10, time.Hour)
	link := filepath.Join(at, "mp3")
	if err := os.Symlink(real, link); err != nil {
		t.Skip(err)
	}
	f := Files{Dir: link, Top: true}
	if its := f.Items(); len(its) != 1 || f.Real() == link {
		t.Fatal(its, f.Real())
	}
}
