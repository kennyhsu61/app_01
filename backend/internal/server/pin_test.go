package server

import "testing"

func TestWeakPin(t *testing.T) {
	for _, p := range []string{"000000", "111111", "123456", "234567", "654321", "890123", "098765"} {
		if !weakPin(p) {
			t.Errorf("%s should be weak", p)
		}
	}
	for _, p := range []string{"135790", "583920", "112233", "246810"} {
		if weakPin(p) {
			t.Errorf("%s should be ok", p)
		}
	}
}
