package server

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"log/slog"
	"math"
	"net"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/golang-jwt/jwt/v5"
	"github.com/redis/go-redis/v9"

	"gameauth/internal/config"
	"gameauth/internal/security"
)

type Server struct {
	cfg       *config.Config
	db        *sql.DB
	rdb       *redis.Client
	tokens    *security.TokenMaker
	argon     security.Argon2Params
	dummyHash string
	kdfSem    chan struct{} // limits concurrent Argon2 (memory-hard) computations
	log       *slog.Logger
}

func New(cfg *config.Config, db *sql.DB, rdb *redis.Client, log *slog.Logger) (*Server, error) {
	s := &Server{cfg: cfg, db: db, rdb: rdb, log: log}
	sc := cfg.Security
	s.argon = security.Argon2Params{Time: sc.Argon2Time, Memory: sc.Argon2MemoryKB, Threads: sc.Argon2Threads, KeyLen: 32, SaltLen: 16}
	s.kdfSem = make(chan struct{}, max(1, sc.MaxConcurrentKDF))
	h, err := security.HashPassword("timing-equalizer-dummy-password", s.argon)
	if err != nil {
		return nil, err
	}
	s.dummyHash = h
	s.tokens = security.NewTokenMaker(sc.JWTSecret, sc.JWTIssuer, time.Duration(sc.AccessTokenTTLMin)*time.Minute)
	return s, nil
}

