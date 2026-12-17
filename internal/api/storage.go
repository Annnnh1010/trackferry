package api

import (
	"io/fs"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"trackferry/internal/cache"
	"trackferry/internal/space"
)

// Space is one thing kept in the data folder that the storage page reports.
type Space struct {
	Kind  string      // mp3 | covers | thumbs | db
	Path  string      // a folder, or for db the database file
	Files space.Files // what of the folder is kept; not for db
}

type spaceView struct {
	Kind      string `json:"kind"`
	Path      string `json:"path"`
	Bytes     int64  `json:"bytes"`
	Files     int    `json:"files"`
	Clearable bool   `json:"clearable"`
	Place     string `json:"place"`   // 实际落在哪：cache 缓存目录，data 数据目录
	Movable   bool   `json:"movable"` // 在这页能换位置
}

type storageView struct {
	Data struct {
		Dir   string `json:"dir"`
		Free  int64  `json:"free_bytes,omitempty"`
		Total int64  `json:"disk_bytes,omitempty"`
	} `json:"data"`
	Songs   *cache.Status `json:"songs"`      // null: online songs cannot be kept
	Parts   []spaceView   `json:"parts"`      // besides the songs
	LimitMB int           `json:"limit_mb"`   // one for every cache, songs included; -1: none
	Used    int64         `json:"used_bytes"` // what counts toward it
	// Transcode is where the converted copies go (#55): "data", or "cache" on the disk mounted
	// for the cache. CanCache: that disk is there to choose.
	Transcode struct {
		Place    string `json:"place"`
		CanCache bool   `json:"can_cache"`
	} `json:"transcode"`
	// SongsPlace is where kept songs go: "cache" on the disk mounted for it, or "data".
	SongsPlace struct {
		Place    string `json:"place"`
		CanCache bool   `json:"can_cache"`
	} `json:"songs_place"`
	// CacheDir 是缓存目录，没有时为 null。By：package 是飞牛应用设置里选的，换目录去应用设置；
	// mount 是 Docker 挂的 /cache。两种都能在这页选听过的歌和转码文件放哪。
	CacheDir *cacheDirView `json:"cache_dir"`
	// Packaged：飞牛应用包，换缓存位置去应用设置；否则是 Docker，挂 /cache。
	Packaged bool `json:"packaged"`
}

type cacheDirView struct {
	Dir   string `json:"dir"`
	By    string `json:"by"`
	Free  int64  `json:"free_bytes,omitempty"`
	Total int64  `json:"disk_bytes,omitempty"`
}

// under 说路径是不是在 dir 里面（dir 为空时不算）。
func under(path, dir string) bool {
	if dir == "" || path == "" {
		return false
	}
	rel, err := filepath.Rel(dir, path)
	return err == nil && rel != ".." && !strings.HasPrefix(rel, "../")
}

// SettingSongsPlace keeps where kept songs go: "data" keeps them in the data folder even when
// a disk is mounted for the cache; anything else uses that disk when it is there.
const SettingSongsPlace = "cache.songs_place"

// storageSongs moves where kept songs go; what was kept is dropped and kept again as heard.
func (s *Server) storageSongs(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Place string `json:"place"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Place != "data" && req.Place != "cache" || s.Cache == nil {
		writeError(w, http.StatusBadRequest, "bad_place", "只能放在数据目录或缓存目录")
		return
	}
	if req.Place == "cache" && s.SongsAt == nil {
		writeError(w, http.StatusBadRequest, "no_cache_disk", s.noCacheDir())
		return
	}
	if err := s.Cache.Move(s.SongsAt[req.Place]); err != nil {
		writeError(w, http.StatusConflict, "cannot_write", cache.Reason(err)+"，没有换")
		return
	}
	if err := s.Store.SetSetting(r.Context(), SettingSongsPlace, req.Place); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("缓存　听过的歌换了地方，原来存的已删", "位置", req.Place)
	s.storage(w, r)
}

// SettingTranscode keeps where the converted copies go: "cache" for the disk mounted for the
// cache, else the data folder.
const SettingTranscode = "transcode.place"

// TranscodePlace is the folder the converted copies go to for a setting, and the place it
// stands for: the cache disk only when it is there (cacheDir is not "").
func TranscodePlace(setting, dataDir, cacheDir string) (dir, place string) {
	if setting == "cache" && cacheDir != "" {
		return cacheDir, "cache"
	}
	return dataDir, "data"
}

func (s *Server) transcodePlace() string {
	if s.Stream != nil && s.Stream.MP3 != nil && s.TranscodeCache != "" && s.Stream.MP3.Where() == s.TranscodeCache {
		return "cache"
	}
	return "data"
}

// storageTranscode moves where the converted copies go; what was converted before is removed.
func (s *Server) storageTranscode(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Place string `json:"place"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Place != "data" && req.Place != "cache" || s.Stream == nil || s.Stream.MP3 == nil {
		writeError(w, http.StatusBadRequest, "bad_place", "只能放在数据目录或缓存目录")
		return
	}
	if req.Place == "cache" && s.TranscodeCache == "" {
		writeError(w, http.StatusBadRequest, "no_cache_disk", s.noCacheDir())
		return
	}
	if err := s.Store.SetSetting(r.Context(), SettingTranscode, req.Place); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	dir, _ := TranscodePlace(req.Place, s.TranscodeData, s.TranscodeCache)
	s.Stream.MP3.SetDir(dir)
	s.Log.Info("缓存　转码的文件换了地方，原来转好的已删", "目录", dir)
	s.storage(w, r)
}

