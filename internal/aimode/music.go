package aimode

import (
	"context"
	"errors"
	"fmt"
	"strings"

	"trackferry/internal/intent"
	"trackferry/internal/names"
)

type musicAction struct {
	track  MusicTrack
	output musicOutput
	next   bool
}

type musicState struct {
	task        bool
	request     musicRequest
	outputHint  string
	online      bool
	offerOnline bool
	useHere     bool
	choices     []MusicTrack
	pending     *musicAction
	rejected    []MusicTrack
}

type MusicPreview struct {
	Text        string       `json:"text"`
	Tool        string       `json:"tool,omitempty"`
	Candidates  []MusicTrack `json:"candidates,omitempty"`
	Destination string       `json:"destination,omitempty"`
}

type musicTurn struct {
	MusicPreview
	action *musicAction
}

func mentions(text string, choices ...string) bool {
	text = names.Norm(text)
	for _, word := range choices {
		if n := names.Norm(word); n != "" && strings.Contains(text, n) {
			return true
		}
	}
	return false
}

func yes(text string) bool {
	switch names.Norm(text) {
	case "要", "对", "对的", "是", "是的", "好", "好的", "可以", "就这个", "就这首", "放吧", "播放吧", "是这首", "对就是这个", "是就是这首", "就是这个", "就是这首", "对放吧", "就它", "好放吧", "对就是这首":
		return true
	}
	return false
}

// confirmMusic accepts the short ways people agree once a candidate is waiting, so "要播放" does not go back to the model.
// Every character must come from agreement words; anything naming a song, a device or a doubt is left to the normal path.
func confirmMusic(text string) bool {
	if yes(text) {
		return true
	}
	q := strings.ReplaceAll(names.Norm(text), "没错", "对")
	if q == "" || len([]rune(q)) > 10 || strings.Contains(q, "下一首") {
		return false
	}
	for _, r := range q {
		if !strings.ContainsRune(agreeRunes, r) {
			return false
		}
	}
	return mentions(q, "要", "好", "放", "播", "行", "嗯", "可以", "对", "开始")
}

const agreeRunes = "要好放播行嗯可以对的吧呀啊了一下这首个就它是呗哈开始给我帮快点"

func onlineAnswer(text string) (confirm, refuse bool) {
	q := names.Norm(text)
	if mentions(q, "不要查在线", "别查在线", "别搜在线", "不要去网上", "别去网上", "不搜在线") {
		return false, true
	}
	switch q {
	case "不要", "不用", "不用了", "别查", "不查", "不要查", "不查了", "不搜了", "只查曲库":
		return false, true
	case "查", "查吧", "要查", "查一下", "帮我查", "查查", "查查吧", "要啊", "要的", "搜吧", "搜一下":
		return true, false
	}
	return yes(q) || explicitlyOnline(text), false
}

func noMusic(text string) bool {
	switch names.Norm(text) {
	case "先别放", "别放", "别播", "先别播", "不放了", "先不放", "不用放", "取消", "取消播放", "不找了", "别放了":
		return true
	}
	return false
}

func rejectMusic(text string) bool {
	switch names.Norm(text) {
	case "不是", "不对", "不是这首", "不是这个", "不是这一首", "换一个候选", "不是这歌":
		return true
	}
	return false
}

func choiceNumber(text string) int {
	switch names.Norm(text) {
	case "第一个", "第一首", "第一版", "选第一个", "选第一首", "第1首", "第1个", "放第一首":
		return 1
	case "第二个", "第二首", "第二版", "选第二个", "选第二首", "第2首", "第2个", "放第二首":
		return 2
	}
	return 0
}

func explicitlyOnline(q string) bool {
	return !mentions(q, "不要在线", "不搜在线", "别去网上", "别联网", "只查曲库", "只在曲库", "不去网上") && mentions(q, "网上找", "在线找", "在线搜", "线上搜", "找在线", "搜在线", "在线音源找", "去网上搜", "网上搜", "曲库没有就在线", "在线也行")
}

