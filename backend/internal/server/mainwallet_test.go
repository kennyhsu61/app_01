package server

import "testing"

func TestWholePoints(t *testing.T) {
	for in, want := range map[int64]int64{0: 0, 99: 0, 100: 100, 150: 100, 61450: 61400, 66450: 66400, 123456: 123400} {
		if got := wholePoints(in); got != want {
			t.Errorf("wholePoints(%d) = %d want %d", in, got, want)
		}
	}
}
