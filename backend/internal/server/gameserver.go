package server

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// 遊戲公司 tigame 的平台（gameserver）API。餘額查詢與上下分目前都對 tigame。
// 遊戲平台（gameserver）API：GET {api}/channel/channelHandle?s=<子操作>&agent=..&timestamp=..&account=..&key=..
//   s=0：登入並取得遊戲網址（回應 s=100，d = {"code":0,"url":"..."}）
//   s=1：查詢會員餘額      （回應 s=101，d = {"code":0,"balance":0}）
// 回應：{"code":0,"msg":"操作成功","data":{"s":..,"m":"/channel/channelHandle","d":{...}}}
// 失敗時 data 可能是字串，例如 "x.x.x.x ip is not allow"、"assign value failed"
// key 只在後端使用：錯誤訊息與 log 都不能帶出完整網址。

type gsResp struct {
	Code int             `json:"code"`
	Msg  string          `json:"msg"`
	Data json.RawMessage `json:"data"`
}

type gsData struct {
	S int             `json:"s"`
	M string          `json:"m"`
	D json.RawMessage `json:"d"`
}

// gsRejected 平台「明確」拒絕（有回應且 code 或 d.code 不為 0）。
// 其他錯誤（逾時、斷線、回應格式不符）代表結果未知，上下分時不可視為失敗。
type gsRejected struct{ msg string }

func (e *gsRejected) Error() string { return e.msg }

// callGameServer 呼叫平台並回傳 data.d（已確認 code 與 d.code 皆為 0）
// extra 為放在 account 與 key 之間的其他參數（以 & 開頭）；lang 由呼叫端自行附加在 key 之後
func (s *Server) callGameServer(ctx context.Context, op int, account string, extra string, tail ...string) (json.RawMessage, error) {
	gs := s.cfg.GameServer
	if gs.API == "" || gs.Key == "" || gs.Agent == 0 {
		return nil, errors.New("gameserver not configured")
	}
	q := "s=" + strconv.Itoa(op) +
		"&agent=" + strconv.Itoa(gs.Agent) +
		"&timestamp=" + strconv.FormatInt(time.Now().UnixMilli(), 10) +
		"&account=" + url.QueryEscape(account) +
		extra +
		"&key=" + url.QueryEscape(gs.Key) +
		strings.Join(tail, "")
	endpoint := strings.TrimRight(gs.API, "/") + "/channel/channelHandle?" + q

	ctx, cancel := context.WithTimeout(ctx, time.Duration(max(1, gs.TimeoutSec))*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return nil, errors.New("gameserver: build request failed")
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return nil, errors.New("gameserver request failed") // 不回傳 err 原文：其中含有帶 key 的網址
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	if err != nil {
		return nil, err
	}
	var gr gsResp
	if err := json.Unmarshal(body, &gr); err != nil {
		return nil, fmt.Errorf("gameserver http %d: bad json", resp.StatusCode)
	}
	if gr.Code != 0 {
		return nil, &gsRejected{fmt.Sprintf("gameserver s=%d code=%d msg=%s data=%s", op, gr.Code, gr.Msg, truncate(string(gr.Data), 200))}
	}
	var d gsData
	if err := json.Unmarshal(gr.Data, &d); err != nil {
		return nil, errors.New("gameserver: bad data")
	}
	var dc struct {
		Code int `json:"code"`
	}
	if err := json.Unmarshal(d.D, &dc); err != nil {
		return nil, errors.New("gameserver: bad d")
	}
	if dc.Code != 0 {
		return nil, &gsRejected{fmt.Sprintf("gameserver s=%d d.code=%d d=%s", op, dc.Code, truncate(string(d.D), 200))}
	}
	return d.D, nil
}

// fetchGameURL s=0：取得進入遊戲的網址（kind = games.game_id）
func (s *Server) fetchGameURL(ctx context.Context, account string, kind int64) (string, error) {
	raw, err := s.callGameServer(ctx, 0, account, "&money=0&orderid=0&kind="+strconv.FormatInt(kind, 10),
		"&lang="+url.QueryEscape(s.cfg.GameServer.Lang))
	if err != nil {
		return "", err
	}
	var d struct {
		URL string `json:"url"`
	}
	if json.Unmarshal(raw, &d) != nil {
		return "", errors.New("gameserver: bad url data")
	}
	pu, err := url.Parse(d.URL)
	if err != nil || (pu.Scheme != "http" && pu.Scheme != "https") || pu.Host == "" {
		return "", errors.New("gameserver: invalid url")
	}
	return d.URL, nil
}

// fetchBalance s=1：查詢會員在遊戲平台的餘額（保留平台回傳的數字原樣，不經 float 轉換）
func (s *Server) fetchBalance(ctx context.Context, account string) (json.Number, error) {
	raw, err := s.callGameServer(ctx, 1, account, "")
	if err != nil {
		return "", err
	}
	dec := json.NewDecoder(strings.NewReader(string(raw)))
	dec.UseNumber()
	var d struct {
		Balance json.Number `json:"balance"`
	}
	if err := dec.Decode(&d); err != nil || d.Balance == "" {
		return "", errors.New("gameserver: bad balance data")
	}
	if _, err := strconv.ParseFloat(string(d.Balance), 64); err != nil {
		return "", errors.New("gameserver: invalid balance")
	}
	return d.Balance, nil
}

var errBalanceUnavailable = apiError{http.StatusBadGateway, CodeGameUnavailable, "餘額暫時無法查詢，請稍後再試", 0}

// handleBalance 查詢目前登入會員在遊戲平台的餘額
func (s *Server) handleBalance(w http.ResponseWriter, r *http.Request) {
	ctx, ai := r.Context(), authFrom(r.Context())
	if e := s.rateLimit(ctx, "rl:balance:user:"+itoa(ai.UserID), 30, time.Minute); e != nil {
		s.fail(w, *e)
		return
	}
	var account string
	if err := s.db.QueryRowContext(ctx, `SELECT account FROM users WHERE id = ? AND status = 1`, ai.UserID).Scan(&account); err != nil {
		s.fail(w, errUnauthorized)
		return
	}
	bal, err := s.fetchBalance(ctx, account)
	if err != nil {
		s.log.Error("balance", "account", account, "err", err)
		s.fail(w, errBalanceUnavailable)
		return
	}
	s.ok(w, map[string]any{"balance": bal, "updated_at": time.Now().UTC()})
}
