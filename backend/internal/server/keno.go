package server

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"
)

// Keno 彩票：01~80 每期開出 20 個號碼，期數依台灣時間對齊（預設每 5 分鐘一期），期號 = yyyyMMdd + 當天第幾期（4 碼）。
//
//	start_at ── 投注 bet_sec ── close_at（停止投注、產生號碼）── 開獎動畫 draw_sec ── done_at（結算、派彩）
//
// 玩法（賠率含本金）：
//
//	pick      選號 1~10 星，依中幾個號碼對照賠率表（下注時把該星數的賠率表存進注單）
//	big_small 20 個號碼總和 >810 大、<810 小、=810 和
//	odd_even  單數號碼較多為單、雙數較多為雙、各 10 個為和
//	up_down   01~40 較多為上、41~80 較多為下、各 10 個為和
//	super     超級號：猜第 20 顆（最後開出的號碼），可一次選多個（每個號碼一注）
//
// 開出「和」時押大小／單雙／上下盤算輸。停機：重新啟動後補開停機前已建立的期數並派獎，沒建立的不補。

const (
	kenoBalls = 80
	kenoDraw  = 20
	kenoMid   = kenoDraw * (kenoBalls + 1) / 2 // 總和中位數 810
)

const (
	srcKenoBet = "keno_bet"
	srcKenoWin = "keno_win"
)

var errKenoClosed = apiError{http.StatusBadRequest, CodeKenoClosed, "本期已停止投注，請等下一期", 0}

type kenoRound struct {
	ID                 string
	Start, Close, Done time.Time
}

func (s *Server) kenoRoundAt(t time.Time) kenoRound {
	tw := t.In(twZone)
	mid := time.Date(tw.Year(), tw.Month(), tw.Day(), 0, 0, 0, 0, twZone)
	return s.kenoRoundOf(mid, int(tw.Sub(mid)/(time.Duration(s.cfg.Keno.CycleSec)*time.Second)))
}

func (s *Server) kenoRoundOf(mid time.Time, idx int) kenoRound {
	c := s.cfg.Keno
	start := mid.Add(time.Duration(idx*c.CycleSec) * time.Second)
	closeAt := start.Add(time.Duration(c.BetSec) * time.Second)
	return kenoRound{
		ID:    mid.Format("20060102") + fmt.Sprintf("%04d", idx+1),
		Start: start, Close: closeAt, Done: closeAt.Add(time.Duration(c.DrawSec) * time.Second),
	}
}

func (s *Server) kenoRoundFromID(id string) (kenoRound, bool) {
	if len(id) != 12 {
		return kenoRound{}, false
	}
	mid, err := time.ParseInLocation("20060102", id[:8], twZone)
	n, err2 := strconv.Atoi(id[8:])
	if err != nil || err2 != nil || n < 1 || n > 86400/s.cfg.Keno.CycleSec {
		return kenoRound{}, false
	}
	return s.kenoRoundOf(mid, n-1), true
}

// kenoDrawNumbers 以密碼學亂數從 01~80 依序開出 20 個不重複號碼（保留開出順序，最後一個為超級號）
func kenoDrawNumbers() []int {
	pool := make([]int, kenoBalls)
	for i := range pool {
		pool[i] = i + 1
	}
	for i := 0; i < kenoDraw; i++ {
		k := i + randIntn(kenoBalls-i)
		pool[i], pool[k] = pool[k], pool[i]
	}
	return append([]int(nil), pool[:kenoDraw]...)
}

type kenoStats struct {
	Sum      int    `json:"sum"`
	BigSmall string `json:"big_small"` // big / small / tie
	Odd      int    `json:"odd"`
	Even     int    `json:"even"`
	OddEven  string `json:"odd_even"` // odd / even / tie
	Up       int    `json:"up"`
	Down     int    `json:"down"`
	UpDown   string `json:"up_down"` // up / down / tie
	Super    int    `json:"super"`
}

