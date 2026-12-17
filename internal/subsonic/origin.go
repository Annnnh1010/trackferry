package subsonic

import (
	"path"
	"strings"
	"unicode"
)

// ArtistRef 表示 OpenSubsonic 条目中结构化的单一位歌手信息。
type ArtistRef struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// directoryAliases 将标准目录名或命名空间标识映射为统一的音源目录分类标识。
var directoryAliases = map[string]string{
	"qq":            "qq",
	"tx":            "qq",
	"qm":            "qq",
	"qqmusic":       "qq",
	"qq音乐":          "qq",
	"qq 音乐":         "qq",
	"wy":            "netease",
	"netease":       "netease",
	"cloudmusic":    "netease",
	"网易云":           "netease",
	"网易云音乐":         "netease",
	"kw":            "kuwo",
	"kuwo":          "kuwo",
	"酷我":            "kuwo",
	"酷我音乐":          "kuwo",
	"kg":            "kugou",
	"kugou":         "kugou",
	"酷狗":            "kugou",
	"酷狗音乐":          "kugou",
	"mg":            "migu",
	"migu":          "migu",
	"咪咕":            "migu",
	"咪咕音乐":          "migu",
	"qs":            "qishui",
	"qishui":        "qishui",
	"luna":          "qishui",
	"汽水":            "qishui",
	"汽水音乐":          "qishui",
	"bili":          "bili",
	"bilibili":      "bili",
	"哔哩哔哩":          "bili",
	"ytm":           "ytm",
	"youtube":       "ytm",
	"youtube music": "ytm",
	"apple":         "apple",
	"apple music":   "apple",
	"deezer":        "deezer",
	"qianqian":      "qianqian",
	"千千音乐":          "qianqian",
	"xiami":         "xiami",
	"虾米":            "xiami",
}

// namespaceAliases 仅保留条目 ID 中显式的下划线命名空间前缀，剔除易与随机哈希碰撞的双字母宽泛词。
var namespaceAliases = map[string]string{
	"qq":       "qq",
	"tx":       "qq",
	"qm":       "qq",
	"wy":       "netease",
	"ne":       "netease",
	"netease":  "netease",
	"kw":       "kuwo",
	"kuwo":     "kuwo",
	"kg":       "kugou",
	"kugou":    "kugou",
	"mg":       "migu",
	"migu":     "migu",
	"qs":       "qishui",
	"qishui":   "qishui",
	"luna":     "qishui",
	"bili":     "bili",
	"bilibili": "bili",
	"ytm":      "ytm",
	"youtube":  "ytm",
	"apple":    "apple",
	"deezer":   "deezer",
	"bd":       "qianqian",
	"qianqian": "qianqian",
	"xm":       "xiami",
	"xiami":    "xiami",
}

// entityPrefixes 是目录条目中常见的实体类型命名空间前缀。
var entityPrefixes = []string{"alb_", "art_", "song_", "tr_", "sg_", "pl_"}

// IsLocalLibraryBrand 判断服务端在 ping 中声明的 type 是否为已知的标准本地文件媒体库实现。
// 对此类服务器，严格遵守 Subsonic 规范的不透明标识符（Opaque ID）契约，绝不拆解条目 ID。
func IsLocalLibraryBrand(serverType string) bool {
	return knownBrand(serverType) != ""
}

// PathOrigin 从标准 Subsonic Child.path 相对路径的目录层级中提取来源分类标识。
// Subsonic 协议规范明确定义了 path 的目录层级语义，适用于按来源目录归档的曲库。
func PathOrigin(relPath string) string {
	s := strings.TrimSpace(strings.ReplaceAll(relPath, "\\", "/"))
	if s == "" || strings.Contains(s, "://") || !strings.Contains(s, "/") {
		return ""
	}
	cleaned := strings.Trim(path.Clean(s), "/")
	if cleaned == "" || cleaned == "." {
		return ""
	}
	// 只看顶层和二级目录，不看文件名，免得歌名偶然和平台名相同
	first, rest, ok := strings.Cut(cleaned, "/")
	if ok {
		if norm, exists := directoryAliases[strings.ToLower(strings.TrimSpace(first))]; exists {
			return norm
		}
		if second, _, ok2 := strings.Cut(rest, "/"); ok2 {
			if norm, exists := directoryAliases[strings.ToLower(strings.TrimSpace(second))]; exists {
				return norm
			}
		}
	}
	return ""
}

