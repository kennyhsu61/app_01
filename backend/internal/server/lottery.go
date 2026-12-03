package server

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"math/big"
	"net/http"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// 每日彩票：1~balls（預設 42）個號碼開出 6 個，每天台灣時間 draw_hour:draw_minute 開獎，開獎前 close_before_min 分鐘停止投注。
// 期號 = 開獎日的台灣日期 yyyyMMdd。
//
// 金流（全部透過遊戲平台，紀錄於 wallet_orders）：
//   投注     → 下分（s=3）扣除投注金額             source=lottery_bet
//   取消投注 → 上分（s=2）退回投注金額（停止投注前） source=lottery_cancel
//   中獎     → 上分 金額 x 賠率（payout_includes_stake=false 時為 x (賠率+1)） source=lottery_win
// 單雙、大小各有「和」（3:3）選項；開出和時押單雙／大小的注單算輸。
// （lottery_tie / betTie 為舊規則「平局退回本金」，只保留給舊資料顯示）
// 平台沒有明確回應時一律標記「待確認」，不自動重送，避免重複扣分或重複派彩。
//
// 背景排程（每 20 秒）：補開所有已過開獎時間但還沒開的期數（服務停機也會在下次啟動時補上）→ 結算 → 派彩。

const lotteryPick = 6

// 大小：號碼 x 2 < balls+1 為小、> balls+1 為大（42 個號碼：1~21 小、22~42 大；號碼數為奇數時正中間的號碼不計）

// lottery_bets.status
const (
	betPlacing    = 0 // 扣分處理中
	betActive     = 1 // 已投注
	betCancelled  = 2 // 已取消（已退回）
	betFailed     = 3 // 投注失敗（扣分未成功）
	betLost       = 4 // 未中獎
	betWon        = 5 // 中獎
	betTie        = 6 // 平局（退回本金）
	betCancelling = 7 // 取消處理中
	betUnknown    = 8 // 待確認（平台結果不明，需人工核對）
)

// lottery_bets.payout_status
const (
	payNone       = 0
	payPending    = 1
	payDone       = 2
	payUnknown    = 3 // 需人工核對
	payProcessing = 4
)

const payMaxAttempts = 10

var (
	errLotteryDisabled = apiError{http.StatusNotFound, CodeNotFound, "彩票目前未開放", 0}
	errLotteryClosed   = apiError{http.StatusBadRequest, CodeLotteryClosed, "本期已停止投注，請等開獎後投注下一期", 0}
	errLotteryNoCancel = apiError{http.StatusBadRequest, CodeLotteryNotCancel, "此注單已無法取消", 0}
	betAmountRe        = regexp.MustCompile(`^[1-9][0-9]{0,8}$`)
)

// ---------- 期數與時間 ----------

type lotteryPeriod struct {
	Period  string
	DrawAt  time.Time
	CloseAt time.Time
}

// periodOf 某個台灣日期的那一期
func (s *Server) periodOf(day time.Time) lotteryPeriod {
	c := s.cfg.Lottery
	y, m, d := day.In(twZone).Date()
	at := time.Date(y, m, d, c.DrawHour, c.DrawMinute, 0, 0, twZone)
	return lotteryPeriod{Period: at.Format("20060102"), DrawAt: at, CloseAt: at.Add(-time.Duration(c.CloseBeforeMin) * time.Minute)}
}

// openPeriod 下一個要開獎的期數（投注中，或已停止投注等待開獎）
func (s *Server) openPeriod(now time.Time) lotteryPeriod {
	p := s.periodOf(now)
	if !now.Before(p.DrawAt) {
		p = s.periodOf(now.In(twZone).AddDate(0, 0, 1))
	}
	return p
}

// latestDuePeriod 最近一個已過開獎時間的期數
func (s *Server) latestDuePeriod(now time.Time) lotteryPeriod {
	p := s.periodOf(now)
	if now.Before(p.DrawAt) {
		p = s.periodOf(now.In(twZone).AddDate(0, 0, -1))
	}
	return p
}

func (s *Server) periodFromString(ps string) (lotteryPeriod, bool) {
	d, err := time.ParseInLocation("20060102", ps, twZone)
	if err != nil {
		return lotteryPeriod{}, false
	}
	return s.periodOf(d), true
}

// ---------- 開獎與判定 ----------

