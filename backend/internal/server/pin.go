package server

import (
	"crypto/hmac"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"net/http"
	"regexp"
	"time"

	"gameauth/internal/security"
)

// PIN 快速登入（不依賴手機系統的指紋）：
//   - 裝置金鑰：APP 在 Android Keystore 產生 EC P-256 金鑰（不需指紋即可使用、無法匯出），
//     登入時以挑戰簽章證明「是同一支手機」，換手機或資料外流都無法使用。
//   - PIN：6 位數，只在伺服器驗證；儲存 Argon2id(HMAC-SHA256(pepper, PIN))，
//     即使資料庫外洩，沒有 pepper 也無法離線窮舉。
//   - 錯誤次數：先「預扣」一次嘗試再驗證，並行請求也無法超過上限；
//     連續錯誤達 pin_fail_limit（預設 5）次即刪除，需用密碼登入後重新設定。
// 簽章訊息格式同指紋：<purpose>|<challenge_id>|<nonce>|<device_id>，purpose = pin_login / pin_register

const (
	purposePinLogin    = "pin_login"
	purposePinRegister = "pin_register"
)

var pinRe = regexp.MustCompile(`^[0-9]{6}$`)

func (s *Server) pinDigest(pin string) string {
	pepper := s.cfg.Security.PinPepper
	if pepper == "" {
		pepper = "pin-pepper|" + s.cfg.Security.JWTSecret
	}
	k := sha256.Sum256([]byte(pepper))
	m := hmac.New(sha256.New, k[:])
	m.Write([]byte(pin))
	return hex.EncodeToString(m.Sum(nil))
}

// weakPin 拒絕 000000、123456、654321 這類容易被猜到的 PIN
func weakPin(pin string) bool {
	same, asc, desc := true, true, true
	for i := 1; i < len(pin); i++ {
		d := int(pin[i]) - int(pin[i-1])
		same = same && d == 0
		asc = asc && (d == 1 || d == -9)
		desc = desc && (d == -1 || d == 9)
	}
	return same || asc || desc
}

func (s *Server) errPinRemoved() apiError {
	return apiError{http.StatusNotFound, CodeCredentialInvalid,
		"PIN 錯誤次數過多，PIN 登入已停用，請用帳號密碼登入後重新設定", 0}
}

var errPinInvalid = apiError{http.StatusNotFound, CodeCredentialInvalid, "此裝置的 PIN 登入已失效，請用帳號密碼登入後重新設定", 0}

// ---------- PIN 登入 ----------

func (s *Server) handlePinLoginChallenge(w http.ResponseWriter, r *http.Request) {
	ctx, ip := r.Context(), s.clientIP(r)
	if e := s.rateLimit(ctx, "rl:pinch:ip:"+ip, s.cfg.Security.LoginPerIPPerMin, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req bioLoginChallengeReq
	if err := decodeJSON(w, r, &req); err != nil || !hex32Re.MatchString(req.CredentialID) || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	var uid int64
	err := s.db.QueryRowContext(ctx,
		`SELECT p.user_id FROM pin_credentials p JOIN users u ON u.id = p.user_id
		  WHERE p.credential_id = ? AND p.device_id = ? AND u.status = 1`, req.CredentialID, req.DeviceID).Scan(&uid)
	if errors.Is(err, sql.ErrNoRows) {
		s.fail(w, errPinInvalid)
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	id, nonce, err := s.newBioChallenge(ctx, bioChallengeRecord{Purpose: purposePinLogin, CredentialID: req.CredentialID, UserID: uid, DeviceID: req.DeviceID})
	if err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"challenge_id": id, "nonce": nonce, "purpose": purposePinLogin, "expires_in": s.cfg.Security.BiometricChallengeTTLSec})
}

type pinLoginReq struct {
	CredentialID string `json:"credential_id"`
	ChallengeID  string `json:"challenge_id"`
	Signature    string `json:"signature"`
	Pin          string `json:"pin"`
	DeviceID     string `json:"device_id"`
}

