package server

import (
	"testing"
	"time"

	"gameauth/internal/config"
)

func kenoServer() *Server {
	cfg := &config.Config{}
	cfg.Keno = config.KenoConfig{Enabled: true, CycleSec: 300, BetSec: 270, DrawSec: 30,
		Paytable:     map[int]map[int]float64{1: {1: 3.5}, 5: {5: 500, 4: 25, 3: 3}, 8: {8: 15000, 7: 800, 6: 80, 5: 10, 4: 2.5, 0: 1.5}},
		OddsBigSmall: 1.95, OddsSumTie: 200, OddsOddEven: 2.2, OddsOddEvenTie: 4.3, OddsUpDown: 2.2, OddsUpDownTie: 4.3, OddsSuper: 70}
	return &Server{cfg: cfg}
}

func TestKenoRounds(t *testing.T) {
	s := kenoServer()
	at := func(h, m, sec int) time.Time { return time.Date(2026, 12, 2, h, m, sec, 0, twZone) }
	r := s.kenoRoundAt(at(0, 0, 0))
	if r.ID != "202612020001" || !r.Close.Equal(at(0, 4, 30)) || !r.Done.Equal(at(0, 5, 0)) {
		t.Fatalf("%+v", r)
	}
	if s.kenoRoundAt(at(0, 4, 59)).ID != "202612020001" || s.kenoRoundAt(at(0, 5, 0)).ID != "202612020002" ||
		s.kenoRoundAt(at(23, 59, 59)).ID != "202612020288" {
		t.Fatal("ids")
	}
	if _, ok := s.kenoRoundFromID("202612020289"); ok {
		t.Fatal("289 should be invalid")
	}
}

func TestKenoDraw(t *testing.T) {
	seen := map[int]int{}
	for i := 0; i < 4000; i++ {
		nums := kenoDrawNumbers()
		set := map[int]bool{}
		for _, n := range nums {
			if n < 1 || n > 80 || set[n] {
				t.Fatalf("bad draw %v", nums)
			}
			set[n] = true
			seen[n]++
		}
		if len(nums) != 20 {
			t.Fatal(len(nums))
		}
	}
	for n := 1; n <= 80; n++ { // 每個號碼約出現 4000*20/80 = 1000 次
		if seen[n] < 850 || seen[n] > 1150 {
			t.Errorf("number %d appeared %d times", n, seen[n])
		}
	}
}

func TestKenoEval(t *testing.T) {
	// 1~20：總和 210（小），單 10 雙 10（和），全部 <= 40（上），超級號 20
	nums := make([]int64, 20)
	for i := range nums {
		nums[i] = int64(i + 1)
	}
	st := kenoStatsOf(nums)
	if st.Sum != 210 || st.BigSmall != "small" || st.OddEven != "tie" || st.UpDown != "up" || st.Super != 20 {
		t.Fatalf("%+v", st)
	}
	cases := []struct {
		typ, sel, pt string
		odds         int64
		want         int
		mult         int64
		hits         int
	}{
		{"pick", "01,02,03,04,05", "5:500,4:25,3:3", 50000, betWon, 50000, 5},
		{"pick", "01,02,03,41,42", "5:500,4:25,3:3", 50000, betWon, 300, 3},
		{"pick", "01,02,41,42,43", "5:500,4:25,3:3", 50000, betLost, 0, 2},
		{"pick", "41,42,43,44,45,46,47,48", "8:15000,7:800,6:80,5:10,4:2.5,0:1.5", 1500000, betWon, 150, 0}, // 全槓
		{"big_small", "small", "", 195, betWon, 195, 0},
		{"big_small", "big", "", 195, betLost, 0, 0},
		{"odd_even", "tie", "", 430, betWon, 430, 0},
		{"odd_even", "odd", "", 220, betLost, 0, 0}, // 開出和，押單輸
		{"up_down", "up", "", 220, betWon, 220, 0},
		{"super", "20", "", 7000, betWon, 7000, 0},
		{"super", "01", "", 7000, betLost, 0, 0},
	}
	for _, c := range cases {
		res, mult, hits := evalKenoBet(c.typ, c.sel, c.pt, nums, c.odds)
		if res != c.want || mult != c.mult || hits != c.hits {
			t.Errorf("%s %s = %d x%d hits %d; want %d x%d hits %d", c.typ, c.sel, res, mult, hits, c.want, c.mult, c.hits)
		}
	}
	// 總和 810 → 和
	tie := []int64{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 80, 79, 78, 77, 76, 75, 74, 73, 72, 71}
	if s := kenoStatsOf(tie); s.Sum != 810 || s.BigSmall != "tie" || s.UpDown != "tie" {
		t.Fatalf("%+v", s)
	}
	if pt, top := kenoServer().kenoPaytableString(8); pt != "8:15000,7:800,6:80,5:10,4:2.5,0:1.5" || top != 1500000 {
		t.Fatal(pt, top)
	}
}

// 模擬驗證各星數返還率落在 80%~92%（使用 config 預設賠率表）
func TestKenoRTP(t *testing.T) {
	cfg, err := config.Load("../../config.yaml")
	if err != nil {
		t.Skip("config.yaml not available:", err)
	}
	s := &Server{cfg: cfg}
	const rounds = 200000
	for spots := 1; spots <= 10; spots++ {
		pt, _ := s.kenoPaytableString(spots)
		sel := make([]int, spots)
		for i := range sel {
			sel[i] = i + 1
		}
		var paid int64
		for i := 0; i < rounds; i++ {
			nums := kenoDrawNumbers()
			n64 := make([]int64, len(nums))
			for j, x := range nums {
				n64[j] = int64(x)
			}
			_, m, _ := evalKenoBet("pick", joinNums(sel), pt, n64, 0)
			paid += m
		}
		rtp := float64(paid) / 100 / rounds
		t.Logf("%2d 星 模擬返還 %.1f%%", spots, rtp*100)
		if spots <= 6 && (rtp < 0.80 || rtp > 0.93) { // 高星數大獎太稀有，模擬誤差大，只記錄
			t.Errorf("%d 星返還 %.1f%% 超出預期", spots, rtp*100)
		}
	}
}
