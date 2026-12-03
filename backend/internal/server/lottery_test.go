package server

import (
	"testing"
	"time"

	"gameauth/internal/config"
)

func lotteryServer() *Server {
	cfg := &config.Config{}
	cfg.Lottery = config.LotteryConfig{Enabled: true, Balls: 42, PayoutIncludesStake: true, DrawHour: 18, CloseBeforeMin: 30,
		OddsPick1: 6, OddsPick2: 50, OddsPick3: 500, OddsOddEven: 3, OddsOddEvenTie: 2.5, OddsBigSmall: 3, OddsBigSmallTie: 2.5}
	return &Server{cfg: cfg}
}

func TestDrawNumbers(t *testing.T) {
	seen := map[int]bool{}
	for i := 0; i < 3000; i++ {
		nums, err := drawNumbers(42)
		if err != nil || len(nums) != 6 {
			t.Fatal(nums, err)
		}
		for j, n := range nums {
			if n < 1 || n > 42 || (j > 0 && n <= nums[j-1]) {
				t.Fatalf("bad draw %v", nums)
			}
			seen[n] = true
		}
	}
	if len(seen) != 42 {
		t.Fatalf("expected all 42 numbers to appear, got %d", len(seen))
	}
}

func TestPeriods(t *testing.T) {
	s := lotteryServer()
	at := func(h, m int) time.Time { return time.Date(2026, 11, 26, h, m, 0, 0, twZone) }
	cases := []struct {
		now        time.Time
		open, due  string
		betAllowed bool
	}{
		{at(10, 0), "20261126", "20261125", true},
		{at(17, 29), "20261126", "20261125", true},
		{at(17, 30), "20261126", "20261125", false}, // 停止投注
		{at(17, 59), "20261126", "20261125", false},
		{at(18, 0), "20261127", "20261126", true}, // 開獎後立即開放下一期
		{at(23, 59), "20261127", "20261126", true},
		{time.Date(2026, 11, 26, 10, 0, 0, 0, time.UTC), "20261127", "20261126", true}, // UTC 10:00 = 台灣 18:00
	}
	for _, c := range cases {
		p := s.openPeriod(c.now)
		if p.Period != c.open || s.latestDuePeriod(c.now).Period != c.due || c.now.Before(p.CloseAt) != c.betAllowed {
			t.Errorf("now=%v open=%s due=%s allowed=%v", c.now, p.Period, s.latestDuePeriod(c.now).Period, c.now.Before(p.CloseAt))
		}
	}
}

func TestEvalBet42(t *testing.T) {
	// 單：3,11,41（3）雙：22,30,42（3）→ 和；小（1~21）：3,11（2）大（22~42）：22,30,41,42（4）→ 大
	draw := []int{3, 11, 22, 30, 41, 42}
	cases := []struct {
		typ, sel string
		want     int
	}{
		{"pick1", "11", betWon}, {"pick1", "12", betLost},
		{"pick2", "03,42", betWon}, {"pick2", "03,40", betLost},
		{"pick3", "11,22,30", betWon}, {"pick3", "11,22,31", betLost},
		{"odd_even", "tie", betWon}, {"odd_even", "odd", betLost}, {"odd_even", "even", betLost}, // 開出和：押單雙算輸
		{"big_small", "big", betWon}, {"big_small", "small", betLost}, {"big_small", "tie", betLost},
	}
	for _, c := range cases {
		if got := evalBet(c.typ, c.sel, draw, 42); got != c.want {
			t.Errorf("%s %s = %d want %d", c.typ, c.sel, got, c.want)
		}
	}
	// 21 為小、22 為大：小 1,2,21（3）大 22,23,40（3）→ 和
	edge := []int{1, 2, 21, 22, 23, 40}
	if evalBet("big_small", "tie", edge, 42) != betWon || evalBet("big_small", "small", edge, 42) != betLost {
		t.Error("21/22 boundary")
	}
	// 單 1,21,23（3）雙 2,22,40（3）→ 和；單數多的情況
	if evalBet("odd_even", "odd", []int{1, 3, 5, 7, 2, 4}, 42) != betWon {
		t.Error("odd majority")
	}
}

func TestPayoutAndNormalize(t *testing.T) {
	// 含本金：1 賠 6 壓 100 → 600；1 賠 3 壓 100 → 300；1 賠 2.5 壓 100 → 250、壓 15 → 37.5
	if payoutCents(betWon, 10000, 600, true) != 60000 || payoutCents(betWon, 10000, 300, true) != 30000 ||
		payoutCents(betWon, 10000, 250, true) != 25000 || payoutCents(betWon, 1500, 250, true) != 3750 ||
		payoutCents(betWon, 10000, 50000, true) != 5000000 || payoutCents(betLost, 10000, 50000, true) != 0 {
		t.Fatal("payout includes stake")
	}
	// 不含本金（設定切換用）：1 賠 2.5 壓 100 → 350
	if payoutCents(betWon, 10000, 600, false) != 70000 || payoutCents(betWon, 10000, 250, false) != 35000 {
		t.Fatal("payout net")
	}
	s := lotteryServer()
	if s.oddsOf("odd_even", "tie") != 250 || s.oddsOf("big_small", "tie") != 250 || s.oddsOf("odd_even", "odd") != 300 ||
		s.oddsOf("pick2", "01,02") != 5000 || s.oddsOf("pick3", "01,02,03") != 50000 {
		t.Fatal("odds")
	}
	if formatOdds(250) != "2.5" || formatOdds(300) != "3" || formatOdds(5000) != "50" {
		t.Fatal("formatOdds")
	}
	if typ, sel, msg := normalizeBet("pick3", []int{33, 5, 12}, "", 42); msg != "" || typ != "pick3" || sel != "05,12,33" {
		t.Fatal(typ, sel, msg)
	}
	for _, ok := range []struct{ typ, side string }{{"odd_even", "tie"}, {"big_small", "tie"}, {"odd_even", "even"}, {"big_small", "small"}} {
		if _, _, msg := normalizeBet(ok.typ, nil, ok.side, 42); msg != "" {
			t.Errorf("should accept %+v: %s", ok, msg)
		}
	}
	for _, bad := range []struct {
		typ  string
		nums []int
		side string
	}{
		{"pick2", []int{5}, ""}, {"pick2", []int{5, 5}, ""}, {"pick1", []int{43}, ""}, {"pick1", []int{0}, ""},
		{"odd_even", nil, "big"}, {"big_small", nil, ""}, {"pick4", []int{1, 2, 3, 4}, ""},
	} {
		if _, _, msg := normalizeBet(bad.typ, bad.nums, bad.side, 42); msg == "" {
			t.Errorf("should reject %+v", bad)
		}
	}
}
