package api

import (
	"context"
	"crypto/sha256"
	"errors"
	"net/http"
	"strings"
	"time"

	"trackferry/internal/lists"
	"trackferry/internal/store"
)

// PrincipalKind 标识请求主体类别。
type PrincipalKind string

const (
	PrincipalUser   PrincipalKind = "user"   // 网页会话或原生客户端设备所属用户
	PrincipalFamily PrincipalKind = "family" // 电视端或小爱语音等家庭共享设备
	PrincipalSystem PrincipalKind = "system" // 固定令牌（HA/脚本），权限等同管理员
)

type ExperiencePolicy string
type ExperienceMode string

const (
	ExperienceLocalOnly   ExperiencePolicy = store.LocalOnly
	ExperienceSwitchable  ExperiencePolicy = store.Switchable
	ExperienceLocalPlayer ExperienceMode   = store.LocalPlayer
	ExperienceHomeControl ExperienceMode   = store.HomeControl
	experienceHeader                       = "X-TrackFerry-Experience"
)

// Principal 表示已通过身份解析的请求主体，后续所有权限判断均只看它。
type Principal struct {
	Kind             PrincipalKind
	UserID           int64
	Username         string
	DisplayName      string
	Role             string // "admin" | "member" | ""
	DeviceID         string // 原生端设备 ID（如适用）
	SessionToken     string // 网页 Cookie 令牌（如适用）
	ExperiencePolicy ExperiencePolicy
	ExperienceMode   ExperienceMode
}

func (p Principal) IsAdmin() bool {
	return p.Kind == PrincipalSystem || (p.Kind == PrincipalUser && p.Role == store.RoleAdmin)
}

func (p Principal) IsMember() bool {
	return p.Kind == PrincipalUser && p.Role == store.RoleMember
}

func (p Principal) IsFamily() bool {
	return p.Kind == PrincipalFamily
}

func (p Principal) IsLocalPlayer() bool {
	return p.Kind == PrincipalUser && p.ExperienceMode == ExperienceLocalPlayer
}

func (p Principal) CanUseHomeControl() bool {
	return p.Kind == PrincipalSystem || p.Kind == PrincipalFamily ||
		p.Kind == PrincipalUser && p.ExperiencePolicy == ExperienceSwitchable && p.ExperienceMode == ExperienceHomeControl
}

func (p Principal) CanChangeExperienceMode() bool {
	return p.Kind == PrincipalUser && p.ExperiencePolicy == ExperienceSwitchable
}

type principalCtxKey struct{}

func withPrincipal(ctx context.Context, p Principal) context.Context {
	return context.WithValue(ctx, principalCtxKey{}, p)
}

func principalFromContext(ctx context.Context) (Principal, bool) {
	p, ok := ctx.Value(principalCtxKey{}).(Principal)
	return p, ok
}

// RouteRole 标识每个 API 路由登记的访问角色，用于启动期记录与测试全覆盖校验。
type RouteRole string

const (
	RoutePublic RouteRole = "public"
	RouteMember RouteRole = "member"
	RouteAdmin  RouteRole = "admin"
	RouteHA     RouteRole = "ha"
	RouteClient RouteRole = "client"
)

func (s *Server) recordRoute(pattern string, role RouteRole) {
	s.routesMu.Lock()
	defer s.routesMu.Unlock()
	if s.routes == nil {
		s.routes = map[string]RouteRole{}
	}
	s.routes[pattern] = role
}

// RegisteredRoutes 返回已注册的所有 API 路由及其角色表副本（供权限单测全覆盖遍历）。
func (s *Server) RegisteredRoutes() map[string]RouteRole {
	s.routesMu.RLock()
	defer s.routesMu.RUnlock()
	out := make(map[string]RouteRole, len(s.routes))
	for k, v := range s.routes {
		out[k] = v
	}
	return out
}

