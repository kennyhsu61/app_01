package server

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"math/big"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// 競速賽車：8 台車，每場 cycle_sec 秒（預設 180），場次依台灣時間對齊，Round ID = yyyyMMdd + 當天第幾場（4 碼）。
//
//	start_at ── 投注 bet_sec ── close_at（停止投注、伺服器決定名次）── 準備 prep_sec ── race_at（起跑，之後才公開結果）
//	         ── 競賽 race_sec ── finish_at（結算、派彩）── 結果畫面 ── 下一場 start_at
//
// 玩法（賠率含本金：派彩 = 金額 x 賠率）：
//
//	win    獨贏：猜第 1 名，可一次選多台（每台一注）
//	exacta 連贏：猜第 1 名-第 2 名，順序須正確
//
// 金流同彩票：投注下分（race_bet）、中獎上分（race_win），結果不明一律「待確認」不自動重送。
// 停機：重新啟動後，停機前已建立的場次會補決定名次並結算派彩（late=1）；停機期間沒有建立的場次不補。

const raceCars = 8

const (
	srcRaceBet = "race_bet"
	srcRaceWin = "race_win"
)

// race_rounds.status
const (
	roundBetting = 0
	roundDrawn   = 1
	roundSettled = 2
)

type raceTrack struct {
	Name    string `json:"name"`
	LengthM int    `json:"length_m"`
	baseMs  int64
}

// 賽道：名稱、長度、冠軍大約完賽時間
var raceTracks = map[int]raceTrack{
	1: {"城市賽道", 2400, 62000},
	2: {"沙漠賽道", 2800, 68000},
	3: {"夜間賽道", 2200, 58000},
}

var (
	errRaceDisabled = apiError{http.StatusNotFound, CodeNotFound, "賽車目前未開放", 0}
	errRaceClosed   = apiError{http.StatusBadRequest, CodeRaceClosed, "本場已停止投注，請等下一場", 0}
)

type raceRound struct {
	ID                         string
	Start, Close, Race, Finish time.Time
}

// raceRoundAt t 所在的那一場
func (s *Server) raceRoundAt(t time.Time) raceRound {
	tw := t.In(twZone)
	mid := time.Date(tw.Year(), tw.Month(), tw.Day(), 0, 0, 0, 0, twZone)
	return s.raceRoundOf(mid, int(tw.Sub(mid)/(time.Duration(s.cfg.Race.CycleSec)*time.Second)))
}

func (s *Server) raceRoundOf(mid time.Time, idx int) raceRound {
	c := s.cfg.Race
	start := mid.Add(time.Duration(idx*c.CycleSec) * time.Second)
	closeAt := start.Add(time.Duration(c.BetSec) * time.Second)
	raceAt := closeAt.Add(time.Duration(c.PrepSec) * time.Second)
	return raceRound{
		ID:    mid.Format("20060102") + fmt.Sprintf("%04d", idx+1),
		Start: start, Close: closeAt, Race: raceAt, Finish: raceAt.Add(time.Duration(c.RaceSec) * time.Second),
	}
}

func (s *Server) raceRoundFromID(id string) (raceRound, bool) {
	if len(id) != 12 {
		return raceRound{}, false
	}
	mid, err := time.ParseInLocation("20060102", id[:8], twZone)
	n, err2 := strconv.Atoi(id[8:])
	if err != nil || err2 != nil || n < 1 || n > 86400/s.cfg.Race.CycleSec {
		return raceRound{}, false
	}
	return s.raceRoundOf(mid, n-1), true
}

func randUint32() uint32 {
	var b [4]byte
	_, _ = rand.Read(b[:])
	return binary.BigEndian.Uint32(b[:])
}

func randIntn(n int) int {
	v, err := rand.Int(rand.Reader, big.NewInt(int64(n)))
	if err != nil {
		panic(err) // 系統亂數源失效，不可繼續開獎
	}
	return int(v.Int64())
}