func (s *Server) handlePinLogin(w http.ResponseWriter, r *http.Request) {
	ctx, ip, ua := r.Context(), s.clientIP(r), truncate(r.UserAgent(), 255)
	limit := s.cfg.Security.PinFailLimit
	if e := s.rateLimit(ctx, "rl:pinlogin:ip:"+ip, s.cfg.Security.LoginPerIPPerMin, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req pinLoginReq
	if err := decodeJSON(w, r, &req); err != nil || !hex32Re.MatchString(req.CredentialID) ||
		!deviceIDRe.MatchString(req.DeviceID) || !pinRe.MatchString(req.Pin) {
		s.fail(w, errBadRequest)
		return
	}
	rec := s.consumeBioChallenge(ctx, req.ChallengeID)
	if rec == nil || rec.Purpose != purposePinLogin || rec.CredentialID != req.CredentialID || rec.DeviceID != req.DeviceID {
		s.fail(w, errChallengeInvalid)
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
		pinHash string
		account string
	)
	err := s.db.QueryRowContext(ctx,
		`SELECT p.user_id, p.public_key, p.pin_hash, u.account FROM pin_credentials p JOIN users u ON u.id = p.user_id
		  WHERE p.credential_id = ? AND p.device_id = ? AND u.status = 1`,
		req.CredentialID, req.DeviceID).Scan(&uid, &pubDER, &pinHash, &account)
	if errors.Is(err, sql.ErrNoRows) {
		s.fail(w, errPinInvalid)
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
	// 1) 必須是同一支手機（裝置金鑰簽章）
	if !security.VerifySignature(pub, signedMessage(purposePinLogin, req.ChallengeID, rec.Nonce, req.DeviceID), sig) {
		s.logLogin(ctx, uid, account, "pin", false, "bad_signature", ip, req.DeviceID, ua)
		s.fail(w, apiError{http.StatusUnauthorized, CodeSignatureInvalid, "裝置驗證失敗，請用帳號密碼登入", 0})
		return
	}
	// 2) 預扣一次嘗試（原子操作，並行請求也不會超過上限）
	res, err := s.db.ExecContext(ctx,
		`UPDATE pin_credentials SET fail_count = fail_count + 1 WHERE credential_id = ? AND fail_count < ?`,
		req.CredentialID, limit)
	if err != nil {
		s.internal(w, err)
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		_, _ = s.db.ExecContext(ctx, `DELETE FROM pin_credentials WHERE credential_id = ?`, req.CredentialID)
		s.fail(w, s.errPinRemoved())
		return
	}
	// 3) 驗證 PIN
	match, err := s.verifyPassword(ctx, s.pinDigest(req.Pin), pinHash)
	if err != nil {
		s.internal(w, err)
		return
	}
	if !match {
		var fails int
		_ = s.db.QueryRowContext(ctx, `SELECT fail_count FROM pin_credentials WHERE credential_id = ?`, req.CredentialID).Scan(&fails)
		s.logLogin(ctx, uid, account, "pin", false, "bad_pin", ip, req.DeviceID, ua)
		if fails >= limit {
			_, _ = s.db.ExecContext(ctx, `DELETE FROM pin_credentials WHERE credential_id = ?`, req.CredentialID)
			s.fail(w, s.errPinRemoved())
			return
		}
		s.fail(w, apiError{http.StatusUnauthorized, CodePinWrong, "PIN 錯誤，還可再試 " + itoa(int64(limit-fails)) + " 次", 0})
		return
	}
	_, _ = s.db.ExecContext(ctx,
		`UPDATE pin_credentials SET fail_count = 0, last_used_at = NOW(3) WHERE credential_id = ?`, req.CredentialID)
	s.loginSuccess(w, ctx, uid, account, req.DeviceID, "pin", ip, ua)
}

// ---------- PIN 管理（需登入） ----------

func (s *Server) handlePinStatus(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	dev := r.URL.Query().Get("device_id")
	if !deviceIDRe.MatchString(dev) {
		s.fail(w, errBadRequest)
		return
	}
	var (
		id string
		lu sql.NullTime
		ca time.Time
	)
	err := s.db.QueryRowContext(ctx,
		`SELECT credential_id, created_at, last_used_at FROM pin_credentials WHERE user_id = ? AND device_id = ?`,
		ai.UserID, dev).Scan(&id, &ca, &lu)
	if errors.Is(err, sql.ErrNoRows) {
		s.ok(w, map[string]any{"enabled": false, "fail_limit": s.cfg.Security.PinFailLimit})
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	out := map[string]any{"enabled": true, "credential_id": id, "created_at": ca, "fail_limit": s.cfg.Security.PinFailLimit}
	if lu.Valid {
		out["last_used_at"] = lu.Time
	}
	s.ok(w, out)
}

func (s *Server) handlePinChallenge(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	if e := s.rateLimit(ctx, "rl:pinregch:user:"+itoa(ai.UserID), 10, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var req credentialChallengeReq
	if err := decodeJSON(w, r, &req); err != nil || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	id, nonce, err := s.newBioChallenge(ctx, bioChallengeRecord{Purpose: purposePinRegister, UserID: ai.UserID, DeviceID: req.DeviceID})
	if err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"challenge_id": id, "nonce": nonce, "purpose": purposePinRegister, "expires_in": s.cfg.Security.BiometricChallengeTTLSec})
}

type setPinReq struct {
	PublicKey   string `json:"public_key"`
	ChallengeID string `json:"challenge_id"`
	Signature   string `json:"signature"`
	Pin         string `json:"pin"`
	DeviceID    string `json:"device_id"`
}

// handleSetPin 建立或變更本裝置的 PIN（變更時會換新的裝置金鑰與憑證 ID）
func (s *Server) handleSetPin(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	var req setPinReq
	if err := decodeJSON(w, r, &req); err != nil || !deviceIDRe.MatchString(req.DeviceID) {
		s.fail(w, errBadRequest)
		return
	}
	if !pinRe.MatchString(req.Pin) {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidPin, "PIN 需為 6 位數字", 0})
		return
	}
	if weakPin(req.Pin) {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidPin, "PIN 太容易被猜到（例如 000000、123456），請換一組", 0})
		return
	}
	rec := s.consumeBioChallenge(ctx, req.ChallengeID)
	if rec == nil || rec.Purpose != purposePinRegister || rec.UserID != ai.UserID || rec.DeviceID != req.DeviceID {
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
	if !security.VerifySignature(pub, signedMessage(purposePinRegister, req.ChallengeID, rec.Nonce, req.DeviceID), sig) {
		s.fail(w, errSignatureInvalid)
		return
	}
	hash, err := s.hashPassword(ctx, s.pinDigest(req.Pin))
	if err != nil {
		s.internal(w, err)
		return
	}
	credID := security.RandomHex(16)
	if _, err := s.db.ExecContext(ctx,
		`INSERT INTO pin_credentials (credential_id, user_id, device_id, public_key, pin_hash) VALUES (?, ?, ?, ?, ?)
		 ON DUPLICATE KEY UPDATE credential_id = VALUES(credential_id), public_key = VALUES(public_key),
		   pin_hash = VALUES(pin_hash), fail_count = 0, last_used_at = NULL, created_at = NOW(3)`,
		credID, ai.UserID, req.DeviceID, pubDER, hash); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"credential_id": credID, "fail_limit": s.cfg.Security.PinFailLimit})
}

func (s *Server) handleDeletePin(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	id := r.PathValue("id")
	if !hex32Re.MatchString(id) {
		s.fail(w, errBadRequest)
		return
	}
	if _, err := s.db.ExecContext(ctx, `DELETE FROM pin_credentials WHERE credential_id = ? AND user_id = ?`, id, ai.UserID); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, nil) // 冪等：已不存在也回成功
}
