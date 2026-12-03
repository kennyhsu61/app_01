package server

import (
	"testing"
	"time"
)

func TestParseCents(t *testing.T) {
	ok := map[string]int64{"1": 100, "50": 5000, "12.5": 1250, "12.05": 1205, "0.01": 1, "999999999.99": 99999999999}
	for in, want := range ok {
		if got, valid := parseCents(in); !valid || got != want {
			t.Errorf("parseCents(%q) = %d,%v want %d", in, got, valid, want)
		}
	}
	for _, in := range []string{"", "0", "0.00", "-1", "01", "1.234", "1e3", "abc", ".5", "1.", "1234567890"} {
		if _, valid := parseCents(in); valid {
			t.Errorf("parseCents(%q) should be invalid", in)
		}
	}
}

func TestBalanceCents(t *testing.T) {
	for in, want := range map[string]int64{"0": 0, "100": 10000, "12.345": 1234, "12.349": 1234, "1e2": 10000, "-5": 0} {
		if got, ok := balanceCents(in); !ok || got != want {
			t.Errorf("balanceCents(%q) = %d,%v want %d", in, got, ok, want)
		}
	}
}

func TestFormatAndOrderID(t *testing.T) {
	if formatCents(10000) != "100" || formatCents(1250) != "12.50" || formatCents(5) != "0.05" {
		t.Fatal("formatCents")
	}
	ts := time.Date(2026, 1, 1, 1, 1, 1, 123e6, twZone)
	if got := newOrderID(3, ts, "test123"); got != "320260101010101123test123" {
		t.Fatalf("orderID = %s", got)
	}
}
