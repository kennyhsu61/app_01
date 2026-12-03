package server

import (
	"testing"
	"time"

	"gameauth/internal/config"
)

func raceServer() *Server {
	cfg := &config.Config{}
	cfg.Race = config.RaceConfig{Enabled: true, CycleSec: 180, BetSec: 140, PrepSec: 10, RaceSec: 20, OddsWin: 7, OddsExacta: 49}
	return &Server{cfg: cfg}
}

func TestRaceRounds(t *testing.T) {
	s := raceServer()
	at := func(h, m, sec int) time.Time { return time.Date(2026, 11, 30, h, m, sec, 0, twZone) }
	r := s.raceRoundAt(at(0, 0, 0))
	if r.ID != "202611300001" || !r.Start.Equal(at(0, 0, 0)) || !r.Close.Equal(at(0, 2, 20)) ||
		!r.Race.Equal(at(0, 2, 30)) || !r.Finish.Equal(at(0, 2, 50)) {
		t.Fatalf("first round %+v", r)
	}
	if r := s.raceRoundAt(at(0, 2, 59)); r.ID != "202611300001" {
		t.Fatal(r.ID)
	}
	if r := s.raceRoundAt(at(0, 3, 0)); r.ID != "202611300002" {
		t.Fatal(r.ID)
	}
	if r := s.raceRoundAt(at(23, 59, 59)); r.ID != "202611300480" {
		t.Fatal(r.ID)
	}
	if r := s.raceRoundAt(time.Date(2026, 11, 30, 16, 0, 0, 0, time.UTC)); r.ID != "202612010001" { // UTC 16:00 = 台灣隔天 00:00
		t.Fatal(r.ID)
	}
	back, ok := s.raceRoundFromID("202611300002")
	if !ok || !back.Start.Equal(at(0, 3, 0)) {
		t.Fatal("from id")
	}
	for _, bad := range []string{"", "20261130000", "202611300000", "202611300481", "2026113a0001"} {
		if _, ok := s.raceRoundFromID(bad); ok {
			t.Errorf("should reject %q", bad)
		}
	}
}

func TestRaceResult(t *testing.T) {
	firsts := map[int]int{}
	for i := 0; i < 8000; i++ {
		order, times := raceResult(1 + i%3)
		seen := map[int]bool{}
		for j, c := range order {
			if c < 1 || c > 8 || seen[c] {
				t.Fatalf("bad order %v", order)
			}
			seen[c] = true
			if j > 0 && times[j] <= times[j-1] {
				t.Fatalf("times not increasing %v", times)
			}
		}
		firsts[order[0]]++
	}
	for c := 1; c <= 8; c++ { // 每台車拿冠軍的次數約 1000 次
		if firsts[c] < 800 || firsts[c] > 1200 {
			t.Errorf("car %d won %d times (expected ~1000)", c, firsts[c])
		}
	}
}

func TestEvalRaceBet(t *testing.T) {
	order := []int64{3, 5, 1, 8, 2, 7, 4, 6}
	cases := []struct {
		typ, sel string
		want     int
	}{
		{"win", "3", betWon}, {"win", "5", betLost},
		{"exacta", "3-5", betWon}, {"exacta", "5-3", betLost}, {"exacta", "3-1", betLost},
	}
	for _, c := range cases {
		if got := evalRaceBet(c.typ, c.sel, order); got != c.want {
			t.Errorf("%s %s = %d want %d", c.typ, c.sel, got, c.want)
		}
	}
	if payoutCents(betWon, 10000, odds100(7), true) != 70000 || payoutCents(betWon, 10000, odds100(49), true) != 490000 {
		t.Fatal("payout")
	}
}