// drawNumbers 以密碼學亂數從 1~balls 取 6 個不重複號碼（由小到大）
func drawNumbers(balls int) ([]int, error) {
	pool := make([]int, balls)
	for i := range pool {
		pool[i] = i + 1
	}
	for i := 0; i < lotteryPick; i++ {
		j, err := rand.Int(rand.Reader, big.NewInt(int64(balls-i)))
		if err != nil {
			return nil, err
		}
		k := i + int(j.Int64())
		pool[i], pool[k] = pool[k], pool[i]
	}
	out := append([]int(nil), pool[:lotteryPick]...)
	sort.Ints(out)
	return out, nil
}

type drawStats struct{ Odd, Even, Big, Small int }

func statsOf(nums []int, balls int) drawStats {
	var st drawStats
	for _, n := range nums {
		if n%2 == 1 {
			st.Odd++
		} else {
			st.Even++
		}
		switch {
		case n*2 > balls+1:
			st.Big++
		case n*2 < balls+1:
			st.Small++
		}
	}
	return st
}

// sideResult 單雙 / 大小的開獎結果："odd"/"even"、"big"/"small" 或 "tie"（和）
func sideResult(betType string, st drawStats) string {
	switch betType {
	case "odd_even":
		switch {
		case st.Odd > st.Even:
			return "odd"
		case st.Even > st.Odd:
			return "even"
		}
	case "big_small":
		switch {
		case st.Big > st.Small:
			return "big"
		case st.Small > st.Big:
			return "small"
		}
	}
	return "tie"
}

// evalBet 判定一注：betWon / betLost（押「和」開出和即中獎；押單雙／大小開出和則算輸）
func evalBet(betType, selection string, nums []int, balls int) int {
	switch betType {
	case "pick1", "pick2", "pick3":
		drawn := map[int]bool{}
		for _, n := range nums {
			drawn[n] = true
		}
		for _, n := range parseNums(selection) {
			if !drawn[n] {
				return betLost
			}
		}
		return betWon
	case "odd_even", "big_small":
		if sideResult(betType, statsOf(nums, balls)) == selection {
			return betWon
		}
		return betLost
	}
	return betLost
}

func parseNums(s string) []int {
	var out []int
	for _, p := range strings.Split(s, ",") {
		if n, err := strconv.Atoi(strings.TrimSpace(p)); err == nil {
			out = append(out, n)
		}
	}
	return out
}

func joinNums(nums []int) string {
	parts := make([]string, len(nums))
	for i, n := range nums {
		parts[i] = fmt.Sprintf("%02d", n)
	}
	return strings.Join(parts, ",")
}

// oddsOf 投注當下的賠率 x100（selection = tie 時用「和」的賠率；2.5 → 250）
func (s *Server) oddsOf(betType, selection string) int64 {
	c := s.cfg.Lottery
	v := 0.0
	switch betType {
	case "pick1":
		v = c.OddsPick1
	case "pick2":
		v = c.OddsPick2
	case "pick3":
		v = c.OddsPick3
	case "odd_even":
		v = c.OddsOddEven
		if selection == "tie" {
			v = c.OddsOddEvenTie
		}
	case "big_small":
		v = c.OddsBigSmall
		if selection == "tie" {
			v = c.OddsBigSmallTie
		}
	}
	return odds100(v)
}

func odds100(v float64) int64 { return int64(math.Round(v * 100)) }

// formatOdds 賠率 x100 → 顯示用數字（250 → 2.5、300 → 3）
func formatOdds(x100 int64) json.Number {
	return json.Number(strconv.FormatFloat(float64(x100)/100, 'f', -1, 64))
}

// payoutCents 派彩金額（分）：中獎 = 金額 x 賠率（含本金）或 金額 x (賠率+1)（不含本金），不足 1 分捨去；
// 舊規則平局 = 本金；未中 = 0。odds100 = 賠率 x100
func payoutCents(result int, amount int64, odds100 int64, includesStake bool) int64 {
	switch result {
	case betWon:
		if includesStake {
			return amount * odds100 / 100
		}
		return amount * (odds100 + 100) / 100
	case betTie:
		return amount
	}
	return 0
}

