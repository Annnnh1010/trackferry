package library

import (
	"context"
	"os"
	"path/filepath"
	"slices"
	"strings"
)

// The library comes from music servers (飞牛音乐, Navidrome, Jellyfin, Emby) and the music
// folder, any of them at once. The choice is kept in the database, so it survives a reload, a
// restart and another device. The rules:
//   - nothing may be on: the library is then empty;
//   - the sources on are kept in order, the first preferred: a song several of them hold is
//     shown once, and plays from the first that has it (see Load);
//   - a server can be on only while an account is linked; linking turns it on;
//   - the folder can be on only where a music folder was really handed in (see FolderAllowed).
const (
	SettingOrder    = "library.order"  // the sources on, the first preferred, by comma; "none": none
	SettingServer   = "library.server" // before several could be on: the kind of the one on, or "off"
	SettingFeiniuOn = "library.feiniu" // before servers were many: 飞牛音乐's own switch
	SettingFolderOn = "library.folder"
)

// SourceFiles stands for the music folder in the order of the sources.
const SourceFiles = "files"

// Sources is what the switches say, and what each of them may do now.
type Sources struct {
	Server        string        `json:"server,omitempty"` // the kind of the first server on
	Order         []string      `json:"order"`            // the sources on, the first preferred: server kinds and "files"
	Servers       []ServerState `json:"servers"`
	Feiniu        bool          `json:"feiniu"`         // 飞牛音乐 provides the library
	Folder        bool          `json:"folder"`         // the music folder provides it
	Linked        bool          `json:"linked"`         // an account of 飞牛音乐 is linked
	FolderAllowed bool          `json:"folder_allowed"` // the folder may be switched on at all
	FolderWhy     string        `json:"folder_why,omitempty"`
}

// ServerState is one server as the switches see it.
type ServerState struct {
	Kind   string `json:"kind"`
	Name   string `json:"name"`
	Linked bool   `json:"linked"`
	On     bool   `json:"on"`
}

// Why the folder may not be switched on.
const (
	FolderPackaged  = "packaged"   // the 飞牛 app package: it has no folder to mount
	FolderNotDocker = "not_docker" // not the Docker image: there is no compose to mount a folder with
	FolderMissing   = "missing"    // Docker, but nothing mounted at the music directory
)

// Sources reads the switches. Never set, they follow the old ones: one server, else the folder.
func (l *Library) Sources(ctx context.Context) Sources {
	var s Sources
	if l.FolderBlock != nil {
		s.FolderWhy = l.FolderBlock()
	}
	s.FolderAllowed = s.FolderWhy == ""
	on := map[string]bool{}
	for _, k := range l.order(ctx) {
		switch srv := l.ServerKind(k); {
		case k == SourceFiles && !s.FolderAllowed, k != SourceFiles && (srv == nil || !srv.Linked()), on[k]:
			continue
		}
		on[k] = true
		s.Order = append(s.Order, k)
	}
	if s.Order == nil {
		s.Order = []string{}
	}
	s.Servers = []ServerState{}
	for _, srv := range l.Servers {
		st := ServerState{Kind: srv.Kind(), Name: srv.Name(), Linked: srv.Linked(), On: on[srv.Kind()]}
		if st.Kind == KindFeiniu {
			s.Linked, s.Feiniu = st.Linked, st.On
		}
		s.Servers = append(s.Servers, st)
	}
	for _, k := range s.Order {
		if k != SourceFiles {
			s.Server = k
			break
		}
	}
	s.Folder = on[SourceFiles]
	return s
}

// order is the order as kept, sources not ready included.
func (l *Library) order(ctx context.Context) []string {
	v, _ := l.st.Setting(ctx, SettingOrder)
	switch v = strings.TrimSpace(v); v {
	case "none":
		return nil
	case "":
	default:
		return strings.Split(v, ",")
	}
	// Kept before several could be on: one server, or the folder when none was.
	want, _ := l.st.Setting(ctx, SettingServer)
	want = strings.TrimSpace(want)
	if want == "" {
		if fv, _ := l.st.Setting(ctx, SettingFeiniuOn); strings.TrimSpace(fv) != "off" {
			want = KindFeiniu
		}
	}
	if srv := l.ServerKind(want); srv != nil && srv.Linked() {
		return []string{want}
	}
	if dv, _ := l.st.Setting(ctx, SettingFolderOn); strings.TrimSpace(dv) != "off" {
		return []string{SourceFiles}
	}
	return nil
}

func (l *Library) keepOrder(ctx context.Context, order []string) error {
	v := strings.Join(order, ",")
	if v == "" {
		v = "none"
	}
	if err := l.st.SetSetting(ctx, SettingOrder, v); err != nil {
		return err
	}
	l.Restart()
	return nil
}

