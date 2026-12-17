package update

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

var TVABIs = []string{"arm64-v8a", "armeabi-v7a"}

var ErrAppTarget = errors.New("不支持这个客户端平台或处理器")
var errAppUnavailable = errors.New("这个服务端版本未提供客户端安装包")
var errAppNotReady = errors.New("安装包还没有准备好")

type AppTarget struct {
	Platform string
	Arch     string
}

type appAsset struct {
	cachePrefix string
	filename    string
	signedFor   string
	limit       int64
}

func (t AppTarget) asset(version string) (appAsset, error) {
	switch {
	case t.Platform == "android" && t.Arch == "universal":
		return appAsset{"trackferry-android-", "trackferry-android-" + version + ".apk", "android-app/universal", 80 << 20}, nil
	case t.Platform == "windows" && t.Arch == "x64":
		return appAsset{"trackferry-windows-", "trackferry-windows-" + version + "-x64-setup.exe", "windows/x64", 200 << 20}, nil
	case t.Platform == "tv":
		for _, abi := range TVABIs {
			if abi == t.Arch {
				return appAsset{"trackferry-tv-", TVAssets(version, abi)[0], "android/" + abi, 80 << 20}, nil
			}
		}
	}
	return appAsset{}, ErrAppTarget
}

type AppStatus struct {
	Version   string `json:"version"`
	ABI       string `json:"abi,omitempty"`
	Phase     string `json:"phase"`
	Done      int64  `json:"done,omitempty"`
	Total     int64  `json:"total,omitempty"`
	Size      int64  `json:"size,omitempty"`
	SHA256    string `json:"sha256,omitempty"`
	Signature string `json:"signature,omitempty"`
	Error     string `json:"error,omitempty"`
	ErrorCode string `json:"error_code,omitempty"`
}

type cachedApp struct {
	info      os.FileInfo
	signature string
	size      int64
	sum       string
}

type clientApps struct {
	mu       sync.Mutex
	dir      string
	busy     map[AppTarget]AppStatus
	seen     map[string]cachedApp
	legacyTV string
}

func (c *Checker) SetClientAppDir(dir string) {
	c.apps = &clientApps{dir: dir, busy: map[AppTarget]AppStatus{}, seen: map[string]cachedApp{}}
}

func (c *Checker) MigrateLegacyTVCache(dir string) {
	apps := c.apps
	if apps == nil || filepath.Clean(dir) == filepath.Clean(apps.dir) {
		return
	}
	version := c.Status().Current
	if parsed, ok := parse(version); !ok || version != format(parsed) {
		return
	}
	apps.mu.Lock()
	defer apps.mu.Unlock()
	apps.legacyTV = dir
	legacy := clientApps{dir: dir, seen: make(map[string]cachedApp)}
	for _, abi := range TVABIs {
		asset, _ := (AppTarget{"tv", abi}).asset(version)
		if keep, _, err := apps.openVerified(version, asset, true); err == nil {
			_ = keep.Close()
			apps.pruneLegacyTV(abi)
			continue
		}
		oldAsset := asset
		oldAsset.filename = "trackferry-tv-" + version + "-" + abi + ".apk"
		old, _, err := legacy.openVerified(version, oldAsset, false)
		if errors.Is(err, os.ErrNotExist) {
			old, _, err = legacy.openVerified(version, asset, false)
		}
		if err != nil {
			continue
		}
		source := old.Name()
		_ = old.Close()
		if err := os.MkdirAll(apps.dir, 0o700); err != nil {
			continue
		}
		destination := filepath.Join(apps.dir, asset.filename)
		if err := os.Rename(source+".sig", destination+".sig"); err != nil {
			continue
		}
		if err := os.Rename(source, destination); err != nil {
			_ = os.Rename(destination+".sig", source+".sig")
			continue
		}
		apps.pruneLegacyTV(abi)
	}
}

func (a *clientApps) pruneLegacyTV(abi string) {
	if a.legacyTV == "" {
		return
	}
	entries, err := os.ReadDir(a.legacyTV)
	if err != nil {
		return
	}
	for _, entry := range entries {
		name := strings.TrimSuffix(entry.Name(), ".sig")
		tail, prefix := strings.CutPrefix(name, "trackferry-tv-")
		version, suffix := strings.CutSuffix(tail, "-android-"+abi+".apk")
		if !suffix {
			version, suffix = strings.CutSuffix(tail, "-"+abi+".apk")
		}
		if parsed, ok := parse(version); prefix && suffix && ok && format(parsed) == version && !entry.IsDir() {
			_ = os.Remove(filepath.Join(a.legacyTV, entry.Name()))
		}
	}
}

