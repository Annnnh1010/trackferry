package api

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"trackferry/internal/auth"
	"trackferry/internal/store"
)

func validateUsername(raw string) (string, string) {
	u := strings.TrimSpace(raw)
	n := utf8.RuneCountInString(u)
	if n < 1 || n > 20 {
		return "", "用户名请填写 1 到 20 个字"
	}
	if strings.ContainsFunc(u, func(r rune) bool { return unicode.IsSpace(r) || unicode.IsControl(r) }) {
		return "", "用户名不能包含空格或控制字符"
	}
	return u, ""
}

// reservedAdminUsername 只留给管理员：reset-admin 会按这个名字重建管理员，成员占了它就建不回来。
const (
	reservedAdminUsername = "admin"
	reservedAdminMessage  = "admin 留给管理员，换一个名字"
)

func validateDisplayName(raw string) (string, string) {
	name := strings.Join(strings.Fields(raw), " ")
	n := utf8.RuneCountInString(name)
	if n < 1 || n > 20 {
		return "", "显示名请填写 1 到 20 个字"
	}
	if strings.ContainsFunc(name, unicode.IsControl) {
		return "", "显示名不能包含控制字符"
	}
	return name, ""
}

// usernameRequired 报告登录时能否省略用户名：有了家庭成员以后，管理员也必须填用户名，
// 否则别人只要猜中密码就能进管理员账号，改用户名也挡不住。
func (s *Server) usernameRequired(ctx context.Context) bool {
	if s.Store == nil {
		return false
	}
	has, err := s.Store.HasMembers(ctx)
	return err != nil || has
}

func parseUserIDParam(r *http.Request) (int64, bool) {
	id, err := strconv.ParseInt(strings.TrimSpace(r.PathValue("id")), 10, 64)
	return id, err == nil && id > 0
}

type userDeviceItem struct {
	Kind       string `json:"kind"` // "web" | "client"
	ID         string `json:"id"`
	Name       string `json:"name"`
	Platform   string `json:"platform,omitempty"`
	LastSeenAt string `json:"last_seen_at,omitempty"`
	LastLink   string `json:"last_link,omitempty"`
	CreatedAt  string `json:"created_at,omitempty"`
	Current    bool   `json:"current,omitempty"`
}

func (s *Server) listDevicesForUser(r *http.Request, userID int64, p Principal) ([]userDeviceItem, error) {
	now := time.Now()
	sessions, err := s.Store.ListUserSessions(r.Context(), userID, now)
	if err != nil {
		return nil, err
	}
	clients, err := s.Store.ClientDevicesByUser(r.Context(), userID)
	if err != nil {
		return nil, err
	}
	curSessHex := ""
	if p.SessionToken != "" {
		sum := sha256.Sum256([]byte(p.SessionToken))
		curSessHex = hex.EncodeToString(sum[:])
	}
	out := make([]userDeviceItem, 0, len(sessions)+len(clients))
	for _, sess := range sessions {
		name := sess.Name
		if name == "" {
			name = "浏览器"
		}
		out = append(out, userDeviceItem{
			Kind:      "web",
			ID:        sess.ID,
			Name:      name,
			Platform:  "web",
			CreatedAt: sess.CreatedAt,
			Current:   curSessHex != "" && sess.ID == curSessHex,
		})
	}
	for _, dev := range clients {
		out = append(out, userDeviceItem{
			Kind:       "client",
			ID:         dev.ID,
			Name:       dev.Name,
			Platform:   dev.Platform,
			LastSeenAt: dev.LastSeenAt,
			LastLink:   dev.LastLink,
			CreatedAt:  dev.PairedAt,
			Current:    p.DeviceID != "" && dev.ID == p.DeviceID,
		})
	}
	return out, nil
}

// --- 管理员成员管理（第 8.2 节） ---

