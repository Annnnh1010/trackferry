package online

import (
	"encoding/json"
	"net/url"
	"strings"
	"testing"
)

func TestKuwoQueryPutsStypeFirst(t *testing.T) {
	q := kuwoQuery(url.Values{"artistid": {"336"}, "stype": {"artist2music"}, "pn": {"0"}})
	if !strings.HasPrefix(q, "stype=artist2music&") || !strings.Contains(q, "artistid=336") {
		t.Fatalf("query = %s", q)
	}
	if q := kuwoQuery(url.Values{"ft": {"album"}}); q != "ft=album" {
		t.Fatalf("no stype = %s", q)
	}
}

func TestDoubleQuoted(t *testing.T) {
	var v struct {
		A string `json:"a"`
		B string `json:"b"`
	}
	in := "{'a':'Jay\\'s \"Best\"','b':'x\ny\\\\'}"
	if err := json.Unmarshal(doubleQuoted([]byte(in)), &v); err != nil {
		t.Fatal(err)
	}
	if v.A != `Jay's "Best"` || v.B != `x y\` {
		t.Fatalf("got %+v", v)
	}
}

func TestMergeShowsTheSameAlbumOnce(t *testing.T) {
	a := ShelfPage{Total: 2, Items: []Shelf{{Kind: "album", Source: "kuwo", ID: "1", Name: "范特西", Artist: "周杰伦"}, {Kind: "album", Source: "kuwo", ID: "2", Name: "八度空间", Artist: "周杰伦"}}}
	b := ShelfPage{Total: 3, More: true, Items: []Shelf{{Kind: "album", Source: "netease", ID: "9", Name: "范特西", Artist: "周杰伦/某人"}, {Kind: "album", Source: "netease", ID: "8", Name: "叶惠美", Artist: "周杰伦"}}}
	p, err := merge([]ShelfPage{a, b, {}}, []error{nil, nil, errNoShelfTest})
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, s := range p.Items {
		got = append(got, s.Source+s.ID)
	}
	if strings.Join(got, ",") != "kuwo1,kuwo2,netease8" || p.Total != 4 || !p.More {
		t.Fatalf("merged = %v total %d more %v", got, p.Total, p.More)
	}
	if _, err := merge([]ShelfPage{{}}, []error{errNoShelfTest}); err != errNoShelfTest {
		t.Fatalf("all failed: %v", err)
	}
}

var errNoShelfTest = ErrNoShelf
