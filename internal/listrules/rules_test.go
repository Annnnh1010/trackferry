package listrules

import (
	"slices"
	"testing"
)

func TestUpcomingFollowsSharedCases(t *testing.T) {
	for _, c := range Cases {
		if got := Upcoming(c.Count, c.Pos, c.Mode); !slices.Equal(got, c.Want) {
			t.Errorf("Upcoming(%d, %d, %q) = %v, want %v", c.Count, c.Pos, c.Mode, got, c.Want)
		}
	}
}