func classifyPlay(text string, outputHint string) bool {
	q := strings.TrimLeftFunc(strings.TrimSpace(text), separators)
	if mentions(q, "不要播", "别放", "别播", "不播", "不放", "先别", "不用放", "别急着放") {
		return false
	}
	for _, prefix := range []string{"请", "麻烦", "帮我", "给我"} {
		q = strings.TrimSpace(strings.TrimPrefix(q, prefix))
	}
	if outputHint != "" {
		n := names.Norm(q)
		for _, p := range []string{"在", "到", "用", "给", "让"} {
			if rest, ok := strings.CutPrefix(n, p+names.Norm(outputHint)); ok {
				q = strings.TrimPrefix(rest, "上")
				break
			}
		}
	}
	q = names.Norm(q)
	for _, prefix := range []string{"放", "播放", "来一首", "来首", "来点", "随便来", "随便放", "随机放", "随机播", "下一首放", "下一首播"} {
		if strings.HasPrefix(q, prefix) {
			return true
		}
	}
	return false
}

func clearSong(text string) (musicRequest, bool) {
	if !classifyPlay(text, "") || mentions(text, "歌词", "里面有句", "里有一句", "唱到", "歌名不知道", "什么歌", "那首", "这首", "那个", "这个", "电视", "音箱", "音响", "功放", "设备", "放到", "播到", "网上", "在线", "下一首放", "下一首播") {
		return musicRequest{}, false
	}
	in := intent.Parse(strings.ReplaceAll(text, "原唱的", "的"))
	if in.Kind != intent.KindSong || in.Title == "" {
		return musicRequest{}, false
	}
	artist := strings.TrimSuffix(strings.TrimSpace(in.Artist), "原唱")
	version := ""
	if mentions(text, "原唱", "原版") {
		version = "原唱"
	}
	return musicRequest{Intent: "play", Candidates: []songGuess{{in.Title, strings.TrimSpace(artist), version}}}, true
}

func (s *Service) PreviewMusic(ctx context.Context, p Provider, source, question string) (MusicPreview, error) {
	if s.music == nil {
		return MusicPreview{}, errors.New("音乐工具未启用")
	}
	if source != "" {
		d, err := s.device(ctx, source)
		if err != nil || !d.InAccount {
			return MusicPreview{}, errors.New("找不到这台音箱")
		}
	}
	result, err := s.musicTurn(ctx, s.Chat(p), Instructions("TrackFerry 音乐助手", ""), []Message{{Role: "user", Content: question}}, source, &musicState{}, func(string, string) {})
	if err != nil {
		return MusicPreview{}, err
	}
	if a := result.action; a != nil {
		if a.next {
			result.Text = "会把这首排进「" + a.output.name + "」的下一首。"
		} else {
			result.Text = "会在「" + a.output.name + "」播放这首。"
		}
	}
	return result.MusicPreview, nil
}

// EnableMusic is called once, before the observer or HTTP handler starts.
func (s *Service) EnableMusic(backend *MusicTools) { s.music = backend }

