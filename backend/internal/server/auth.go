package server

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"strings"
	"time"
	"unicode"

	"github.com/go-sql-driver/mysql"

	"gameauth/internal/security"
)

var (
	accountRe  = regexp.MustCompile(`^[a-z0-9_]{4,20}$`)
	deviceIDRe = regexp.MustCompile(`^[A-Za-z0-9-]{8,64}$`)
	hex32Re    = regexp.MustCompile(`^[0-9a-f]{32}$`)
)

func normalizeAccount(a string) string { return strings.ToLower(strings.TrimSpace(a)) }

// 密碼 8~64 碼、需同時含英文字母與數字、不可含控制字元
func validatePassword(p string) bool {
	if l := len(p); l < 8 || l > 64 {
		return false
	}
	var hasLetter, hasDigit bool
	for _, r := range p {
		switch {
		case r < 0x20 || r == 0x7f:
			return false
		case r >= '0' && r <= '9':
			hasDigit = true
		case unicode.IsLetter(r):
			hasLetter = true
		}
	}
	return hasLetter && hasDigit
}

type userInfo struct {
	ID      int64  `json:"id"`
	Account string `json:"account"`
}

type tokenResp struct {
	AccessToken      string   `json:"access_token"`
	TokenType        string   `json:"token_type"`
	AccessExpiresIn  int      `json:"access_expires_in"`
	RefreshToken     string   `json:"refresh_token"`
	RefreshExpiresIn int      `json:"refresh_expires_in"`
	User             userInfo `json:"user"`
}

// ---------- PoW 挑戰（登入 / 註冊前必須先取得並解題） ----------

type powChallengeReq struct {
	Purpose string `json:"purpose"`
	Account string `json:"account"`
}

type powRecord struct {
	Nonce      string `json:"n"`
	Difficulty int    `json:"d"`
	Purpose    string `json:"p"`
	Account    string `json:"a"`
}

func (s *Server) handlePowChallenge(w http.ResponseWriter, r *http.Request) {
	ctx, ip := r.Context(), s.clientIP(r)
	sc := s.cfg.Security
	if e := s.rateLimit(ctx, "rl:ch:ip:"+ip, sc.ChallengePerIPPerMin, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req powChallengeReq
	if err := decodeJSON(w, r, &req); err != nil {
		s.fail(w, errBadRequest)
		return
	}
	req.Account = normalizeAccount(req.Account)
	if req.Purpose != "login" && req.Purpose != "register" {
		s.fail(w, errBadRequest)
		return
	}
	if !accountRe.MatchString(req.Account) {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidAccount, "帳號需為 4~20 碼英文、數字或底線", 0})
		return
	}
	diff := s.powDifficulty(ctx, req.Account, ip)
	id, nonce := security.RandomHex(16), security.RandomHex(16)
	b, _ := json.Marshal(powRecord{Nonce: nonce, Difficulty: diff, Purpose: req.Purpose, Account: req.Account})
	if err := s.rdb.Set(ctx, s.key("pow", id), b, time.Duration(sc.PowTTLSec)*time.Second).Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{
		"challenge_id": id,
		"nonce":        nonce,
		"difficulty":   diff,
		"algorithm":    "sha256(nonce:solution) leading zero bits",
		"expires_in":   sc.PowTTLSec,
	})
}

// 帳號或 IP 近期失敗次數多時，提高 PoW 難度（讓機器人成本暴增）
func (s *Server) powDifficulty(ctx context.Context, account, ip string) int {
	sc := s.cfg.Security
	acctFails, _ := s.rdb.Get(ctx, s.key("fail", "acct", account)).Int()
	ipFails, _ := s.rdb.Get(ctx, s.key("fail", "ip", ip)).Int()
	if acctFails >= sc.FailEscalateThreshold || ipFails >= sc.IPFailEscalateThreshold {
		return sc.PowHighDifficulty
	}
	return sc.PowBaseDifficulty
}

func (s *Server) consumePow(ctx context.Context, id, solution, purpose, account string) bool {
	if !hex32Re.MatchString(id) {
		return false
	}
	v, err := s.getDel(ctx, "pow:"+id)
	if err != nil {
		return false
	}
	var rec powRecord
	if json.Unmarshal([]byte(v), &rec) != nil {
		return false
	}
	if rec.Purpose != purpose || rec.Account != account {
		return false
	}
	return security.VerifyPoW(rec.Nonce, solution, rec.Difficulty)
}