// resolvePrincipal 从固定令牌、原生端设备令牌或网页 Cookie 中解析当前请求主体。
func (s *Server) resolvePrincipal(r *http.Request) (Principal, bool, bool) {
	// 1. 固定令牌（系统/外部集成）→ 权限等同管理员，不走 CSRF
	if s.Token != "" && s.bearer(r) {
		return Principal{
			Kind:        PrincipalSystem,
			UserID:      1,
			Username:    "system",
			DisplayName: "系统",
			Role:        store.RoleAdmin,
		}, false, true
	}

	// 2. 原生端设备令牌 → 归属该设备对应且未停用的用户，不走 CSRF
	if s.Store != nil {
		if token := extractBearerToken(r); token != "" {
			sum := sha256.Sum256([]byte(token))
			if dev, u, err := s.Store.ClientUserByToken(r.Context(), sum[:]); err == nil && !u.Disabled {
				s.touchClientAsync(dev.ID, detectClientLink(r))
				return userPrincipal(u, dev.ID, ""), false, true
			}
		}
	}

	// 3. 网页 Cookie 会话 → 归属该会话对应且未停用的用户，写操作需要 CSRF 头
	if s.Store != nil {
		if ck, err := r.Cookie(sessionCookie); err == nil && ck.Value != "" {
			if u, _, err := s.Store.SessionUser(r.Context(), ck.Value, time.Now()); err == nil && !u.Disabled {
				return userPrincipal(u, "", ck.Value), true, true
			}
		}
	}

	return Principal{}, false, false
}

func userPrincipal(user store.User, deviceID, sessionToken string) Principal {
	principal := Principal{
		Kind: PrincipalUser, UserID: user.ID, Username: user.Username, DisplayName: user.DisplayName,
		Role: user.Role, DeviceID: deviceID, SessionToken: sessionToken,
		ExperiencePolicy: ExperienceLocalOnly, ExperienceMode: ExperienceLocalPlayer,
	}
	if user.ExperiencePolicy == store.Switchable && (user.ExperienceMode == store.HomeControl || user.ExperienceMode == store.LocalPlayer) {
		principal.ExperiencePolicy = ExperienceSwitchable
		principal.ExperienceMode = ExperienceMode(user.ExperienceMode)
	}
	return principal
}

func experienceNegotiated(r *http.Request) bool {
	return strings.TrimSpace(r.Header.Get(experienceHeader)) == "1"
}

// requireRole 按声明的角色拦截请求；未登录返回 401，权限不足统一返回 403 forbidden。
func (s *Server) requireRole(role RouteRole, next http.Handler) http.Handler {
	next = s.guardExperience(next)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p, needCSRF, ok := s.resolvePrincipal(r)
		if !ok {
			w.Header().Set("WWW-Authenticate", `Bearer realm="trackferry"`)
			writeError(w, http.StatusUnauthorized, "unauthorized", "请先登录")
			return
		}
		if role == RouteAdmin && !p.IsAdmin() {
			writeError(w, http.StatusForbidden, "forbidden", "这需要管理员来做")
			return
		}
		req := r.WithContext(withPrincipal(r.Context(), p))
		if needCSRF {
			s.csrf(next).ServeHTTP(w, req)
			return
		}
		next.ServeHTTP(w, req)
	})
}

// buildUserCapabilities 返回给 GET /api/session 与 GET /api/client/v1/me 的 user 与 can 字段。
func (s *Server) buildUserCapabilities(ctx context.Context, p Principal) (userObj map[string]any, canObj map[string]any) {
	userObj = map[string]any{
		"id":       p.UserID,
		"username": p.Username,
		"name":     p.DisplayName,
		"role":     p.Role,
	}
	if p.IsAdmin() {
		canObj = map[string]any{
			"settings":      true,
			"alarm_devices": "*",
			"manage_lists":  "all",
		}
		if p.IsLocalPlayer() {
			canObj["alarm_devices"] = []string{}
		}
		return userObj, canObj
	}
	alarmDevs := []string{}
	if s.Store != nil && p.UserID > 0 && !p.IsLocalPlayer() {
		if list, err := s.Store.AlarmGrantDevices(ctx, p.UserID); err == nil && list != nil {
			alarmDevs = list
		}
	}
	canObj = map[string]any{
		"settings":      false,
		"alarm_devices": alarmDevs,
		"manage_lists":  "some",
	}
	return userObj, canObj
}