// raceResult 以密碼學亂數決定 1~8 名的車號，並產生依名次遞增的完賽時間（毫秒）
func raceResult(track int) ([]int, []int64) {
	order := make([]int, raceCars)
	for i := range order {
		order[i] = i + 1
	}
	for i := raceCars - 1; i > 0; i-- {
		j := randIntn(i + 1)
		order[i], order[j] = order[j], order[i]
	}
	base := raceTracks[track].baseMs
	if base == 0 {
		base = 62000
	}
	times := make([]int64, raceCars)
	t := base - 1500 + int64(randIntn(3000))
	for i := range times {
		times[i] = t
		t += 30 + int64(randIntn(870)) // 與前一名差 0.03 ~ 0.9 秒
	}
	return order, times
}

func joinInts[T int | int64](v []T) string {
	parts := make([]string, len(v))
	for i, x := range v {
		parts[i] = strconv.FormatInt(int64(x), 10)
	}
	return strings.Join(parts, ",")
}

func parseInts(s string) []int64 {
	var out []int64
	for _, p := range strings.Split(s, ",") {
		if n, err := strconv.ParseInt(strings.TrimSpace(p), 10, 64); err == nil {
			out = append(out, n)
		}
	}
	return out
}

// evalRaceBet 判定：betWon / betLost
func evalRaceBet(betType, selection string, order []int64) int {
	if len(order) < 2 {
		return betLost
	}
	switch betType {
	case "win":
		if selection == strconv.FormatInt(order[0], 10) {
			return betWon
		}
	case "exacta":
		if selection == fmt.Sprintf("%d-%d", order[0], order[1]) {
			return betWon
		}
	}
	return betLost
}

// ---------- 排程 ----------

// StartRace 啟動賽車排程（每秒檢查一次；啟動時會補開停機前未完成的場次）
func (s *Server) StartRace(ctx context.Context) {
	if !s.cfg.Race.Enabled {
		return
	}
	go func() {
		t := time.NewTicker(time.Second)
		defer t.Stop()
		for {
			s.raceTick(ctx)
			select {
			case <-ctx.Done():
				return
			case <-t.C:
			}
		}
	}()
}

func (s *Server) raceTick(ctx context.Context) {
	defer func() {
		if v := recover(); v != nil {
			s.log.Error("race tick panic", "err", v)
		}
	}()
	lockKey := s.key("lock", "race", "tick")
	token := fmt.Sprintf("%08x%08x", randUint32(), randUint32())
	got, err := s.rdb.SetNX(ctx, lockKey, token, time.Minute).Result()
	if err != nil || !got {
		return
	}
	defer unlockScript.Run(context.Background(), s.rdb, []string{lockKey}, token)

	now := time.Now()
	if cur := s.raceRoundAt(now); now.Before(cur.Close) {
		if err := s.ensureRound(ctx, cur); err != nil {
			s.log.Error("race create round", "err", err)
		}
	}
	if err := s.drawRounds(ctx, now); err != nil {
		s.log.Error("race draw", "err", err)
	}
	if err := s.settleRace(ctx, now); err != nil {
		s.log.Error("race settle", "err", err)
	}
	if err := s.payPendingBets(ctx, "race_bets", srcRaceWin, ""); err != nil {
		s.log.Error("race payout", "err", err)
	}
}

// ensureRound 建立場次（賽道隨機）；已存在則不變
func (s *Server) ensureRound(ctx context.Context, r raceRound) error {
	_, err := s.db.ExecContext(ctx,
		`INSERT IGNORE INTO race_rounds (round_id, start_at, close_at, race_at, finish_at, track, seed)
		 VALUES (?, ?, ?, ?, ?, ?, ?)`,
		r.ID, r.Start.UTC(), r.Close.UTC(), r.Race.UTC(), r.Finish.UTC(), 1+randIntn(len(raceTracks)), randUint32())
	return err
}

