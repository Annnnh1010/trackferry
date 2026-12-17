package takeover

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"path"
	"slices"
	"strings"

	"trackferry/internal/store"
	"trackferry/internal/xiaomi"
)

// URLProfile 是对音频推送地址的脱敏特征摘要：不保留真实 IP、域名或令牌，仅保留排障所需信号。
type URLProfile struct {
	Scheme   string `json:"scheme,omitempty"`
	HostKind string `json:"host_kind,omitempty"` // loopback | docker_bridge | private_ipv4 | ipv6 | public_ipv4 | domain | unknown
	Port     string `json:"port,omitempty"`
	Ext      string `json:"ext,omitempty"`
}

// InspectStreamURL 提取音频 URL 的脱敏结构特征（协议、主机类别、端口、扩展名）。
func InspectStreamURL(raw string) URLProfile {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || u.Scheme == "" {
		return URLProfile{HostKind: "unknown"}
	}
	p := URLProfile{
		Scheme: strings.ToLower(u.Scheme),
		Port:   u.Port(),
		Ext:    strings.ToLower(path.Ext(u.Path)),
	}
	if p.Port == "" {
		if p.Scheme == "https" {
			p.Port = "443"
		} else if p.Scheme == "http" {
			p.Port = "80"
		}
	}
	host := strings.ToLower(strings.TrimSpace(u.Hostname()))
	switch {
	case host == "":
		p.HostKind = "unknown"
	case host == "localhost":
		p.HostKind = "loopback"
	default:
		if ip := net.ParseIP(host); ip != nil {
			switch {
			case ip.IsLoopback():
				p.HostKind = "loopback"
			case ip.To4() == nil:
				p.HostKind = "ipv6"
			case isDockerBridgeIPv4(ip.To4()):
				p.HostKind = "docker_bridge"
			case ip.IsPrivate() || ip.IsLinkLocalUnicast():
				p.HostKind = "private_ipv4"
			default:
				p.HostKind = "public_ipv4"
			}
		} else {
			p.HostKind = "domain"
		}
	}
	return p
}

func isDockerBridgeIPv4(ip4 net.IP) bool {
	if len(ip4) != 4 {
		return false
	}
	// Docker 默认网桥与常见 compose 网桥：172.17.0.0/16 ~ 172.31.0.0/16。
	return ip4[0] == 172 && ip4[1] >= 17 && ip4[1] <= 31
}

// HostKindLabel 返回中文地址类别描述，供页面与日志直接阅读。
func (p URLProfile) HostKindLabel() string {
	switch p.HostKind {
	case "loopback":
		return "本机回环地址"
	case "docker_bridge":
		return "容器内网地址（172.17-31.x.x）"
	case "private_ipv4":
		return "局域网 IPv4"
	case "ipv6":
		return "IPv6 地址"
	case "public_ipv4":
		return "公网 IPv4"
	case "domain":
		return "域名/反代地址"
	default:
		return "未知地址"
	}
}

// Summary 返回不含真实地址和令牌的简短特征串。
func (p URLProfile) Summary() string {
	var parts []string
	if p.Scheme != "" {
		parts = append(parts, strings.ToUpper(p.Scheme))
	}
	parts = append(parts, p.HostKindLabel())
	if p.Port != "" {
		parts = append(parts, "端口 "+p.Port)
	}
	if p.Ext != "" {
		parts = append(parts, "格式 "+p.Ext)
	}
	return strings.Join(parts, " · ")
}

// PushAttempt 记录单次向音箱推送播放指令的脱敏轨迹。
type PushAttempt struct {
	API        string
	Route      string
	Profile    URLProfile
	OK         bool
	DeviceCode int
	ErrText    string
}

func (a PushAttempt) format() string {
	method := xiaomi.PlayAPIMethod(a.API)
	var b strings.Builder
	b.WriteString(method)
	if a.Route != "" {
		b.WriteString("[")
		b.WriteString(routeLabel(a.Route))
		b.WriteString("]")
	}
	if a.OK {
		b.WriteString(":已受理")
	} else if a.DeviceCode != 0 {
		fmt.Fprintf(&b, ":音箱拒收(%d)", a.DeviceCode)
	} else if a.ErrText != "" {
		b.WriteString(":")
		b.WriteString(a.ErrText)
	} else {
		b.WriteString(":失败")
	}
	return b.String()
}

func routeLabel(route string) string {
	switch route {
	case store.RouteHome:
		return "在家"
	case store.RouteAway:
		return "在外"
	default:
		return ""
	}
}

