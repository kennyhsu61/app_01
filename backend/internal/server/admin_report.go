package server

import (
	"database/sql"
	"encoding/json"
	"math/big"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"
)

// ======================================================================
// 管理後台查詢：注單、平台輸贏結算（日 / 週 / 月）、玩家資料、新增玩家統計。
// 日期一律以台灣時間（UTC+8）計算；結算依「下注時間」歸日。
// 有效投注 = 已投注 + 已開獎（不含取消、失敗、處理中）；
// 平台輸贏 = 已開獎注單的投注額 − 派彩（正數 = 平台贏）。
// ======================================================================

// 各遊戲注單表（白名單，SQL 只會用到這裡的字串）
var adminBetTables = map[string]struct{ table, roundCol string }{
	"race":    {"race_bets", "round_id"},
	"keno":    {"keno_bets", "round_id"},
	"lottery": {"lottery_bets", "period"},
}

// 有效投注與已開獎的狀態
const (
	validBetStatuses   = "1,4,5,6"
	settledBetStatuses = "4,5,6"
)

var accountPrefixRe = strings.NewReplacer(`\`, `\\`, `_`, `\_`, `%`, `\%`)

// twDayRange 解析 from / to（yyyy-MM-dd，台灣日期，含 to 當天）→ UTC [start, end)
func twDayRange(from, to string, defDays int, maxDays int) (time.Time, time.Time, bool) {
	now := time.Now().In(twZone)
	today := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, twZone)
	end := today.AddDate(0, 0, 1)
	if to != "" {
		d, err := time.ParseInLocation("2006-01-02", to, twZone)
		if err != nil {
			return time.Time{}, time.Time{}, false
		}
		end = d.AddDate(0, 0, 1)
	}
	start := end.AddDate(0, 0, -defDays)
	if from != "" {
		d, err := time.ParseInLocation("2006-01-02", from, twZone)
		if err != nil {
			return time.Time{}, time.Time{}, false
		}
		start = d
	}
	if !start.Before(end) || end.Sub(start) > time.Duration(maxDays)*24*time.Hour {
		return time.Time{}, time.Time{}, false
	}
	return start.UTC(), end.UTC(), true
}

// periodExpr 依統計單位回傳 SQL 分組運算式（col 為 UTC 時間欄位，轉成台灣時間）
func periodExpr(unit, col string) (string, bool) {
	tw := "DATE_ADD(" + col + ", INTERVAL 8 HOUR)"
	switch unit {
	case "day":
		return "DATE_FORMAT(" + tw + ", '%Y-%m-%d')", true
	case "week": // 以週一為一週的開始，標示為該週週一的日期
		return "DATE_FORMAT(DATE_SUB(DATE(" + tw + "), INTERVAL WEEKDAY(" + tw + ") DAY), '%Y-%m-%d')", true
	case "month":
		return "DATE_FORMAT(" + tw + ", '%Y-%m')", true
	}
	return "", false
}

// 統計單位的預設與最長查詢天數
func unitDays(unit string) (def, max int) {
	switch unit {
	case "week":
		return 12 * 7, 2 * 366
	case "month":
		return 365, 3 * 366
	}
	return 31, 366
}

// accountUserID 帳號 → user id（找不到回傳 0）
func (s *Server) accountUserID(r *http.Request, account string) (int64, bool) {
	a := strings.ToLower(strings.TrimSpace(account))
	if !accountRe.MatchString(a) {
		return 0, false
	}
	var id int64
	err := s.db.QueryRowContext(r.Context(), `SELECT id FROM users WHERE account = ?`, a).Scan(&id)
	if err != nil && err != sql.ErrNoRows {
		return 0, false
	}
	return id, true
}

// ---------- 注單查詢 ----------

type adminBetDTO struct {
	ID        int64       `json:"id"`
	Account   string      `json:"account"`
	Round     string      `json:"round"`
	Type      string      `json:"type"`
	Selection string      `json:"selection"`
	Amount    string      `json:"amount"`
	Odds      json.Number `json:"odds"`
	Hits      *int        `json:"hits,omitempty"`
	Status    int         `json:"status"`
	Payout    string      `json:"payout"`
	CreatedAt time.Time   `json:"created_at"`
	IP        string      `json:"ip"`
}

// handleAdminBets GET /admin/bets?game=race|keno|lottery&account=&date=&round=&status=&page=&size=
// 回傳注單與彙總（筆數、有效投注、派彩、平台輸贏）
func (s *Server) handleAdminBets(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	game, ok := adminBetTables[q.Get("game")]
	if !ok {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "請選擇遊戲", 0})
		return
	}
	page, size, ok := pageArgs(q.Get("page"), q.Get("size"), 20, 50)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	where, args := "1 = 1", []any{}
	if a := q.Get("account"); a != "" {
		uid, ok := s.accountUserID(r, a)
		if !ok {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "帳號格式錯誤", 0})
			return
		}
		where, args = where+" AND user_id = ?", append(args, uid)
	}
	if d := q.Get("date"); d != "" {
		day, err := time.ParseInLocation("2006-01-02", d, twZone)
		if err != nil {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND created_at >= ? AND created_at < ?", append(args, day.UTC(), day.AddDate(0, 0, 1).UTC())
	}
	if rd := strings.TrimSpace(q.Get("round")); rd != "" {
		if len(rd) > 12 || strings.Trim(rd, "0123456789") != "" {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "期號只能是數字", 0})
			return
		}
		where, args = where+" AND "+game.roundCol+" = ?", append(args, rd)
	}
	if st := q.Get("status"); st != "" {
		n, err := strconv.Atoi(st)
		if err != nil || n < 0 || n > 8 {
			s.fail(w, errBadRequest)
			return
		}
		where, args = where+" AND status = ?", append(args, n)
	}

	var (
		count                         int
		betSum, settledSum, payoutSum string
	)
	if err := s.db.QueryRowContext(r.Context(),
		`SELECT COUNT(*),
		        COALESCE(SUM(CASE WHEN status IN (`+validBetStatuses+`) THEN amount END), 0),
		        COALESCE(SUM(CASE WHEN status IN (`+settledBetStatuses+`) THEN amount END), 0),
		        COALESCE(SUM(CASE WHEN status IN (`+settledBetStatuses+`) THEN payout END), 0)
		   FROM `+game.table+` WHERE `+where, args...).Scan(&count, &betSum, &settledSum, &payoutSum); err != nil {
		s.internal(w, err)
		return
	}
	hitsCol := "NULL"
	if game.table == "keno_bets" {
		hitsCol = "hits"
	}
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT id, account, `+game.roundCol+`, bet_type, selection, amount, odds, `+hitsCol+`, status, payout, created_at, ip
		   FROM `+game.table+` WHERE `+where+` ORDER BY id DESC LIMIT ? OFFSET ?`,
		append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []adminBetDTO{}
	for rows.Next() {
		var (
			d    adminBetDTO
			odds string
			hits sql.NullInt64
		)
		if err := rows.Scan(&d.ID, &d.Account, &d.Round, &d.Type, &d.Selection, &d.Amount, &odds, &hits, &d.Status, &d.Payout, &d.CreatedAt, &d.IP); err != nil {
			s.internal(w, err)
			return
		}
		d.Odds = json.Number(odds)
		if hits.Valid {
			h := int(hits.Int64)
			d.Hits = &h
		}
		items = append(items, d)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{
		"items": items, "total": count, "page": page, "size": size,
		"summary": map[string]any{
			"bet": betSum, "settled": settledSum, "payout": payoutSum,
			"profit": subDecimal(settledSum, payoutSum),
		},
	})
}

