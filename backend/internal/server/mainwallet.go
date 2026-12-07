package server

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// 主帳戶點數：賽車 / Keno / 彩票的投注、取消、派彩都只動主帳戶（與注單在同一個資料庫交易內完成）。
// TiGame 老虎機：進入遊戲時把主帳戶點數全部轉入（s=2），離開時把遊戲內點數全部轉回（s=3）。
// 儲值：會員申請 → 管理員審核通過才加入主帳戶。每一筆增減都寫入 wallet_ledger。

const (
	srcTigameIn  = "tigame_in"
	srcTigameOut = "tigame_out"
)

// TiGame 轉點規則：只轉整數點數（>= 1 點就轉，小數不轉）
// wholePoints 去掉小數，只留整數點數（單位：分）
func wholePoints(cents int64) int64 { return cents - cents%100 }

// 管理員單次登入最長可用時間
const adminSessionMax = 12 * time.Hour

var (
	errMainInsufficient = apiError{http.StatusBadRequest, CodeMainInsufficient, "餘額不足", 0}
	errForbidden        = apiError{http.StatusForbidden, CodeForbidden, "沒有權限", 0}
	errWalletBusy       = apiError{http.StatusConflict, CodeTransferBusy, "帳戶處理中，請稍後再試", 0}
)

// dbExec 讓錢包函式可用在 *sql.DB 或 *sql.Tx
type dbExec interface {
	ExecContext(ctx context.Context, query string, args ...any) (sql.Result, error)
	QueryRowContext(ctx context.Context, query string, args ...any) *sql.Row
}

var errInsufficientFunds = errors.New("insufficient funds")

func ensureWallet(ctx context.Context, x dbExec, uid int64) error {
	_, err := x.ExecContext(ctx, `INSERT IGNORE INTO wallets (user_id, balance) VALUES (?, 0)`, uid)
	return err
}

// walletChange 主帳戶增減 cents（正數加點、負數扣點），寫入明細，回傳新餘額（分）與明細 id。
// 扣點時餘額不足回傳 errInsufficientFunds。必須在交易內呼叫，才能與注單等資料一起成功或失敗。
func walletChange(ctx context.Context, tx *sql.Tx, uid, cents int64, typ, refType, refID string) (int64, int64, error) {
	if err := ensureWallet(ctx, tx, uid); err != nil {
		return 0, 0, err
	}
	var res sql.Result
	var err error
	if cents < 0 {
		res, err = tx.ExecContext(ctx, `UPDATE wallets SET balance = balance - ? WHERE user_id = ? AND balance >= ?`,
			formatCents(-cents), uid, formatCents(-cents))
	} else {
		res, err = tx.ExecContext(ctx, `UPDATE wallets SET balance = balance + ? WHERE user_id = ?`, formatCents(cents), uid)
	}
	if err != nil {
		return 0, 0, err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return 0, 0, errInsufficientFunds
	}
	var balS string
	if err := tx.QueryRowContext(ctx, `SELECT balance FROM wallets WHERE user_id = ?`, uid).Scan(&balS); err != nil {
		return 0, 0, err
	}
	bal, _ := balanceCents(balS)
	amount := formatCents(cents)
	if cents < 0 {
		amount = "-" + formatCents(-cents)
	}
	lr, err := tx.ExecContext(ctx,
		`INSERT INTO wallet_ledger (user_id, type, amount, balance_after, ref_type, ref_id) VALUES (?, ?, ?, ?, ?, ?)`,
		uid, typ, amount, formatCents(bal), refType, refID)
	if err != nil {
		return 0, 0, err
	}
	lid, _ := lr.LastInsertId()
	return bal, lid, nil
}

// walletCreditTx 開一個交易加點（派彩、退款用）
func (s *Server) walletCreditTx(ctx context.Context, uid, cents int64, typ, refType, refID string) (int64, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	bal, _, err := walletChange(ctx, tx, uid, cents, typ, refType, refID)
	if err != nil {
		_ = tx.Rollback()
		return 0, err
	}
	return bal, tx.Commit()
}

func (s *Server) mainBalance(ctx context.Context, uid int64) (int64, error) {
	var balS string
	err := s.db.QueryRowContext(ctx, `SELECT balance FROM wallets WHERE user_id = ?`, uid).Scan(&balS)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, nil
	}
	if err != nil {
		return 0, err
	}
	bal, _ := balanceCents(balS)
	return bal, nil
}