// ---------- 註冊 ----------

type credentialsReq struct {
	Account     string `json:"account"`
	Password    string `json:"password"`
	DeviceID    string `json:"device_id"`
	PowID       string `json:"pow_id"`
	PowSolution string `json:"pow_solution"`
}

func (s *Server) handleRegister(w http.ResponseWriter, r *http.Request) {
	ctx, ip, ua := r.Context(), s.clientIP(r), truncate(r.UserAgent(), 255)
	if e := s.rateLimit(ctx, "rl:reg:ip:"+ip, s.cfg.Security.RegisterPerIPPerHour, time.Hour); e != nil {
		s.fail(w, *e)
		return
	}
	var req credentialsReq
	if err := decodeJSON(w, r, &req); err != nil || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	acct := normalizeAccount(req.Account)
	if !accountRe.MatchString(acct) {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidAccount, "帳號需為 4~20 碼英文、數字或底線", 0})
		return
	}
	if !validatePassword(req.Password) {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidPassword, "密碼需 8~64 碼，且同時包含英文字母與數字", 0})
		return
	}
	if strings.Contains(strings.ToLower(req.Password), acct) {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidPassword, "密碼不可包含帳號", 0})
		return
	}
	if !s.consumePow(ctx, req.PowID, req.PowSolution, "register", acct) {
		s.fail(w, errPowInvalid)
		return
	}
	hash, err := s.hashPassword(ctx, req.Password)
	if err != nil {
		s.internal(w, err)
		return
	}
	res, err := s.db.ExecContext(ctx, `INSERT INTO users (account, password_hash, register_ip) VALUES (?, ?, ?)`, acct, hash, ip)
	var me *mysql.MySQLError
	if errors.As(err, &me) && me.Number == 1062 {
		s.fail(w, apiError{http.StatusConflict, CodeAccountExists, "此帳號已被註冊", 0})
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	uid, _ := res.LastInsertId()
	s.loginSuccess(w, ctx, uid, acct, req.DeviceID, "register", ip, ua)
}

// ---------- 帳號密碼登入 ----------