// noCacheDir 说没有缓存目录时去哪设一个。
func (s *Server) noCacheDir() string {
	if s.Packaged {
		return "没有缓存目录：在飞牛应用设置里选一个，重启应用后再选"
	}
	return "没有缓存目录：给容器挂一个目录到 /cache，重启后再选"
}

func (s *Server) storage(w http.ResponseWriter, _ *http.Request) {
	var v storageView
	v.Data.Dir = s.Config.DataDir
	v.Data.Free, v.Data.Total, _ = cache.Space(s.Config.DataDir)
	if s.Cache != nil {
		st := s.Cache.Status()
		// 飞牛包用软链把缓存放到别的盘：显示它真正在哪，剩余空间也按那块盘算
		if r, err := filepath.EvalSymlinks(st.Folder); err == nil && r != st.Folder {
			st.Folder = r
			st.FreeBytes, st.DiskBytes, _ = cache.Space(r)
		}
		v.Songs = &st
	}
	v.Packaged = s.Packaged
	if d, by := s.PackageCache, "package"; d != "" || s.CacheDisk != "" {
		if d == "" {
			d, by = s.CacheDisk, "mount"
		}
		c := &cacheDirView{Dir: d, By: by}
		c.Free, c.Total, _ = cache.Space(d)
		v.CacheDir = c
	}
	cacheDir := ""
	if v.CacheDir != nil {
		cacheDir = v.CacheDir.Dir
	}
	v.LimitMB = space.DefaultMB
	if s.Space != nil {
		v.LimitMB = s.Space.LimitMB()
	}
	if v.Songs != nil {
		v.Used = v.Songs.Bytes
	}
	v.Transcode.Place, v.Transcode.CanCache = s.transcodePlace(), s.TranscodeCache != ""
	v.SongsPlace.Place, v.SongsPlace.CanCache = "data", s.SongsAt != nil
	if v.Songs != nil && under(v.Songs.Folder, cacheDir) {
		v.SongsPlace.Place = "cache"
	}
	v.Parts = []spaceView{}
	for _, p := range s.Spaces {
		pv := spaceView{Kind: p.Kind, Path: p.Path, Clearable: p.Kind != "db"}
		if p.Kind != "db" {
			pv.Path = p.Files.Real()
		}
		pv.Place, pv.Movable = "data", p.Kind == "mp3" && s.TranscodeCache != ""
		if under(pv.Path, cacheDir) {
			pv.Place = "cache"
		}
		if p.Kind == "db" {
			for _, end := range []string{"", "-wal", "-shm"} {
				if fi, err := os.Stat(p.Path + end); err == nil {
					pv.Bytes += fi.Size()
				}
			}
		} else {
			p.Files.Walk(func(_ string, fi fs.FileInfo) { pv.Bytes += fi.Size(); pv.Files++ })
			v.Used += pv.Bytes
		}
		v.Parts = append(v.Parts, pv)
	}
	writeJSON(w, http.StatusOK, v)
}

// storageClear empties one kind; each is made again when it is next needed.
func (s *Server) storageClear(w http.ResponseWriter, r *http.Request) {
	kind := r.PathValue("kind")
	if kind == "songs" {
		if s.Cache != nil {
			s.Cache.Clear()
		}
		s.storage(w, r)
		return
	}
	for _, p := range s.Spaces {
		if p.Kind == kind && kind != "db" {
			p.Files.Walk(func(f string, _ fs.FileInfo) { os.Remove(f) })
			s.storage(w, r)
			return
		}
	}
	writeError(w, http.StatusNotFound, "not_found", "没有这一类")
}