// normalizeBet 檢查投注內容，回傳 (bet_type, selection, 錯誤訊息)
func normalizeBet(betType string, numbers []int, side string, balls int) (string, string, string) {
	need := map[string]int{"pick1": 1, "pick2": 2, "pick3": 3}
	switch betType {
	case "pick1", "pick2", "pick3":
		n := need[betType]
		if len(numbers) != n {
			return "", "", fmt.Sprintf("請選擇 %d 個號碼", n)
		}
		seen := map[int]bool{}
		for _, x := range numbers {
			if x < 1 || x > balls || seen[x] {
				return "", "", fmt.Sprintf("號碼必須是 1~%d 且不可重複", balls)
			}
			seen[x] = true
		}
		nums := append([]int(nil), numbers...)
		sort.Ints(nums)
		return betType, joinNums(nums), ""
	case "odd_even":
		if side != "odd" && side != "even" && side != "tie" {
			return "", "", "請選擇單、雙或和"
		}
		return betType, side, ""
	case "big_small":
		if side != "big" && side != "small" && side != "tie" {
			return "", "", "請選擇大、小或和"
		}
		return betType, side, ""
	}
	return "", "", "投注類型錯誤"
}

// ---------- 背景排程：補開、結算、派彩 ----------

// StartLottery 啟動開獎排程（啟動時立即執行一次，補開停機期間漏開的期數）
func (s *Server) StartLottery(ctx context.Context) {
	if !s.cfg.Lottery.Enabled {
		return
	}
	go func() {
		s.lotteryTick(ctx)
		t := time.NewTicker(20 * time.Second)
		defer t.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-t.C:
				s.lotteryTick(ctx)
			}
		}
	}()
}

func (s *Server) lotteryTick(ctx context.Context) {
	defer func() {
		if v := recover(); v != nil {
			s.log.Error("lottery tick panic", "err", v)
		}
	}()
	// 多台後端同時執行時只讓一台處理
	lockKey := s.key("lock", "lottery", "tick")
	tok := make([]byte, 16)
	_, _ = rand.Read(tok)
	token := fmt.Sprintf("%x", tok)
	got, err := s.rdb.SetNX(ctx, lockKey, token, 5*time.Minute).Result()
	if err != nil || !got {
		return
	}
	defer unlockScript.Run(context.Background(), s.rdb, []string{lockKey}, token)

	if err := s.drawDue(ctx); err != nil {
		s.log.Error("lottery draw", "err", err)
	}
	if err := s.settleBets(ctx); err != nil {
		s.log.Error("lottery settle", "err", err)
	}
	if err := s.payPendingBets(ctx, "lottery_bets", srcLotteryWin, srcLotteryTie); err != nil {
		s.log.Error("lottery payout", "err", err)
	}
}

// drawDue 開出所有已過開獎時間、但還沒開的期數
func (s *Server) drawDue(ctx context.Context) error {
	now := time.Now()
	latest := s.latestDuePeriod(now)
	var last sql.NullString
	if err := s.db.QueryRowContext(ctx, `SELECT MAX(period) FROM lottery_draws`).Scan(&last); err != nil {
		return err
	}
	start := latest.DrawAt
	if !last.Valid {
		// 沒有任何開獎紀錄（第一次啟用或紀錄已清除）：只補開還有未結算注單的期數；
		// 沒有注單時，只有在開獎時間 10 分鐘內才開這一期，避免一啟動就補開一期沒人投注的舊期數
		var oldest sql.NullString
		if err := s.db.QueryRowContext(ctx,
			`SELECT MIN(period) FROM lottery_bets WHERE status IN (?, ?, ?, ?)`,
			betPlacing, betActive, betCancelling, betUnknown).Scan(&oldest); err != nil {
			return err
		}
		if op, ok := s.periodFromString(oldest.String); oldest.Valid && ok && !op.DrawAt.After(latest.DrawAt) {
			start = op.DrawAt
		} else if now.Sub(latest.DrawAt) > 10*time.Minute {
			return nil
		}
	} else {
		lp, ok := s.periodFromString(last.String)
		if !ok {
			return fmt.Errorf("bad period in db: %s", last.String)
		}
		start = lp.DrawAt.AddDate(0, 0, 1)
	}
	if days := max(1, s.cfg.Lottery.CatchUpDays); start.Before(latest.DrawAt.AddDate(0, 0, -(days - 1))) {
		start = latest.DrawAt.AddDate(0, 0, -(days - 1))
	}
	for d := start; !d.After(latest.DrawAt); d = d.AddDate(0, 0, 1) {
		p := s.periodOf(d)
		nums, err := drawNumbers(s.cfg.Lottery.Balls)
		if err != nil {
			return err
		}
		st := statsOf(nums, s.cfg.Lottery.Balls)
		late := now.Sub(p.DrawAt) > 2*time.Minute
		res, err := s.db.ExecContext(ctx,
			`INSERT IGNORE INTO lottery_draws (period, draw_at, numbers, odd_count, big_count, small_count, late)
			 VALUES (?, ?, ?, ?, ?, ?, ?)`,
			p.Period, p.DrawAt.UTC(), joinNums(nums), st.Odd, st.Big, st.Small, late)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n > 0 {
			s.log.Info("lottery drawn", "period", p.Period, "numbers", joinNums(nums), "late", late)
		}
	}
	return nil
}

