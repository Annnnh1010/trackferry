package main

import (
	"context"
	"crypto/tls"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/grandcat/zeroconf"

	"trackferry/internal/store"
	"trackferry/internal/tv"
)

type tvListener struct {
	net.Listener
	key      tls.Certificate
	pairer   *tv.Pairer
	serverID string
	mainPort int
}

func listenTV(address, private string, st *store.Store, log *slog.Logger) *tvListener {
	if address == "off" || address == "" {
		return nil
	}
	ln, err := net.Listen("tcp", address)
	if err != nil {
		log.Warn("电视　未能打开连接端口", "原因", err)
		return nil
	}
	cert, pin, err := tv.Identity(filepath.Join(private, "tv-key.der"))
	if err != nil {
		ln.Close()
		log.Warn("电视　无法加载服务身份", "原因", err)
		return nil
	}
	return &tvListener{Listener: ln, key: cert, pairer: tv.NewPairer(pin, serverName(os.Hostname), st)}
}

// serverName is what a television shows for this server: the machine's own name, as the owner
// knows it from the NAS. A container that does not share the host's network gets a random id
// for a name; that and an empty name read as plain "TrackFerry".
func serverName(hostname func() (string, error)) string {
	name, err := hostname()
	name = strings.TrimSuffix(strings.TrimSpace(name), ".local")
	if err != nil || name == "" || strings.EqualFold(name, "localhost") || containerID.MatchString(name) || utf8.RuneCountInString(name) > 40 {
		return "TrackFerry"
	}
	return name
}

var containerID = regexp.MustCompile(`^[0-9a-f]{12}([0-9a-f]{52})?$`)

func (t *tvListener) serve(ctx context.Context, handler http.Handler, serverID string, mainPort int, log *slog.Logger) func() {
	t.serverID = serverID
	t.mainPort = mainPort
	srv := &http.Server{Handler: handler, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second,
		IdleTimeout: 60 * time.Second, MaxHeaderBytes: 16 << 10,
		TLSConfig:   &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{t.key}},
		BaseContext: func(net.Listener) context.Context { return ctx },
	}
	announceCtx, cancel := context.WithCancel(ctx)
	done := make(chan struct{})
	go func() { defer close(done); t.announce(announceCtx, log) }()
	go func() {
		if err := srv.ServeTLS(t.Listener, "", ""); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Warn("电视　连接服务已停止", "原因", err)
			cancel()
		}
	}()
	return func() {
		cancel()
		srv.Close()
		<-done
	}
}

func (t *tvListener) announce(ctx context.Context, log *slog.Logger) {
	addr := t.Addr().(*net.TCPAddr)
	if addr.IP.IsLoopback() {
		return
	}
	var current *zeroconf.Server
	defer func() {
		if current != nil {
			current.Shutdown()
		}
	}()
	var previous []string
	refresh := func() {
		ifaces, ips := lanAddresses(systemInterfaces(), addr.IP)
		slices.Sort(ips)
		if current != nil && slices.Equal(previous, ips) {
			return
		}
		if current != nil {
			current.Shutdown()
			current = nil
		}
		if len(ips) == 0 {
			return
		}
		// 实例名保持每台服务器唯一；TXT 记录保留原有电视端字段，并补齐通用原生客户端所需的
		// server_id、主端口 port 与 client_proto=1。
		var err error
		current, err = zeroconf.RegisterProxy("TrackFerry "+t.pairer.Pin[:6], "_trackferry._tcp", "local.", addr.Port,
			"trackferry-"+t.pairer.Pin[:12]+".local.", ips,
			mdnsTXTRecords(t.pairer.Pin, t.pairer.Name, version, t.serverID, t.mainPort), ifaces)
		if err != nil {
			log.Debug("电视　局域网广播暂不可用", "原因", err)
			return
		}
		previous = ips
	}
	refresh()
	tick := time.NewTicker(15 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			refresh()
		}
	}
}

// lanInterface 是一块网卡和它的地址，单独拿出来方便测试。
type lanInterface struct {
	iface net.Interface
	ips   []net.IP
}

func systemInterfaces() []lanInterface {
	list, err := net.Interfaces()
	if err != nil {
		return nil
	}
	out := make([]lanInterface, 0, len(list))
	for _, iface := range list {
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		item := lanInterface{iface: iface}
		for _, a := range addrs {
			if ip, _, err := net.ParseCIDR(a.String()); err == nil {
				item.ips = append(item.ips, ip)
			}
		}
		out = append(out, item)
	}
	return out
}

// virtualInterface 认出容器网桥、虚拟机和组网工具的网卡。主机网络模式下 docker0（172.17.0.1）
// 之类的地址也会被枚举出来，广播出去后手机和电视会拿它去连，当然连不上。
func virtualInterface(name string) bool {
	for _, prefix := range []string{"docker", "br-", "veth", "virbr", "vnet", "cni", "flannel", "cali", "cilium",
		"kube", "lxc", "lxd", "podman", "weave", "vmnet", "vboxnet", "tailscale", "zt", "wg", "tun", "tap", "utun"} {
		if strings.HasPrefix(name, prefix) {
			return true
		}
	}
	return false
}

// lanAddresses 挑出局域网广播用的网卡和地址：开着、支持组播、不是回环和虚拟网卡。
// 全被筛掉时（网卡名不常见）退回到所有网卡，至少和以前一样能被发现。
func lanAddresses(all []lanInterface, bind net.IP) ([]net.Interface, []string) {
	pick := func(strict bool) ([]net.Interface, []string) {
		var ifaces []net.Interface
		var ips []string
		for _, item := range all {
			f := item.iface.Flags
			if strict && (f&net.FlagUp == 0 || f&net.FlagLoopback != 0 || f&net.FlagMulticast == 0 || virtualInterface(item.iface.Name)) {
				continue
			}
			used := false
			for _, ip := range item.ips {
				if ip.IsGlobalUnicast() && (bind.IsUnspecified() || bind.Equal(ip)) {
					ips = append(ips, ip.String())
					used = true
				}
			}
			if used {
				ifaces = append(ifaces, item.iface)
			}
		}
		return ifaces, ips
	}
	if ifaces, ips := pick(true); len(ips) > 0 {
		return ifaces, ips
	}
	_, ips := pick(false)
	return nil, ips
}

// mdnsTXTRecords 生成 _trackferry._tcp 的 TXT 记录，兼容原有电视端字段并补齐通用客户端通道字段。
func mdnsTXTRecords(pin, name, ver, serverID string, mainPort int) []string {
	if mainPort <= 0 {
		mainPort = 18561
	}
	txt := []string{
		"protocol=1",
		"id=" + pin,
		"name=" + name,
		"version=" + ver,
		"port=" + strconv.Itoa(mainPort),
		"client_proto=1",
	}
	if serverID != "" {
		txt = append(txt, "server_id="+serverID)
	}
	return txt
}