func (s *Service) musicTurn(ctx context.Context, p Provider, prompt string, history []Message, source string, state *musicState, step func(string, string)) (musicTurn, error) {
	latest := history[len(history)-1].Content
	action := func(a musicAction) musicTurn {
		state.pending = nil
		return musicTurn{MusicPreview: MusicPreview{Tool: lookupName, Candidates: []MusicTrack{a.track}, Destination: a.output.name}, action: &a}
	}
	if state.task {
		if noMusic(latest) {
			*state = musicState{}
			return musicTurn{MusicPreview: MusicPreview{Text: "好，先不放。"}}, nil
		}
		confirmed := confirmMusic(latest)
		if state.pending != nil && confirmed {
			return action(*state.pending), nil
		}
		if state.offerOnline {
			confirm, refuse := onlineAnswer(latest)
			if confirm {
				state.offerOnline, state.online = false, true
				step("确认在线查询", "沿用刚才的歌曲线索，已收到确认")
				return s.searchMusic(ctx, source, state.request, state, false, step), nil
			}
			if refuse {
				state.offerOnline, state.online = false, false
				return musicTurn{MusicPreview: MusicPreview{Tool: lookupName, Text: "好，只查曲库。你还记得另一句歌词吗？"}}, nil
			}
		}
		if confirmed && state.useHere {
			state.outputHint, state.useHere = "", false
			return s.searchMusic(ctx, source, state.request, state, true, step), nil
		}
		if i := choiceNumber(latest); i > 0 && i <= len(state.choices) {
			return s.presentMusic(ctx, source, state, []MusicTrack{state.choices[i-1]}, false, step), nil
		}
		if rejectMusic(latest) {
			if state.pending != nil {
				state.rejected = append(state.rejected, state.pending.track)
			}
			state.pending = nil
			state.choices = nil
			return musicTurn{MusicPreview: MusicPreview{Tool: lookupName, Text: "好，再想想。你还记得一句歌词，或者是谁唱的吗？"}}, nil
		}
	}
	if state.task && len(state.request.Candidates) > 0 {
		if hint := s.spokenTarget(ctx, latest, ""); hint != "" && (names.Norm(latest) == names.Norm(hint) || mentions(latest, "改到", "换到", "在电视上放", "放到")) &&
			!strings.Contains(latest, "《") {
			state.outputHint = hint
			state.pending = nil
			return s.searchMusic(ctx, source, state.request, state, false, step), nil
		}
	}
	if simple, ok := clearSong(latest); ok && s.spokenTarget(ctx, latest, "") == "" {
		plain := s.music.lookup(ctx, simple.Candidates, false)
		if len(plain.tracks) > 0 {
			*state = musicState{task: true, request: simple}
			return s.presentMusic(ctx, source, state, plain.tracks, true, step), nil
		}
	}
	if explicitlyOnline(latest) {
		state.online = true
	}
	prior := state.request
	state.pending = nil
	state.choices = nil
	state.offerOnline, state.useHere = false, false
	// The model can keep track of clues from conversational history; these sentences are metadata, not authority to play.
	if len(state.rejected) > 0 {
		prompt += "\n听者已经排除以下歌，避免再次提出："
		for _, t := range state.rejected {
			prompt += "\n" + truncate(t.Title+" / "+t.Artist, 90)
		}
	}
	expectTool := looksLikeSearch(latest) || classifyPlay(latest, "") ||
		state.task && !mentions(latest, "谁写的", "谁作词", "谁作曲", "什么意思", "为什么")
	answer, err := requestMusic(ctx, p, prompt, history, expectTool)
	if err != nil {
		return musicTurn{}, err
	}
	if ctx.Err() != nil {
		return musicTurn{}, ctx.Err()
	}
	if len(answer.calls) == 0 {
		if state.task && !mentions(latest, "谁写的", "谁作词", "谁作曲", "什么意思", "为什么") || looksLikeSearch(latest) {
			state.task = true
			return musicTurn{MusicPreview: MusicPreview{Text: "我还没确定是哪首。你记得歌手，或者一句原词吗？"}}, nil
		}
		*state = musicState{}
		return musicTurn{MusicPreview: MusicPreview{Text: SpokenAnswer(answer.text)}}, nil
	}
	if len(answer.calls) != 1 {
		return musicTurn{MusicPreview: MusicPreview{Text: "我一次帮你找一首。你想先找哪首？"}}, nil
	}
	q, err := parseMusicCall(answer.calls[0])
	if err != nil {
		return musicTurn{MusicPreview: MusicPreview{Text: "我没弄清楚想找哪首。你能再说一个线索吗？"}}, nil
	}
	step("找歌工具", "模型开始按线索找歌")
	if hint := s.spokenTarget(ctx, latest, q.Destination); hint != "" {
		state.outputHint = hint
	} else if classifyPlay(latest, "") && !mentions(latest, "那个", "这首", "那首", "这歌", "刚才") {
		state.outputHint = ""
	}
	if len(q.Candidates) == 0 && state.outputHint != "" && len(prior.Candidates) > 0 {
		q.Candidates = prior.Candidates
	}
	if mentions(latest, "下一首放", "下一首播", "排下一首", "排到下一首", "排在下一首", "下一首听") {
		q.Intent = "next"
	} else if q.Intent == "next" && prior.Intent != "next" {
		q.Intent = "find"
	}
	state.task, state.request = true, q
	state.choices = nil
	if len(q.Candidates) == 0 {
		if q.Question == "" || !strings.ContainsAny(q.Question, "?？") {
			q.Question = "你还记得一句歌词，或者是谁唱的吗？"
		}
		return musicTurn{MusicPreview: MusicPreview{Tool: lookupName, Text: SpokenAnswer(truncate(q.Question, 65))}}, nil
	}
	guess := q.Candidates[0]
	named := guess.Artist != "" && mentions(latest, guess.Title) && mentions(latest, guess.Artist)
	delegated := q.Intent == "recommend" && mentions(latest, "随便", "随机", "来一首", "来点")
	direct := classifyPlay(latest, state.outputHint) && (q.Intent == "play" || q.Intent == "next" || q.Intent == "recommend") && (named || delegated)
	return s.searchMusic(ctx, source, q, state, direct, step), nil
}