func kenoStatsOf(nums []int64) kenoStats {
	var st kenoStats
	for _, n := range nums {
		st.Sum += int(n)
		if n%2 == 1 {
			st.Odd++
		} else {
			st.Even++
		}
		if n <= kenoBalls/2 {
			st.Up++
		} else {
			st.Down++
		}
	}
	pick := func(a, b int, x, y string) string {
		switch {
		case a > b:
			return x
		case b > a:
			return y
		}
		return "tie"
	}
	st.BigSmall = pick(st.Sum, kenoMid, "big", "small")
	st.OddEven = pick(st.Odd, st.Even, "odd", "even")
	st.UpDown = pick(st.Up, st.Down, "up", "down")
	if len(nums) > 0 {
		st.Super = int(nums[len(nums)-1])
	}
	return st
}

// parsePaytable "5:500,4:25,3:3" → 中幾個 → 倍數 x100
func parsePaytable(s string) map[int]int64 {
	out := map[int]int64{}
	for _, p := range strings.Split(s, ",") {
		h, m, ok := strings.Cut(strings.TrimSpace(p), ":")
		if !ok {
			continue
		}
		hits, err1 := strconv.Atoi(h)
		mult, ok2 := balanceCents(m)
		if err1 == nil && ok2 {
			out[hits] = mult
		}
	}
	return out
}

func (s *Server) kenoPaytableString(spots int) (string, int64) {
	row := s.cfg.Keno.Paytable[spots]
	hits := make([]int, 0, len(row))
	for h := range row {
		hits = append(hits, h)
	}
	sort.Sort(sort.Reverse(sort.IntSlice(hits)))
	parts := make([]string, len(hits))
	var top int64
	for i, h := range hits {
		x := odds100(row[h])
		parts[i] = fmt.Sprintf("%d:%s", h, formatOdds(x))
		if x > top {
			top = x
		}
	}
	return strings.Join(parts, ","), top
}

// evalKenoBet 回傳 (結果 betWon/betLost, 倍數 x100, 選號中幾個)
func evalKenoBet(betType, selection, paytable string, nums []int64, sideOdds100 int64) (int, int64, int) {
	st := kenoStatsOf(nums)
	switch betType {
	case "pick":
		drawn := map[int64]bool{}
		for _, n := range nums {
			drawn[n] = true
		}
		hits := 0
		for _, n := range parseInts(selection) {
			if drawn[n] {
				hits++
			}
		}
		if m, ok := parsePaytable(paytable)[hits]; ok && m > 0 {
			return betWon, m, hits
		}
		return betLost, 0, hits
	case "big_small":
		if st.BigSmall == selection {
			return betWon, sideOdds100, 0
		}
	case "odd_even":
		if st.OddEven == selection {
			return betWon, sideOdds100, 0
		}
	case "up_down":
		if st.UpDown == selection {
			return betWon, sideOdds100, 0
		}
	case "super":
		if n, err := strconv.Atoi(selection); err == nil && n == st.Super {
			return betWon, sideOdds100, 0
		}
	}
	return betLost, 0, 0
}

// ---------- 排程 ----------

// StartKeno 啟動 Keno 排程（每秒檢查；啟動時補開停機前未完成的期數）
func (s *Server) StartKeno(ctx context.Context) {
	if !s.cfg.Keno.Enabled {
		return
	}
	go func() {
		t := time.NewTicker(time.Second)
		defer t.Stop()
		for {
			s.kenoTick(ctx)
			select {
			case <-ctx.Done():
				return
			case <-t.C:
			}
		}
	}()
}

func (s *Server) kenoTick(ctx context.Context) {
	defer func() {
		if v := recover(); v != nil {
			s.log.Error("keno tick panic", "err", v)
		}
	}()
	lockKey := s.key("lock", "keno", "tick")
	token := fmt.Sprintf("%08x%08x", randUint32(), randUint32())
	got, err := s.rdb.SetNX(ctx, lockKey, token, time.Minute).Result()
	if err != nil || !got {
		return
	}
	defer unlockScript.Run(context.Background(), s.rdb, []string{lockKey}, token)

	now := time.Now()
	if cur := s.kenoRoundAt(now); now.Before(cur.Close) {
		if err := s.ensureKenoRound(ctx, cur); err != nil {
			s.log.Error("keno create round", "err", err)
		}
	}
	if err := s.drawKeno(ctx, now); err != nil {
		s.log.Error("keno draw", "err", err)
	}
	if err := s.settleKeno(ctx, now); err != nil {
		s.log.Error("keno settle", "err", err)
	}
	if err := s.payPendingBets(ctx, "keno_bets", srcKenoWin, ""); err != nil {
		s.log.Error("keno payout", "err", err)
	}
}