func (s *Server) Routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", s.handleHealth)

	// 公開 API（皆有頻率限制）
	mux.HandleFunc("POST /api/v1/auth/pow-challenge", s.handlePowChallenge)
	mux.HandleFunc("POST /api/v1/auth/register", s.handleRegister)
	mux.HandleFunc("POST /api/v1/auth/login", s.handleLogin)
	mux.HandleFunc("POST /api/v1/auth/biometric/challenge", s.handleBiometricLoginChallenge)
	mux.HandleFunc("POST /api/v1/auth/biometric/login", s.handleBiometricLogin)
	mux.HandleFunc("POST /api/v1/auth/pin/challenge", s.handlePinLoginChallenge)
	mux.HandleFunc("POST /api/v1/auth/pin/login", s.handlePinLogin)
	mux.HandleFunc("POST /api/v1/auth/refresh", s.handleRefresh)

	// 需登入
	mux.Handle("POST /api/v1/auth/logout", s.auth(s.handleLogout))
	mux.Handle("GET /api/v1/me", s.auth(s.handleMe))
	mux.Handle("GET /api/v1/biometric/credentials", s.auth(s.handleListCredentials))
	mux.Handle("POST /api/v1/biometric/credentials/challenge", s.auth(s.handleCredentialChallenge))
	mux.Handle("POST /api/v1/biometric/credentials", s.auth(s.handleCreateCredential))
	mux.Handle("PATCH /api/v1/biometric/credentials/{id}", s.auth(s.handleRenameCredential))
	mux.Handle("DELETE /api/v1/biometric/credentials/{id}", s.auth(s.handleDeleteCredential))
	mux.Handle("GET /api/v1/pin", s.auth(s.handlePinStatus))
	mux.Handle("POST /api/v1/pin/challenge", s.auth(s.handlePinChallenge))
	mux.Handle("PUT /api/v1/pin", s.auth(s.handleSetPin))
	mux.Handle("DELETE /api/v1/pin/{id}", s.auth(s.handleDeletePin))
	mux.Handle("GET /api/v1/games", s.auth(s.handleGames))
	mux.Handle("POST /api/v1/games/{code}/launch", s.auth(s.handleGameLaunch))
	// 主帳戶點數（APP 顯示的點數）、TiGame 轉點紀錄與遊戲內點數
	mux.Handle("GET /api/v1/wallet/balance", s.auth(s.handleMainBalance))
	mux.Handle("GET /api/v1/wallet/tigame", s.auth(s.handleTigameBalance))
	mux.Handle("POST /api/v1/wallet/recall", s.auth(s.handleRecall))
	mux.Handle("GET /api/v1/wallet/options", s.auth(s.handleWalletOptions))
	mux.Handle("GET /api/v1/wallet/orders", s.auth(s.handleWalletOrders))
	// 儲值申請
	mux.Handle("POST /api/v1/deposits", s.auth(s.handleCreateDeposit))
	mux.Handle("GET /api/v1/deposits", s.auth(s.handleMyDeposits))
	mux.Handle("POST /api/v1/deposits/{id}/cancel", s.auth(s.handleCancelDeposit))
	// 管理 APP（需管理員角色）
	mux.Handle("GET /api/v1/admin/me", s.admin(s.handleAdminMe))
	mux.Handle("GET /api/v1/admin/deposits", s.admin(s.handleAdminDeposits))
	mux.Handle("POST /api/v1/admin/deposits/{id}/approve", s.admin(s.handleAdminReviewDeposit(true)))
	mux.Handle("POST /api/v1/admin/deposits/{id}/reject", s.admin(s.handleAdminReviewDeposit(false)))
	mux.Handle("GET /api/v1/admin/bets", s.admin(s.handleAdminBets))
	mux.Handle("GET /api/v1/admin/report", s.admin(s.handleAdminReport))
	mux.Handle("GET /api/v1/admin/users", s.admin(s.handleAdminUsers))
	mux.Handle("GET /api/v1/admin/user-stats", s.admin(s.handleAdminUserStats))
	mux.Handle("POST /api/v1/admin/credit", s.admin(s.handleAdminCredit))
	mux.Handle("GET /api/v1/lottery/info", s.auth(s.handleLotteryInfo))
	mux.Handle("GET /api/v1/lottery/draws", s.auth(s.handleLotteryDraws))
	mux.Handle("GET /api/v1/lottery/bets", s.auth(s.handleMyBets))
	mux.Handle("POST /api/v1/lottery/bets", s.auth(s.handlePlaceBet))
	mux.Handle("POST /api/v1/lottery/bets/{id}/cancel", s.auth(s.handleCancelBet))
	mux.Handle("GET /api/v1/race/info", s.auth(s.handleRaceInfo))
	mux.Handle("GET /api/v1/race/rounds", s.auth(s.handleRaceRounds))
	mux.Handle("GET /api/v1/race/bets", s.auth(s.handleRaceBets))
	mux.Handle("POST /api/v1/race/bets", s.auth(s.handlePlaceRaceBet))
	mux.Handle("GET /api/v1/keno/info", s.auth(s.handleKenoInfo))
	mux.Handle("GET /api/v1/keno/rounds", s.auth(s.handleKenoRounds))
	mux.Handle("GET /api/v1/keno/bets", s.auth(s.handleKenoBets))
	mux.Handle("POST /api/v1/keno/bets", s.auth(s.handlePlaceKenoBet))

	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		s.fail(w, apiError{http.StatusNotFound, CodeNotFound, "API 不存在", 0})
	})
	return s.recoverer(s.logRequests(s.securityHeaders(mux)))
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Second)
	defer cancel()
	if err := s.db.PingContext(ctx); err != nil {
		s.fail(w, errUnavailable)
		return
	}
	if err := s.rdb.Ping(ctx).Err(); err != nil {
		s.fail(w, errUnavailable)
		return
	}
	s.ok(w, map[string]string{"status": "ok"})
}

// ---------- middleware ----------

type ctxAuthKey struct{}

type authInfo struct {
	UserID    int64
	SessionID string
}

func authFrom(ctx context.Context) authInfo {
	v, _ := ctx.Value(ctxAuthKey{}).(authInfo)
	return v
}

func (s *Server) auth(h http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hdr := r.Header.Get("Authorization")
		if !strings.HasPrefix(hdr, "Bearer ") {
			s.fail(w, errUnauthorized)
			return
		}
		claims, err := s.tokens.Parse(strings.TrimPrefix(hdr, "Bearer "))
		if err != nil {
			if errors.Is(err, jwt.ErrTokenExpired) {
				s.fail(w, errTokenExpired)
				return
			}
			s.fail(w, errUnauthorized)
			return
		}
		uid, err := strconv.ParseInt(claims.Subject, 10, 64)
		if err != nil || claims.SessionID == "" {
			s.fail(w, errUnauthorized)
			return
		}
		// Session 必須仍存在於 Redis（登出 / 撤銷後立即失效）
		v, err := s.rdb.Get(r.Context(), s.key("sess", claims.SessionID)).Result()
		if errors.Is(err, redis.Nil) || (err == nil && v != claims.Subject) {
			s.fail(w, errSessionRevoked)
			return
		}
		if err != nil {
			s.log.Error("redis session check", "err", err)
			s.fail(w, errUnavailable)
			return
		}
		ctx := context.WithValue(r.Context(), ctxAuthKey{}, authInfo{UserID: uid, SessionID: claims.SessionID})
		h(w, r.WithContext(ctx))
	})
}

