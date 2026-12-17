package api

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"math/big"
	"net/http"
	"net/url"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"trackferry/internal/auth"
	"trackferry/internal/store"
)

const clientPairTTL = 5 * time.Minute

type clientDeviceMeta struct {
	DeviceName string `json:"device_name"`
	Platform   string `json:"platform"`
	OSVersion  string `json:"os_version"`
	AppVersion string `json:"app_version"`
}

func normalizeDeviceMeta(m clientDeviceMeta) (name, platform, osVer, appVer string, errMsg string) {
	platform = strings.ToLower(strings.TrimSpace(m.Platform))
	switch platform {
	case store.PlatformPhone, store.PlatformDesktop, store.PlatformTV:
	case "":
		platform = store.PlatformPhone
	default:
		return "", "", "", "", "platform 仅支持 phone、desktop 或 tv"
	}
	name = strings.TrimSpace(m.DeviceName)
	if name == "" {
		switch platform {
		case store.PlatformDesktop:
			name = "桌面客户端"
		case store.PlatformTV:
			name = "电视客户端"
		default:
			name = "手机客户端"
		}
	}
	if utf8.RuneCountInString(name) > 40 || strings.ContainsFunc(name, unicode.IsControl) {
		return "", "", "", "", "设备名称不能超过 40 个字符，且不能包含控制字符"
	}
	osVer = strings.TrimSpace(m.OSVersion)
	appVer = strings.TrimSpace(m.AppVersion)
	if utf8.RuneCountInString(osVer) > 64 || utf8.RuneCountInString(appVer) > 64 {
		return "", "", "", "", "系统版本或应用版本字段过长"
	}
	return name, platform, osVer, appVer, ""
}

func randomHex(nBytes int) (string, error) {
	b := make([]byte, nBytes)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

func randomSixDigitCode() (string, error) {
	n, err := rand.Int(rand.Reader, big.NewInt(1_000_000))
	if err != nil {
		return "", err
	}
	return fmt.Sprintf("%06d", n.Int64()), nil
}

// clientPairStart 客户端发起 6 位码配对。
func (s *Server) clientPairStart(w http.ResponseWriter, r *http.Request) {
	var req clientDeviceMeta
	if !readJSON(w, r, &req) {
		return
	}
	name, platform, osVer, appVer, msg := normalizeDeviceMeta(req)
	if msg != "" {
		writeError(w, http.StatusBadRequest, "bad_device", msg)
		return
	}
	now := time.Now().UTC()
	_ = s.Store.PrunePairings(r.Context(), now)

	id, err := randomHex(16)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	code, err := randomSixDigitCode()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	exp := now.Add(clientPairTTL)
	p := store.ClientPairing{
		ID:         id,
		Kind:       store.PairingKindCode,
		Code:       code,
		DeviceName: name,
		Platform:   platform,
		OSVersion:  osVer,
		AppVersion: appVer,
		Status:     store.PairingPending,
		CreatedAt:  now.Format(time.RFC3339),
		ExpiresAt:  exp.Format(time.RFC3339),
	}
	if err := s.Store.CreatePairing(r.Context(), p); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{
		"id":         p.ID,
		"code":       p.Code,
		"status":     p.Status,
		"expires_at": p.ExpiresAt,
		"expires_in": int(clientPairTTL.Seconds()),
	})
}