func (s *Server) ensureKenoRound(ctx context.Context, r kenoRound) error {
	_, err := s.db.ExecContext(ctx,
		`INSERT IGNORE INTO keno_rounds (round_id, start_at, close_at, done_at) VALUES (?, ?, ?, ?)`,
		r.ID, r.Start.UTC(), r.Close.UTC(), r.Done.UTC())
	return err
}

func (s *Server) drawKeno(ctx context.Context, now time.Time) error {
	rows, err := s.db.QueryContext(ctx,
		`SELECT round_id, close_at FROM keno_rounds WHERE status = ? AND close_at <= ? ORDER BY round_id LIMIT 100`,
		roundBetting, now.UTC())
	if err != nil {
		return err
	}
	type pending struct {
		id      string
		closeAt time.Time
	}
	var list []pending
	for rows.Next() {
		var p pending
		if err := rows.Scan(&p.id, &p.closeAt); err != nil {
			rows.Close()
			return err
		}
		list = append(list, p)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	for _, p := range list {
		nums := kenoDrawNumbers()
		late := now.Sub(p.closeAt) > 10*time.Second // 停止投注後太久才開 = 服務中斷後補開
		res, err := s.db.ExecContext(ctx,
			`UPDATE keno_rounds SET status = ?, numbers = ?, late = ?, drawn_at = UTC_TIMESTAMP(3) WHERE round_id = ? AND status = ?`,
			roundDrawn, joinInts(nums), late, p.id, roundBetting)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n > 0 {
			s.log.Info("keno drawn", "round", p.id, "numbers", joinInts(nums), "late", late)
		}
	}
	return nil
}

func (s *Server) settleKeno(ctx context.Context, now time.Time) error {
	rows, err := s.db.QueryContext(ctx,
		`SELECT b.id, b.bet_type, b.selection, b.amount, b.odds, COALESCE(b.paytable, ''), r.numbers
		   FROM keno_bets b JOIN keno_rounds r ON r.round_id = b.round_id
		  WHERE b.status = ? AND r.status >= ? AND r.done_at <= ? ORDER BY b.id LIMIT 1000`,
		betActive, roundDrawn, now.UTC())
	if err != nil {
		return err
	}
	type row struct {
		id                                               int64
		betType, selection, amount, odds, paytable, nums string
	}
	var list []row
	for rows.Next() {
		var r row
		if err := rows.Scan(&r.id, &r.betType, &r.selection, &r.amount, &r.odds, &r.paytable, &r.nums); err != nil {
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
		amount, ok1 := balanceCents(r.amount)
		odds, ok2 := balanceCents(r.odds)
		if !ok1 || !ok2 {
			s.log.Error("keno settle: bad bet", "bet", r.id)
			continue
		}
		result, mult, hits := evalKenoBet(r.betType, r.selection, r.paytable, parseInts(r.nums), odds)
		pay := amount * mult / 100
		ps := payNone
		if pay > 0 {
			ps = payPending
		}
		var hitsVal any
		if r.betType == "pick" {
			hitsVal = hits
		}
		if _, err := s.db.ExecContext(ctx,
			`UPDATE keno_bets SET status = ?, payout = ?, payout_status = ?, hits = ?, settled_at = UTC_TIMESTAMP(3) WHERE id = ? AND status = ?`,
			result, formatCents(pay), ps, hitsVal, r.id, betActive); err != nil {
			return err
		}
	}
	_, err = s.db.ExecContext(ctx,
		`UPDATE keno_rounds r SET r.status = ?, r.settled_at = UTC_TIMESTAMP(3)
		  WHERE r.status = ? AND r.done_at <= ?
		    AND NOT EXISTS (SELECT 1 FROM keno_bets b WHERE b.round_id = r.round_id AND b.status IN (?, ?))`,
		roundSettled, roundDrawn, now.UTC(), betPlacing, betActive)
	return err
}

// ---------- API ----------

type kenoRoundDTO struct {
	RoundID string    `json:"round_id"`
	StartAt time.Time `json:"start_at"`
	CloseAt time.Time `json:"close_at"`
	DoneAt  time.Time `json:"done_at"`
	Status  int       `json:"status"`
	// 停止投注後才公開（依開出順序）
	Numbers []int64    `json:"numbers"`
	Stats   *kenoStats `json:"stats"`
	Late    bool       `json:"late"`
}

const kenoRoundCols = `round_id, start_at, close_at, done_at, status, COALESCE(numbers, ''), late`

func scanKenoRound(sc interface{ Scan(...any) error }, now time.Time) (kenoRoundDTO, error) {
	var (
		d    kenoRoundDTO
		nums string
	)
	err := sc.Scan(&d.RoundID, &d.StartAt, &d.CloseAt, &d.DoneAt, &d.Status, &nums, &d.Late)
	d.Numbers = []int64{}
	if err == nil && d.Status >= roundDrawn && !now.Before(d.CloseAt) && nums != "" {
		d.Numbers = parseInts(nums)
		st := kenoStatsOf(d.Numbers)
		d.Stats = &st
	}
	return d, err
}

func (s *Server) kenoEnabled(w http.ResponseWriter) bool {
	if !s.cfg.Keno.Enabled {
		s.fail(w, apiError{http.StatusNotFound, CodeNotFound, "Keno 目前未開放", 0})
		return false
	}
	return true
}

func (s *Server) handleKenoInfo(w http.ResponseWriter, r *http.Request) {
	if !s.kenoEnabled(w) {
		return
	}
	ctx := r.Context()
	now := time.Now()
	c := s.cfg.Keno
	cur := s.kenoRoundAt(now)
	if now.Before(cur.Close) {
		if err := s.ensureKenoRound(ctx, cur); err != nil {
			s.internal(w, err)
			return
		}
	}
	paytable := map[string]map[string]json.Number{}
	for spots, row := range c.Paytable {
		m := map[string]json.Number{}
		for h, v := range row {
			m[strconv.Itoa(h)] = formatOdds(odds100(v))
		}
		paytable[strconv.Itoa(spots)] = m
	}
	f := func(v float64) json.Number { return formatOdds(odds100(v)) }
	resp := map[string]any{
		"server_time": now.UTC(), "cycle_sec": c.CycleSec, "bet_sec": c.BetSec, "draw_sec": c.DrawSec,
		"min_bet": c.MinBet, "max_bet": c.MaxBet, "paytable": paytable,
		"odds": map[string]json.Number{
			"big_small": f(c.OddsBigSmall), "sum_tie": f(c.OddsSumTie), "odd_even": f(c.OddsOddEven), "odd_even_tie": f(c.OddsOddEvenTie),
			"up_down": f(c.OddsUpDown), "up_down_tie": f(c.OddsUpDownTie), "super": f(c.OddsSuper),
		},
		"current": nil, "last": nil,
		"next_start_at": cur.Start.Add(time.Duration(c.CycleSec) * time.Second).UTC(),
	}
	if d, err := scanKenoRound(s.db.QueryRowContext(ctx, `SELECT `+kenoRoundCols+` FROM keno_rounds WHERE round_id = ?`, cur.ID), now); err == nil {
		resp["current"] = d
	} else if !errors.Is(err, sql.ErrNoRows) {
		s.internal(w, err)
		return
	}
	if d, err := scanKenoRound(s.db.QueryRowContext(ctx,
		`SELECT `+kenoRoundCols+` FROM keno_rounds WHERE status >= ? AND done_at <= ? AND round_id <> ? ORDER BY round_id DESC LIMIT 1`,
		roundDrawn, now.UTC(), cur.ID), now); err == nil {
		resp["last"] = d
	} else if !errors.Is(err, sql.ErrNoRows) {
		s.internal(w, err)
		return
	}
	s.ok(w, resp)
}

// handleKenoRounds 開獎紀錄：?date=yyyy-MM-dd&round_id=&page=&size=（只列出動畫已結束的期數）
func (s *Server) handleKenoRounds(w http.ResponseWriter, r *http.Request) {
	if !s.kenoEnabled(w) {
		return
	}
	q := r.URL.Query()
	page, size, ok := pageArgs(q.Get("page"), q.Get("size"), 20, 50)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	now := time.Now()
	where, args := "status >= ? AND done_at <= ?", []any{roundDrawn, now.UTC()}
	if id := q.Get("round_id"); id != "" {
		if _, ok := s.kenoRoundFromID(id); !ok {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "期號格式錯誤（例如 202612020001）", 0})
			return
		}
		where, args = where+" AND round_id = ?", append(args, id)
	}
	if d := q.Get("date"); d != "" {
		day, err := time.ParseInLocation("2006-01-02", d, twZone)
		if err != nil {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND round_id LIKE ?", append(args, day.Format("20060102")+"%")
	}
	var total int
	if err := s.db.QueryRowContext(r.Context(), `SELECT COUNT(*) FROM keno_rounds WHERE `+where, args...).Scan(&total); err != nil {
		s.internal(w, err)
		return
	}
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT `+kenoRoundCols+` FROM keno_rounds WHERE `+where+` ORDER BY round_id DESC LIMIT ? OFFSET ?`,
		append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []kenoRoundDTO{}
	for rows.Next() {
		d, err := scanKenoRound(rows, now)
		if err != nil {
			s.internal(w, err)
			return
		}
		items = append(items, d)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items, "total": total, "page": page, "size": size})
}

type kenoBetDTO struct {
	ID           int64       `json:"id"`
	RoundID      string      `json:"round_id"`
	Type         string      `json:"type"`
	Selection    string      `json:"selection"`
	Amount       string      `json:"amount"`
	Odds         json.Number `json:"odds"`
	Paytable     string      `json:"paytable"`
	Hits         *int        `json:"hits"`
	Status       int         `json:"status"`
	Payout       string      `json:"payout"`
	PayoutStatus int         `json:"payout_status"`
	CreatedAt    time.Time   `json:"created_at"`
	Numbers      []int64     `json:"numbers"` // 該期開獎號碼（開獎後才有）
}

// handlePlaceKenoBet 投注：
//
//	{"type":"pick","numbers":[5,12,33],"amount":"100"}     選號 1~10 星（一注）
//	{"type":"super","numbers":[7,66],"amount":"100"}        超級號，可多選（每個號碼一注）
//	{"type":"big_small","side":"big","amount":"100"}        side：big/small/tie、odd/even/tie、up/down/tie
func (s *Server) handlePlaceKenoBet(w http.ResponseWriter, r *http.Request) {
	if !s.kenoEnabled(w) {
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
	if e := s.rateLimit(ctx, "rl:keno:bet:user:"+itoa(ai.UserID), 30, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	bad := func(msg string) { s.fail(w, apiError{http.StatusBadRequest, CodeKenoInvalidBet, msg, 0}) }
	c := s.cfg.Keno
	seen := map[int]bool{}
	for _, n := range req.Numbers {
		if n < 1 || n > kenoBalls || seen[n] {
			bad("號碼必須是 01~80 且不可重複")
			return
		}
		seen[n] = true
	}
	sorted := append([]int(nil), req.Numbers...)
	sort.Ints(sorted)

	type pend struct {
		sel, paytable string
		odds          int64
	}
	var bets []pend
	side := func(a, b string, odds, tieOdds float64) bool {
		switch req.Side {
		case a, b:
			bets = []pend{{sel: req.Side, odds: odds100(odds)}}
		case "tie":
			bets = []pend{{sel: "tie", odds: odds100(tieOdds)}}
		default:
			return false
		}
		return true
	}
	switch req.Type {
	case "pick":
		if len(sorted) < 1 || len(sorted) > 10 {
			bad("選號玩法請選 1~10 個號碼")
			return
		}
		pt, top := s.kenoPaytableString(len(sorted))
		bets = []pend{{sel: joinNums(sorted), paytable: pt, odds: top}}
	case "super":
		if len(sorted) < 1 {
			bad("請至少選 1 個超級號")
			return
		}
		for _, n := range sorted {
			bets = append(bets, pend{sel: fmt.Sprintf("%02d", n), odds: odds100(c.OddsSuper)})
		}
	case "big_small":
		if !side("big", "small", c.OddsBigSmall, c.OddsSumTie) {
			bad("請選擇大、小或和")
			return
		}
	case "odd_even":
		if !side("odd", "even", c.OddsOddEven, c.OddsOddEvenTie) {
			bad("請選擇單、雙或和")
			return
		}
	case "up_down":
		if !side("up", "down", c.OddsUpDown, c.OddsUpDownTie) {
			bad("請選擇上、下或和")
			return
		}
	default:
		bad("投注類型錯誤")
		return
	}
	amt := strings.TrimSpace(req.Amount)
	n, _ := strconv.Atoi(amt)
	if !betAmountRe.MatchString(amt) || n < c.MinBet || n > c.MaxBet {
		s.fail(w, apiError{http.StatusBadRequest, CodeInvalidAmount, fmt.Sprintf("每注金額需為 %d ~ %d 的整數", c.MinBet, c.MaxBet), 0})
		return
	}
	cents := int64(n) * 100
	total := cents * int64(len(bets))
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
	round := s.kenoRoundAt(now)
	if !now.Before(round.Close) {
		s.fail(w, errKenoClosed)
		return
	}
	bg := context.WithoutCancel(ctx)
	if err := s.ensureKenoRound(bg, round); err != nil {
		s.internal(w, err)
		return
	}
	tx, err := s.db.BeginTx(bg, nil)
	if err != nil {
		s.internal(w, err)
		return
	}
	var status int
	var closeAt time.Time
	if err := tx.QueryRowContext(bg, `SELECT status, close_at FROM keno_rounds WHERE round_id = ? FOR UPDATE`, round.ID).Scan(&status, &closeAt); err != nil {
		_ = tx.Rollback()
		s.internal(w, err)
		return
	}
	if status != roundBetting || !time.Now().Before(closeAt) {
		_ = tx.Rollback()
		s.fail(w, errKenoClosed)
		return
	}
	out := make([]kenoBetDTO, 0, len(bets))
	for _, b := range bets {
		res, err := tx.ExecContext(bg,
			`INSERT INTO keno_bets (user_id, account, round_id, bet_type, selection, amount, odds, paytable, status, ip)
			 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			ai.UserID, account, round.ID, req.Type, b.sel, formatCents(cents), formatCents(b.odds), nullStr(b.paytable), betPlacing, s.clientIP(r))
		if err != nil {
			_ = tx.Rollback()
			s.internal(w, err)
			return
		}
		id, _ := res.LastInsertId()
		out = append(out, kenoBetDTO{ID: id, RoundID: round.ID, Type: req.Type, Selection: b.sel, Amount: formatCents(cents),
			Odds: formatOdds(b.odds), Paytable: b.paytable, Status: betActive, Payout: "0", CreatedAt: now.UTC(), Numbers: []int64{}})
	}
	if err := tx.Commit(); err != nil {
		s.internal(w, err)
		return
	}
	ids := make([]any, len(out))
	marks := make([]string, len(out))
	for i, b := range out {
		ids[i], marks[i] = b.ID, "?"
	}
	orderID, result, balAfter, err := s.platformTransfer(bg, ai.UserID, account, opWithdraw, total, s.clientIP(r), srcKenoBet, out[0].ID, true)
	st := betFailed
	switch {
	case err != nil:
	case result == orderSuccess:
		st = betActive
	case result == orderUnknown:
		st = betUnknown
	}
	if _, uerr := s.db.ExecContext(bg, `UPDATE keno_bets SET status = ?, bet_order_id = ? WHERE id IN (`+strings.Join(marks, ",")+`)`,
		append([]any{st, nullStr(orderID)}, ids...)...); uerr != nil {
		s.log.Error("keno bet update", "bets", ids, "err", uerr)
	}
	switch {
	case err != nil:
		s.internal(w, err)
	case st == betActive:
		s.log.Info("keno bet", "bets", ids, "account", account, "round", round.ID, "type", req.Type, "amount_each", n)
		s.ok(w, map[string]any{"bets": out, "total": formatCents(total), "balance": balAfter})
	case st == betUnknown:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferUnknown, "投注扣分結果確認中，請稍後到投注紀錄查看，請勿重複投注", 0})
	default:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferRejected, "投注扣分失敗，請稍後再試", 0})
	}
}

