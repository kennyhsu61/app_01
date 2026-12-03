package server

import (
	"context"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"
	"unicode/utf8"

	"gameauth/internal/security"
)

// 指紋登入採「挑戰—簽章」機制：
//   APP 在 Android Keystore 產生 EC P-256 金鑰對（私鑰需通過指紋驗證才可使用，且無法匯出），
//   只把公鑰上傳伺服器。登入時伺服器發出一次性挑戰，APP 經指紋解鎖私鑰簽章後送回驗證。
// 簽章訊息格式：  <purpose>|<challenge_id>|<nonce>|<device_id>

type bioChallengeRecord struct {
	Nonce        string `json:"n"`
	Purpose      string `json:"p"` // login | register
	CredentialID string `json:"c,omitempty"`
	UserID       int64  `json:"u"`
	DeviceID     string `json:"d"`
}

func signedMessage(purpose, challengeID, nonce, deviceID string) []byte {
	return []byte(purpose + "|" + challengeID + "|" + nonce + "|" + deviceID)
}

func (s *Server) newBioChallenge(ctx context.Context, rec bioChallengeRecord) (string, string, error) {
	id := security.RandomHex(16)
	rec.Nonce = security.RandomB64URL(32)
	b, _ := json.Marshal(rec)
	ttl := time.Duration(s.cfg.Security.BiometricChallengeTTLSec) * time.Second
	if err := s.rdb.Set(ctx, s.key("bioch", id), b, ttl).Err(); err != nil {
		return "", "", err
	}
	return id, rec.Nonce, nil
}

func (s *Server) consumeBioChallenge(ctx context.Context, id string) *bioChallengeRecord {
	if !hex32Re.MatchString(id) {
		return nil
	}
	v, err := s.getDel(ctx, "bioch:"+id)
	if err != nil {
		return nil
	}
	var rec bioChallengeRecord
	if json.Unmarshal([]byte(v), &rec) != nil {
		return nil
	}
	return &rec
}

func decodeB64(s string, maxLen int) ([]byte, bool) {
	if s == "" || len(s) > maxLen {
		return nil, false
	}
	b, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		return nil, false
	}
	return b, true
}

// ---------- 指紋登入 ----------

type bioLoginChallengeReq struct {
	CredentialID string `json:"credential_id"`
	DeviceID     string `json:"device_id"`
}

func (s *Server) handleBiometricLoginChallenge(w http.ResponseWriter, r *http.Request) {
	ctx, ip := r.Context(), s.clientIP(r)
	if e := s.rateLimit(ctx, "rl:bioch:ip:"+ip, s.cfg.Security.LoginPerIPPerMin, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req bioLoginChallengeReq
	if err := decodeJSON(w, r, &req); err != nil || !hex32Re.MatchString(req.CredentialID) || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	if ttl := s.ttlSec(ctx, "lock:cred:"+req.CredentialID); ttl > 0 {
		s.fail(w, apiError{http.StatusForbidden, CodeCredentialLocked, "指紋驗證失敗次數過多，請稍後再試或改用密碼登入", ttl})
		return
	}
	var (
		uid int64
		dev string
	)
	err := s.db.QueryRowContext(ctx,
		`SELECT c.user_id, c.device_id FROM biometric_credentials c JOIN users u ON u.id = c.user_id
		  WHERE c.credential_id = ? AND c.status = 1 AND u.status = 1`, req.CredentialID).Scan(&uid, &dev)
	if errors.Is(err, sql.ErrNoRows) || (err == nil && dev != req.DeviceID) {
		s.fail(w, errCredentialInvalid)
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	id, nonce, err := s.newBioChallenge(ctx, bioChallengeRecord{Purpose: "login", CredentialID: req.CredentialID, UserID: uid, DeviceID: req.DeviceID})
	if err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"challenge_id": id, "nonce": nonce, "purpose": "login", "expires_in": s.cfg.Security.BiometricChallengeTTLSec})
}

type bioLoginReq struct {
	CredentialID string `json:"credential_id"`
	ChallengeID  string `json:"challenge_id"`
	Signature    string `json:"signature"`
	DeviceID     string `json:"device_id"`
}