// clientPairStatus 客户端轮询配对状态；管理员批准后仅返回一次设备令牌。
func (s *Server) clientPairStatus(w http.ResponseWriter, r *http.Request) {
	id := strings.TrimSpace(r.PathValue("id"))
	if id == "" {
		writeError(w, http.StatusBadRequest, "bad_request", "缺少配对编号")
		return
	}
	p, err := s.Store.GetPairing(r.Context(), id)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_pairing", "配对请求不存在或已失效")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	now := time.Now().UTC()
	if exp, perr := time.Parse(time.RFC3339, p.ExpiresAt); perr == nil && !now.Before(exp) && (p.Status == store.PairingPending || p.Status == store.PairingApproved) {
		_ = s.Store.PrunePairings(r.Context(), now)
		writeJSON(w, http.StatusOK, map[string]any{
			"id":         p.ID,
			"status":     store.PairingExpired,
			"expires_at": p.ExpiresAt,
		})
		return
	}
	if p.Status == store.PairingApproved {
		tok, devID, cerr := s.Store.ConsumePairingToken(r.Context(), p.ID)
		if errors.Is(cerr, store.ErrNotFound) {
			writeJSON(w, http.StatusOK, map[string]any{
				"id":         p.ID,
				"status":     store.PairingConsumed,
				"expires_at": p.ExpiresAt,
			})
			return
		}
		if cerr != nil {
			writeError(w, http.StatusInternalServerError, "internal", cerr.Error())
			return
		}
		dev, derr := s.Store.ClientDevice(r.Context(), devID)
		if derr != nil {
			writeError(w, http.StatusInternalServerError, "internal", derr.Error())
			return
		}
		serverID, _ := s.Store.ServerID(r.Context())
		writeJSON(w, http.StatusOK, map[string]any{
			"id":        p.ID,
			"status":    store.PairingApproved,
			"token":     tok,
			"device":    dev,
			"server_id": serverID,
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"id":         p.ID,
		"status":     p.Status,
		"expires_at": p.ExpiresAt,
	})
}

// clientPairApprove 在网页端通过配对 ID 或 6 位码确认配对；管理员可指定归属 user_id，成员只能归自己。
func (s *Server) clientPairApprove(w http.ResponseWriter, r *http.Request) {
	pairingID := strings.TrimSpace(r.PathValue("id"))
	var req struct {
		ID     string `json:"id"`
		Code   string `json:"code"`
		Name   string `json:"name"`
		UserID int64  `json:"user_id"`
	}
	if r.Body != nil && r.ContentLength != 0 {
		if !readJSON(w, r, &req) {
			return
		}
	}
	pUser, _ := principalFromContext(r.Context())
	ownerID := pUser.UserID
	if ownerID <= 0 {
		ownerID = 1
	}
	if req.UserID > 0 && req.UserID != ownerID {
		if !pUser.IsAdmin() {
			writeError(w, http.StatusForbidden, "forbidden", "这需要管理员来做")
			return
		}
		if !pUser.CanUseHomeControl() {
			writeLocalOnly(w)
			return
		}
		targetU, uerr := s.Store.UserByID(r.Context(), req.UserID)
		if errors.Is(uerr, store.ErrNotFound) || (uerr == nil && targetU.Disabled) {
			writeError(w, http.StatusBadRequest, "no_user", "指定的成员不存在或已停用")
			return
		}
		if uerr != nil {
			writeError(w, http.StatusInternalServerError, "internal", uerr.Error())
			return
		}
		ownerID = targetU.ID
	}
	if pairingID == "" {
		pairingID = strings.TrimSpace(req.ID)
	}
	var p store.ClientPairing
	var err error
	if pairingID != "" {
		p, err = s.Store.GetPairing(r.Context(), pairingID)
	} else if code := strings.TrimSpace(req.Code); code != "" {
		p, err = s.Store.GetPendingPairingByCode(r.Context(), code)
	} else {
		writeError(w, http.StatusBadRequest, "bad_request", "请提供配对编号或 6 位配对码")
		return
	}
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_pairing", "没有找到待确认的配对请求")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	now := time.Now().UTC()
	if exp, perr := time.Parse(time.RFC3339, p.ExpiresAt); perr == nil && !now.Before(exp) {
		_ = s.Store.PrunePairings(r.Context(), now)
		writeError(w, http.StatusGone, "pair_expired", "配对码已过期，请在客户端重新发起")
		return
	}
	if p.Status != store.PairingPending {
		writeError(w, http.StatusConflict, "pair_not_pending", "该配对请求已处理或已失效")
		return
	}
	devName := p.DeviceName
	if custom := strings.TrimSpace(req.Name); custom != "" {
		if utf8.RuneCountInString(custom) > 40 || strings.ContainsFunc(custom, unicode.IsControl) {
			writeError(w, http.StatusBadRequest, "bad_name", "设备名称请填写 1 到 40 个字符")
			return
		}
		devName = custom
	}
	devID, err := randomHex(16)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	token, err := randomHex(32)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	sum := sha256.Sum256([]byte(token))
	dev := store.ClientDevice{
		ID:         devID,
		UserID:     ownerID,
		Name:       devName,
		Platform:   p.Platform,
		OSVersion:  p.OSVersion,
		AppVersion: p.AppVersion,
		PairedAt:   now.Format(time.RFC3339),
		LastSeenAt: now.Format(time.RFC3339),
		LastLink:   detectClientLink(r),
	}
	if err := s.Store.ApprovePairing(r.Context(), p.ID, dev, sum[:], token, now); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusGone, "pair_expired", "配对请求已过期或已被处理")
			return
		}
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if s.Log != nil {
		s.Log.Info("客户端　配对已确认", "设备", dev.Name, "平台", dev.Platform)
	}
	writeJSON(w, http.StatusOK, map[string]any{"pairing_id": p.ID, "device": dev})
}