func pushStepDetail(api, route string, p URLProfile, err error) string {
	var parts []string
	if rl := routeLabel(route); rl != "" {
		parts = append(parts, rl+"线路")
	}
	parts = append(parts, xiaomi.PlayAPIMethod(api))
	if p.Ext != "" {
		parts = append(parts, p.Ext)
	}
	if err != nil {
		parts = append(parts, describe(err))
	}
	return strings.Join(parts, " · ")
}

func formatPlayStatus(p *xiaomi.PlayStatus, err error) string {
	if p != nil {
		var b strings.Builder
		fmt.Fprintf(&b, "status=%d vol=%d pos=%dms dur=%dms", p.Status, p.Volume, p.Position, p.Duration)
		if p.AudioID != "" {
			b.WriteString(" audio_id=")
			b.WriteString(p.AudioID)
		}
		if err != nil {
			b.WriteString("（末次读取失败：")
			b.WriteString(describe(err))
			b.WriteString("）")
		}
		return b.String()
	}
	if err != nil {
		return "读取失败：" + describe(err)
	}
	return "未读到状态"
}

// NoFetchInput 汇总一次未取流接管的全部排障上下文。
type NoFetchInput struct {
	Hardware       string
	Kind           string
	Hush           string
	MP3            bool
	PrimaryProfile URLProfile
	AltProfile     *URLProfile
	SwitchedRoute  bool
	Attempts       []PushAttempt
	PollCount      int
	LastStatus     *xiaomi.PlayStatus
	LastStatusErr  error
	Released       bool
}

// NoFetchDiagnosis 是未取流的根因判断、页面建议与脱敏日志字段。
type NoFetchDiagnosis struct {
	Summary     string   // 精简根因判断（用于日志）
	Detail      string   // 面向用户的多行诊断结论与编号建议（写入 run.Detail）
	Suggestions []string // 建议列表
	TriedAPIs   string   // 尝试过的推流接口链，如 player_play_music→player_play_url
	AttemptLog  string   // 每次推送结果摘要
	StatusSnap  string   // 守护期间状态回读摘要
}