// lockUserWait 取得會員的轉點鎖，最多等待 10 秒（離開遊戲與立即進入下一個遊戲時會排隊而不是失敗）
func (s *Server) lockUserWait(ctx context.Context, uid int64) (func(), *apiError) {
	deadline := time.Now().Add(10 * time.Second)
	for {
		unlock, e := s.lockUser(ctx, uid)
		if e == nil {
			return unlock, nil
		}
		if e.Code != CodeTransferBusy || time.Now().After(deadline) {
			if e.Code == CodeTransferBusy {
				x := errWalletBusy
				return nil, &x
			}
			return nil, e
		}
		select {
		case <-ctx.Done():
			x := errWalletBusy
			return nil, &x
		case <-time.After(250 * time.Millisecond):
		}
	}
}

// ---------- TiGame 轉點 ----------

// tigameIn 把主帳戶點數全部轉入 TiGame。回傳轉入金額（分）。呼叫前須持有會員轉點鎖。
func (s *Server) tigameIn(ctx context.Context, uid int64, account, ip string) (int64, *apiError) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		e := errInternal
		return 0, &e
	}
	if err := ensureWallet(ctx, tx, uid); err != nil {
		_ = tx.Rollback()
		e := errInternal
		return 0, &e
	}
	var balS string
	if err := tx.QueryRowContext(ctx, `SELECT balance FROM wallets WHERE user_id = ? FOR UPDATE`, uid).Scan(&balS); err != nil {
		_ = tx.Rollback()
		e := errInternal
		return 0, &e
	}
	cents, _ := balanceCents(balS)
	cents = wholePoints(cents) // 只轉整數點數，小數留在主帳戶
	if cents <= 0 {
		_ = tx.Rollback()
		return 0, nil
	}
	_, ledgerID, err := walletChange(ctx, tx, uid, -cents, srcTigameIn, "tigame", "")
	if err != nil {
		_ = tx.Rollback()
		e := errInternal
		return 0, &e
	}
	if err := tx.Commit(); err != nil {
		e := errInternal
		return 0, &e
	}
	orderID, result, _, terr := s.platformTransfer(ctx, uid, account, opDeposit, cents, ip, srcTigameIn, 0, false)
	if orderID != "" {
		_, _ = s.db.ExecContext(ctx, `UPDATE wallet_ledger SET ref_id = ? WHERE id = ?`, orderID, ledgerID)
	}
	switch {
	case terr == nil && result == orderSuccess:
		return cents, nil
	case terr != nil || result == orderFailed:
		// 平台明確拒絕（或尚未呼叫平台）：退回主帳戶
		if _, err := s.walletCreditTx(ctx, uid, cents, "tigame_refund", "tigame", orderID); err != nil {
			s.log.Error("tigame refund failed", "account", account, "order", orderID, "err", err)
		}
		return 0, &apiError{http.StatusBadGateway, CodeTransferRejected, "點數轉入遊戲失敗，點數已退回主帳戶，請稍後再試", 0}
	default:
		// 結果不明：點數可能已在遊戲中，需人工核對 wallet_orders（status=3）
		return 0, &apiError{http.StatusBadGateway, CodeTransferUnknown, "點數轉入結果確認中，請稍後再試或聯絡客服", 0}
	}
}

// tigameOut 把 TiGame 內的點數全部轉回主帳戶。回傳轉回金額（分）。呼叫前須持有會員轉點鎖。
func (s *Server) tigameOut(ctx context.Context, uid int64, account, ip string) (int64, *apiError) {
	bal, err := s.fetchBalance(ctx, account)
	if err != nil {
		s.log.Error("tigame balance", "account", account, "err", err)
		e := errBalanceUnavailable
		return 0, &e
	}
	cents, ok := balanceCents(string(bal))
	if !ok {
		e := errBalanceUnavailable
		return 0, &e
	}
	// 只轉回整數點數（>= 1 點就轉；小數留在 TiGame）
	cents = wholePoints(cents)
	if cents <= 0 {
		return 0, nil
	}
	orderID, result, _, terr := s.platformTransfer(ctx, uid, account, opWithdraw, cents, ip, srcTigameOut, 0, false)
	switch {
	case terr == nil && result == orderSuccess:
		if _, err := s.walletCreditTx(ctx, uid, cents, srcTigameOut, "tigame", orderID); err != nil {
			// 平台已扣點但主帳戶加點失敗：記錄錯誤供人工補點（wallet_orders 有成功單號）
			s.log.Error("tigame out credit failed", "account", account, "order", orderID, "amount", formatCents(cents), "err", err)
			e := errInternal
			return 0, &e
		}
		return cents, nil
	case terr != nil || result == orderFailed:
		return 0, &apiError{http.StatusBadGateway, CodeTransferRejected, "遊戲點數轉回失敗，請稍後再試", 0}
	default:
		return 0, &apiError{http.StatusBadGateway, CodeTransferUnknown, "遊戲點數轉回結果確認中，請稍後再試或聯絡客服", 0}
	}
}

