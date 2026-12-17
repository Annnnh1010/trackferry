package takeover

import (
	"context"
	"testing"
	"time"
)

func TestListEndsWhenItsTimeIsUp(t *testing.T) {
	d, sp, q, _ := queueSetup(t)
	q.until = time.Now().Add(-time.Second)
	d.turn(q)(EndPlayed)
	if len(sp.started) != 0 || d.queues["d1"] != nil {
		t.Fatal("went on")
	}
}

func TestRandomSongsAlwaysFollowASingleOne(t *testing.T) {
	d, sp, _, asked := queueSetup(t)
	d.Random = func(int) []int64 { return []int64{7, 8} }
	d.After("d1", "LX06", 7, nil, false)(EndPlayed)
	if len(sp.started) != 1 || (*asked)[0] != 8 { // 7 has just been heard
		t.Fatal(*asked)
	}
	if d.queues["d1"].until.IsZero() {
		t.Fatal("no end")
	}
}

// With nothing following a single song on its own, "next" still brings another one, not the same
// song again.
func TestNextAfterALoneSongDrawsAnother(t *testing.T) {
	d, sp, _, asked := queueSetup(t)
	d.Random = func(int) []int64 { return nil } // 单曲播完：停止
	d.Draw = func(int) []int64 { return []int64{7, 9} }
	d.After("d1", "LX06", 7, nil, true)
	*asked = nil
	if err := d.Skip(context.Background(), "d1", 1); err != nil {
		t.Fatal(err)
	}
	if len(sp.started) != 1 || len(*asked) == 0 || (*asked)[len(*asked)-1] != 9 {
		t.Fatal(*asked)
	}
}
