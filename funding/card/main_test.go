package main

import (
	"encoding/xml"
	"strings"
	"testing"

	"trackferry/funding"
)

func TestDraw(t *testing.T) {
	for _, raised := range []float64{0, 25, 499, 500, 750, 1000, 5000} {
		p := funding.Builtin()
		p.Raised, p.Backers = raised, 3
		s := draw(p)
		if err := xml.Unmarshal([]byte(s), new(struct{})); err != nil {
			t.Fatalf("¥%v: not valid XML: %v", raised, err)
		}
		for _, g := range p.Goals {
			if !strings.Contains(s, yuan(g.At)) || !strings.Contains(s, g.Title) {
				t.Fatalf("goal %v missing", g.At)
			}
		}
	}
	p := funding.Builtin()
	p.Goals[0].Title = `<b>&"`
	if strings.Contains(draw(p), "<b>") {
		t.Fatal("title not escaped")
	}
}

func TestYuan(t *testing.T) {
	for v, want := range map[float64]string{0: "¥0", 25: "¥25", 1000: "¥1,000", 1234567: "¥1,234,567", 24.6: "¥24.60", 68.88: "¥68.88", 1000.5: "¥1,000.50"} {
		if got := yuan(v); got != want {
			t.Errorf("yuan(%v) = %q, want %q", v, got, want)
		}
	}
}
