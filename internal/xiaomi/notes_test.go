package xiaomi

import "testing"

func TestWantsMP3(t *testing.T) {
	for _, c := range []struct {
		hw      string
		on, off bool
		want    bool
	}{
		{"L05B", false, false, true}, // nobody chose: the model decides
		{"l05b", false, true, false}, // switched off
		{"LX06", false, false, false},
		{"LX06", true, false, true},
	} {
		if got := WantsMP3(c.hw, c.on, c.off); got != c.want {
			t.Errorf("%+v: %v", c, got)
		}
	}
}