// subDecimal / addDecimal 兩個十進位字串相減 / 相加（精確計算，可為負數），回傳 2 位小數
func subDecimal(a, b string) string { return decOp(a, b, -1) }
func addDecimal(a, b string) string { return decOp(a, b, 1) }

func decOp(a, b string, sign int64) string {
	x, ok1 := new(big.Rat).SetString(a)
	y, ok2 := new(big.Rat).SetString(b)
	if !ok1 {
		x = new(big.Rat)
	}
	if !ok2 {
		y = new(big.Rat)
	}
	return x.Add(x, y.Mul(y, big.NewRat(sign, 1))).FloatString(2)
}

// ---------- 平台輸贏結算 ----------

type reportCell struct {
	Count   int    `json:"count"`   // 有效注單數
	Players int    `json:"players"` // 下注人數
	Bet     string `json:"bet"`     // 有效投注額
	Settled string `json:"settled"` // 已開獎投注額
	Payout  string `json:"payout"`  // 派彩
	Profit  string `json:"profit"`  // 平台輸贏（正數 = 平台贏）
}

type reportRow struct {
	Period  string                 `json:"period"`
	Games   map[string]*reportCell `json:"games"`
	Total   *reportCell            `json:"total"`
	Deposit string                 `json:"deposit"` // 該期間審核通過的儲值
}