// handleRecall 把 TiGame 內的點數全部轉回主帳戶（離開遊戲、開啟遊戲清單時呼叫）
func (s *Server) handleRecall(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	if e := s.rateLimit(ctx, "rl:recall:user:"+itoa(ai.UserID), 30, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	account, ok := s.activeAccount(ctx, ai.UserID)
	if !ok {
		s.fail(w, errUnauthorized)
		return
	}
	unlock, lerr := s.lockUserWait(ctx, ai.UserID)
	if lerr != nil {
		s.fail(w, *lerr)
		return
	}
	defer unlock()
	moved, e := s.tigameOut(context.WithoutCancel(ctx), ai.UserID, account, s.clientIP(r))
	if e != nil {
		s.fail(w, *e)
		return
	}
	bal, err := s.mainBalance(ctx, ai.UserID)
	if err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"recalled": formatCents(moved), "balance": formatCents(bal)})
}

func (s *Server) activeAccount(ctx context.Context, uid int64) (string, bool) {
	var account string
	err := s.db.QueryRowContext(ctx, `SELECT account FROM users WHERE id = ? AND status = 1`, uid).Scan(&account)
	return account, err == nil
}

// handleMainBalance 主帳戶點數（APP 上顯示的點數）
func (s *Server) handleMainBalance(w http.ResponseWriter, r *http.Request) {
	ai := authFrom(r.Context())
	bal, err := s.mainBalance(r.Context(), ai.UserID)
	if err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"balance": formatCents(bal), "updated_at": time.Now().UTC()})
}