func looksLikeSearch(s string) bool {
	return mentions(s, "找一首歌", "帮我找歌", "这是什么歌", "是哪首歌", "哪首歌里", "歌名是什么", "什么歌来的", "歌词有一句", "想找首歌")
}

func (s *Service) searchMusic(ctx context.Context, source string, q musicRequest, state *musicState, direct bool, step func(string, string)) musicTurn {
	if state.online {
		step("查询歌源", "先查本地曲库，未命中时查已启用的在线音源")
	}
	result := s.music.lookup(ctx, q.Candidates, state.online)
	step("曲库核对", fmt.Sprintf("核对了 %d 个候选，共有 %d 个可播版本", len(q.Candidates), len(result.tracks)))
	for _, check := range result.onlineChecks {
		step("在线音源", check)
	}
	var tracks []MusicTrack
	for _, t := range result.tracks {
		rejected := false
		for _, r := range state.rejected {
			if names.Norm(t.Title) == names.Norm(r.Title) && names.Norm(t.Artist) == names.Norm(r.Artist) && names.Norm(t.Album) == names.Norm(r.Album) {
				rejected = true
				break
			}
		}
		if !rejected {
			tracks = append(tracks, t)
		}
	}
	if len(tracks) > 0 {
		return s.presentMusic(ctx, source, state, tracks, direct, step)
	}
	text := "还没有在曲库确认到这首。你记得歌手，或是另一句词吗？"
	if result.unreadable {
		text = "曲库里有对应的歌，不过现在读不到音频。"
	}
	if !state.online && len(state.rejected) == 0 {
		state.offerOnline = true
		g := q.Candidates[0]
		text = "可能是" + songName(g.Title, g.Artist) + "，曲库里暂时找不到能放的版本。要我查在线音源吗？"
	} else if result.onlineUnavailable {
		text = "目前没有启用的在线音源。可以换一个线索，我再从曲库找。"
	} else if result.onlineFailed {
		text = "在线也没确认有能完整播放的版本。你想换一个版本找吗？"
	} else if state.online {
		text = "曲库和在线音源都没找到匹配的可播版本。你还记得别的线索吗？"
	}
	return musicTurn{MusicPreview: MusicPreview{Tool: lookupName, Text: SpokenAnswer(text)}}
}

func songName(title, artist string) string {
	if artist == "" {
		return "《" + title + "》"
	}
	return artist + "的《" + title + "》"
}

func (s *Service) presentMusic(ctx context.Context, source string, state *musicState, tracks []MusicTrack, direct bool, step func(string, string)) musicTurn {
	view := MusicPreview{Tool: lookupName, Candidates: tracks[:min(len(tracks), 2)]}
	output, question := s.destination(ctx, source, state.outputHint)
	if output.id == "" {
		if source == "" && state.outputHint == "" {
			view.Text = "找到了可播版本。试听配置时可勾选一台音箱作为默认目标。"
		} else {
			view.Text = question
			state.useHere = source != "" && mentions(state.outputHint, "本机", "手机", "浏览器")
		}
		state.choices = view.Candidates
		return musicTurn{MusicPreview: view}
	}
	view.Destination = output.name
	if !output.ready {
		view.Text = output.name + "现在不可用。"
		if output.id != source && source != "" {
			view.Text += "要改在这里放吗？"
			state.useHere = true
		}
		state.choices = view.Candidates
		return musicTurn{MusicPreview: view}
	}
	if len(view.Candidates) > 1 && state.request.Intent != "recommend" {
		state.choices = view.Candidates
		a, b := view.Candidates[0], view.Candidates[1]
		label := func(t MusicTrack) string {
			if t.Album != "" && a.Artist == b.Artist {
				return songName(t.Title, t.Artist) + "，收录在" + t.Album
			}
			return songName(t.Title, t.Artist)
		}
		view.Text = SpokenAnswer("我找到了两个版本。第一首是" + label(a) + "，第二首是" + label(b) + "。你说的是哪首？")
		return musicTurn{MusicPreview: view}
	}
	state.choices = nil
	t := tracks[0]
	a := musicAction{track: t, output: output, next: state.request.Intent == "next"}
	if direct {
		return musicTurn{MusicPreview: view, action: &a}
	}
	state.pending = &a
	label := "你的曲库里有这首"
	if t.Source != "library" {
		label = "在线音源找到了能放的版本"
	}
	where := ""
	if output.id != source {
		where = "在" + output.name
	}
	verb := where + "放吗？"
	if a.next {
		verb = "排到" + output.name + "的下一首吗？"
	}
	view.Text = SpokenAnswer("你是不是想听" + songName(t.Title, t.Artist) + "？" + label + "。要" + verb)
	step("等待确认", "已找到候选，等待听者确认目标和动作")
	return musicTurn{MusicPreview: view}
}