// namespaceOrigin 仅对非传统本地媒体库类型的服务端，按严格的 <namespace>_<id> 下划线命名空间提取来源分类。
// 不使用连字符（-）或冒号切分，防止与 UUID 或哈希型不透明标识符发生碰撞。
func namespaceOrigin(rawID string) string {
	s := strings.TrimSpace(rawID)
	if s == "" {
		return ""
	}
	low := strings.ToLower(s)
	if strings.HasPrefix(low, "local_") || strings.HasPrefix(low, "lalb_") || strings.HasPrefix(low, "lart_") {
		return ""
	}
	for _, p := range entityPrefixes {
		if rest, ok := strings.CutPrefix(low, p); ok {
			low = rest
			break
		}
	}
	head, rest, ok := strings.Cut(low, "_")
	if !ok || head == "" || strings.TrimSpace(rest) == "" || strings.ContainsAny(rest, " \t\r\n") {
		return ""
	}
	return namespaceAliases[head]
}

// ResolveSongOrigin 按标准 Subsonic 防腐层顺序提取曲目的上游目录/平台标识：
// 1. 优先读取标准 path 字段的目录分类；
// 2. 若曲目标记为本地文件或服务器声明为已知本地媒体库品牌，严格将 ID 视为不透明标识并结束；
// 3. 否则识别显式的下划线命名空间前缀。
func ResolveSongOrigin(serverType string, s Song) string {
	if p := PathOrigin(s.Path); p != "" {
		return p
	}
	if s.IsLocal || IsLocalLibraryBrand(serverType) {
		return ""
	}
	for _, id := range []string{s.ID, s.AlbumID, s.ArtistID} {
		if o := namespaceOrigin(id); o != "" {
			return o
		}
	}
	return ""
}

// ResolveAlbumOrigin 按标准防腐层边界提取专辑条目的来源平台标识。
func ResolveAlbumOrigin(serverType string, a Album) string {
	if IsLocalLibraryBrand(serverType) {
		return ""
	}
	for _, id := range []string{a.ID, a.ArtistID} {
		if o := namespaceOrigin(id); o != "" {
			return o
		}
	}
	return ""
}

// ResolveArtistOrigin 按标准防腐层边界提取歌手条目的来源平台标识。
func ResolveArtistOrigin(serverType string, ar Artist) string {
	if IsLocalLibraryBrand(serverType) {
		return ""
	}
	return namespaceOrigin(ar.ID)
}

// ResolveIDOrigin 在仅持有服务器类型与条目 ID（如历史记录回填）时按防腐层边界解析来源标识。
func ResolveIDOrigin(serverType, id string) string {
	if IsLocalLibraryBrand(serverType) {
		return ""
	}
	return namespaceOrigin(id)
}

// NeteaseSongID 在来源明确为网易云且曲目 ID 携带纯数字曲目编号时提取该编号，用于查询曲目评论。
func NeteaseSongID(id string) string {
	low := strings.ToLower(strings.TrimSpace(id))
	for _, prefix := range []string{"wy_", "ne_", "netease_"} {
		if rest, ok := strings.CutPrefix(low, prefix); ok && rest != "" {
			for _, r := range rest {
				if !unicode.IsDigit(r) {
					return ""
				}
			}
			return rest
		}
	}
	return ""
}

// cleanArtist 整合 OpenSubsonic 结构化歌手列表、显示署名与单字段歌手名，过滤无意义的未知歌手占位词。
func cleanArtist(artist, display string, list []ArtistRef) string {
	isPlaceholder := func(s string) bool {
		v := strings.ToLower(strings.TrimSpace(s))
		return v == "" || v == "unknown" || v == "unknown artist" || v == "未知歌手" || v == "未知艺术家" || v == "未知艺人"
	}
	if d := strings.TrimSpace(display); !isPlaceholder(d) {
		return d
	}
	if len(list) > 0 {
		var names []string
		seen := map[string]bool{}
		for _, item := range list {
			n := strings.TrimSpace(item.Name)
			if isPlaceholder(n) {
				continue
			}
			k := strings.ToLower(n)
			if !seen[k] {
				seen[k] = true
				names = append(names, n)
			}
		}
		if len(names) > 0 {
			// 若原始 artist 字符串已经包含全部歌手（如以顿号或斜杠连接），保留可读分隔格式
			if a := strings.TrimSpace(artist); !isPlaceholder(a) && len(names) > 1 {
				allIn := true
				for _, n := range names {
					if !strings.Contains(a, n) {
						allIn = false
						break
					}
				}
				if allIn {
					return a
				}
			}
			return strings.Join(names, " / ")
		}
	}
	if a := strings.TrimSpace(artist); !isPlaceholder(a) {
		return a
	}
	return ""
}

// cleanAlbum 过滤无意义的未知专辑占位词。
func cleanAlbum(album string) string {
	v := strings.TrimSpace(album)
	low := strings.ToLower(v)
	if low == "unknown" || low == "unknown album" || low == "未知专辑" {
		return ""
	}
	return v
}

// SongArtist 返回曲目的规范化歌手署名。
func SongArtist(s Song) string {
	return cleanArtist(s.Artist, s.DisplayArtist, s.Artists)
}

// SongAlbum 返回曲目的规范化专辑名。
func SongAlbum(s Song) string {
	return cleanAlbum(s.Album)
}