// handleTigameBalance TiGame 遊戲內點數（轉點紀錄頁顯示用）
func (s *Server) handleTigameBalance(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	if e := s.rateLimit(ctx, "rl:balance:user:"+itoa(ai.UserID), 30, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	account, ok := s.activeAccount(ctx, ai.UserID)
	if !ok {
		s.fail(w, errUnauthorized)
		return
	}
	bal, err := s.fetchBalance(ctx, account)
	if err != nil {
		s.log.Error("tigame balance", "account", account, "err", err)
		s.fail(w, errBalanceUnavailable)
		return
	}
	s.ok(w, map[string]any{"balance": bal, "updated_at": time.Now().UTC()})
}

// ---------- 儲值申請（會員） ----------

const (
	depPending         = 0
	depApproved        = 1
	depRejected        = 2
	depCancelled       = 3
	maxPendingDeposits = 3
)

type depositDTO struct {
	ID              int64      `json:"id"`
	Account         string     `json:"account,omitempty"`
	Amount          string     `json:"amount"`
	Status          int        `json:"status"`
	Note            string     `json:"note"`
	ReviewerAccount *string    `json:"reviewer_account,omitempty"`
	ReviewedAt      *time.Time `json:"reviewed_at"`
	CreatedAt       time.Time  `json:"created_at"`
	IP              string     `json:"ip,omitempty"`
}

// handleCreateDeposit 申請儲值：{"amount":"500"}（只能選 gameserver.deposit_options 的金額）
func (s *Server) handleCreateDeposit(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	var req struct {
		Amount string `json:"amount"`
	}
	if decodeJSON(w, r, &req) != nil {
		s.fail(w, errBadRequest)
		return
	}
	if e := s.rateLimit(ctx, "rl:deposit:user:"+itoa(ai.UserID), 10, time.Hour); e != nil {
		s.fail(w, *e)
		return
	}
	cents, ok := parseCents(req.Amount)
	allowed := false
	for _, o := range s.cfg.GameServer.DepositOptions {
		if ok && int64(o)*100 == cents {
			allowed = true
		}
	}
	if !allowed {
		s.fail(w, errDepositOption)
		return
	}
	account, ok := s.activeAccount(ctx, ai.UserID)
	if !ok {
		s.fail(w, errUnauthorized)
		return
	}
	var pending int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM deposit_requests WHERE user_id = ? AND status = ?`, ai.UserID, depPending).Scan(&pending); err != nil {
		s.internal(w, err)
		return
	}
	if pending >= maxPendingDeposits {
		s.fail(w, apiError{http.StatusConflict, CodeDepositLimit, fmt.Sprintf("尚有 %d 筆儲值待審核，請等審核後再申請", pending), 0})
		return
	}
	res, err := s.db.ExecContext(ctx, `INSERT INTO deposit_requests (user_id, account, amount, ip) VALUES (?, ?, ?, ?)`,
		ai.UserID, account, formatCents(cents), s.clientIP(r))
	if err != nil {
		s.internal(w, err)
		return
	}
	id, _ := res.LastInsertId()
	s.log.Info("deposit request", "id", id, "account", account, "amount", formatCents(cents))
	s.ok(w, depositDTO{ID: id, Amount: formatCents(cents), Status: depPending, CreatedAt: time.Now().UTC()})
}

// handleMyDeposits 我的儲值紀錄：?status=0|1|2|3&date=yyyy-MM-dd&page=&size=
func (s *Server) handleMyDeposits(w http.ResponseWriter, r *http.Request) {
	ai := authFrom(r.Context())
	s.listDeposits(w, r, "user_id = ?", []any{ai.UserID}, false)
}

// handleCancelDeposit 取消待審核的儲值申請
func (s *Server) handleCancelDeposit(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil || id <= 0 {
		s.fail(w, errBadRequest)
		return
	}
	res, err := s.db.ExecContext(ctx, `UPDATE deposit_requests SET status = ? WHERE id = ? AND user_id = ? AND status = ?`,
		depCancelled, id, ai.UserID, depPending)
	if err != nil {
		s.internal(w, err)
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		s.fail(w, apiError{http.StatusBadRequest, CodeDepositState, "此筆儲值已審核或不存在，無法取消", 0})
		return
	}
	s.ok(w, map[string]any{"id": id, "status": depCancelled})
}

// listDeposits 共用查詢：status、date（台灣日期）、account（僅管理員）、分頁；回傳筆數與已通過合計
func (s *Server) listDeposits(w http.ResponseWriter, r *http.Request, where string, args []any, admin bool) {
	q := r.URL.Query()
	page, size, ok := pageArgs(q.Get("page"), q.Get("size"), 20, 50)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	if st := q.Get("status"); st != "" {
		n, err := strconv.Atoi(st)
		if err != nil || n < depPending || n > depCancelled {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND status = ?", append(args, n)
	}
	if d := q.Get("date"); d != "" {
		day, err := time.ParseInLocation("2006-01-02", d, twZone)
		if err != nil {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND created_at >= ? AND created_at < ?", append(args, day.UTC(), day.AddDate(0, 0, 1).UTC())
	}
	if admin {
		if a := strings.ToLower(strings.TrimSpace(q.Get("account"))); a != "" {
			if !accountRe.MatchString(a) {
				s.fail(w, errBadRequest)
				return
			}
			where, args = where+" AND account = ?", append(args, a)
		}
	}
	var total int
	var sumApproved string
	if err := s.db.QueryRowContext(r.Context(),
		`SELECT COUNT(*), COALESCE(SUM(CASE WHEN status = 1 THEN amount END), 0) FROM deposit_requests WHERE `+where, args...).
		Scan(&total, &sumApproved); err != nil {
		s.internal(w, err)
		return
	}
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT id, account, amount, status, note, reviewer_account, reviewed_at, created_at, ip FROM deposit_requests
		  WHERE `+where+` ORDER BY id DESC LIMIT ? OFFSET ?`, append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []depositDTO{}
	for rows.Next() {
		var (
			d        depositDTO
			reviewer sql.NullString
			reviewed sql.NullTime
		)
		if err := rows.Scan(&d.ID, &d.Account, &d.Amount, &d.Status, &d.Note, &reviewer, &reviewed, &d.CreatedAt, &d.IP); err != nil {
			s.internal(w, err)
			return
		}
		if reviewed.Valid {
			t := reviewed.Time
			d.ReviewedAt = &t
		}
		if admin {
			if reviewer.Valid {
				d.ReviewerAccount = &reviewer.String
			}
		} else { // 會員端不回傳帳號、IP 與審核人
			d.Account, d.IP = "", ""
		}
		items = append(items, d)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items, "total": total, "page": page, "size": size, "sum_approved": sumApproved})
}

// ---------- 管理員 ----------