// settleBets 結算已開獎期數中「已投注」的注單（扣分較晚完成的注單也會在之後的排程補結算）
func (s *Server) settleBets(ctx context.Context) error {
	type row struct {
		id                         int64
		betType, selection, amount string
		odds                       string
		numbers                    string
	}
	rows, err := s.db.QueryContext(ctx,
		`SELECT b.id, b.bet_type, b.selection, b.amount, b.odds, d.numbers
		   FROM lottery_bets b JOIN lottery_draws d ON d.period = b.period
		  WHERE b.status = ? ORDER BY b.id LIMIT 1000`, betActive)
	if err != nil {
		return err
	}
	var list []row
	for rows.Next() {
		var r row
		if err := rows.Scan(&r.id, &r.betType, &r.selection, &r.amount, &r.odds, &r.numbers); err != nil {
			rows.Close()
			return err
		}
		list = append(list, r)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	for _, r := range list {
		amount, ok := balanceCents(r.amount)
		if !ok {
			s.log.Error("lottery settle: bad amount", "bet", r.id, "amount", r.amount)
			continue
		}
		odds, ok := balanceCents(r.odds) // DECIMAL 賠率 → x100
		if !ok || odds <= 0 {
			s.log.Error("lottery settle: bad odds", "bet", r.id, "odds", r.odds)
			continue
		}
		result := evalBet(r.betType, r.selection, parseNums(r.numbers), s.cfg.Lottery.Balls)
		pay := payoutCents(result, amount, odds, s.cfg.Lottery.PayoutIncludesStake)
		ps := payNone
		if pay > 0 {
			ps = payPending
		}
		if _, err := s.db.ExecContext(ctx,
			`UPDATE lottery_bets SET status = ?, payout = ?, payout_status = ?, settled_at = UTC_TIMESTAMP(3)
			  WHERE id = ? AND status = ?`, result, formatCents(pay), ps, r.id, betActive); err != nil {
			return err
		}
	}
	if len(list) > 0 {
		s.log.Info("lottery settled", "bets", len(list))
	}
	return nil
}

// payPendingBets 對中獎（與舊規則平局）的注單上分派彩；table 為 lottery_bets 或 race_bets（固定字串，非使用者輸入）
func (s *Server) payPendingBets(ctx context.Context, table, winSrc, tieSrc string) error {
	type row struct {
		id, uid          int64
		account, payout  string
		status, attempts int
	}
	rows, err := s.db.QueryContext(ctx,
		`SELECT id, user_id, account, payout, status, payout_attempts FROM `+table+`
		  WHERE payout_status = ? ORDER BY id LIMIT 200`, payPending)
	if err != nil {
		return err
	}
	var list []row
	for rows.Next() {
		var r row
		if err := rows.Scan(&r.id, &r.uid, &r.account, &r.payout, &r.status, &r.attempts); err != nil {
			rows.Close()
			return err
		}
		list = append(list, r)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	for _, r := range list {
		cents, ok := balanceCents(r.payout)
		if !ok || cents <= 0 {
			continue
		}
		// 先搶到「派彩處理中」才呼叫平台，避免重複派彩
		res, err := s.db.ExecContext(ctx,
			`UPDATE `+table+` SET payout_status = ?, payout_attempts = payout_attempts + 1 WHERE id = ? AND payout_status = ?`,
			payProcessing, r.id, payPending)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n == 0 {
			continue
		}
		src := winSrc
		if r.status == betTie && tieSrc != "" {
			src = tieSrc
		}
		orderID, result, _, err := s.platformTransfer(ctx, r.uid, r.account, opDeposit, cents, "", src, r.id, false)
		next := payPending
		switch {
		case err != nil:
			s.log.Error("payout order", "table", table, "bet", r.id, "err", err)
		case result == orderSuccess:
			next = payDone
		case result == orderFailed:
			if r.attempts+1 >= payMaxAttempts {
				next = payUnknown
			}
		default:
			next = payUnknown
		}
		if _, err := s.db.ExecContext(ctx,
			`UPDATE `+table+` SET payout_status = ?, payout_order_id = COALESCE(?, payout_order_id) WHERE id = ?`,
			next, nullStr(orderID), r.id); err != nil {
			s.log.Error("payout update", "table", table, "bet", r.id, "err", err)
		}
	}
	return nil
}

func nullStr(s string) any {
	if s == "" {
		return nil
	}
	return s
}

// ---------- API ----------

type drawDTO struct {
	Period     string    `json:"period"`
	DrawAt     time.Time `json:"draw_at"`
	Numbers    []int     `json:"numbers"`
	OddCount   int       `json:"odd_count"`
	EvenCount  int       `json:"even_count"`
	BigCount   int       `json:"big_count"`
	SmallCount int       `json:"small_count"`
	OddEven    string    `json:"odd_even"`  // odd / even / tie
	BigSmall   string    `json:"big_small"` // big / small / tie
	Late       bool      `json:"late"`
	DrawnAt    time.Time `json:"drawn_at"`
}

func (s *Server) makeDraw(period string, drawAt, drawnAt time.Time, numbers string, late bool) drawDTO {
	nums := parseNums(numbers)
	st := statsOf(nums, s.cfg.Lottery.Balls)
	return drawDTO{
		Period: period, DrawAt: drawAt, Numbers: nums,
		OddCount: st.Odd, EvenCount: st.Even, BigCount: st.Big, SmallCount: st.Small,
		OddEven: sideResult("odd_even", st), BigSmall: sideResult("big_small", st),
		Late: late, DrawnAt: drawnAt,
	}
}

// handleLotteryInfo 目前期數、截止／開獎時間、賠率與上一期開獎結果
func (s *Server) handleLotteryInfo(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.Lottery.Enabled {
		s.fail(w, errLotteryDisabled)
		return
	}
	now := time.Now()
	p := s.openPeriod(now)
	c := s.cfg.Lottery
	resp := map[string]any{
		"period": p.Period, "draw_at": p.DrawAt.UTC(), "close_at": p.CloseAt.UTC(), "server_time": now.UTC(),
		"open": now.Before(p.CloseAt), "min_bet": c.MinBet, "max_bet": c.MaxBet,
		"balls": c.Balls, "payout_includes_stake": c.PayoutIncludesStake,
		"odds": map[string]json.Number{
			"pick1": formatOdds(odds100(c.OddsPick1)), "pick2": formatOdds(odds100(c.OddsPick2)), "pick3": formatOdds(odds100(c.OddsPick3)),
			"odd_even": formatOdds(odds100(c.OddsOddEven)), "odd_even_tie": formatOdds(odds100(c.OddsOddEvenTie)),
			"big_small": formatOdds(odds100(c.OddsBigSmall)), "big_small_tie": formatOdds(odds100(c.OddsBigSmallTie)),
		},
		"last_draw": nil,
	}
	var (
		period, numbers string
		drawAt, drawnAt time.Time
		late            bool
	)
	err := s.db.QueryRowContext(r.Context(),
		`SELECT period, draw_at, numbers, late, drawn_at FROM lottery_draws ORDER BY period DESC LIMIT 1`).
		Scan(&period, &drawAt, &numbers, &late, &drawnAt)
	if err == nil {
		resp["last_draw"] = s.makeDraw(period, drawAt, drawnAt, numbers, late)
	} else if !errors.Is(err, sql.ErrNoRows) {
		s.internal(w, err)
		return
	}
	s.ok(w, resp)
}

// handleLotteryDraws 開獎紀錄查詢：?period=yyyyMMdd（指定期數）&page=&size=
func (s *Server) handleLotteryDraws(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.Lottery.Enabled {
		s.fail(w, errLotteryDisabled)
		return
	}
	q := r.URL.Query()
	page, size, ok := pageArgs(q.Get("page"), q.Get("size"), 20, 50)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	where, args := "1=1", []any{}
	if p := q.Get("period"); p != "" {
		if _, ok := s.periodFromString(p); !ok || len(p) != 8 {
			s.fail(w, errBadRequest)
			return
		}
		where, args = "period = ?", append(args, p)
	}
	var total int
	if err := s.db.QueryRowContext(r.Context(), `SELECT COUNT(*) FROM lottery_draws WHERE `+where, args...).Scan(&total); err != nil {
		s.internal(w, err)
		return
	}
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT period, draw_at, numbers, late, drawn_at FROM lottery_draws WHERE `+where+
			` ORDER BY period DESC LIMIT ? OFFSET ?`, append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []drawDTO{}
	for rows.Next() {
		var (
			period, numbers string
			drawAt, drawnAt time.Time
			late            bool
		)
		if err := rows.Scan(&period, &drawAt, &numbers, &late, &drawnAt); err != nil {
			s.internal(w, err)
			return
		}
		items = append(items, s.makeDraw(period, drawAt, drawnAt, numbers, late))
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items, "total": total, "page": page, "size": size})
}

func pageArgs(pg, sz string, defSize, maxSize int) (int, int, bool) {
	page, size := 1, defSize
	var err error
	if pg != "" {
		if page, err = strconv.Atoi(pg); err != nil || page < 1 || page > 10000 {
			return 0, 0, false
		}
	}
	if sz != "" {
		if size, err = strconv.Atoi(sz); err != nil || size < 1 || size > maxSize {
			return 0, 0, false
		}
	}
	return page, size, true
}

type betDTO struct {
	ID           int64       `json:"id"`
	Period       string      `json:"period"`
	Type         string      `json:"type"`
	Selection    string      `json:"selection"`
	Amount       string      `json:"amount"`
	Odds         json.Number `json:"odds"`
	Status       int         `json:"status"`
	Payout       string      `json:"payout"`
	PayoutStatus int         `json:"payout_status"`
	CreatedAt    time.Time   `json:"created_at"`
	Cancelable   bool        `json:"cancelable"`
	DrawNumbers  []int       `json:"draw_numbers"`
}

// handlePlaceBet 投注：POST /api/v1/lottery/bets
//
//	{"type":"pick2","numbers":[5,12],"amount":"100"} 或 {"type":"odd_even","side":"odd","amount":"100"}
//	單號可一次選多個號碼：{"type":"pick1","numbers":[5,12,33],"amount":"100"} → 成立 3 張單號注單，每張 100，
//	總額 300 一次下分扣除（全部成功或全部失敗）；之後每張可個別取消。
func (s *Server) handlePlaceBet(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.Lottery.Enabled {
		s.fail(w, errLotteryDisabled)
		return
	}
	ctx, ai := r.Context(), authFrom(r.Context())
	var req struct {
		Type    string `json:"type"`
		Numbers []int  `json:"numbers"`
		Side    string `json:"side"`
		Amount  string `json:"amount"`
	}
	if decodeJSON(w, r, &req) != nil {
		s.fail(w, errBadRequest)
		return
	}
	if e := s.rateLimit(ctx, "rl:lottery:bet:user:"+itoa(ai.UserID), 20, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	c := s.cfg.Lottery

	// 每張注單的選號；單號多選時拆成多張
	var betType string
	var selections []string
	if req.Type == "pick1" && len(req.Numbers) > 1 {
		seen := map[int]bool{}
		for _, x := range req.Numbers {
			t, sel, msg := normalizeBet("pick1", []int{x}, "", c.Balls)
			if msg == "" && seen[x] {
				msg = fmt.Sprintf("號碼必須是 1~%d 且不可重複", c.Balls)
			}
			if msg != "" {
				s.fail(w, apiError{http.StatusBadRequest, CodeLotteryInvalidBet, msg, 0})
				return
			}
			seen[x] = true
			betType = t
			selections = append(selections, sel)
		}
		sort.Strings(selections)
	} else {
		t, sel, msg := normalizeBet(req.Type, req.Numbers, req.Side, c.Balls)
		if msg != "" {
			s.fail(w, apiError{http.StatusBadRequest, CodeLotteryInvalidBet, msg, 0})
			return
		}
		betType, selections = t, []string{sel}
	}

	amt := strings.TrimSpace(req.Amount)
	n, _ := strconv.Atoi(amt)
	if !betAmountRe.MatchString(amt) || n < c.MinBet || n > c.MaxBet {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidAmount, fmt.Sprintf("每注金額需為 %d ~ %d 的整數", c.MinBet, c.MaxBet), 0})
		return
	}
	cents := int64(n) * 100                 // 每張注單金額
	total := cents * int64(len(selections)) // 一次扣除的總額
	var account string
	if err := s.db.QueryRowContext(ctx, `SELECT account FROM users WHERE id = ? AND status = 1`, ai.UserID).Scan(&account); err != nil {
		s.fail(w, errUnauthorized)
		return
	}
	unlock, lerr := s.lockUser(ctx, ai.UserID)
	if lerr != nil {
		s.fail(w, *lerr)
		return
	}
	defer unlock()

	if e := s.checkBalance(ctx, account, total); e != nil {
		s.fail(w, *e)
		return
	}
	now := time.Now()
	p := s.openPeriod(now)
	if !now.Before(p.CloseAt) {
		s.fail(w, errLotteryClosed)
		return
	}
	bg := context.WithoutCancel(ctx)

	// 先在同一個交易中寫入所有注單（扣分處理中）
	tx, err := s.db.BeginTx(bg, nil)
	if err != nil {
		s.internal(w, err)
		return
	}
	bets := make([]betDTO, 0, len(selections))
	for _, sel := range selections {
		odds := s.oddsOf(betType, sel)
		res, err := tx.ExecContext(bg,
			`INSERT INTO lottery_bets (user_id, account, period, bet_type, selection, amount, odds, status, ip)
			 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			ai.UserID, account, p.Period, betType, sel, formatCents(cents), formatCents(odds), betPlacing, s.clientIP(r))
		if err != nil {
			_ = tx.Rollback()
			s.internal(w, err)
			return
		}
		id, _ := res.LastInsertId()
		bets = append(bets, betDTO{ID: id, Period: p.Period, Type: betType, Selection: sel, Amount: formatCents(cents),
			Odds: formatOdds(odds), Status: betActive, Payout: "0", CreatedAt: now.UTC(), Cancelable: true, DrawNumbers: []int{}})
	}
	if err := tx.Commit(); err != nil {
		s.internal(w, err)
		return
	}
	ids := make([]any, len(bets))
	marks := make([]string, len(bets))
	for i, b := range bets {
		ids[i], marks[i] = b.ID, "?"
	}

	// 一次下分扣除總額（交易紀錄的 ref_id 為第一張注單）
	orderID, result, balAfter, err := s.platformTransfer(bg, ai.UserID, account, opWithdraw, total, s.clientIP(r), srcLotteryBet, bets[0].ID, true)
	status := betFailed
	switch {
	case err != nil:
	case result == orderSuccess:
		status = betActive
	case result == orderUnknown:
		status = betUnknown
	}
	if _, uerr := s.db.ExecContext(bg, `UPDATE lottery_bets SET status = ?, bet_order_id = ? WHERE id IN (`+strings.Join(marks, ",")+`)`,
		append([]any{status, nullStr(orderID)}, ids...)...); uerr != nil {
		s.log.Error("lottery bet update", "bets", ids, "err", uerr)
	}
	switch {
	case err != nil:
		s.internal(w, err)
	case status == betActive:
		s.log.Info("lottery bet", "bets", ids, "account", account, "period", p.Period, "type", betType,
			"selections", strings.Join(selections, " "), "amount_each", n, "total", formatCents(total))
		s.ok(w, map[string]any{"bets": bets, "bet": bets[0], "total": formatCents(total), "balance": balAfter})
	case status == betUnknown:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferUnknown, "投注扣分結果確認中，請稍後到「我的投注」查看，請勿重複投注", 0})
	default:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferRejected, "投注扣分失敗，請稍後再試", 0})
	}
}

