// Package space keeps everything the program caches under one limit: the online songs kept,
// the MP3s converted, the platforms' cover pictures and the library's small covers. Past the
// limit, what was used longest ago goes first, whatever it is. What was used in the last few
// minutes stays even then: a song is being played, a conversion streamed.
package space

import (
	"io/fs"
	"math"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Limits, in MB. NoLimit leaves only the disk's own end.
const (
	NoLimit   = -1
	DefaultMB = 4096
	MinMB     = 512
	MaxMB     = 100 << 10
)

// Valid reports whether mb can be the limit.
func Valid(mb int) bool { return mb == NoLimit || mb >= MinMB && mb <= MaxMB }

// Bytes is mb as bytes; no limit is the largest.
func Bytes(mb int) int64 {
	if mb == NoLimit {
		return math.MaxInt64
	}
	return int64(mb) << 20
}

// Item is one thing kept.
type Item struct {
	Size int64
	Used time.Time
	Drop func() bool // removes it; false when it could not be
}

// Part is a kind of thing kept.
type Part interface {
	Items() []Item
}

// Files is a folder of plain files; Match picks the ones it keeps (nil: all but half-written ones).
type Files struct {
	Dir   string
	Where func() string // set: where the folder is now, for one that may move; Dir is not read
	Top   bool          // only the folder itself, not below it
	Match func(name string) bool
}

// Items lists the files, used as their times say: readers touch them.
func (f Files) Items() []Item {
	var out []Item
	f.Walk(func(p string, fi fs.FileInfo) {
		out = append(out, Item{Size: fi.Size(), Used: fi.ModTime(), Drop: func() bool { return os.Remove(p) == nil }})
	})
	return out
}

// Real is where the folder really is: the 飞牛 app links it to a cache folder of the user's.
func (f Files) Real() string {
	dir := f.Dir
	if f.Where != nil {
		dir = f.Where()
	}
	if r, err := filepath.EvalSymlinks(dir); err == nil {
		return r
	}
	return dir
}

// Walk visits the files that are kept.
func (f Files) Walk(visit func(p string, fi fs.FileInfo)) {
	root := f.Real() // a walk does not follow a link it starts at
	filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		switch {
		case err != nil:
			return nil
		case d.IsDir():
			if f.Top && p != root {
				return fs.SkipDir
			}
			return nil
		case !d.Type().IsRegular() || strings.HasSuffix(d.Name(), ".part") || f.Match != nil && !f.Match(d.Name()):
			return nil
		}
		if fi, err := d.Info(); err == nil {
			visit(p, fi)
		}
		return nil
	})
}

// Fresh is how recently used a thing stays, over the limit or not.
const Fresh = 10 * time.Minute

// settle is how long a burst of writes is waited out before one trim.
const settle = 3 * time.Second

// Budget holds the parts to one limit. Safe for concurrent use.
type Budget struct {
	parts []Part
	limit atomic.Int64
	mu    sync.Mutex // one trim at a time
	due   atomic.Bool
	now   func() time.Time
}

// New holds parts to limitMB.
func New(limitMB int, parts ...Part) *Budget {
	b := &Budget{parts: parts, now: time.Now}
	b.limit.Store(Bytes(limitMB))
	return b
}

// Add holds one more part.
func (b *Budget) Add(p Part) {
	b.mu.Lock()
	b.parts = append(b.parts, p)
	b.mu.Unlock()
}

// SetLimit changes the limit; what no longer fits goes at once.
func (b *Budget) SetLimit(mb int) {
	b.limit.Store(Bytes(mb))
	b.Trim()
}

// LimitMB is the limit, or NoLimit.
func (b *Budget) LimitMB() int {
	l := b.limit.Load()
	if l == math.MaxInt64 {
		return NoLimit
	}
	return int(l >> 20)
}

// Grew says something was written: a trim follows shortly, once for a burst.
func (b *Budget) Grew() {
	if b == nil || b.due.Swap(true) {
		return
	}
	time.AfterFunc(settle, func() {
		b.due.Store(false)
		b.Trim()
	})
}

// Trim drops what was used longest ago until everything fits, never what is fresh.
// It returns what is kept, in bytes.
func (b *Budget) Trim() int64 {
	b.mu.Lock()
	defer b.mu.Unlock()
	var all []Item
	var total int64
	for _, p := range b.parts {
		for _, it := range p.Items() {
			all = append(all, it)
			total += it.Size
		}
	}
	limit := b.limit.Load()
	if total <= limit {
		return total
	}
	slices.SortFunc(all, func(x, y Item) int { return x.Used.Compare(y.Used) })
	fresh := b.now().Add(-Fresh)
	for _, it := range all {
		if total <= limit || it.Used.After(fresh) {
			break
		}
		if it.Drop() {
			total -= it.Size
		}
	}
	return total
}