func (c *Checker) appDetails(target AppTarget) (AppStatus, appAsset, error) {
	version := c.Status().Current
	parsed, ok := parse(version)
	if c.apps == nil || !ok || version != format(parsed) {
		return AppStatus{}, appAsset{}, errAppUnavailable
	}
	asset, err := target.asset(version)
	if err != nil {
		return AppStatus{}, appAsset{}, err
	}
	state := AppStatus{Version: version}
	if target.Platform == "tv" {
		state.ABI = target.Arch
	}
	return state, asset, nil
}

func (c *Checker) ClientApp(target AppTarget) (AppStatus, error) {
	state, asset, err := c.appDetails(target)
	if err != nil {
		return state, err
	}
	apps := c.apps
	apps.mu.Lock()
	defer apps.mu.Unlock()
	return apps.status(target, state, asset), nil
}

func (a *clientApps) status(target AppTarget, state AppStatus, asset appAsset) AppStatus {
	work := a.busy[target]
	if work.Version == state.Version && work.Phase == "download" {
		return work
	}
	file, verified, err := a.openVerified(state.Version, asset, true)
	if err == nil {
		_ = file.Close()
		state.Phase, state.Size, state.SHA256, state.Signature = "ready", verified.size, verified.sum, verified.signature
		return state
	}
	if work.Version == state.Version && work.Phase == "failed" {
		return work
	}
	return state
}

func (c *Checker) PrepareClientApp(ctx context.Context, target AppTarget) (AppStatus, error) {
	state, asset, err := c.appDetails(target)
	if err != nil {
		return state, err
	}
	apps := c.apps
	apps.mu.Lock()
	state = apps.status(target, state, asset)
	if state.Phase == "ready" || state.Phase == "download" {
		apps.mu.Unlock()
		return state, nil
	}
	state = AppStatus{Version: state.Version, ABI: state.ABI, Phase: "download"}
	apps.busy[target] = state
	apps.mu.Unlock()
	go c.fetchClientApp(context.WithoutCancel(ctx), apps, target, state.Version, asset)
	return state, nil
}

func (c *Checker) fetchClientApp(ctx context.Context, apps *clientApps, target AppTarget, version string, asset appAsset) {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Minute)
	defer cancel()
	err := c.downloadClientApp(ctx, apps, target, version, asset)
	apps.mu.Lock()
	defer apps.mu.Unlock()
	state := apps.busy[target]
	if err == nil {
		delete(apps.busy, target)
		if target.Platform == "tv" {
			apps.pruneLegacyTV(target.Arch)
		}
		return
	}
	if c.Log != nil {
		c.Log.Warn("更新　安装包没有取到", "版本", version, "平台", target.Platform, "原因", err)
	}
	state.Phase = "failed"
	switch {
	case errors.Is(err, errNoAsset):
		state.Error = "这个服务端版本还没有发布对应的安装包"
		state.ErrorCode = "asset_missing"
	case errors.Is(err, errInvalidAppSignature):
		state.Error = "安装包签名校验没通过，请重新下载"
		state.ErrorCode = "signature_invalid"
	case errors.Is(err, errAppReleaseFetch):
		state.Error = "服务端下载不到新版本"
		state.ErrorCode = "release_unreachable"
	default:
		state.Error = "服务端无法保存安装包，请稍后重试"
		state.ErrorCode = "app_storage"
	}
	apps.busy[target] = state
}

var errInvalidAppSignature = errors.New("安装包签名无效")
var errAppReleaseFetch = errors.New("无法从发布页下载")

