package online

import "context"

// LXResolver is 洛雪（LX Music）自定义源脚本：只把平台歌曲换成播放地址，不做搜索。
// 脚本由用户自己提供，进程内跑，与内建适配器分属两层：搜索与候选仍由平台适配器给出。
type LXResolver interface {
	// Offers reports whether the script covers this platform (kuwo/kugou/migu/netease).
	Offers(platform string) bool
	// URL is the address the script gives, at the quality asked.
	URL(ctx context.Context, platform string, c Candidate, q Quality) (string, error)
	// Label is the script's name, for logs and the settings page.
	Label() string
}

// WrapLX keeps a platform's search and its own address, and has the script asked for the songs
// the platform itself will not give: members-only, paid, or no address at all. A platform the
// script does not cover is returned unchanged.
func WrapLX(src Source, lx LXResolver) Source {
	if lx == nil || !lx.Offers(src.Name()) {
		return src
	}
	return lxSource{Source: src, lx: lx}
}

// lxSource is one platform, with the script behind it for the songs it holds back.
type lxSource struct {
	Source
	lx LXResolver
}

// ResolveFree is the hook Service tries when the platform gave no full audio: the script has
// the last word there, and the platform's own free attempt comes after it. Whichever of the two
// gives a reason, that reason is kept: a restricted song must stay "restricted", not become a
// platform fault.
func (s lxSource) ResolveFree(ctx context.Context, c Candidate) (string, error) {
	u, lxErr := s.lx.URL(ctx, s.Source.Name(), c, QualityOf(ctx))
	if lxErr == nil && u != "" {
		return u, nil
	}
	if inner, ok := s.Source.(interface {
		ResolveFree(context.Context, Candidate) (string, error)
	}); ok {
		free, ferr := inner.ResolveFree(ctx, c)
		if ferr == nil && free != "" {
			return free, nil
		}
		if ferr != nil {
			return "", ferr
		}
	}
	if lxErr != nil {
		return "", lxErr
	}
	return "", ErrNoAudio
}
