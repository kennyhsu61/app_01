package server

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"math/big"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/go-sql-driver/mysql"
	"github.com/redis/go-redis/v9"
)

// 上下分：POST /api/v1/wallet/deposit（平台 s=2）、POST /api/v1/wallet/withdraw（平台 s=3）
//   body：{"amount":"100"}（字串，最多兩位小數，避免浮點誤差）
//   - 上分金額只能是 gameserver.deposit_options 其中之一
//   - 下分金額不可超過當下平台餘額（送出前由後端重新查詢 s=1）
//   - 同一會員同時只能有一筆交易（Redis 鎖），避免重複點擊造成重複上下分
//   - 先寫入 wallet_orders（處理中）再呼叫平台；平台沒有明確回應時標記「待確認」，絕不自動重送

const (
	opDeposit  = 2
	opWithdraw = 3

	orderPending = 0
	orderSuccess = 1
	orderFailed  = 2
	orderUnknown = 3
)

var (
	amountRe = regexp.MustCompile(`^(0|[1-9][0-9]{0,8})(\.[0-9]{1,2})?$`)

	errInvalidAmount   = apiError{http.StatusBadRequest, CodeInvalidAmount, "金額格式錯誤（最多兩位小數）", 0}
	errDepositOption   = apiError{http.StatusBadRequest, CodeInvalidAmount, "儲值金額只能選擇指定的選項", 0}
	errInsufficient    = apiError{http.StatusBadRequest, CodeInsufficientBalance, "下分金額超過目前遊戲餘額", 0}
	errTransferBusy    = apiError{http.StatusConflict, CodeTransferBusy, "上一筆交易處理中，請稍候", 0}
	errTransferUnknown = apiError{http.StatusBadGateway, CodeTransferUnknown, "交易結果確認中，請稍後查看餘額與交易紀錄，請勿重複操作", 0}
)

func opName(op int) string {
	if op == opDeposit {
		return "上分"
	}
	return "下分"
}

// parseCents 金額字串 → 分（整數），必須大於 0
func parseCents(s string) (int64, bool) {
	s = strings.TrimSpace(s)
	if !amountRe.MatchString(s) {
		return 0, false
	}
	whole, frac, _ := strings.Cut(s, ".")
	w, _ := strconv.ParseInt(whole, 10, 64)
	for len(frac) < 2 {
		frac += "0"
	}
	f, _ := strconv.ParseInt(frac, 10, 64)
	c := w*100 + f
	return c, c > 0
}

// balanceCents 平台餘額（任意精度數字字串）→ 分，無條件捨去；負數視為 0
func balanceCents(n string) (int64, bool) {
	r, ok := new(big.Rat).SetString(n)
	if !ok {
		return 0, false
	}
	r.Mul(r, big.NewRat(100, 1))
	q := new(big.Int).Quo(r.Num(), r.Denom()) // 向 0 截斷
	if q.Sign() < 0 || !q.IsInt64() {
		return 0, q.Sign() < 0
	}
	return q.Int64(), true
}

// formatCents 分 → 送給平台的金額字串（整數不帶小數）
func formatCents(c int64) string {
	if c%100 == 0 {
		return strconv.FormatInt(c/100, 10)
	}
	return fmt.Sprintf("%d.%02d", c/100, c%100)
}

// newOrderID = agent + yyyyMMddHHmmssSSS + 帳號
func newOrderID(agent int, t time.Time, account string) string {
	return strconv.Itoa(agent) + t.Format("20060102150405") + fmt.Sprintf("%03d", t.Nanosecond()/1e6) + account
}

var unlockScript = redis.NewScript(`
if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
return 0`)

func (s *Server) handleDeposit(w http.ResponseWriter, r *http.Request)  { s.transfer(w, r, opDeposit) }
func (s *Server) handleWithdraw(w http.ResponseWriter, r *http.Request) { s.transfer(w, r, opWithdraw) }

func (s *Server) transfer(w http.ResponseWriter, r *http.Request, op int) {
	ctx, ai := r.Context(), authFrom(r.Context())
	var req struct {
		Amount string `json:"amount"`
	}
	if decodeJSON(w, r, &req) != nil {
		s.fail(w, errBadRequest)
		return
	}
	if e := s.rateLimit(ctx, "rl:transfer:user:"+itoa(ai.UserID), 10, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	cents, ok := parseCents(req.Amount)
	if !ok {
		s.fail(w, errInvalidAmount)
		return
	}
	if op == opDeposit {
		allowed := false
		for _, o := range s.cfg.GameServer.DepositOptions {
			if int64(o)*100 == cents {
				allowed = true
				break
			}
		}
		if !allowed {
			s.fail(w, errDepositOption)
			return
		}
	}
	var account string
	if err := s.db.QueryRowContext(ctx, `SELECT account FROM users WHERE id = ? AND status = 1`, ai.UserID).Scan(&account); err != nil {
		s.fail(w, errUnauthorized)
		return
	}

	// 同一會員一次只處理一筆
	unlock, lerr := s.lockUser(ctx, ai.UserID)
	if lerr != nil {
		s.fail(w, *lerr)
		return
	}
	defer unlock()

	if op == opWithdraw {
		if e := s.checkBalance(ctx, account, cents); e != nil {
			s.fail(w, *e)
			return
		}
	}

	// 開始交易後不受用戶端中斷影響：一定要把結果寫回資料庫
	orderID, result, balAfter, err := s.platformTransfer(context.WithoutCancel(ctx), ai.UserID, account, op, cents, s.clientIP(r), srcManual, 0, true)
	if err != nil {
		s.internal(w, err)
		return
	}
	switch result {
	case orderSuccess:
		resp := map[string]any{"order_id": orderID, "type": op, "amount": formatCents(cents), "status": orderSuccess}
		if balAfter != nil {
			resp["balance"] = balAfter
		}
		s.ok(w, resp)
	case orderFailed:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferRejected, opName(op) + "失敗，請稍後再試", 0})
	default:
		s.fail(w, errTransferUnknown)
	}
}