// handleAdminReport GET /admin/report?unit=day|week|month&from=yyyy-MM-dd&to=yyyy-MM-dd
func (s *Server) handleAdminReport(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	unit := q.Get("unit")
	if unit == "" {
		unit = "day"
	}
	pk, ok := periodExpr(unit, "created_at")
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	defDays, maxDays := unitDays(unit)
	start, end, ok := twDayRange(q.Get("from"), q.Get("to"), defDays, maxDays)
	if !ok {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "日期區間錯誤（最長 " + strconv.Itoa(maxDays) + " 天）", 0})
		return
	}

	var parts []string
	var args []any
	for name, g := range adminBetTables {
		parts = append(parts, `SELECT '`+name+`' AS game, user_id, amount, payout, status, created_at FROM `+g.table+
			` WHERE created_at >= ? AND created_at < ? AND status IN (`+validBetStatuses+`)`)
		args = append(args, start, end)
	}
	union := strings.Join(parts, " UNION ALL ")
	aggCols := `COUNT(*), COUNT(DISTINCT user_id), COALESCE(SUM(amount), 0),
		COALESCE(SUM(CASE WHEN status IN (` + settledBetStatuses + `) THEN amount ELSE 0 END), 0),
		COALESCE(SUM(CASE WHEN status IN (` + settledBetStatuses + `) THEN payout ELSE 0 END), 0)`

	byPeriod := map[string]*reportRow{}
	get := func(p string) *reportRow {
		if row, ok := byPeriod[p]; ok {
			return row
		}
		row := &reportRow{Period: p, Games: map[string]*reportCell{}, Deposit: "0.00"}
		byPeriod[p] = row
		return row
	}
	scanCell := func(sc interface{ Scan(...any) error }, lead ...any) (*reportCell, error) {
		c := &reportCell{}
		if err := sc.Scan(append(lead, &c.Count, &c.Players, &c.Bet, &c.Settled, &c.Payout)...); err != nil {
			return nil, err
		}
		c.Profit = subDecimal(c.Settled, c.Payout)
		return c, nil
	}

	// 各期間、各遊戲
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT `+pk+` AS pk, game, `+aggCols+` FROM (`+union+`) b GROUP BY pk, game`, args...)
	if err != nil {
		s.internal(w, err)
		return
	}
	for rows.Next() {
		var p, game string
		c, err := scanCell(rows, &p, &game)
		if err != nil {
			rows.Close()
			s.internal(w, err)
			return
		}
		get(p).Games[game] = c
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	// 各期間合計（人數需另外去重）
	rows, err = s.db.QueryContext(r.Context(),
		`SELECT `+pk+` AS pk, `+aggCols+` FROM (`+union+`) b GROUP BY pk`, args...)
	if err != nil {
		s.internal(w, err)
		return
	}
	for rows.Next() {
		var p string
		c, err := scanCell(rows, &p)
		if err != nil {
			rows.Close()
			s.internal(w, err)
			return
		}
		get(p).Total = c
	}
	rows.Close()
	// 整個區間合計
	grand, err := scanCell(s.db.QueryRowContext(r.Context(), `SELECT `+aggCols+` FROM (`+union+`) b`, args...))
	if err != nil {
		s.internal(w, err)
		return
	}
	// 審核通過的儲值（依審核時間）
	dpk, _ := periodExpr(unit, "reviewed_at")
	rows, err = s.db.QueryContext(r.Context(),
		`SELECT `+dpk+` AS pk, SUM(amount) FROM deposit_requests
		  WHERE status = ? AND reviewed_at >= ? AND reviewed_at < ? GROUP BY pk`, depApproved, start, end)
	if err != nil {
		s.internal(w, err)
		return
	}
	depositTotal := "0.00"
	for rows.Next() {
		var p, sum string
		if err := rows.Scan(&p, &sum); err != nil {
			rows.Close()
			s.internal(w, err)
			return
		}
		get(p).Deposit = sum
		depositTotal = addDecimal(depositTotal, sum)
	}
	rows.Close()

	list := make([]*reportRow, 0, len(byPeriod))
	for _, row := range byPeriod {
		if row.Total == nil {
			row.Total = &reportCell{Bet: "0.00", Settled: "0.00", Payout: "0.00", Profit: "0.00"}
		}
		list = append(list, row)
	}
	sortReportRows(list)
	s.ok(w, map[string]any{
		"unit": unit, "from": start.In(twZone).Format("2006-01-02"), "to": end.In(twZone).AddDate(0, 0, -1).Format("2006-01-02"),
		"rows": list, "total": grand, "deposit": depositTotal,
	})
}

// 新的期間在前
func sortReportRows(list []*reportRow) {
	sort.Slice(list, func(i, j int) bool { return list[i].Period > list[j].Period })
}

// ---------- 玩家查詢 ----------

type adminUserDTO struct {
	ID          int64      `json:"id"`
	Account     string     `json:"account"`
	Status      int        `json:"status"`
	Role        int        `json:"role"`
	Balance     string     `json:"balance"`
	RegisterIP  string     `json:"register_ip"`
	LastLoginAt *time.Time `json:"last_login_at"`
	LastLoginIP string     `json:"last_login_ip"`
	CreatedAt   time.Time  `json:"created_at"`
}

// handleAdminUsers GET /admin/users?account=（開頭符合）&from=&to=（建立日期）&page=&size=
func (s *Server) handleAdminUsers(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	page, size, ok := pageArgs(q.Get("page"), q.Get("size"), 20, 50)
	if !ok {
		s.fail(w, errBadRequest)
		return
	}
	where, args := "1 = 1", []any{}
	if a := strings.ToLower(strings.TrimSpace(q.Get("account"))); a != "" {
		if len(a) > 20 || strings.Trim(a, "abcdefghijklmnopqrstuvwxyz0123456789_") != "" {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "帳號只能是英數字與底線", 0})
			return
		}
		where, args = where+` AND u.account LIKE ?`, append(args, accountPrefixRe.Replace(a)+"%")
	}
	if q.Get("from") != "" || q.Get("to") != "" {
		start, end, ok := twDayRange(q.Get("from"), q.Get("to"), 36500, 36500)
		if !ok {
			s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "日期區間錯誤", 0})
			return
		}
		where, args = where+" AND u.created_at >= ? AND u.created_at < ?", append(args, start, end)
	}
	var total int
	if err := s.db.QueryRowContext(r.Context(), `SELECT COUNT(*) FROM users u WHERE `+where, args...).Scan(&total); err != nil {
		s.internal(w, err)
		return
	}
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT u.id, u.account, u.status, u.role, COALESCE(w.balance, 0), u.register_ip, u.last_login_at, u.last_login_ip, u.created_at
		   FROM users u LEFT JOIN wallets w ON w.user_id = u.id
		  WHERE `+where+` ORDER BY u.id DESC LIMIT ? OFFSET ?`, append(args, size, (page-1)*size)...)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []adminUserDTO{}
	for rows.Next() {
		var (
			d     adminUserDTO
			login sql.NullTime
		)
		if err := rows.Scan(&d.ID, &d.Account, &d.Status, &d.Role, &d.Balance, &d.RegisterIP, &login, &d.LastLoginIP, &d.CreatedAt); err != nil {
			s.internal(w, err)
			return
		}
		if login.Valid {
			t := login.Time
			d.LastLoginAt = &t
		}
		items = append(items, d)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items, "total": total, "page": page, "size": size})
}

