// 執行 SQL 檔：go run ./cmd/migrate -config config.yaml sql/migrate_002_pin.sql
package main

import (
	"context"
	"flag"
	"fmt"
	"os"
	"strings"
	"time"

	"gameauth/internal/config"
	"gameauth/internal/storage"
)

func main() {
	cfgPath := flag.String("config", "config.yaml", "config file")
	flag.Parse()
	cfg, err := config.Load(*cfgPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	db, err := storage.OpenMySQL(cfg.MySQL)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	defer db.Close()
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	for _, f := range flag.Args() {
		b, err := os.ReadFile(f)
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		for _, stmt := range splitSQL(string(b)) {
			if _, err := db.ExecContext(ctx, stmt); err != nil {
				fmt.Fprintf(os.Stderr, "%s: %v\n--- %s\n", f, err, stmt)
				os.Exit(1)
			}
		}
		fmt.Println("OK", f)
	}
}

// 去除 -- 註解後以分號切割（不支援字串內含分號的語句）
func splitSQL(s string) []string {
	var lines []string
	for _, l := range strings.Split(s, "\n") {
		if t := strings.TrimSpace(l); t != "" && !strings.HasPrefix(t, "--") {
			lines = append(lines, l)
		}
	}
	var out []string
	for _, p := range strings.Split(strings.Join(lines, "\n"), ";") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}