// clientPairReject 管理员拒绝 6 位码配对请求。
func (s *Server) clientPairReject(w http.ResponseWriter, r *http.Request) {
	id := strings.TrimSpace(r.PathValue("id"))
	if id == "" {
		writeError(w, http.StatusBadRequest, "bad_request", "缺少配对编号")
		return
	}
	if err := s.Store.RejectPairing(r.Context(), id); errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_pairing", "没有找到待确认的配对请求")
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

// clientPairQRCreate 在网页端生成一次性配对二维码令牌；配上的设备归生成者本人。
func (s *Server) clientPairQRCreate(w http.ResponseWriter, r *http.Request) {
	now := time.Now().UTC()
	_ = s.Store.PrunePairings(r.Context(), now)

	pUser, _ := principalFromContext(r.Context())
	ownerID := pUser.UserID
	if ownerID <= 0 {
		ownerID = 1
	}

	id, err := randomHex(16)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	qrToken, err := randomHex(32)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	sum := sha256.Sum256([]byte(qrToken))
	exp := now.Add(clientPairTTL)
	p := store.ClientPairing{
		ID:        id,
		UserID:    ownerID,
		Kind:      store.PairingKindQR,
		TokenHash: sum[:],
		Status:    store.PairingPending,
		CreatedAt: now.Format(time.RFC3339),
		ExpiresAt: exp.Format(time.RFC3339),
	}
	if err := s.Store.CreatePairing(r.Context(), p); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	serverID, err := s.Store.ServerID(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	params := url.Values{}
	params.Set("server_id", serverID)
	params.Set("token", qrToken)
	params.Set("name", s.clientServerName())
	qrPayload := "trackferry://pair?" + params.Encode()

	writeJSON(w, http.StatusCreated, map[string]any{
		"id":         p.ID,
		"qr_token":   qrToken,
		"qr_payload": qrPayload,
		"server_id":  serverID,
		"expires_at": p.ExpiresAt,
		"expires_in": int(clientPairTTL.Seconds()),
	})
}

// clientPairQRRedeem 客户端扫码后凭一次性 qr_token 一步换取设备专属 Bearer Token。
func (s *Server) clientPairQRRedeem(w http.ResponseWriter, r *http.Request) {
	var req struct {
		QRToken string `json:"qr_token"`
		clientDeviceMeta
	}
	if !readJSON(w, r, &req) {
		return
	}
	qrToken := strings.TrimSpace(req.QRToken)
	if qrToken == "" {
		writeError(w, http.StatusBadRequest, "bad_qr_token", "缺少二维码配对令牌")
		return
	}
	name, platform, osVer, appVer, msg := normalizeDeviceMeta(req.clientDeviceMeta)
	if msg != "" {
		writeError(w, http.StatusBadRequest, "bad_device", msg)
		return
	}
	now := time.Now().UTC()
	devID, err := randomHex(16)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	deviceToken, err := randomHex(32)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	qrHash := sha256.Sum256([]byte(qrToken))
	devHash := sha256.Sum256([]byte(deviceToken))
	dev := store.ClientDevice{
		ID:         devID,
		Name:       name,
		Platform:   platform,
		OSVersion:  osVer,
		AppVersion: appVer,
		PairedAt:   now.Format(time.RFC3339),
		LastSeenAt: now.Format(time.RFC3339),
		LastLink:   detectClientLink(r),
	}
	if err := s.Store.ConsumeQRPairing(r.Context(), qrHash[:], dev, devHash[:], now); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusGone, "qr_invalid", "二维码已失效或已被使用，请重新生成")
			return
		}
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	serverID, _ := s.Store.ServerID(r.Context())
	if s.Log != nil {
		s.Log.Info("客户端　扫码配对完成", "设备", dev.Name, "平台", dev.Platform)
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"token":     deviceToken,
		"device":    dev,
		"server_id": serverID,
	})
}