func (s *Server) handleBiometricLogin(w http.ResponseWriter, r *http.Request) {
	ctx, ip, ua := r.Context(), s.clientIP(r), truncate(r.UserAgent(), 255)
	sc := s.cfg.Security
	if e := s.rateLimit(ctx, "rl:biologin:ip:"+ip, sc.LoginPerIPPerMin, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req bioLoginReq
	if err := decodeJSON(w, r, &req); err != nil || !hex32Re.MatchString(req.CredentialID) || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	rec := s.consumeBioChallenge(ctx, req.ChallengeID)
	if rec == nil || rec.Purpose != "login" || rec.CredentialID != req.CredentialID || rec.DeviceID != req.DeviceID {
		s.fail(w, errChallengeInvalid)
		return
	}
	if ttl := s.ttlSec(ctx, "lock:cred:"+req.CredentialID); ttl > 0 {
		s.fail(w, apiError{http.StatusForbidden, CodeCredentialLocked, "指紋驗證失敗次數過多，請稍後再試或改用密碼登入", ttl})
		return
	}
	sig, ok := decodeB64(req.Signature, 200)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	var (
		uid     int64
		pubDER  []byte
		account string
	)
	err := s.db.QueryRowContext(ctx,
		`SELECT c.user_id, c.public_key, u.account FROM biometric_credentials c JOIN users u ON u.id = c.user_id
		  WHERE c.credential_id = ? AND c.device_id = ? AND c.status = 1 AND u.status = 1`,
		req.CredentialID, req.DeviceID).Scan(&uid, &pubDER, &account)
	if errors.Is(err, sql.ErrNoRows) {
		s.fail(w, errCredentialInvalid)
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	pub, err := security.ParseECPublicKey(pubDER)
	if err != nil {
		s.internal(w, err)
		return
	}
	if !security.VerifySignature(pub, signedMessage("login", req.ChallengeID, rec.Nonce, req.DeviceID), sig) {
		n, _ := s.incr(ctx, "fail:cred:"+req.CredentialID, 15*time.Minute)
		if n >= int64(sc.CredentialFailLockThreshold) {
			s.rdb.Set(ctx, s.key("lock", "cred", req.CredentialID), 1, 15*time.Minute)
		}
		s.logLogin(ctx, uid, account, "biometric", false, "bad_signature", ip, req.DeviceID, ua)
		s.fail(w, errSignatureInvalid)
		return
	}
	s.rdb.Del(ctx, s.key("fail", "cred", req.CredentialID))
	_, _ = s.db.ExecContext(ctx, `UPDATE biometric_credentials SET last_used_at = NOW(3) WHERE credential_id = ?`, req.CredentialID)
	s.loginSuccess(w, ctx, uid, account, req.DeviceID, "biometric", ip, ua)
}

// ---------- 指紋憑證管理（需登入） ----------

type credentialDTO struct {
	CredentialID string     `json:"credential_id"`
	Name         string     `json:"name"`
	DeviceID     string     `json:"device_id"`
	CreatedAt    time.Time  `json:"created_at"`
	LastUsedAt   *time.Time `json:"last_used_at"`
}

func (s *Server) handleListCredentials(w http.ResponseWriter, r *http.Request) {
	ai := authFrom(r.Context())
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT credential_id, name, device_id, created_at, last_used_at FROM biometric_credentials
		  WHERE user_id = ? AND status = 1 ORDER BY id`, ai.UserID)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []credentialDTO{}
	for rows.Next() {
		var c credentialDTO
		var lu sql.NullTime
		if err := rows.Scan(&c.CredentialID, &c.Name, &c.DeviceID, &c.CreatedAt, &lu); err != nil {
			s.internal(w, err)
			return
		}
		if lu.Valid {
			c.LastUsedAt = &lu.Time
		}
		items = append(items, c)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"max": s.cfg.Security.MaxBiometricCredentials, "items": items})
}

type credentialChallengeReq struct {
	DeviceID string `json:"device_id"`
}

func (s *Server) handleCredentialChallenge(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	if e := s.rateLimit(ctx, "rl:credch:user:"+itoa(ai.UserID), 10, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req credentialChallengeReq
	if err := decodeJSON(w, r, &req); err != nil || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	var cnt int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM biometric_credentials WHERE user_id = ? AND status = 1`, ai.UserID).Scan(&cnt); err != nil {
		s.internal(w, err)
		return
	}
	if cnt >= s.cfg.Security.MaxBiometricCredentials {
		s.fail(w, s.limitErr())
		return
	}
	id, nonce, err := s.newBioChallenge(ctx, bioChallengeRecord{Purpose: "register", UserID: ai.UserID, DeviceID: req.DeviceID})
	if err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"challenge_id": id, "nonce": nonce, "purpose": "register", "expires_in": s.cfg.Security.BiometricChallengeTTLSec})
}

func (s *Server) limitErr() apiError {
	return apiError{http.StatusBadRequest, CodeBiometricLimit, "每個帳號最多只能設定 " + itoa(int64(s.cfg.Security.MaxBiometricCredentials)) + " 組指紋", 0}
}

type createCredentialReq struct {
	Name        string `json:"name"`
	PublicKey   string `json:"public_key"` // Base64(X.509 SubjectPublicKeyInfo DER)
	ChallengeID string `json:"challenge_id"`
	Signature   string `json:"signature"` // Base64(ASN.1 DER ECDSA)
	DeviceID    string `json:"device_id"`
}