// handleKenoBets 我的投注紀錄：?round_id=&date=yyyy-MM-dd&type=&status=pending|won|lost&page=&size=
func (s *Server) handleKenoBets(w http.ResponseWriter, r *http.Request) {
	if !s.kenoEnabled(w) {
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
	if id := q.Get("round_id"); id != "" {
		if _, ok := s.kenoRoundFromID(id); !ok {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "期號格式錯誤（例如 202612020001）", 0})
			return
		}
		where, args = where+" AND b.round_id = ?", append(args, id)
	}
	if d := q.Get("date"); d != "" {
		day, err := time.ParseInLocation("2006-01-02", d, twZone)
		if err != nil {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND b.round_id LIKE ?", append(args, day.Format("20060102")+"%")
	}
	if t := q.Get("type"); t != "" {
		switch t {
		case "pick", "super", "big_small", "odd_even", "up_down":
			where, args = where+" AND b.bet_type = ?", append(args, t)
		default:
			s.fail(w, errBadRequest)
			return
		}
	}
	switch q.Get("status") {
	case "":
	case "pending":
		where += " AND b.status IN (0, 1)"
	case "won":
		where += " AND b.status = 5"
	case "lost":
		where += " AND b.status = 4"
	default:
		s.fail(w, errBadRequest)
		return
	}
	var total int
	var sumBet, sumPay string
	if err := s.db.QueryRowContext(ctx,
		`SELECT COUNT(*), COALESCE(SUM(CASE WHEN b.status IN (1, 4, 5) THEN b.amount END), 0), COALESCE(SUM(CASE WHEN b.status = 5 THEN b.payout END), 0)
		   FROM keno_bets b WHERE `+where, args...).Scan(&total, &sumBet, &sumPay); err != nil {
		s.internal(w, err)
		return
	}
	now := time.Now()
	rows, err := s.db.QueryContext(ctx,
		`SELECT b.id, b.round_id, b.bet_type, b.selection, b.amount, b.odds, COALESCE(b.paytable, ''), b.hits, b.status, b.payout,
		        b.payout_status, b.created_at, COALESCE(r.numbers, ''), r.close_at, COALESCE(r.status, 0)
		   FROM keno_bets b LEFT JOIN keno_rounds r ON r.round_id = b.round_id
		  WHERE `+where+` ORDER BY b.id DESC LIMIT ? OFFSET ?`, append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []kenoBetDTO{}
	for rows.Next() {
		var (
			b           kenoBetDTO
			odds, nums  string
			hits        sql.NullInt64
			closeAt     sql.NullTime
			roundStatus int
		)
		if err := rows.Scan(&b.ID, &b.RoundID, &b.Type, &b.Selection, &b.Amount, &odds, &b.Paytable, &hits, &b.Status, &b.Payout,
			&b.PayoutStatus, &b.CreatedAt, &nums, &closeAt, &roundStatus); err != nil {
			s.internal(w, err)
			return
		}
		b.Odds = json.Number("0")
		if x, ok := balanceCents(odds); ok {
			b.Odds = formatOdds(x)
		}
		if hits.Valid {
			h := int(hits.Int64)
			b.Hits = &h
		}
		b.Numbers = []int64{}
		if roundStatus >= roundDrawn && closeAt.Valid && !now.Before(closeAt.Time) && nums != "" {
			b.Numbers = parseInts(nums)
		}
		items = append(items, b)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items, "total": total, "page": page, "size": size, "sum_bet": sumBet, "sum_payout": sumPay})
}