// admin 需登入且為管理員（每次請求都從資料庫確認角色，撤銷權限立即生效）
func (s *Server) admin(h http.HandlerFunc) http.Handler {
	return s.auth(func(w http.ResponseWriter, r *http.Request) {
		ai := authFrom(r.Context())
		var role int
		var loginAt time.Time
		err := s.db.QueryRowContext(r.Context(),
			`SELECT u.role, s.created_at FROM users u JOIN user_sessions s ON s.user_id = u.id
			  WHERE u.id = ? AND u.status = 1 AND s.session_id = ? AND s.revoked_at IS NULL`,
			ai.UserID, ai.SessionID).Scan(&role, &loginAt)
		if err != nil || role != 1 {
			s.log.Warn("admin access denied", "user", ai.UserID, "path", r.URL.Path, "ip", s.clientIP(r))
			s.fail(w, errForbidden)
			return
		}
		// 管理員登入時效較短：同一次登入超過 adminSessionMax 必須重新登入（手機遺失時降低風險）
		if time.Since(loginAt) > adminSessionMax {
			s.fail(w, apiError{http.StatusUnauthorized, CodeSessionRevoked, "管理登入已超過 12 小時，請重新登入", 0})
			return
		}
		if e := s.rateLimit(r.Context(), "rl:admin:user:"+itoa(ai.UserID), 120, time.Minute); e != nil {
			s.fail(w, *e)
			return
		}
		h(w, r)
	})
}

func (s *Server) handleAdminMe(w http.ResponseWriter, r *http.Request) {
	ai := authFrom(r.Context())
	account, _ := s.activeAccount(r.Context(), ai.UserID)
	var pending int
	var pendingSum string
	_ = s.db.QueryRowContext(r.Context(), `SELECT COUNT(*), COALESCE(SUM(amount), 0) FROM deposit_requests WHERE status = ?`, depPending).
		Scan(&pending, &pendingSum)
	s.ok(w, map[string]any{"account": account, "role": 1, "pending_count": pending, "pending_amount": pendingSum})
}

// handleAdminDeposits 儲值申請查詢：?status=&account=&date=&page=&size=
func (s *Server) handleAdminDeposits(w http.ResponseWriter, r *http.Request) {
	s.listDeposits(w, r, "1 = 1", nil, true)
}

// handleAdminReviewDeposit 審核：approve 通過（加入主帳戶）/ reject 拒絕（{"reason":"..."}）
func (s *Server) handleAdminReviewDeposit(approve bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ctx, ai := r.Context(), authFrom(r.Context())
		id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
		if err != nil || id <= 0 {
			s.fail(w, errBadRequest)
			return
		}
		var req struct {
			Reason string `json:"reason"`
		}
		if r.ContentLength > 0 && decodeJSON(w, r, &req) != nil {
			s.fail(w, errBadRequest)
			return
		}
		reason := strings.TrimSpace(req.Reason)
		if !approve && (reason == "" || len([]rune(reason)) > 100) {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "請填寫拒絕原因（100 字以內）", 0})
			return
		}
		reviewer, _ := s.activeAccount(ctx, ai.UserID)
		ip := s.clientIP(r)
		bg := context.WithoutCancel(ctx)
		tx, err := s.db.BeginTx(bg, nil)
		if err != nil {
			s.internal(w, err)
			return
		}
		var uid int64
		var amount string
		var status int
		err = tx.QueryRowContext(bg, `SELECT user_id, amount, status FROM deposit_requests WHERE id = ? FOR UPDATE`, id).Scan(&uid, &amount, &status)
		if errors.Is(err, sql.ErrNoRows) {
			_ = tx.Rollback()
			s.fail(w, apiError{http.StatusNotFound, CodeNotFound, "找不到此儲值申請", 0})
			return
		}
		if err != nil {
			_ = tx.Rollback()
			s.internal(w, err)
			return
		}
		if status != depPending {
			_ = tx.Rollback()
			s.fail(w, apiError{http.StatusConflict, CodeDepositState, "此筆儲值已處理過", 0})
			return
		}
		newStatus := depRejected
		if approve {
			newStatus = depApproved
			cents, _ := balanceCents(amount)
			if _, _, err := walletChange(bg, tx, uid, cents, "deposit", "deposit", strconv.FormatInt(id, 10)); err != nil {
				_ = tx.Rollback()
				s.internal(w, err)
				return
			}
		}
		if _, err := tx.ExecContext(bg,
			`UPDATE deposit_requests SET status = ?, note = ?, reviewer_id = ?, reviewer_account = ?, reviewer_ip = ?, reviewed_at = UTC_TIMESTAMP(3)
			  WHERE id = ?`, newStatus, reason, ai.UserID, reviewer, ip, id); err != nil {
			_ = tx.Rollback()
			s.internal(w, err)
			return
		}
		if err := tx.Commit(); err != nil {
			s.internal(w, err)
			return
		}
		s.log.Info("deposit reviewed", "id", id, "approve", approve, "amount", amount, "reviewer", reviewer, "ip", ip)
		s.ok(w, map[string]any{"id": id, "status": newStatus})
	}
}
