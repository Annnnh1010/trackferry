// Package listrules 由 design/generate_list_rules.py 从 design/list-rules.json 生成，不要手改。
package listrules

const (
	// Page：「接下来」一次显示多少首，点「更多」再加这么多
	Page = 60
	// LibraryPage：「全部歌曲」一页多少首，各端一样
	LibraryPage = 50
	// Follow：单曲开播时一次跟上多少首随机歌；之后按播放模式往下放，不再零碎续加
	Follow = 500
	// PushMost：把不在曲库里的一串在线歌推到音箱或电视时，从选中那首起最多带多少首
	PushMost = 200
	// MaxQueue：一个播放列表最多多少首
	MaxQueue = 20000
)

// WrapModes：「接下来」先列当前之后的歌；只有列表循环时，才把当前之前的歌接在后面。随机放完一轮会重新打乱，所以不接。
var WrapModes = []string{"loop"}

// Upcoming 是「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。
func Upcoming(count, pos int, mode string) []int {
	out := []int{}
	if count <= 0 || pos >= count {
		return out
	}
	for i := max(pos+1, 0); i < count; i++ {
		out = append(out, i)
	}
	for _, m := range WrapModes {
		if m == mode {
			for i := 0; i < pos; i++ {
				out = append(out, i)
			}
			break
		}
	}
	return out
}

// Case 是各端共用的一条核对用例。
type Case struct {
	Count, Pos int
	Mode       string
	Want       []int
}

// Cases 各端测试都要逐条跑过。
var Cases = []Case{
	{0, 0, "loop", []int{}},
	{1, 0, "loop", []int{}},
	{5, 2, "loop", []int{3, 4, 0, 1}},
	{5, 2, "shuffle", []int{3, 4}},
	{5, 2, "one", []int{3, 4}},
	{5, 2, "order", []int{3, 4}},
	{5, 4, "loop", []int{0, 1, 2, 3}},
	{5, 4, "order", []int{}},
	{3, -1, "loop", []int{0, 1, 2}},
	{3, 7, "loop", []int{}},
}