// 交易來源（wallet_orders.source）
const (
	srcManual        = "manual"
	srcLotteryBet    = "lottery_bet"
	srcLotteryCancel = "lottery_cancel"
	srcLotteryWin    = "lottery_win"
	srcLotteryTie    = "lottery_tie"
)

// lockUser 同一會員同時只能有一筆會動到平台分數的操作（上下分、彩票投注／取消）
func (s *Server) lockUser(ctx context.Context, uid int64) (func(), *apiError) {
	lockKey := s.key("lock", "transfer", itoa(uid))
	tok := make([]byte, 16)
	_, _ = rand.Read(tok)
	token := hex.EncodeToString(tok)
	got, err := s.rdb.SetNX(ctx, lockKey, token, 60*time.Second).Result()
	if err != nil {
		s.log.Error("transfer lock", "err", err)
		e := errUnavailable
		return nil, &e
	}
	if !got {
		e := errTransferBusy
		return nil, &e
	}
	return func() { unlockScript.Run(context.Background(), s.rdb, []string{lockKey}, token) }, nil
}

// checkBalance 確認平台餘額足夠扣除 cents
func (s *Server) checkBalance(ctx context.Context, account string, cents int64) *apiError {
	bal, err := s.fetchBalance(ctx, account)
	if err != nil {
		s.log.Error("check balance", "account", account, "err", err)
		e := errBalanceUnavailable
		return &e
	}
	bc, ok := balanceCents(string(bal))
	if !ok {
		e := errBalanceUnavailable
		return &e
	}
	if cents > bc {
		e := errInsufficient
		return &e
	}
	return nil
}

// platformTransfer 對平台上分（s=2）或下分（s=3）並寫入 wallet_orders。
// 回傳 orderSuccess / orderFailed（平台明確拒絕，可安全重試）/ orderUnknown（結果不明，不可自動重送）。
// err 只在寫入資料庫失敗（尚未呼叫平台）時回傳。ctx 應為不會被用戶端中斷的 context。
func (s *Server) platformTransfer(ctx context.Context, uid int64, account string, op int, cents int64, ip, source string, refID int64, wantBalance bool) (string, int, any, error) {
	orderID, err := s.insertOrder(ctx, uid, account, op, cents, ip, source, refID)
	if err != nil {
		return "", 0, nil, err
	}
	extra := "&money=" + formatCents(cents) + "&orderid=" + orderID
	_, callErr := s.callGameServer(ctx, op, account, extra)
	var rej *gsRejected
	switch {
	case callErr == nil:
		var balAfter any
		if wantBalance {
			if b, err := s.fetchBalance(ctx, account); err == nil {
				balAfter = string(b)
			}
		}
		s.finishOrder(ctx, orderID, orderSuccess, balAfter, "ok")
		s.log.Info("transfer", "op", op, "source", source, "ref", refID, "account", account, "order", orderID, "amount", formatCents(cents))
		return orderID, orderSuccess, balAfter, nil
	case errors.As(callErr, &rej):
		s.finishOrder(ctx, orderID, orderFailed, nil, rej.Error())
		s.log.Warn("transfer rejected", "op", op, "source", source, "ref", refID, "account", account, "order", orderID, "err", rej.Error())
		return orderID, orderFailed, nil, nil
	default:
		s.finishOrder(ctx, orderID, orderUnknown, nil, callErr.Error())
		s.log.Error("transfer unknown", "op", op, "source", source, "ref", refID, "account", account, "order", orderID, "err", callErr)
		return orderID, orderUnknown, nil, nil
	}
}