// handleCancelBet 取消投注（停止投注前），退回投注金額
func (s *Server) handleCancelBet(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.Lottery.Enabled {
		s.fail(w, errLotteryDisabled)
		return
	}
	ctx, ai := r.Context(), authFrom(r.Context())
	betID, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil || betID <= 0 {
		s.fail(w, errBadRequest)
		return
	}
	if e := s.rateLimit(ctx, "rl:lottery:cancel:user:"+itoa(ai.UserID), 20, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	unlock, lerr := s.lockUser(ctx, ai.UserID)
	if lerr != nil {
		s.fail(w, *lerr)
		return
	}
	defer unlock()

	var (
		period, account, amount string
		status                  int
	)
	err = s.db.QueryRowContext(ctx, `SELECT period, account, amount, status FROM lottery_bets WHERE id = ? AND user_id = ?`,
		betID, ai.UserID).Scan(&period, &account, &amount, &status)
	if errors.Is(err, sql.ErrNoRows) {
		s.fail(w, apiError{http.StatusNotFound, CodeNotFound, "找不到此注單", 0})
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	p, ok := s.periodFromString(period)
	if !ok || status != betActive {
		s.fail(w, errLotteryNoCancel)
		return
	}
	if !time.Now().Before(p.CloseAt) {
		s.fail(w, apiError{http.StatusBadRequest, CodeLotteryNotCancel, "本期已停止投注，無法取消", 0})
		return
	}
	cents, ok := balanceCents(amount)
	if !ok || cents <= 0 {
		s.internal(w, fmt.Errorf("bad bet amount %q", amount))
		return
	}
	bg := context.WithoutCancel(ctx)
	res, err := s.db.ExecContext(bg, `UPDATE lottery_bets SET status = ? WHERE id = ? AND status = ?`, betCancelling, betID, betActive)
	if err != nil {
		s.internal(w, err)
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		s.fail(w, errLotteryNoCancel)
		return
	}
	orderID, result, balAfter, err := s.platformTransfer(bg, ai.UserID, account, opDeposit, cents, s.clientIP(r), srcLotteryCancel, betID, true)
	next := betActive // 平台拒絕：注單維持有效
	switch {
	case err != nil:
	case result == orderSuccess:
		next = betCancelled
	case result == orderUnknown:
		next = betUnknown
	}
	if _, uerr := s.db.ExecContext(bg, `UPDATE lottery_bets SET status = ?, refund_order_id = COALESCE(?, refund_order_id) WHERE id = ?`,
		next, nullStr(orderID), betID); uerr != nil {
		s.log.Error("lottery cancel update", "bet", betID, "err", uerr)
	}
	switch {
	case err != nil:
		s.internal(w, err)
	case next == betCancelled:
		s.ok(w, map[string]any{"id": betID, "status": betCancelled, "balance": balAfter})
	case next == betUnknown:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferUnknown, "取消退回結果確認中，請稍後查看餘額與交易紀錄", 0})
	default:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferRejected, "取消失敗，注單仍有效，請稍後再試", 0})
	}
}