func (s *Server) handleCreateCredential(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	var req createCredentialReq
	if err := decodeJSON(w, r, &req); err != nil || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	name := strings.TrimSpace(req.Name)
	if n := utf8.RuneCountInString(name); n < 1 || n > 20 {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "指紋名稱需為 1~20 個字", 0})
		return
	}
	rec := s.consumeBioChallenge(ctx, req.ChallengeID)
	if rec == nil || rec.Purpose != "register" || rec.UserID != ai.UserID || rec.DeviceID != req.DeviceID {
		s.fail(w, errChallengeInvalid)
		return
	}
	pubDER, ok1 := decodeB64(req.PublicKey, 600)
	sig, ok2 := decodeB64(req.Signature, 200)
	if !ok1 || !ok2 {
		s.fail(w, errBadRequest)
		return
	}
	pub, err := security.ParseECPublicKey(pubDER)
	if err != nil {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "公鑰格式錯誤", 0})
		return
	}
	// 證明 APP 確實持有私鑰（且已通過指紋驗證才能簽章）
	if !security.VerifySignature(pub, signedMessage("register", req.ChallengeID, rec.Nonce, req.DeviceID), sig) {
		s.fail(w, errSignatureInvalid)
		return
	}

	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer tx.Rollback()
	var lockID int64
	if err := tx.QueryRowContext(ctx, `SELECT id FROM users WHERE id = ? FOR UPDATE`, ai.UserID).Scan(&lockID); err != nil {
		s.internal(w, err)
		return
	}
	var cnt, dup int
	if err := tx.QueryRowContext(ctx,
		`SELECT COUNT(*), COALESCE(SUM(name = ?), 0) FROM biometric_credentials WHERE user_id = ? AND status = 1`,
		name, ai.UserID).Scan(&cnt, &dup); err != nil {
		s.internal(w, err)
		return
	}
	if cnt >= s.cfg.Security.MaxBiometricCredentials {
		s.fail(w, s.limitErr())
		return
	}
	if dup > 0 {
		s.fail(w, apiError{http.StatusBadRequest, CodeBiometricNameDup, "指紋名稱重複，請換一個名稱", 0})
		return
	}
	credID := security.RandomHex(16)
	if _, err := tx.ExecContext(ctx,
		`INSERT INTO biometric_credentials (credential_id, user_id, name, public_key, device_id) VALUES (?, ?, ?, ?, ?)`,
		credID, ai.UserID, name, pubDER, req.DeviceID); err != nil {
		s.internal(w, err)
		return
	}
	if err := tx.Commit(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, credentialDTO{CredentialID: credID, Name: name, DeviceID: req.DeviceID, CreatedAt: time.Now().UTC()})
}

type renameCredentialReq struct {
	Name string `json:"name"`
}

func (s *Server) handleRenameCredential(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	id := r.PathValue("id")
	var req renameCredentialReq
	if !hex32Re.MatchString(id) || decodeJSON(w, r, &req) != nil {
		s.fail(w, errBadRequest)
		return
	}
	name := strings.TrimSpace(req.Name)
	if n := utf8.RuneCountInString(name); n < 1 || n > 20 {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "指紋名稱需為 1~20 個字", 0})
		return
	}
	var exists, dup int
	err := s.db.QueryRowContext(ctx,
		`SELECT COALESCE(SUM(credential_id = ?), 0), COALESCE(SUM(credential_id <> ? AND name = ?), 0)
		   FROM biometric_credentials WHERE user_id = ? AND status = 1`,
		id, id, name, ai.UserID).Scan(&exists, &dup)
	if err != nil {
		s.internal(w, err)
		return
	}
	if exists == 0 {
		s.fail(w, apiError{http.StatusNotFound, CodeNotFound, "找不到此指紋設定", 0})
		return
	}
	if dup > 0 {
		s.fail(w, apiError{http.StatusBadRequest, CodeBiometricNameDup, "指紋名稱重複，請換一個名稱", 0})
		return
	}
	if _, err := s.db.ExecContext(ctx,
		`UPDATE biometric_credentials SET name = ? WHERE credential_id = ? AND user_id = ? AND status = 1`,
		name, id, ai.UserID); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]string{"credential_id": id, "name": name})
}

func (s *Server) handleDeleteCredential(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	id := r.PathValue("id")
	if !hex32Re.MatchString(id) {
		s.fail(w, errBadRequest)
		return
	}
	res, err := s.db.ExecContext(ctx,
		`UPDATE biometric_credentials SET status = 0, revoked_at = NOW(3) WHERE credential_id = ? AND user_id = ? AND status = 1`,
		id, ai.UserID)
	if err != nil {
		s.internal(w, err)
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		s.fail(w, apiError{http.StatusNotFound, CodeNotFound, "找不到此指紋設定", 0})
		return
	}
	s.rdb.Del(ctx, s.key("fail", "cred", id), s.key("lock", "cred", id))
	s.ok(w, nil)
}
