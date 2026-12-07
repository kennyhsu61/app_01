package server

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// 遊戲類型（games.game_type）
//   1 = 百人遊戲  3 = 捕魚機遊戲  4 = 老虎機 Slot
// 是否上線（games.online）
//   0 = 未上線：直接使用 games.url 進入
//   1 = 已上線：由遊戲平台 gameserver API 以會員帳號取得進入網址（含 token）
// 畫面方向（games.orientation）
//   0 = 自動（跟隨手機旋轉）  1 = 直向  2 = 橫向
// 遊戲公司（games.company）
//   tigame = 目前的遊戲平台（config.yaml 的 gameserver）
//   接入新公司時：在 launchURL 加一個 case，並在 config 加上該公司的 API 設定

const companyTigame = "tigame"

// launchURL 依遊戲公司取得進入遊戲的網址（已上線遊戲）
func (s *Server) launchURL(ctx context.Context, company, account string, gameID int64) (string, error) {
	switch company {
	case companyTigame:
		return s.fetchGameURL(ctx, account, gameID)
	default:
		return "", fmt.Errorf("unsupported game company %q", company)
	}
}

type gameDTO struct {
	Company  string `json:"company"`
	Code     string `json:"code"`
	GameID   int64  `json:"game_id"`
	GameType int    `json:"game_type"`
	Name     string `json:"name"`
	IconURL  string `json:"icon_url"`
	Online   int    `json:"online"`
	// 0=自動 1=直向 2=橫向
	Orientation int `json:"orientation"`
}

var gameCodeRe = regexp.MustCompile(`^[A-Za-z0-9_-]{1,32}$`)

// 遊戲清單由資料表 games 控制，日後新增遊戲只要 INSERT 一筆即可，APP 不需改版
func (s *Server) handleGames(w http.ResponseWriter, r *http.Request) {
	rows, err := s.db.QueryContext(r.Context(),
		`SELECT company, code, COALESCE(game_id, 0), COALESCE(game_type, '0'), name, icon_url, COALESCE(online, 0), orientation
		   FROM games WHERE status = 1 ORDER BY sort_order, id`)
	if err != nil {
		s.internal(w, err)
		return
	}
	defer rows.Close()
	items := []gameDTO{}
	for rows.Next() {
		var (
			g  gameDTO
			gt string
		)
		if err := rows.Scan(&g.Company, &g.Code, &g.GameID, &gt, &g.Name, &g.IconURL, &g.Online, &g.Orientation); err != nil {
			s.internal(w, err)
			return
		}
		g.GameType, _ = strconv.Atoi(strings.TrimSpace(gt))
		items = append(items, g)
	}
	if err := rows.Err(); err != nil {
		s.internal(w, err)
		return
	}
	s.ok(w, map[string]any{"items": items})
}

var errGameUnavailable = apiError{http.StatusBadGateway, CodeGameUnavailable, "遊戲暫時無法進入，請稍後再試", 0}

// handleGameLaunch 取得進入遊戲的網址（每次進入遊戲都重新取得，token 才不會過期）
func (s *Server) handleGameLaunch(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	code := r.PathValue("code")
	if !gameCodeRe.MatchString(code) {
		s.fail(w, errBadRequest)
		return
	}
	if e := s.rateLimit(ctx, "rl:launch:user:"+itoa(ai.UserID), 30, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var (
		gameID  int64
		company string
		dbURL   string
		online  int
		orient  int
		account string
	)
	err := s.db.QueryRowContext(ctx,
		`SELECT g.company, COALESCE(g.game_id, 0), g.url, COALESCE(g.online, 0), g.orientation, u.account
		   FROM games g JOIN users u ON u.id = ?
		  WHERE g.code = ? AND g.status = 1 AND u.status = 1`, ai.UserID, code).Scan(&company, &gameID, &dbURL, &online, &orient, &account)
	if errors.Is(err, sql.ErrNoRows) {
		s.fail(w, apiError{http.StatusNotFound, CodeNotFound, "找不到此遊戲或已下架", 0})
		return
	}
	if err != nil {
		s.internal(w, err)
		return
	}
	if online != 1 {
		s.ok(w, map[string]any{"url": dbURL, "online": online, "orientation": orient, "company": company})
		return
	}
	if gameID <= 0 {
		s.log.Error("game launch: online game without game_id", "code", code)
		s.fail(w, errGameUnavailable)
		return
	}
	// TiGame：進入遊戲前把主帳戶點數全部轉入遊戲（離開時由 APP 呼叫 /wallet/recall 轉回）
	var moved int64
	if company == companyTigame {
		unlock, lerr := s.lockUserWait(ctx, ai.UserID)
		if lerr != nil {
			s.fail(w, *lerr)
			return
		}
		m, e := s.tigameIn(context.WithoutCancel(ctx), ai.UserID, account, s.clientIP(r))
		unlock()
		if e != nil {
			s.fail(w, *e)
			return
		}
		moved = m
	}
	u, err := s.launchURL(ctx, company, account, gameID)
	if err != nil {
		s.log.Error("game launch", "company", company, "code", code, "kind", gameID, "account", account, "err", err)
		s.fail(w, errGameUnavailable)
		return
	}
	s.ok(w, map[string]any{"url": u, "online": online, "orientation": orient, "company": company, "transferred": formatCents(moved)})
}

func itoa(n int64) string { return strconv.FormatInt(n, 10) }