func (c *Checker) downloadClientApp(ctx context.Context, apps *clientApps, target AppTarget, version string, asset appAsset) error {
	if err := os.MkdirAll(apps.dir, 0o700); err != nil {
		return err
	}
	url, sig, err := c.findAsset(ctx, version, []string{asset.filename})
	if err != nil {
		return errors.Join(errAppReleaseFetch, err)
	}
	file, err := os.CreateTemp(apps.dir, ".download-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	hash := sha256.New()
	err = c.fetch(ctx, url, io.MultiWriter(file, hash), asset.limit, func(done, total int64) {
		apps.mu.Lock()
		state := apps.busy[target]
		state.Done, state.Total = done, total
		apps.busy[target] = state
		apps.mu.Unlock()
	})
	if err != nil {
		_ = file.Close()
		return errors.Join(errAppReleaseFetch, err)
	}
	err = file.Sync()
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	signature := strings.TrimSpace(sig)
	if verify(version, asset.signedFor, hex.EncodeToString(hash.Sum(nil)), signature) != nil {
		return errInvalidAppSignature
	}
	path := filepath.Join(apps.dir, asset.filename)
	if err := os.WriteFile(path+".sig", []byte(signature+"\n"), 0o600); err != nil {
		return err
	}
	if err := os.Rename(file.Name(), path); err != nil {
		return err
	}
	old, _ := filepath.Glob(filepath.Join(apps.dir, asset.cachePrefix+"*"))
	for _, item := range old {
		if name := filepath.Base(item); !strings.HasPrefix(name, asset.cachePrefix+version+".") &&
			!strings.HasPrefix(name, asset.cachePrefix+version+"-") {
			_ = os.Remove(item)
		}
	}
	return nil
}

func (c *Checker) OpenClientApp(ctx context.Context, target AppTarget) (*os.File, AppStatus, error) {
	state, asset, err := c.appDetails(target)
	if err != nil {
		return nil, state, err
	}
	apps := c.apps
	apps.mu.Lock()
	if apps.busy[target].Phase == "download" {
		apps.mu.Unlock()
		return nil, state, errAppNotReady
	}
	file, verified, err := apps.openVerified(state.Version, asset, false)
	apps.mu.Unlock()
	if err != nil {
		if errors.Is(err, errInvalidAppSignature) {
			_, _ = c.PrepareClientApp(ctx, target)
		}
		return nil, state, errAppNotReady
	}
	state.Phase, state.Size, state.SHA256, state.Signature = "ready", verified.size, verified.sum, verified.signature
	return file, state, nil
}

func (a *clientApps) openVerified(version string, asset appAsset, useCache bool) (*os.File, cachedApp, error) {
	path := filepath.Join(a.dir, asset.filename)
	sig, err := os.ReadFile(path + ".sig")
	if err != nil {
		return nil, cachedApp{}, err
	}
	file, err := os.Open(path)
	if err != nil {
		return nil, cachedApp{}, err
	}
	signature := strings.TrimSpace(string(sig))
	info, err := file.Stat()
	if err == nil && info.Mode().IsRegular() && info.Size() > 0 && info.Size() <= asset.limit {
		if previous, ok := a.seen[path]; useCache && ok && previous.signature == signature &&
			os.SameFile(previous.info, info) && previous.info.ModTime().Equal(info.ModTime()) && previous.size == info.Size() {
			return file, previous, nil
		}
		hash := sha256.New()
		bytes, readErr := io.Copy(hash, io.LimitReader(file, asset.limit+1))
		sum := hex.EncodeToString(hash.Sum(nil))
		_, seekErr := file.Seek(0, io.SeekStart)
		if readErr == nil && seekErr == nil && bytes == info.Size() && verify(version, asset.signedFor, sum, signature) == nil {
			verified := cachedApp{info: info, signature: signature, size: bytes, sum: sum}
			a.seen[path] = verified
			return file, verified, nil
		}
	}
	_ = file.Close()
	delete(a.seen, path)
	_ = os.Remove(path)
	_ = os.Remove(path + ".sig")
	return nil, cachedApp{}, errInvalidAppSignature
}

type TVApp = AppStatus

func (c *Checker) SetTVDir(dir string) { c.SetClientAppDir(dir) }

func (c *Checker) TVApp(abi string) (TVApp, error) {
	return c.ClientApp(AppTarget{"tv", abi})
}

func (c *Checker) PrepareTV(ctx context.Context, abi string) (TVApp, error) {
	return c.PrepareClientApp(ctx, AppTarget{"tv", abi})
}

func (c *Checker) TVFile(abi string) (string, TVApp, error) {
	file, state, err := c.OpenClientApp(context.Background(), AppTarget{"tv", abi})
	if err != nil {
		return "", state, err
	}
	defer file.Close()
	return file.Name(), state, nil
}