// handleMyBets 我的投注：?period=yyyyMMdd&page=&size=
func (s *Server) handleMyBets(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.Lottery.Enabled {
		s.fail(w, errLotteryDisabled)
		return
	}
	ctx, ai := r.Context(), authFrom(r.Context())
	q := r.URL.Query()
	page, size, ok := pageArgs(q.Get("page"), q.Get("size"), 20, 50)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	where, args := "b.user_id = ?", []any{ai.UserID}
	if p := q.Get("period"); p != "" {
		if _, ok := s.periodFromString(p); !ok || len(p) != 8 {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND b.period = ?", append(args, p)
	}
	var total int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM lottery_bets b WHERE `+where, args...).Scan(&total); err != nil {
		s.internal(w, err)
		return
	}
	rows, err := s.db.QueryContext(ctx,
		`SELECT b.id, b.period, b.bet_type, b.selection, b.amount, b.odds, b.status, b.payout, b.payout_status, b.created_at,
		        COALESCE(d.numbers, '')
		   FROM lottery_bets b LEFT JOIN lottery_draws d ON d.period = b.period
		  WHERE `+where+` ORDER BY b.id DESC LIMIT ? OFFSET ?`, append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	now := time.Now()
	items := []betDTO{}
	for rows.Next() {
		var (
			b             betDTO
			numbers, odds string
		)
		if err := rows.Scan(&b.ID, &b.Period, &b.Type, &b.Selection, &b.Amount, &odds, &b.Status, &b.Payout,
			&b.PayoutStatus, &b.CreatedAt, &numbers); err != nil {
			s.internal(w, err)
			return
		}
		if x, ok := balanceCents(odds); ok {
			b.Odds = formatOdds(x)
		} else {
			b.Odds = json.Number("0")
		}
		b.DrawNumbers = []int{}
		if numbers != "" {
			b.DrawNumbers = parseNums(numbers)
		}
		if p, ok := s.periodFromString(b.Period); ok && b.Status == betActive && now.Before(p.CloseAt) {
			b.Cancelable = true
		}
		items = append(items, b)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items, "total": total, "page": page, "size": size})
}