func (s *Server) usersList(w http.ResponseWriter, r *http.Request) {
	users, err := s.Store.ListUsers(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	listMap, err := s.Store.UserManagedListIDs(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	alarmMap, err := s.Store.UserAlarmGrantMap(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	now := time.Now()
	type userView struct {
		ID               int64    `json:"id"`
		Username         string   `json:"username"`
		DisplayName      string   `json:"display_name"`
		Role             string   `json:"role"`
		Disabled         bool     `json:"disabled"`
		CreatedAt        string   `json:"created_at"`
		DeviceCount      int      `json:"device_count"`
		ListIDs          []string `json:"list_ids"`
		AlarmDevices     []string `json:"alarm_devices"`
		ExperiencePolicy string   `json:"experience_policy,omitempty"`
	}
	out := make([]userView, 0, len(users))
	for _, u := range users {
		sess, _ := s.Store.ListUserSessions(r.Context(), u.ID, now)
		devs, _ := s.Store.ClientDevicesByUser(r.Context(), u.ID)
		lids := listMap[u.ID]
		if lids == nil {
			lids = []string{}
		}
		aids := alarmMap[u.ID]
		if aids == nil {
			aids = []string{}
		}
		var policy string
		if experienceNegotiated(r) {
			policy = u.ExperiencePolicy
		}
		out = append(out, userView{
			ID:               u.ID,
			Username:         u.Username,
			DisplayName:      u.DisplayName,
			Role:             u.Role,
			Disabled:         u.Disabled,
			CreatedAt:        u.CreatedAt,
			DeviceCount:      len(sess) + len(devs),
			ListIDs:          lids,
			AlarmDevices:     aids,
			ExperiencePolicy: policy,
		})
	}
	w.Header().Add("Vary", experienceHeader)
	w.Header().Set("Cache-Control", "private, no-store")
	writeJSON(w, http.StatusOK, map[string]any{"users": out})
}

func (s *Server) userCreate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Username         string          `json:"username"`
		DisplayName      string          `json:"display_name"`
		Password         string          `json:"password"`
		ExperiencePolicy json.RawMessage `json:"experience_policy"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	username, msg := validateUsername(req.Username)
	if msg == "" && strings.EqualFold(username, reservedAdminUsername) {
		msg = reservedAdminMessage
	}
	if msg != "" {
		writeError(w, http.StatusBadRequest, "bad_username", msg)
		return
	}
	displayName := strings.TrimSpace(req.DisplayName)
	if displayName == "" {
		displayName = username
	}
	displayName, msg = validateDisplayName(displayName)
	if msg != "" {
		writeError(w, http.StatusBadRequest, "bad_name", msg)
		return
	}
	policy, ok := policyInput(w, req.ExperiencePolicy, store.Switchable)
	if !ok {
		return
	}
	hash, salt, err := auth.Hash(req.Password)
	if err != nil {
		writeError(w, http.StatusBadRequest, "weak_password", "密码至少 8 位")
		return
	}
	u, err := s.Store.CreateMemberWithPolicy(r.Context(), username, displayName, store.AdminCredential{
		Hash: hash, Salt: salt, Iterations: auth.Iterations,
	}, policy)
	if isDuplicateUsernameErr(err) {
		writeError(w, http.StatusConflict, "duplicate_username", "这个用户名已经有人用了")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	p, _ := principalFromContext(r.Context())
	if s.Log != nil {
		s.Log.Info("成员　添加家庭成员", "操作人", p.DisplayName, "成员", u.Username, "显示名", u.DisplayName, "播放体验", policy)
	}
	writeUser(w, r, http.StatusCreated, u)
}

func (s *Server) userUpdate(w http.ResponseWriter, r *http.Request) {
	id, ok := parseUserIDParam(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_id", "成员编号不对")
		return
	}
	var req struct {
		Username         *string         `json:"username"`
		DisplayName      *string         `json:"display_name"`
		Disabled         *bool           `json:"disabled"`
		ExperiencePolicy json.RawMessage `json:"experience_policy"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	var cleanUsername *string
	if req.Username != nil {
		n, msg := validateUsername(*req.Username)
		if msg == "" && id != 1 && strings.EqualFold(n, reservedAdminUsername) {
			msg = reservedAdminMessage
		}
		if msg != "" {
			writeError(w, http.StatusBadRequest, "bad_username", msg)
			return
		}
		cleanUsername = &n
	}
	var cleanName *string
	if req.DisplayName != nil {
		n, msg := validateDisplayName(*req.DisplayName)
		if msg != "" {
			writeError(w, http.StatusBadRequest, "bad_name", msg)
			return
		}
		cleanName = &n
	}
	policy, ok := policyInput(w, req.ExperiencePolicy, "")
	if !ok {
		return
	}
	change, err := s.Store.UpdateUserWithPolicy(r.Context(), id, cleanUsername, cleanName, req.Disabled, policy)
	u := change.User
	if errors.Is(err, store.ErrDuplicateUsername) {
		writeError(w, http.StatusConflict, "duplicate_username", "这个用户名已经有人用了")
		return
	}
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_user", "没有这个成员")
		return
	}
	if errors.Is(err, store.ErrAdminProtected) {
		if policy != "" {
			writeError(w, http.StatusConflict, "admin_protected", "管理员账号不能锁定为纯听模式")
		} else {
			writeError(w, http.StatusBadRequest, "admin_protected", "管理员账号不能停用")
		}
		return
	}
	if errors.Is(err, store.ErrExperience) {
		writeError(w, http.StatusBadRequest, "bad_experience_policy", "播放体验设置无效")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	p, _ := principalFromContext(r.Context())
	if u.Disabled || change.Previous != u.ExperiencePolicy && u.ExperiencePolicy == store.LocalOnly {
		s.experience.invalidate(u.ID, [32]byte{})
	}
	if s.Log != nil {
		s.Log.Info("成员　修改成员信息", "操作人", p.DisplayName, "成员", u.Username, "显示名", u.DisplayName, "停用", u.Disabled, "原播放权限", change.Previous, "播放权限", u.ExperiencePolicy, "切换设备数", change.Affected)
	}
	writeUser(w, r, http.StatusOK, u)
}

func (s *Server) userResetPassword(w http.ResponseWriter, r *http.Request) {
	id, ok := parseUserIDParam(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_id", "成员编号不对")
		return
	}
	var req struct {
		Password string `json:"password"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	target, err := s.Store.UserByID(r.Context(), id)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_user", "没有这个成员")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	hash, salt, err := auth.Hash(req.Password)
	if err != nil {
		writeError(w, http.StatusBadRequest, "weak_password", "密码至少 8 位")
		return
	}
	if err := s.Store.SetUserPassword(r.Context(), id, store.AdminCredential{
		Hash: hash, Salt: salt, Iterations: auth.Iterations,
	}); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	_ = s.Store.DeleteUserSessions(r.Context(), id)
	_ = s.Store.RevokeUserClientDevices(r.Context(), id, time.Now().UTC())
	s.experience.invalidate(id, [32]byte{})
	p, _ := principalFromContext(r.Context())
	if s.Log != nil {
		s.Log.Info("成员　重置密码并踢出全部设备", "操作人", p.DisplayName, "成员", target.Username)
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) userDelete(w http.ResponseWriter, r *http.Request) {
	id, ok := parseUserIDParam(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_id", "成员编号不对")
		return
	}
	target, _ := s.Store.UserByID(r.Context(), id)
	err := s.Store.DeleteUser(r.Context(), id)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_user", "没有这个成员")
		return
	}
	if errors.Is(err, store.ErrAdminProtected) {
		writeError(w, http.StatusBadRequest, "admin_protected", "管理员账号不能删除")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.experience.invalidate(id, [32]byte{})
	p, _ := principalFromContext(r.Context())
	if s.Log != nil {
		s.Log.Info("成员　删除家庭成员", "操作人", p.DisplayName, "成员", target.Username)
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) userDevicesList(w http.ResponseWriter, r *http.Request) {
	id, ok := parseUserIDParam(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_id", "成员编号不对")
		return
	}
	if _, err := s.Store.UserByID(r.Context(), id); errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_user", "没有这个成员")
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	p, _ := principalFromContext(r.Context())
	items, err := s.listDevicesForUser(r, id, p)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": items})
}

func (s *Server) userDeviceKick(w http.ResponseWriter, r *http.Request) {
	id, ok := parseUserIDParam(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_id", "成员编号不对")
		return
	}
	kind := strings.TrimSpace(r.PathValue("kind"))
	devID := strings.TrimSpace(r.PathValue("devId"))
	s.kickDeviceOfUser(w, r, id, kind, devID)
}

func (s *Server) kickDeviceOfUser(w http.ResponseWriter, r *http.Request, userID int64, kind, devID string) {
	var err error
	switch kind {
	case "web":
		err = s.Store.DeleteSessionByHashHex(r.Context(), userID, devID)
	case "client":
		err = s.Store.RevokeClientDeviceForUser(r.Context(), userID, devID, time.Now().UTC())
		if err == nil {
			s.clientTouchMu.Lock()
			delete(s.clientSeen, devID)
			s.clientTouchMu.Unlock()
		}
	default:
		writeError(w, http.StatusBadRequest, "bad_kind", "设备类型不对")
		return
	}
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_device", "这台设备已经下线")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	p, _ := principalFromContext(r.Context())
	if s.Log != nil {
		s.Log.Info("成员　移除设备", "操作人", p.DisplayName, "目标用户ID", userID, "类型", kind, "设备", devID)
	}
	w.WriteHeader(http.StatusNoContent)
}

// --- 闹钟音箱授权（第 6.2 节） ---

func (s *Server) userAlarmDevicesGet(w http.ResponseWriter, r *http.Request) {
	id, ok := parseUserIDParam(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_id", "成员编号不对")
		return
	}
	if _, err := s.Store.UserByID(r.Context(), id); errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_user", "没有这个成员")
		return
	}
	devs, err := s.Store.AlarmGrantDevices(r.Context(), id)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"device_ids": devs})
}

func (s *Server) userAlarmDevicesSet(w http.ResponseWriter, r *http.Request) {
	id, ok := parseUserIDParam(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_id", "成员编号不对")
		return
	}
	target, err := s.Store.UserByID(r.Context(), id)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_user", "没有这个成员")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	var req struct {
		DeviceIDs []string `json:"device_ids"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if err := s.Store.SetAlarmGrants(r.Context(), id, req.DeviceIDs); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	p, _ := principalFromContext(r.Context())
	if s.Log != nil {
		s.Log.Info("成员　更新闹钟音箱授权", "操作人", p.DisplayName, "成员", target.Username, "音箱数", len(req.DeviceIDs))
	}
	devs, _ := s.Store.AlarmGrantDevices(r.Context(), id)
	writeJSON(w, http.StatusOK, map[string]any{"device_ids": devs})
}

// --- 歌单管理者（第 5.2 节） ---

func (s *Server) listManagersSet(w http.ResponseWriter, r *http.Request) {
	listID := strings.TrimSpace(r.PathValue("id"))
	if listID == "" {
		writeError(w, http.StatusBadRequest, "bad_id", "缺少歌单编号")
		return
	}
	var req struct {
		UserIDs []int64 `json:"user_ids"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	// 歌单必须存在且可改：不存在的编号会留下没人看得见的管理者记录，只读歌单（网易云、榜单）本来就不能删歌
	if s.Lists != nil {
		ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
		l, _, err := s.Lists.Playlist(ctx, listID)
		cancel()
		if err != nil {
			listError(w, err)
			return
		}
		if l.ReadOnly || l.ID == "favorites" {
			writeError(w, http.StatusBadRequest, "read_only_list", "这个歌单不能设置管理者")
			return
		}
		listID = l.ID
	}
	// 过滤确认每个 user_id 都存在且未停用
	validIDs := make([]int64, 0, len(req.UserIDs))
	for _, uid := range req.UserIDs {
		u, err := s.Store.UserByID(r.Context(), uid)
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusBadRequest, "no_user", "指定的成员不存在")
			return
		}
		if err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		if !u.Disabled {
			validIDs = append(validIDs, u.ID)
		}
	}
	if err := s.Store.SetListManagers(r.Context(), listID, validIDs); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	p, _ := principalFromContext(r.Context())
	if s.Log != nil {
		s.Log.Info("歌单　更新管理者", "操作人", p.DisplayName, "歌单", listID, "管理者数", len(validIDs))
	}
	managers, _ := s.Store.ListManagers(r.Context(), listID)
	writeJSON(w, http.StatusOK, map[string]any{"managers": managers})
}

// --- 我的账号：自己的设备与改密码（第 7、8.3 节） ---

func (s *Server) meDevicesList(w http.ResponseWriter, r *http.Request) {
	p, ok := principalFromContext(r.Context())
	if !ok || p.UserID <= 0 {
		writeError(w, http.StatusUnauthorized, "unauthorized", "请先登录")
		return
	}
	items, err := s.listDevicesForUser(r, p.UserID, p)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": items})
}

func (s *Server) meDeviceKick(w http.ResponseWriter, r *http.Request) {
	p, ok := principalFromContext(r.Context())
	if !ok || p.UserID <= 0 {
		writeError(w, http.StatusUnauthorized, "unauthorized", "请先登录")
		return
	}
	kind := strings.TrimSpace(r.PathValue("kind"))
	devID := strings.TrimSpace(r.PathValue("devId"))
	s.kickDeviceOfUser(w, r, p.UserID, kind, devID)
}