// canManageList 按第 5.1/5.2 节判定主体是否能删歌/改名/换封面/改随机排除/删歌单：
// 管理员或系统始终可以；无管理者的歌单所有人可以；有管理者时仅管理者本人可以。
func (s *Server) canManageList(ctx context.Context, p Principal, listID string) (bool, []store.ListManager, error) {
	if s.Store == nil {
		return true, nil, nil
	}
	managers, err := s.Store.ListManagers(ctx, listID)
	if err != nil {
		return false, nil, err
	}
	if p.IsAdmin() {
		return true, managers, nil
	}
	if len(managers) == 0 {
		return true, managers, nil
	}
	if p.Kind == PrincipalUser {
		for _, m := range managers {
			if m.ID == p.UserID {
				return true, managers, nil
			}
		}
	}
	return false, managers, nil
}

// writeListLocked 返回标准的 403 list_locked 错误文案。
func writeListLocked(w http.ResponseWriter, managers []store.ListManager, action string) {
	names := make([]string, 0, len(managers))
	for _, m := range managers {
		if m.Name != "" {
			names = append(names, m.Name)
		}
	}
	who := "专人"
	if len(names) > 0 {
		who = strings.Join(names, "、")
	}
	if action == "" {
		action = "修改这个歌单"
	}
	writeError(w, http.StatusForbidden, "list_locked", "这个歌单由"+who+"管理，你不能"+action)
}

// listWithManagers 在对外返回歌单对象时附加 can_manage 与 managers 字段。
type listWithManagers struct {
	lists.List
	CanManage bool                `json:"can_manage"`
	Managers  []store.ListManager `json:"managers"`
}

func principalOrFamily(ctx context.Context) Principal {
	if p, ok := principalFromContext(ctx); ok {
		return p
	}
	return Principal{Kind: PrincipalFamily}
}

func canManageWith(p Principal, managers []store.ListManager) bool {
	if p.IsAdmin() || len(managers) == 0 {
		return true
	}
	if p.Kind == PrincipalUser {
		for _, m := range managers {
			if m.ID == p.UserID {
				return true
			}
		}
	}
	return false
}

func (s *Server) decorateLists(ctx context.Context, p Principal, all []lists.List) []listWithManagers {
	out := make([]listWithManagers, 0, len(all))
	var mgrMap map[string][]store.ListManager
	if s.Store != nil && len(all) > 0 {
		mgrMap, _ = s.Store.AllListManagers(ctx)
	}
	for _, l := range all {
		var ms []store.ListManager
		if !l.ReadOnly && l.ID != "favorites" && mgrMap != nil {
			ms = mgrMap[l.ID]
		}
		if ms == nil {
			ms = []store.ListManager{}
		}
		can := !l.ReadOnly && canManageWith(p, ms)
		out = append(out, listWithManagers{
			List:      l,
			CanManage: can,
			Managers:  ms,
		})
	}
	return out
}

func (s *Server) decorateList(ctx context.Context, p Principal, l lists.List) listWithManagers {
	var ms []store.ListManager
	if !l.ReadOnly && l.ID != "favorites" && s.Store != nil {
		ms, _ = s.Store.ListManagers(ctx, l.ID)
	}
	if ms == nil {
		ms = []store.ListManager{}
	}
	return listWithManagers{
		List:      l,
		CanManage: !l.ReadOnly && canManageWith(p, ms),
		Managers:  ms,
	}
}

// checkListManage 检查当前请求主体是否可管理指定歌单；拒绝时写回 403 list_locked 并返回 false。
func (s *Server) checkListManage(w http.ResponseWriter, r *http.Request, listID, action string) bool {
	if listID == "" || listID == "favorites" {
		return true
	}
	p := principalOrFamily(r.Context())
	ok, managers, err := s.canManageList(r.Context(), p, listID)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return false
	}
	if !ok {
		writeListLocked(w, managers, action)
		return false
	}
	return true
}

// canManageAlarm 按第 6.1/6.2 节判定主体是否能管理指定音箱上的闹钟。
func (s *Server) canManageAlarm(ctx context.Context, p Principal, deviceID string) (bool, error) {
	if p.IsAdmin() {
		return true, nil
	}
	if s.Store == nil || p.Kind != PrincipalUser || p.UserID <= 0 || strings.TrimSpace(deviceID) == "" {
		return false, nil
	}
	return s.Store.HasAlarmGrant(ctx, p.UserID, strings.TrimSpace(deviceID))
}

func isDuplicateUsernameErr(err error) bool {
	return errors.Is(err, store.ErrDuplicateUsername)
}