// insertOrder 寫入「處理中」紀錄；同一毫秒撞號時換下一毫秒重試
func (s *Server) insertOrder(ctx context.Context, uid int64, account string, op int, cents int64, ip, source string, refID int64) (string, error) {
	for i := 0; i < 3; i++ {
		id := newOrderID(s.cfg.GameServer.Agent, time.Now().In(twZone), account)
		if len(id) > 100 {
			return "", errors.New("order id too long")
		}
		_, err := s.db.ExecContext(ctx,
			`INSERT INTO wallet_orders (order_id, user_id, account, op, source, ref_id, amount, status, ip) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			id, uid, account, op, source, nullID(refID), formatCents(cents), orderPending, ip)
		var me *mysql.MySQLError
		if errors.As(err, &me) && me.Number == 1062 {
			time.Sleep(2 * time.Millisecond)
			continue
		}
		return id, err
	}
	return "", errors.New("order id collision")
}

func nullID(id int64) any {
	if id == 0 {
		return nil
	}
	return id
}

func (s *Server) finishOrder(ctx context.Context, orderID string, status int, balAfter any, msg string) {
	if _, err := s.db.ExecContext(ctx,
		`UPDATE wallet_orders SET status = ?, balance_after = ?, message = ? WHERE order_id = ?`,
		status, balAfter, truncate(msg, 255), orderID); err != nil {
		s.log.Error("finish order", "order", orderID, "status", status, "err", err)
	}
}

// handleWalletOptions 上分可選金額
func (s *Server) handleWalletOptions(w http.ResponseWriter, r *http.Request) {
	s.ok(w, map[string]any{"deposit_options": s.cfg.GameServer.DepositOptions})
}

// 交易紀錄的日期篩選與單號時間一律以台灣時間（UTC+8）為準
var twZone = time.FixedZone("UTC+8", 8*3600)

// handleWalletOrders 交易紀錄查詢
//
//	GET /api/v1/wallet/orders?type=0|2|3&status=-1|0|1|2|3&from=yyyy-MM-dd&to=yyyy-MM-dd&page=1&size=20
//	type 0=全部、status -1=全部；from/to 為台灣日期（含當天），未給則不限；最多查 92 天
func (s *Server) handleWalletOrders(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	q := r.URL.Query()
	atoiDef := func(k string, def int) (int, bool) {
		v := q.Get(k)
		if v == "" {
			return def, true
		}
		n, err := strconv.Atoi(v)
		return n, err == nil
	}
	typ, ok1 := atoiDef("type", 0)
	status, ok2 := atoiDef("status", -1)
	page, ok3 := atoiDef("page", 1)
	size, ok4 := atoiDef("size", 20)
	if !ok1 || !ok2 || !ok3 || !ok4 || (typ != 0 && typ != opDeposit && typ != opWithdraw) ||
		status < -1 || status > orderUnknown || page < 1 || page > 10000 || size < 1 || size > 50 {
		s.fail(w, errBadRequest)
		return
	}
	where := []string{"user_id = ?"}
	args := []any{ai.UserID}
	if typ != 0 {
		where = append(where, "op = ?")
		args = append(args, typ)
	}
	if status >= 0 {
		where = append(where, "status = ?")
		args = append(args, status)
	}
	var from, to time.Time
	if v := q.Get("from"); v != "" {
		t, err := time.ParseInLocation("2006-01-02", v, twZone)
		if err != nil {
			s.fail(w, errBadRequest)
			return
		}
		from = t
		where = append(where, "created_at >= ?")
		args = append(args, t.UTC())
	}
	if v := q.Get("to"); v != "" {
		t, err := time.ParseInLocation("2006-01-02", v, twZone)
		if err != nil {
			s.fail(w, errBadRequest)
			return
		}
		to = t.AddDate(0, 0, 1)
		where = append(where, "created_at < ?")
		args = append(args, to.UTC())
	}
	if !from.IsZero() && !to.IsZero() && (to.Before(from) || to.Sub(from) > 92*24*time.Hour) {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "查詢區間需在 92 天內，且起日不可晚於迄日", 0})
		return
	}
	cond := strings.Join(where, " AND ")

	// 筆數與成功交易的上分／下分合計
	var total int64
	var sumDep, sumWd string
	err := s.db.QueryRowContext(ctx,
		`SELECT COUNT(*),
		        COALESCE(SUM(CASE WHEN op = 2 AND status = 1 THEN amount END), 0),
		        COALESCE(SUM(CASE WHEN op = 3 AND status = 1 THEN amount END), 0)
		   FROM wallet_orders WHERE `+cond, args...).Scan(&total, &sumDep, &sumWd)
	if err != nil {
		s.internal(w, err)
		return
	}

	rows, err := s.db.QueryContext(ctx,
		`SELECT order_id, op, source, amount, status, balance_after, created_at FROM wallet_orders
		  WHERE `+cond+` ORDER BY id DESC LIMIT ? OFFSET ?`, append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	type item struct {
		OrderID      string    `json:"order_id"`
		Type         int       `json:"type"`
		Source       string    `json:"source"`
		Amount       string    `json:"amount"`
		Status       int       `json:"status"`
		BalanceAfter *string   `json:"balance_after"`
		CreatedAt    time.Time `json:"created_at"`
	}
	items := []item{}
	for rows.Next() {
		var it item
		if err := rows.Scan(&it.OrderID, &it.Type, &it.Source, &it.Amount, &it.Status, &it.BalanceAfter, &it.CreatedAt); err != nil {
			s.internal(w, err)
			return
		}
		items = append(items, it)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{
		"items": items, "total": total, "page": page, "size": size,
		"sum_deposit": sumDep, "sum_withdraw": sumWd,
	})
}