func (s *Service) destination(ctx context.Context, source, hint string) (musicOutput, string) {
	all, err := s.music.outputs(ctx)
	if err != nil {
		return musicOutput{}, "暂时读不到播放设备。"
	}
	want := names.Norm(hint)
	if want == "" || want == "这里" || want == "这台" || want == "这台音箱" || want == "本音箱" {
		for _, d := range all {
			if d.kind == "speaker" && d.id == source {
				return d, ""
			}
		}
		return musicOutput{}, "找不到发起对话的音箱。"
	}
	if want == "本机" || want == "手机" || want == "浏览器" {
		return musicOutput{}, "这个设备目前不能从音箱发起播放。你想用这里的音箱吗？"
	}
	var online, exact []musicOutput
	for _, d := range all {
		if want == names.Norm(d.name) || want == names.Norm(d.alias) {
			exact = append(exact, d)
		}
		typeMatch := want == "电视" && d.kind == "tv" || (want == "音箱" || want == "音响") && d.kind == "speaker" || want == d.kind && d.kind != "speaker"
		if typeMatch && d.ready {
			online = append(online, d)
		}
	}
	choices := exact
	if want == "电视" || want == "音箱" || want == "音响" || len(exact) == 0 {
		choices = online
	}
	if len(choices) == 1 {
		return choices[0], ""
	}
	if len(choices) > 1 {
		return musicOutput{}, "有不止一台设备符合。你想用" + choices[0].name + "，还是" + choices[1].name + "？"
	}
	return musicOutput{}, "还没找到可用的「" + truncate(hint, 30) + "」。你想用哪台设备？"
}

func (s *Service) spokenTarget(ctx context.Context, text, suggested string) string {
	raw := names.Norm(text)
	explicit := func(label string) bool {
		n := names.Norm(label)
		if n == "" {
			return false
		}
		if raw == n {
			return true
		}
		if strings.Contains(raw, "放到"+n) || strings.Contains(raw, "播到"+n) || strings.Contains(raw, "改到"+n) || strings.Contains(raw, "换到"+n) {
			return true
		}
		if strings.HasSuffix(raw, "到"+n) && mentions(raw, "放", "播", "听") {
			return true
		}
		for _, prefix := range []string{"在", "到", "用", "给", "让"} {
			if _, rest, ok := strings.Cut(raw, prefix+n); ok && mentions(rest, "放", "播", "听") {
				return true
			}
		}
		return false
	}
	all, _ := s.music.outputs(ctx)
	var exact string
	for _, output := range all {
		for _, name := range []string{output.name, output.alias} {
			if len(names.Norm(name)) > len(names.Norm(exact)) && explicit(name) {
				exact = name
			}
		}
	}
	if exact != "" {
		return exact
	}
	if suggested != "" && explicit(suggested) {
		return suggested
	}
	for _, generic := range []string{"电视", "这台音箱", "本音箱", "这里", "音箱", "音响", "Chromecast", "DLNA", "本机", "手机", "浏览器"} {
		if explicit(generic) {
			return generic
		}
	}
	// A destination phrase with an unknown device must not silently fall back to this speaker.
	if mentions(text, "放到", "播到", "改到", "换到") {
		return "你指定的设备"
	}
	if (strings.HasPrefix(raw, "在") || strings.HasPrefix(raw, "用")) && mentions(raw, "电视", "音箱", "音响", "功放", "设备") && mentions(raw, "放", "播", "听") {
		return "你指定的设备"
	}
	if strings.HasPrefix(raw, "在") {
		for _, verb := range []string{"播放", "放", "播", "听"} {
			if d, _, ok := strings.Cut(strings.TrimPrefix(raw, "在"), verb); ok && d != "" && len([]rune(d)) <= 10 {
				return "你指定的设备"
			}
		}
	}
	return ""
}