// toggle puts a source in the order, last, or takes it out.
func (l *Library) toggle(ctx context.Context, kind string, on bool) error {
	order := slices.DeleteFunc(slices.Clone(l.Sources(ctx).Order), func(k string) bool { return k == kind })
	if on {
		order = append(order, kind)
	}
	return l.keepOrder(ctx, order)
}

// ErrSourceRule is a switch the rules do not allow; its text is for the page.
type ErrSourceRule string

func (e ErrSourceRule) Error() string { return string(e) }

// SetServer switches a server. Switched on it joins the others, last in the order.
func (l *Library) SetServer(ctx context.Context, kind string, on bool) error {
	srv := l.ServerKind(kind)
	if srv == nil {
		return ErrSourceRule("没有这种曲库。")
	}
	if on && !srv.Linked() {
		return ErrSourceRule("还没连上" + srv.Name() + "，先填账号连一次。")
	}
	return l.toggle(ctx, kind, on) // a server logged out leaves its songs behind until the next scan
}

// SetFeiniu switches 飞牛音乐.
func (l *Library) SetFeiniu(ctx context.Context, on bool) error {
	return l.SetServer(ctx, KindFeiniu, on)
}

// SetFolder switches the music folder. It refuses where no folder was handed in.
func (l *Library) SetFolder(ctx context.Context, on bool) error {
	if on {
		s := l.Sources(ctx)
		switch {
		case s.FolderWhy == FolderPackaged:
			return ErrSourceRule("飞牛应用包装的没有音乐文件夹，曲库请用飞牛音乐或其他音乐服务器。")
		case s.FolderWhy == FolderNotDocker:
			return ErrSourceRule("音乐文件夹只在 Docker 部署里能用。")
		case !s.FolderAllowed:
			return ErrSourceRule("还没有把音乐文件夹挂进来，先在 compose.yaml 里挂上再打开。")
		}
	}
	return l.toggle(ctx, SourceFiles, on)
}

// SetOrder puts the sources on in a new order, the first preferred. It must name each of
// them once, and nothing else.
func (l *Library) SetOrder(ctx context.Context, order []string) error {
	cur := l.Sources(ctx).Order
	if len(order) != len(cur) {
		return ErrSourceRule("曲库的来源刚变过，刷新后再排。")
	}
	for _, k := range order {
		if !slices.Contains(cur, k) {
			return ErrSourceRule("曲库的来源刚变过，刷新后再排。")
		}
	}
	return l.keepOrder(ctx, order)
}

// Linked is called after an account of a server is linked: it joins the sources on.
func (l *Library) Linked(ctx context.Context, kind string) error {
	return l.SetServer(ctx, kind, true)
}

// FolderCheck is the usual FolderBlock. The folder may be switched on only in the Docker
// image, and only when compose really mounts something at the music directory (the image
// ships /music empty, and that empty directory must not pass for a folder the user mounted).
// The 飞牛 app package never has one; neither has a bare binary.
func FolderCheck(dir string, packaged bool) func() string {
	return func() string {
		switch {
		case packaged:
			return FolderPackaged
		case !InDocker():
			return FolderNotDocker
		case dir == "":
			return FolderMissing
		}
		if _, err := os.Stat(dir); err != nil || !Mounted(dir) {
			return FolderMissing
		}
		return ""
	}
}

// InDocker reports whether this is the Docker image: the image sets TRACKFERRY_DOCKER; Docker
// itself leaves /.dockerenv, which also covers images built from older Dockerfiles.
func InDocker() bool {
	if os.Getenv("TRACKFERRY_DOCKER") != "" {
		return true
	}
	_, err := os.Stat("/.dockerenv")
	return err == nil
}

// Mounted reports whether something is mounted at path or under it (several folders may be
// mounted as /music/A, /music/B), from /proc/self/mountinfo. Where that cannot be read it
// reports false: nothing proves a mount.
func Mounted(path string) bool {
	raw, err := os.ReadFile("/proc/self/mountinfo")
	if err != nil {
		return false
	}
	return mountedIn(string(raw), path)
}

// mountedIn reads mountinfo text: the fifth field of each line is the mount point.
func mountedIn(mountinfo, path string) bool {
	want, err := filepath.Abs(path)
	if err != nil {
		return false
	}
	want = filepath.Clean(want)
	for _, line := range strings.Split(mountinfo, "\n") {
		if f := strings.Fields(line); len(f) >= 5 && (f[4] == want || strings.HasPrefix(f[4], want+"/")) {
			return true
		}
	}
	return false
}