// DiagnoseNoFetch 根据地址特征、推流接口尝试记录和状态回读，生成精准诊断与操作建议。
func DiagnoseNoFetch(in NoFetchInput) NoFetchDiagnosis {
	var triedMethods []string
	var attemptStrs []string
	for _, a := range in.Attempts {
		m := xiaomi.PlayAPIMethod(a.API)
		if !slices.Contains(triedMethods, m) {
			triedMethods = append(triedMethods, m)
		}
		attemptStrs = append(attemptStrs, a.format())
	}
	triedAPIs := strings.Join(triedMethods, "→")
	if triedAPIs == "" {
		triedAPIs = xiaomi.PlayAPIMethod(xiaomi.DefaultPlayAPI(in.Hardware))
	}
	attemptLog := strings.Join(attemptStrs, " ; ")
	statusSnap := formatPlayStatus(in.LastStatus, in.LastStatusErr)

	if in.Released {
		return NoFetchDiagnosis{
			Summary:    "新口令交回小爱，终止等待取流",
			Detail:     "播放指令已受理，但在音箱取流前收到了交给小爱的新口令，已停止等待。",
			TriedAPIs:  triedAPIs,
			AttemptLog: attemptLog,
			StatusSnap: statusSnap,
		}
	}

	p := in.PrimaryProfile
	bothAPIs := len(triedMethods) >= 2
	hwTag := strings.ToUpper(strings.TrimSpace(in.Hardware))

	var headline string
	var summary string
	var tips []string

	apiNote := fmt.Sprintf("已下发 %s", triedAPIs)
	if bothAPIs {
		apiNote = fmt.Sprintf("已自动尝试 %s 两种接口", triedAPIs)
	}
	routeNote := ""
	if in.SwitchedRoute {
		routeNote = "并切换了备选线路，"
	}

	switch {
	case p.HostKind == "loopback":
		summary = "取歌地址为本机回环地址，音箱无法访问"
		headline = fmt.Sprintf("小米已受理播放指令（%s），但当前取歌地址是本机回环地址（%s），音箱无法从自身访问。", apiNote, p.Summary())
		tips = append(tips,
			"在「设置 → 小爱音箱 → 取歌地址」把 localhost / 127.0.0.1 改成 NAS 的局域网 IP（例如 http://192.168.x.x:18561），点击「保存并试一下」。",
		)

	case p.HostKind == "docker_bridge":
		summary = "取歌地址疑似 Docker 容器桥接内网 IP，音箱不可达"
		headline = fmt.Sprintf("小米已受理播放指令（%s），但取歌地址是容器内网网段（%s），局域网音箱通常无法直连。", apiNote, p.Summary())
		tips = append(tips,
			"在「设置 → 小爱音箱 → 取歌地址」填写宿主机（NAS）的局域网 IP 与映射端口（例如 http://192.168.x.x:18561），不要填容器内部 IP。",
			"确认宿主机防火墙已放行该端口，并用同一 Wi-Fi 的手机浏览器访问取歌地址验证可达。",
		)

	case p.HostKind == "ipv6":
		summary = "取歌地址为 IPv6，小爱音箱固件通常不支持"
		headline = fmt.Sprintf("小米已受理播放指令（%s），但取歌地址是 IPv6（%s），多数小爱音箱固件无法通过 IPv6 拉取音频流。", apiNote, p.Summary())
		tips = append(tips,
			"在「设置 → 小爱音箱 → 取歌地址」改填 NAS 的局域网 IPv4 地址（例如 http://192.168.x.x:18561）。",
		)

	case p.Scheme == "https" || p.HostKind == "domain":
		summary = "HTTPS 或域名/反代地址下音箱未取流（可能证书/TLS/反代或网络不可达）"
		headline = fmt.Sprintf("小米已受理播放指令（%s，%s%s），但音箱始终未连接取流接口。", apiNote, routeNote, p.Summary())
		if hwTag != "" {
			tips = append(tips, fmt.Sprintf("部分轻量固件音箱（如 %s）对 HTTPS 证书链、TLS 1.3 或反代重定向较挑剔，请先在「设置 → 小爱音箱 → 取歌地址」改用局域网 http://<NAS内网IP>:<端口> 测试。", hwTag))
		} else {
			tips = append(tips, "部分小爱音箱固件对 HTTPS 证书链、TLS 1.3 或反代重定向较挑剔，请先在「设置 → 小爱音箱 → 取歌地址」改用局域网 http://<NAS内网IP>:<端口> 测试。")
		}
		tips = append(tips,
			"若必须走反向代理，请确认代理已放行 /stream/ 路径且不强制跳转登录或返回 307/302 重定向。",
			"检查路由器是否开启 AP/客户端隔离或设备互访白名单，并用与音箱连同一 Wi-Fi 的手机在设置页点击「保存并试一下」。",
		)

	default:
		summary = "指令已受理但音箱零取流，疑似单台音箱到服务端网络链路不通"
		headline = fmt.Sprintf("小米已受理播放指令（%s，%s%s），但音箱始终没有来取流，说明问题大概率在这台音箱到 NAS 的网络链路上。", apiNote, routeNote, p.Summary())
		tips = append(tips,
			"检查路由器是否开启了 AP/客户端隔离、访客网络或设备互访白名单（如部分小米路由器需将音箱加入局域网互访白名单）；注意 L05C 等型号仅连 2.4GHz，可能与 5GHz/有线网段隔离。",
			"核对这台音箱实际连接的 Wi-Fi 与 IP 是否和 NAS 处于同一局域网，并用连同一 Wi-Fi 的手机在「设置 → 小爱音箱 → 取歌地址」点「保存并试一下」，同时确认 NAS 防火墙放行了端口。",
		)
		if p.Ext == ".flac" && xiaomi.NoFLAC(in.Hardware) {
			tips = append(tips, "当前推送的是 FLAC 无损格式，该型号可能无法处理无损流，请确认音箱页已开启「无损转 MP3」且服务端具备转码能力。")
		} else if in.Hush == HushStrong || in.Hush == HushWait {
			tips = append(tips, "当前「压住小爱的回答」不是普通模式，可先切回「普通」再测一次，排除米家静音/暂停干扰。")
		} else {
			tips = append(tips, "若仍无取流，请给音箱断电重启、确认没有其他程序（如 xiaomusic）同时接管，并在「设置 → 日志与诊断」导出诊断包反馈。")
		}
	}

	if in.LastStatus == nil && in.LastStatusErr != nil {
		tips = append(tips, fmt.Sprintf("守护期间读取音箱状态也失败（%s），请同时确认音箱在线且小米连接正常。", describe(in.LastStatusErr)))
	}

	var b strings.Builder
	b.WriteString(headline)
	for i, tip := range tips {
		fmt.Fprintf(&b, "\n%d. %s", i+1, tip)
	}

	return NoFetchDiagnosis{
		Summary:     summary,
		Detail:      b.String(),
		Suggestions: tips,
		TriedAPIs:   triedAPIs,
		AttemptLog:  attemptLog,
		StatusSnap:  statusSnap,
	}
}

func deviceErrorCode(err error) int {
	var de *xiaomi.DeviceError
	if errors.As(err, &de) {
		return de.Code
	}
	return 0
}
