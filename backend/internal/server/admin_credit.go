package server

import (
	"context"
	"database/sql"
	"errors"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// 管理員加點：直接把點數加到會員主帳戶。
// 以一筆「已通過」的儲值紀錄（deposit_requests）保存，審核人 = 操作的管理員，
// 因此會出現在儲值查詢、平台結算的儲值合計、會員的儲值紀錄與錢包明細中，可完整追蹤。

const maxAdminCreditCents = 1_000_000 * 100 // 單次加點上限 1,000,000 點

var requestIDRe = regexp.MustCompile(`^[A-Za-z0-9-]{8,64}$`)

// handleAdminCredit POST /admin/credit {"account":"...","amount":"100","reason":"...","request_id":"uuid"}
// request_id：APP 每次開啟確認視窗產生一個，同一個 request_id 只會加點一次（防止重複送出）。
func (s *Server) handleAdminCredit(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	var req struct {
		Account   string `json:"account"`
		Amount    string `json:"amount"`
		Reason    string `json:"reason"`
		RequestID string `json:"request_id"`
	}
	if decodeJSON(w, r, &req) != nil {
		s.fail(w, errBadRequest)
		return
	}
	account := strings.ToLower(strings.TrimSpace(req.Account))
	if !accountRe.MatchString(account) {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "帳號格式錯誤", 0})
		return
	}
	cents, ok := parseCents(req.Amount)
	if !ok || cents > maxAdminCreditCents {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "加點金額需大於 0，最多 1000000 點，小數最多兩位", 0})
		return
	}
	reason := strings.TrimSpace(req.Reason)
	if reason == "" || len([]rune(reason)) > 100 {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "請填寫加點原因（100 字以內）", 0})
		return
	}
	if !requestIDRe.MatchString(req.RequestID) {
		s.fail(w, errBadRequest)
		return
	}
	if e := s.rateLimit(ctx, "rl:admincredit:user:"+itoa(ai.UserID), 30, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	// 防重複：同一個 request_id 24 小時內只處理一次
	dedupKey := s.key("admincredit", req.RequestID)
	got, err := s.rdb.SetNX(ctx, dedupKey, 1, 24*time.Hour).Result()
	if err != nil {
		s.internal(w, err)
		return
	}
	if !got {
		s.fail(w, apiError{http.StatusConflict, CodeDepositState, "此筆加點已送出過，請勿重複操作", 0})
		return
	}

	admin, _ := s.activeAccount(ctx, ai.UserID)
	ip := s.clientIP(r)
	bg := context.WithoutCancel(ctx)
	fail := func(e apiError) {
		s.rdb.Del(bg, dedupKey) // 沒有加點成功：允許用同一個 request_id 重試
		s.fail(w, e)
	}
	tx, err := s.db.BeginTx(bg, nil)
	if err != nil {
		s.rdb.Del(bg, dedupKey)
		s.internal(w, err)
		return
	}
	var uid int64
	var status int
	err = tx.QueryRowContext(bg, `SELECT id, status FROM users WHERE account = ?`, account).Scan(&uid, &status)
	if errors.Is(err, sql.ErrNoRows) {
		_ = tx.Rollback()
		fail(apiError{http.StatusNotFound, CodeNotFound, "找不到此會員帳號", 0})
		return
	}
	if err != nil {
		_ = tx.Rollback()
		s.rdb.Del(bg, dedupKey)
		s.internal(w, err)
		return
	}
	if status != 1 {
		_ = tx.Rollback()
		fail(apiError{http.StatusBadRequest, CodeBadRequest, "此會員帳號已停用，無法加點", 0})
		return
	}
	res, err := tx.ExecContext(bg,
		`INSERT INTO deposit_requests (user_id, account, amount, status, note, ip, reviewer_id, reviewer_account, reviewer_ip, reviewed_at)
		 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))`,
		uid, account, formatCents(cents), depApproved, "管理員加點："+reason, ip, ai.UserID, admin, ip)
	if err != nil {
		_ = tx.Rollback()
		s.rdb.Del(bg, dedupKey)
		s.internal(w, err)
		return
	}
	depID, _ := res.LastInsertId()
	bal, _, err := walletChange(bg, tx, uid, cents, "admin_credit", "deposit", strconv.FormatInt(depID, 10))
	if err != nil {
		_ = tx.Rollback()
		s.rdb.Del(bg, dedupKey)
		s.internal(w, err)
		return
	}
	if err := tx.Commit(); err != nil {
		s.rdb.Del(bg, dedupKey)
		s.internal(w, err)
		return
	}
	s.log.Info("admin credit", "id", depID, "account", account, "amount", formatCents(cents), "admin", admin, "ip", ip, "reason", reason)
	s.ok(w, map[string]any{"id": depID, "account": account, "amount": formatCents(cents), "balance": formatCents(bal)})
}