// drawRounds 停止投注的場次決定名次（含停機前未完成的場次）
func (s *Server) drawRounds(ctx context.Context, now time.Time) error {
	rows, err := s.db.QueryContext(ctx,
		`SELECT round_id, track, race_at FROM race_rounds WHERE status = ? AND close_at <= ? ORDER BY round_id LIMIT 100`,
		roundBetting, now.UTC())
	if err != nil {
		return err
	}
	type pending struct {
		id     string
		track  int
		raceAt time.Time
	}
	var list []pending
	for rows.Next() {
		var p pending
		if err := rows.Scan(&p.id, &p.track, &p.raceAt); err != nil {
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
		order, times := raceResult(p.track)
		late := now.After(p.raceAt) // 起跑時還沒決定名次 = 服務中斷後補開
		res, err := s.db.ExecContext(ctx,
			`UPDATE race_rounds SET status = ?, result = ?, finish_ms = ?, late = ?, drawn_at = UTC_TIMESTAMP(3)
			  WHERE round_id = ? AND status = ?`,
			roundDrawn, joinInts(order), joinInts(times), late, p.id, roundBetting)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n > 0 {
			s.log.Info("race drawn", "round", p.id, "result", joinInts(order), "late", late)
		}
	}
	return nil
}

// settleRace 比賽結束的場次結算注單（扣分較晚完成的注單也會在之後補結算）
func (s *Server) settleRace(ctx context.Context, now time.Time) error {
	rows, err := s.db.QueryContext(ctx,
		`SELECT b.id, b.bet_type, b.selection, b.amount, b.odds, r.result
		   FROM race_bets b JOIN race_rounds r ON r.round_id = b.round_id
		  WHERE b.status = ? AND r.status >= ? AND r.finish_at <= ? ORDER BY b.id LIMIT 1000`,
		betActive, roundDrawn, now.UTC())
	if err != nil {
		return err
	}
	type row struct {
		id                                      int64
		betType, selection, amount, odds, order string
	}
	var list []row
	for rows.Next() {
		var r row
		if err := rows.Scan(&r.id, &r.betType, &r.selection, &r.amount, &r.odds, &r.order); err != nil {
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
			s.log.Error("race settle: bad bet", "bet", r.id)
			continue
		}
		result := evalRaceBet(r.betType, r.selection, parseInts(r.order))
		pay := payoutCents(result, amount, odds, true)
		ps := payNone
		if pay > 0 {
			ps = payPending
		}
		if _, err := s.db.ExecContext(ctx,
			`UPDATE race_bets SET status = ?, payout = ?, payout_status = ?, settled_at = UTC_TIMESTAMP(3) WHERE id = ? AND status = ?`,
			result, formatCents(pay), ps, r.id, betActive); err != nil {
			return err
		}
	}
	// 比賽結束且沒有待結算注單的場次標記為已結算
	_, err = s.db.ExecContext(ctx,
		`UPDATE race_rounds r SET r.status = ?, r.settled_at = UTC_TIMESTAMP(3)
		  WHERE r.status = ? AND r.finish_at <= ?
		    AND NOT EXISTS (SELECT 1 FROM race_bets b WHERE b.round_id = r.round_id AND b.status IN (?, ?))`,
		roundSettled, roundDrawn, now.UTC(), betPlacing, betActive)
	return err
}

// ---------- API ----------

type roundDTO struct {
	RoundID  string    `json:"round_id"`
	StartAt  time.Time `json:"start_at"`
	CloseAt  time.Time `json:"close_at"`
	RaceAt   time.Time `json:"race_at"`
	FinishAt time.Time `json:"finish_at"`
	Track    int       `json:"track"`
	Seed     uint32    `json:"seed"`
	Status   int       `json:"status"`
	// 起跑後才公開
	Result   []int64 `json:"result"`
	FinishMs []int64 `json:"finish_ms"`
	Late     bool    `json:"late"`
}

const roundCols = `round_id, start_at, close_at, race_at, finish_at, track, seed, status, COALESCE(result, ''), COALESCE(finish_ms, ''), late`

func scanRound(sc interface{ Scan(...any) error }, now time.Time) (roundDTO, error) {
	var (
		d              roundDTO
		result, timesS string
	)
	err := sc.Scan(&d.RoundID, &d.StartAt, &d.CloseAt, &d.RaceAt, &d.FinishAt, &d.Track, &d.Seed, &d.Status, &result, &timesS, &d.Late)
	d.Result, d.FinishMs = []int64{}, []int64{}
	if err == nil && d.Status >= roundDrawn && !now.Before(d.RaceAt) {
		d.Result, d.FinishMs = parseInts(result), parseInts(timesS)
	}
	return d, err
}

func (s *Server) raceEnabled(w http.ResponseWriter) bool {
	if !s.cfg.Race.Enabled {
		s.fail(w, errRaceDisabled)
		return false
	}
	return true
}

// handleRaceInfo 設定、目前場次（含已公開的結果）與上一場結果
func (s *Server) handleRaceInfo(w http.ResponseWriter, r *http.Request) {
	if !s.raceEnabled(w) {
		return
	}
	ctx := r.Context()
	now := time.Now()
	c := s.cfg.Race
	cur := s.raceRoundAt(now)
	if now.Before(cur.Close) {
		if err := s.ensureRound(ctx, cur); err != nil {
			s.internal(w, err)
			return
		}
	}
	resp := map[string]any{
		"server_time": now.UTC(), "cycle_sec": c.CycleSec, "bet_sec": c.BetSec, "prep_sec": c.PrepSec, "race_sec": c.RaceSec,
		"min_bet": c.MinBet, "max_bet": c.MaxBet,
		"odds":   map[string]json.Number{"win": formatOdds(odds100(c.OddsWin)), "exacta": formatOdds(odds100(c.OddsExacta))},
		"tracks": raceTracks, "current": nil, "last": nil,
		// 目前場次沒有建立時（例如服務在停止投注後才啟動），APP 依此倒數下一場
		"next_start_at": cur.Start.Add(time.Duration(c.CycleSec) * time.Second).UTC(),
	}
	if d, err := scanRound(s.db.QueryRowContext(ctx, `SELECT `+roundCols+` FROM race_rounds WHERE round_id = ?`, cur.ID), now); err == nil {
		resp["current"] = d
	} else if !errors.Is(err, sql.ErrNoRows) {
		s.internal(w, err)
		return
	}
	if d, err := scanRound(s.db.QueryRowContext(ctx,
		`SELECT `+roundCols+` FROM race_rounds WHERE status >= ? AND race_at <= ? AND round_id <> ? ORDER BY round_id DESC LIMIT 1`,
		roundDrawn, now.UTC(), cur.ID), now); err == nil {
		resp["last"] = d
	} else if !errors.Is(err, sql.ErrNoRows) {
		s.internal(w, err)
		return
	}
	s.ok(w, resp)
}

// handleRaceRounds 歷史結果：?date=yyyy-MM-dd（台灣日期）&round_id=&page=&size=（只列出已公開結果的場次）
func (s *Server) handleRaceRounds(w http.ResponseWriter, r *http.Request) {
	if !s.raceEnabled(w) {
		return
	}
	q := r.URL.Query()
	page, size, ok := pageArgs(q.Get("page"), q.Get("size"), 20, 50)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	now := time.Now()
	where, args := "status >= ? AND race_at <= ?", []any{roundDrawn, now.UTC()}
	if id := q.Get("round_id"); id != "" {
		if _, ok := s.raceRoundFromID(id); !ok {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "Round ID 格式錯誤（例如 202611300001）", 0})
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
	if err := s.db.QueryRowContext(r.Context(), `SELECT COUNT(*) FROM race_rounds WHERE `+where, args...).Scan(&total); err != nil {
		s.internal(w, err)
		return
	}
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT `+roundCols+` FROM race_rounds WHERE `+where+` ORDER BY round_id DESC LIMIT ? OFFSET ?`,
		append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []roundDTO{}
	for rows.Next() {
		d, err := scanRound(rows, now)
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

type raceBetDTO struct {
	ID           int64       `json:"id"`
	RoundID      string      `json:"round_id"`
	Type         string      `json:"type"`
	Selection    string      `json:"selection"`
	Amount       string      `json:"amount"`
	Odds         json.Number `json:"odds"`
	Status       int         `json:"status"`
	Payout       string      `json:"payout"`
	PayoutStatus int         `json:"payout_status"`
	CreatedAt    time.Time   `json:"created_at"`
	Result       []int64     `json:"result"` // 該場名次（起跑後才有）
}

// handlePlaceRaceBet 投注：{"type":"win","cars":[3,5],"amount":"100"}（獨贏可多選，每台一注）
// 或 {"type":"exacta","cars":[3,5],"amount":"100"}（第 1 名 3、第 2 名 5）
func (s *Server) handlePlaceRaceBet(w http.ResponseWriter, r *http.Request) {
	if !s.raceEnabled(w) {
		return
	}
	ctx, ai := r.Context(), authFrom(r.Context())
	var req struct {
		Type   string `json:"type"`
		Cars   []int  `json:"cars"`
		Amount string `json:"amount"`
	}
	if decodeJSON(w, r, &req) != nil {
		s.fail(w, errBadRequest)
		return
	}
	if e := s.rateLimit(ctx, "rl:race:bet:user:"+itoa(ai.UserID), 30, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	bad := func(msg string) { s.fail(w, apiError{http.StatusBadRequest, CodeRaceInvalidBet, msg, 0}) }
	seen := map[int]bool{}
	for _, c := range req.Cars {
		if c < 1 || c > raceCars || seen[c] {
			bad("車號必須是 1~8 且不可重複")
			return
		}
		seen[c] = true
	}
	c := s.cfg.Race
	var selections []string
	var odds int64
	switch req.Type {
	case "win":
		if len(req.Cars) == 0 {
			bad("請至少選擇 1 台車")
			return
		}
		for i := 1; i <= raceCars; i++ { // 依車號排序
			if seen[i] {
				selections = append(selections, strconv.Itoa(i))
			}
		}
		odds = odds100(c.OddsWin)
	case "exacta":
		if len(req.Cars) != 2 {
			bad("連贏請選擇第 1 名與第 2 名各 1 台")
			return
		}
		selections = []string{fmt.Sprintf("%d-%d", req.Cars[0], req.Cars[1])}
		odds = odds100(c.OddsExacta)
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
	total := cents * int64(len(selections))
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
	round := s.raceRoundAt(now)
	if !now.Before(round.Close) {
		s.fail(w, errRaceClosed)
		return
	}
	bg := context.WithoutCancel(ctx)
	if err := s.ensureRound(bg, round); err != nil {
		s.internal(w, err)
		return
	}
	tx, err := s.db.BeginTx(bg, nil)
	if err != nil {
		s.internal(w, err)
		return
	}
	// 鎖住場次列並確認仍在投注中（避免與決定名次同時發生）
	var status int
	var closeAt time.Time
	if err := tx.QueryRowContext(bg, `SELECT status, close_at FROM race_rounds WHERE round_id = ? FOR UPDATE`, round.ID).Scan(&status, &closeAt); err != nil {
		_ = tx.Rollback()
		s.internal(w, err)
		return
	}
	if status != roundBetting || !time.Now().Before(closeAt) {
		_ = tx.Rollback()
		s.fail(w, errRaceClosed)
		return
	}
	bets := make([]raceBetDTO, 0, len(selections))
	for _, sel := range selections {
		res, err := tx.ExecContext(bg,
			`INSERT INTO race_bets (user_id, account, round_id, bet_type, selection, amount, odds, status, ip) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			ai.UserID, account, round.ID, req.Type, sel, formatCents(cents), formatCents(odds), betPlacing, s.clientIP(r))
		if err != nil {
			_ = tx.Rollback()
			s.internal(w, err)
			return
		}
		id, _ := res.LastInsertId()
		bets = append(bets, raceBetDTO{ID: id, RoundID: round.ID, Type: req.Type, Selection: sel, Amount: formatCents(cents),
			Odds: formatOdds(odds), Status: betActive, Payout: "0", CreatedAt: now.UTC(), Result: []int64{}})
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
	orderID, result, balAfter, err := s.platformTransfer(bg, ai.UserID, account, opWithdraw, total, s.clientIP(r), srcRaceBet, bets[0].ID, true)
	st := betFailed
	switch {
	case err != nil:
	case result == orderSuccess:
		st = betActive
	case result == orderUnknown:
		st = betUnknown
	}
	if _, uerr := s.db.ExecContext(bg, `UPDATE race_bets SET status = ?, bet_order_id = ? WHERE id IN (`+strings.Join(marks, ",")+`)`,
		append([]any{st, nullStr(orderID)}, ids...)...); uerr != nil {
		s.log.Error("race bet update", "bets", ids, "err", uerr)
	}
	switch {
	case err != nil:
		s.internal(w, err)
	case st == betActive:
		s.log.Info("race bet", "bets", ids, "account", account, "round", round.ID, "type", req.Type,
			"selections", strings.Join(selections, " "), "amount_each", n)
		s.ok(w, map[string]any{"bets": bets, "total": formatCents(total), "balance": balAfter})
	case st == betUnknown:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferUnknown, "投注扣分結果確認中，請稍後到投注紀錄查看，請勿重複投注", 0})
	default:
		s.fail(w, apiError{http.StatusBadGateway, CodeTransferRejected, "投注扣分失敗，請稍後再試", 0})
	}
}

