package lists

import "testing"

func TestShelfID(t *testing.T) {
	for id, want := range map[string][3]string{
		"album:kuwo:1287":           {"album", "kuwo", "1287"},
		"artist:netease:6452":       {"artist", "netease", "6452"},
		"album:subsonic-ab12:al:1":  {"album", "subsonic-ab12", "al:1"},
		"artist:subsonic-ab12:ar-1": {"artist", "subsonic-ab12", "ar-1"},
	} {
		k, s, e, ok := shelfID(id)
		if !ok || [3]string{k, s, e} != want || !fixedOnline(id) {
			t.Errorf("%s = %s %s %s %v", id, k, s, e, ok)
		}
	}
	for _, id := range []string{"album:kuwo", "album::1", "album:kuwo:", "playlist:1", "chartx:1", "12"} {
		if _, _, _, ok := shelfID(id); ok {
			t.Errorf("%s taken as an online album or artist", id)
		}
	}
	if (List{Kind: "album", Name: "范特西"}).Title() != "专辑“范特西”" || (List{Kind: "artist", Name: "周杰伦"}).Title() != "周杰伦的歌" {
		t.Error("titles")
	}
}