// clientPasswordAuth 使用用户名/密码直接换取设备专属 Bearer Token（单用户时可省略 username）。
func (s *Server) clientPasswordAuth(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Username string `json:"username"`
		Password string `json:"password"`
		clientDeviceMeta
	}
	if !readJSON(w, r, &req) {
		return
	}
	uname := strings.TrimSpace(req.Username)
	ipKey := clientKey(r)
	userKey := ipKey + "|" + strings.ToLower(uname)
	if uname != "" {
		if s.throttledKey(w, userKey) || s.throttledBy(w, s.ipLimiter, ipKey) {
			return
		}
	} else if s.throttledKey(w, ipKey) || s.throttledBy(w, s.ipLimiter, ipKey) {
		return
	}

	pwd := req.Password
	req.Password = ""

	name, platform, osVer, appVer, msg := normalizeDeviceMeta(req.clientDeviceMeta)
	if msg != "" {
		writeError(w, http.StatusBadRequest, "bad_device", msg)
		return
	}
	if uname == "" && s.usernameRequired(r.Context()) {
		writeError(w, http.StatusBadRequest, "username_required", "已经有家庭成员了，管理员也要填用户名")
		return
	}
	var u store.User
	var err error
	if uname == "" {
		u, err = s.Store.AdminUser(r.Context())
	} else {
		u, err = s.Store.UserByUsername(r.Context(), uname)
	}
	if errors.Is(err, store.ErrNotFound) {
		need, _ := s.setupRequired(r.Context())
		if need {
			writeError(w, http.StatusConflict, "setup_required", "尚未设置管理密码，请先在网页端完成初始化")
			return
		}
		now := time.Now()
		if uname != "" {
			s.limiter.Fail(userKey, now)
		} else {
			s.limiter.Fail(ipKey, now)
		}
		s.ipLimiter.Fail(ipKey, now)
		writeError(w, http.StatusUnauthorized, "bad_password", "用户名或密码不正确")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if u.Disabled || !auth.Verify(pwd, u.PasswordHash, u.Salt, u.Iterations) {
		now := time.Now()
		if uname != "" {
			s.limiter.Fail(userKey, now)
		} else {
			s.limiter.Fail(ipKey, now)
		}
		s.ipLimiter.Fail(ipKey, now)
		writeError(w, http.StatusUnauthorized, "bad_password", "用户名或密码不正确")
		return
	}
	if uname != "" {
		s.limiter.Reset(userKey)
	} else {
		s.limiter.Reset(ipKey)
	}

	now := time.Now().UTC()
	devID, err := randomHex(16)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	deviceToken, err := randomHex(32)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	sum := sha256.Sum256([]byte(deviceToken))
	dev := store.ClientDevice{
		ID:         devID,
		UserID:     u.ID,
		Name:       name,
		Platform:   platform,
		OSVersion:  osVer,
		AppVersion: appVer,
		PairedAt:   now.Format(time.RFC3339),
		LastSeenAt: now.Format(time.RFC3339),
		LastLink:   detectClientLink(r),
	}
	if err := s.Store.CreateClientDevice(r.Context(), dev, sum[:]); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	serverID, _ := s.Store.ServerID(r.Context())
	if s.Log != nil {
		s.Log.Info("客户端　密码换取设备令牌", "用户", u.Username, "设备", dev.Name, "平台", dev.Platform, "链路", dev.LastLink)
	}
	p := userPrincipal(u, dev.ID, "")
	userObj, canObj := s.buildUserCapabilities(r.Context(), p)
	writeJSON(w, http.StatusOK, map[string]any{
		"token":     deviceToken,
		"device":    dev,
		"server_id": serverID,
		"user":      userObj,
		"can":       canObj,
	})
}