// handleRaceBets 我的投注紀錄：?round_id=&date=yyyy-MM-dd&type=win|exacta&status=&page=&size=
func (s *Server) handleRaceBets(w http.ResponseWriter, r *http.Request) {
	if !s.raceEnabled(w) {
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
		if _, ok := s.raceRoundFromID(id); !ok {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "Round ID 格式錯誤（例如 202611300001）", 0})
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
		if t != "win" && t != "exacta" {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND b.bet_type = ?", append(args, t)
	}
	if st := q.Get("status"); st != "" {
		switch st {
		case "pending": // 未開獎
			where += " AND b.status IN (0, 1)"
		case "won":
			where += " AND b.status = 5"
		case "lost":
			where += " AND b.status = 4"
		default:
			s.fail(w, errBadRequest)
			return
		}
	}
	var total int
	var sumBet, sumPay string
	if err := s.db.QueryRowContext(ctx,
		`SELECT COUNT(*), COALESCE(SUM(CASE WHEN b.status IN (1, 4, 5) THEN b.amount END), 0), COALESCE(SUM(CASE WHEN b.status = 5 THEN b.payout END), 0)
		   FROM race_bets b WHERE `+where, args...).Scan(&total, &sumBet, &sumPay); err != nil {
		s.internal(w, err)
		return
	}
	now := time.Now()
	rows, err := s.db.QueryContext(ctx,
		`SELECT b.id, b.round_id, b.bet_type, b.selection, b.amount, b.odds, b.status, b.payout, b.payout_status, b.created_at,
		        COALESCE(r.result, ''), r.race_at, COALESCE(r.status, 0)
		   FROM race_bets b LEFT JOIN race_rounds r ON r.round_id = b.round_id
		  WHERE `+where+` ORDER BY b.id DESC LIMIT ? OFFSET ?`, append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []raceBetDTO{}
	for rows.Next() {
		var (
			b            raceBetDTO
			odds, result string
			raceAt       sql.NullTime
			roundStatus  int
		)
		if err := rows.Scan(&b.ID, &b.RoundID, &b.Type, &b.Selection, &b.Amount, &odds, &b.Status, &b.Payout, &b.PayoutStatus,
			&b.CreatedAt, &result, &raceAt, &roundStatus); err != nil {
			s.internal(w, err)
			return
		}
		b.Odds = json.Number("0")
		if x, ok := balanceCents(odds); ok {
			b.Odds = formatOdds(x)
		}
		b.Result = []int64{}
		if roundStatus >= roundDrawn && raceAt.Valid && !now.Before(raceAt.Time) {
			b.Result = parseInts(result)
		}
		items = append(items, b)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items, "total": total, "page": page, "size": size, "sum_bet": sumBet, "sum_payout": sumPay})
}