func (s *Server) securityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("X-Frame-Options", "DENY")
		h.Set("Cache-Control", "no-store")
		h.Set("Referrer-Policy", "no-referrer")
		if r.TLS != nil {
			h.Set("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
		}
		next.ServeHTTP(w, r)
	})
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

func (s *Server) logRequests(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		rec := &statusRecorder{ResponseWriter: w, status: 200}
		next.ServeHTTP(rec, r)
		s.log.Info("http", "method", r.Method, "path", r.URL.Path, "status", rec.status,
			"ms", time.Since(start).Milliseconds(), "ip", s.clientIP(r))
	})
}

func (s *Server) recoverer(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			if v := recover(); v != nil {
				s.log.Error("panic", "err", v, "path", r.URL.Path)
				s.fail(w, errInternal)
			}
		}()
		next.ServeHTTP(w, r)
	})
}

// ---------- helpers ----------

func (s *Server) clientIP(r *http.Request) string {
	if s.cfg.Server.TrustProxyHeaders {
		if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
			first, _, _ := strings.Cut(xff, ",")
			if ip := net.ParseIP(strings.TrimSpace(first)); ip != nil {
				return ip.String()
			}
		}
		if ip := net.ParseIP(strings.TrimSpace(r.Header.Get("X-Real-IP"))); ip != nil {
			return ip.String()
		}
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func (s *Server) key(parts ...string) string {
	return s.cfg.Redis.KeyPrefix + strings.Join(parts, ":")
}

// INCR + 首次設定過期（固定視窗計數器）
var incrScript = redis.NewScript(`
local c = redis.call('INCR', KEYS[1])
if redis.call('PTTL', KEYS[1]) < 0 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
return c`)

// 一次性取出（相容 Redis < 6.2 無 GETDEL）
var getDelScript = redis.NewScript(`
local v = redis.call('GET', KEYS[1])
if v then redis.call('DEL', KEYS[1]) end
return v`)

func (s *Server) incr(ctx context.Context, key string, window time.Duration) (int64, error) {
	return incrScript.Run(ctx, s.rdb, []string{s.key(key)}, window.Milliseconds()).Int64()
}

func (s *Server) getDel(ctx context.Context, key string) (string, error) {
	return getDelScript.Run(ctx, s.rdb, []string{s.key(key)}).Text()
}

// rateLimit 超過上限回傳 429；Redis 故障時 fail-closed。
func (s *Server) rateLimit(ctx context.Context, key string, limit int, window time.Duration) *apiError {
	n, err := s.incr(ctx, key, window)
	if err != nil {
		s.log.Error("rate limit", "err", err)
		e := errUnavailable
		return &e
	}
	if n > int64(limit) {
		return &apiError{http.StatusTooManyRequests, CodeRateLimited, "請求過於頻繁，請稍後再試", s.ttlSec(ctx, key)}
	}
	return nil
}

func (s *Server) ttlSec(ctx context.Context, key string) int {
	d, err := s.rdb.PTTL(ctx, s.key(key)).Result()
	if err != nil || d <= 0 {
		return 0
	}
	return int(math.Ceil(d.Seconds()))
}

func (s *Server) hashPassword(ctx context.Context, pw string) (string, error) {
	select {
	case s.kdfSem <- struct{}{}:
	case <-ctx.Done():
		return "", ctx.Err()
	}
	defer func() { <-s.kdfSem }()
	return security.HashPassword(pw, s.argon)
}

func (s *Server) verifyPassword(ctx context.Context, pw, hash string) (bool, error) {
	select {
	case s.kdfSem <- struct{}{}:
	case <-ctx.Done():
		return false, ctx.Err()
	}
	defer func() { <-s.kdfSem }()
	return security.VerifyPassword(pw, hash)
}

func decodeJSON(w http.ResponseWriter, r *http.Request, dst any) error {
	r.Body = http.MaxBytesReader(w, r.Body, 16<<10)
	dec := json.NewDecoder(r.Body)
	dec.DisallowUnknownFields()
	return dec.Decode(dst)
}

func truncate(s string, n int) string {
	if len(s) <= n {
		return s
	}
	return s[:n]
}