// clientLogout 注销并即时吊销当前客户端设备令牌。
func (s *Server) clientLogout(w http.ResponseWriter, r *http.Request) {
	dev, ok := clientDeviceFromContext(r.Context())
	if !ok {
		writeError(w, http.StatusUnauthorized, "client_unauthorized", "未识别的设备")
		return
	}
	if err := s.Store.RevokeClientDevice(r.Context(), dev.ID, time.Now().UTC()); err != nil && !errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

// clientDevicesList 列出客户端设备：管理员看全部（含待确认配对），成员仅看自己的设备。
func (s *Server) clientDevicesList(w http.ResponseWriter, r *http.Request) {
	now := time.Now().UTC()
	p, _ := principalFromContext(r.Context())
	var devices []store.ClientDevice
	var err error
	if p.IsAdmin() && p.CanUseHomeControl() {
		devices, err = s.Store.ClientDevices(r.Context())
	} else {
		devices, err = s.Store.ClientDevicesByUser(r.Context(), p.UserID)
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	pending := []store.ClientPairing{}
	if p.IsAdmin() && p.CanUseHomeControl() {
		pending, err = s.Store.PendingPairings(r.Context(), now)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"devices":          devices,
		"pending_pairings": pending,
	})
}

// clientDeviceRename 修改客户端设备名称（管理员可改全部，成员只能改自己的设备）。
func (s *Server) clientDeviceRename(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string `json:"name"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	name := strings.TrimSpace(req.Name)
	if name == "" || utf8.RuneCountInString(name) > 40 || strings.ContainsFunc(name, unicode.IsControl) {
		writeError(w, http.StatusBadRequest, "bad_name", "设备名称请填写 1 到 40 个字符")
		return
	}
	id := r.PathValue("id")
	p, _ := principalFromContext(r.Context())
	if !p.IsAdmin() || p.IsLocalPlayer() {
		existing, err := s.Store.ClientDevice(r.Context(), id)
		if errors.Is(err, store.ErrNotFound) || existing.RevokedAt != "" {
			writeError(w, http.StatusNotFound, "no_device", "设备不存在或已吊销")
			return
		}
		if err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		if existing.UserID != p.UserID {
			writeError(w, http.StatusForbidden, "forbidden", "只能修改自己的设备名称")
			return
		}
	}
	dev, err := s.Store.RenameClientDevice(r.Context(), id, name)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_device", "设备不存在或已吊销")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, dev)
}

// clientDeviceRevoke 即时吊销客户端设备（管理员可删全部，成员只能删自己的设备）。
func (s *Server) clientDeviceRevoke(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	p, _ := principalFromContext(r.Context())
	var err error
	if p.IsAdmin() && p.CanUseHomeControl() {
		err = s.Store.RevokeClientDevice(r.Context(), id, time.Now().UTC())
	} else {
		existing, gerr := s.Store.ClientDevice(r.Context(), id)
		if errors.Is(gerr, store.ErrNotFound) || existing.RevokedAt != "" {
			writeError(w, http.StatusNotFound, "no_device", "设备不存在或已吊销")
			return
		}
		if gerr != nil {
			writeError(w, http.StatusInternalServerError, "internal", gerr.Error())
			return
		}
		if existing.UserID != p.UserID {
			writeError(w, http.StatusForbidden, "forbidden", "只能移除自己的设备")
			return
		}
		err = s.Store.RevokeClientDeviceForUser(r.Context(), p.UserID, id, time.Now().UTC())
	}
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_device", "设备不存在或已吊销")
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.clientTouchMu.Lock()
	delete(s.clientSeen, id)
	s.clientTouchMu.Unlock()
	w.WriteHeader(http.StatusNoContent)
}