// handleAdminUserStats GET /admin/user-stats?unit=day|month&from=&to= 新增玩家統計
func (s *Server) handleAdminUserStats(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	unit := q.Get("unit")
	if unit == "" {
		unit = "day"
	}
	if unit != "day" && unit != "month" {
		s.fail(w, errBadRequest)
		return
	}
	pk, _ := periodExpr(unit, "created_at")
	defDays, maxDays := unitDays(unit)
	start, end, ok := twDayRange(q.Get("from"), q.Get("to"), defDays, maxDays)
	if !ok {
		s.fail(w, apiError{http.StatusBadRequest, CodeBadRequest, "日期區間錯誤（最長 " + strconv.Itoa(maxDays) + " 天）", 0})
		return
	}
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT `+pk+` AS pk, COUNT(*) FROM users WHERE role = 0 AND created_at >= ? AND created_at < ?
		  GROUP BY pk ORDER BY pk DESC`, start, end)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	type statRow struct {
		Period string `json:"period"`
		Count  int    `json:"count"`
	}
	list := []statRow{}
	inRange := 0
	for rows.Next() {
		var sr statRow
		if err := rows.Scan(&sr.Period, &sr.Count); err != nil {
			s.internal(w, err)
			return
		}
		inRange += sr.Count
		list = append(list, sr)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	var all int
	_ = s.db.QueryRowContext(r.Context(), `SELECT COUNT(*) FROM users WHERE role = 0`).Scan(&all)
	s.ok(w, map[string]any{
		"unit": unit, "from": start.In(twZone).Format("2006-01-02"), "to": end.In(twZone).AddDate(0, 0, -1).Format("2006-01-02"),
		"rows": list, "in_range": inRange, "all_players": all,
	})
}