func (s *Server) handleLogin(w http.ResponseWriter, r *http.Request) {
	ctx, ip, ua := r.Context(), s.clientIP(r), truncate(r.UserAgent(), 255)
	sc := s.cfg.Security
	if e := s.rateLimit(ctx, "rl:login:ip:"+ip, sc.LoginPerIPPerMin, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req credentialsReq
	if err := decodeJSON(w, r, &req); err != nil || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	acct := normalizeAccount(req.Account)
	if !accountRe.MatchString(acct) || req.Password == "" || len(req.Password) > 64 {
		s.fail(w, errLoginFailed)
		return
	}
	if ttl := s.ttlSec(ctx, "lock:acct:"+acct); ttl > 0 {
		s.fail(w, apiError{http.StatusForbidden, CodeAccountLocked, "登入失敗次數過多，帳號暫時鎖定", ttl})
		return
	}
	if !s.consumePow(ctx, req.PowID, req.PowSolution, "login", acct) {
		s.fail(w, errPowInvalid)
		return
	}

	var (
		uid    int64
		hash   string
		status int
	)
	err := s.db.QueryRowContext(ctx, `SELECT id, password_hash, status FROM users WHERE account = ?`, acct).Scan(&uid, &hash, &status)
	if errors.Is(err, sql.ErrNoRows) {
		_, _ = s.verifyPassword(ctx, req.Password, s.dummyHash) // 時間等化，避免以回應時間探測帳號是否存在
		s.recordLoginFailure(ctx, acct, ip)
		s.logLogin(ctx, 0, acct, "password", false, "no_user", ip, req.DeviceID, ua)
		s.fail(w, errLoginFailed)
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	match, err := s.verifyPassword(ctx, req.Password, hash)
	if err != nil {
		s.internal(w, err)
		return
	}
	if !match {
		lockSec := s.recordLoginFailure(ctx, acct, ip)
		s.logLogin(ctx, uid, acct, "password", false, "bad_password", ip, req.DeviceID, ua)
		if lockSec > 0 {
			s.fail(w, apiError{http.StatusForbidden, CodeAccountLocked, "登入失敗次數過多，帳號暫時鎖定", lockSec})
			return
		}
		s.fail(w, errLoginFailed)
		return
	}
	if status != 1 {
		s.logLogin(ctx, uid, acct, "password", false, "disabled", ip, req.DeviceID, ua)
		s.fail(w, errAccountDisabled)
		return
	}
	s.rdb.Del(ctx, s.key("fail", "acct", acct))
	s.loginSuccess(w, ctx, uid, acct, req.DeviceID, "password", ip, ua)
}

// 回傳 >0 代表已觸發鎖定（秒數）
func (s *Server) recordLoginFailure(ctx context.Context, acct, ip string) int {
	sc := s.cfg.Security
	win := time.Duration(sc.FailWindowMin) * time.Minute
	n, err := s.incr(ctx, "fail:acct:"+acct, win)
	_, _ = s.incr(ctx, "fail:ip:"+ip, win)
	if err == nil && n >= int64(sc.AccountLockThreshold) {
		lock := time.Duration(sc.AccountLockMin) * time.Minute
		s.rdb.Set(ctx, s.key("lock", "acct", acct), 1, lock)
		s.rdb.Del(ctx, s.key("fail", "acct", acct))
		return int(lock.Seconds())
	}
	return 0
}

func (s *Server) loginSuccess(w http.ResponseWriter, ctx context.Context, uid int64, acct, deviceID, method, ip, ua string) {
	tp, err := s.createSession(ctx, uid, deviceID, method, ip, ua)
	if err != nil {
		s.internal(w, err)
		return
	}
	if _, err := s.db.ExecContext(ctx, `UPDATE users SET last_login_at = NOW(3), last_login_ip = ? WHERE id = ?`, ip, uid); err != nil {
		s.log.Warn("update last login", "err", err)
	}
	s.logLogin(ctx, uid, acct, method, true, "", ip, deviceID, ua)
	tp.User = userInfo{ID: uid, Account: acct}
	s.ok(w, tp)
}

func (s *Server) logLogin(ctx context.Context, uid int64, acct, method string, success bool, reason, ip, dev, ua string) {
	var u any
	if uid > 0 {
		u = uid
	}
	_, err := s.db.ExecContext(ctx,
		`INSERT INTO login_logs (user_id, account, method, success, reason, ip, device_id, user_agent) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
		u, truncate(acct, 32), method, success, reason, ip, truncate(dev, 64), ua)
	if err != nil {
		s.log.Warn("insert login log", "err", err)
	}
}

// ---------- Session / Token ----------

func (s *Server) refreshTTL() time.Duration {
	return time.Duration(s.cfg.Security.RefreshTokenTTLDays) * 24 * time.Hour
}

func (s *Server) createSession(ctx context.Context, uid int64, deviceID, method, ip, ua string) (*tokenResp, error) {
	sid := security.RandomHex(16)
	secret := security.RandomB64URL(32)
	ttl := s.refreshTTL()
	_, err := s.db.ExecContext(ctx,
		`INSERT INTO user_sessions (session_id, user_id, refresh_token_hash, device_id, login_method, ip, user_agent, expires_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
		sid, uid, security.SHA256Hex(secret), deviceID, method, ip, ua, time.Now().UTC().Add(ttl))
	if err != nil {
		return nil, err
	}
	if err := s.rdb.Set(ctx, s.key("sess", sid), uid, ttl).Err(); err != nil {
		return nil, err
	}
	return s.issueTokens(uid, sid, secret)
}

func (s *Server) issueTokens(uid int64, sid, secret string) (*tokenResp, error) {
	at, err := s.tokens.Issue(uid, sid)
	if err != nil {
		return nil, err
	}
	return &tokenResp{
		AccessToken:      at,
		TokenType:        "Bearer",
		AccessExpiresIn:  int(s.tokens.TTL().Seconds()),
		RefreshToken:     sid + "." + secret,
		RefreshExpiresIn: int(s.refreshTTL().Seconds()),
	}, nil
}

func (s *Server) revokeSession(ctx context.Context, sid, reason string) {
	if _, err := s.db.ExecContext(ctx,
		`UPDATE user_sessions SET revoked_at = NOW(3), revoke_reason = ? WHERE session_id = ? AND revoked_at IS NULL`, reason, sid); err != nil {
		s.log.Warn("revoke session", "err", err)
	}
	s.rdb.Del(ctx, s.key("sess", sid))
}

type refreshReq struct {
	RefreshToken string `json:"refresh_token"`
	DeviceID     string `json:"device_id"`
}

// Refresh Token 輪換：每次使用後換新；舊 token 被重複使用 → 視為外洩，撤銷整個 session
func (s *Server) handleRefresh(w http.ResponseWriter, r *http.Request) {
	ctx, ip := r.Context(), s.clientIP(r)
	if e := s.rateLimit(ctx, "rl:refresh:ip:"+ip, s.cfg.Security.RefreshPerIPPerMin, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req refreshReq
	if err := decodeJSON(w, r, &req); err != nil {
		s.fail(w, errBadRequest)
		return
	}
	sid, secret, ok := strings.Cut(req.RefreshToken, ".")
	if !ok || !hex32Re.MatchString(sid) || secret == "" || len(secret) > 64 {
		s.fail(w, errRefreshInvalid)
		return
	}
	var (
		uid     int64
		hash    string
		dev     string
		exp     time.Time
		revoked sql.NullTime
		account string
		status  int
	)
	err := s.db.QueryRowContext(ctx,
		`SELECT s.user_id, s.refresh_token_hash, s.device_id, s.expires_at, s.revoked_at, u.account, u.status
		   FROM user_sessions s JOIN users u ON u.id = s.user_id WHERE s.session_id = ?`, sid).
		Scan(&uid, &hash, &dev, &exp, &revoked, &account, &status)
	if errors.Is(err, sql.ErrNoRows) {
		s.fail(w, errRefreshInvalid)
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	if revoked.Valid || time.Now().After(exp) {
		s.fail(w, errRefreshInvalid)
		return
	}
	if !security.ConstantEq(security.SHA256Hex(secret), hash) {
		s.log.Warn("refresh token reuse detected", "sid", sid, "uid", uid, "ip", ip)
		s.revokeSession(ctx, sid, "refresh_reuse")
		s.fail(w, errRefreshInvalid)
		return
	}
	if dev != req.DeviceID {
		s.revokeSession(ctx, sid, "device_mismatch")
		s.fail(w, errRefreshInvalid)
		return
	}
	if status != 1 {
		s.revokeSession(ctx, sid, "user_disabled")
		s.fail(w, errAccountDisabled)
		return
	}
	newSecret := security.RandomB64URL(32)
	ttl := s.refreshTTL()
	res, err := s.db.ExecContext(ctx,
		`UPDATE user_sessions SET refresh_token_hash = ?, expires_at = ?, last_refresh_at = NOW(3)
		  WHERE session_id = ? AND refresh_token_hash = ? AND revoked_at IS NULL`,
		security.SHA256Hex(newSecret), time.Now().UTC().Add(ttl), sid, hash)
	if err != nil {
		s.internal(w, err)
		return
	}
	if n, _ := res.RowsAffected(); n != 1 {
		s.fail(w, errRefreshInvalid)
		return
	}
	if err := s.rdb.Set(ctx, s.key("sess", sid), uid, ttl).Err(); err != nil {
		s.internal(w, err)
		return
	}
	tp, err := s.issueTokens(uid, sid, newSecret)
	if err != nil {
		s.internal(w, err)
		return
	}
	tp.User = userInfo{ID: uid, Account: account}
	s.ok(w, tp)
}

func (s *Server) handleLogout(w http.ResponseWriter, r *http.Request) {
	ai := authFrom(r.Context())
	s.revokeSession(r.Context(), ai.SessionID, "logout")
	s.ok(w, nil)
}

func (s *Server) handleMe(w http.ResponseWriter, r *http.Request) {
	ai := authFrom(r.Context())
	var (
		account   string
		createdAt time.Time
		lastLogin sql.NullTime
	)
	err := s.db.QueryRowContext(r.Context(), `SELECT account, created_at, last_login_at FROM users WHERE id = ?`, ai.UserID).
		Scan(&account, &createdAt, &lastLogin)
	if err != nil {
		s.internal(w, err)
		return
	}
	var ll *time.Time
	if lastLogin.Valid {
		ll = &lastLogin.Time
	}
	s.ok(w, map[string]any{"id": ai.UserID, "account": account, "created_at": createdAt, "last_login_at": ll})
}
