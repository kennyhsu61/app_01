package main

import (
	"context"
	"crypto/tls"
	"errors"
	"flag"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"gameauth/internal/config"
	"gameauth/internal/server"
	"gameauth/internal/storage"
)

func main() {
	cfgPath := flag.String("config", "config.yaml", "設定檔路徑")
	flag.Parse()

	log := slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelInfo}))

	cfg, err := config.Load(*cfgPath)
	if err != nil {
		log.Error("load config", "err", err)
		os.Exit(1)
	}
	db, err := storage.OpenMySQL(cfg.MySQL)
	if err != nil {
		log.Error("connect mysql", "err", err)
		os.Exit(1)
	}
	defer db.Close()
	rdb, err := storage.OpenRedis(cfg.Redis)
	if err != nil {
		log.Error("connect redis", "err", err)
		os.Exit(1)
	}
	defer rdb.Close()

	srv, err := server.New(cfg, db, rdb, log)
	if err != nil {
		log.Error("init server", "err", err)
		os.Exit(1)
	}

	// 每日彩票開獎排程（啟動時會先補開停機期間漏開的期數）
	bgCtx, stopBg := context.WithCancel(context.Background())
	defer stopBg()
	srv.StartLottery(bgCtx)
	srv.StartRace(bgCtx)
	srv.StartKeno(bgCtx) // Keno 期數排程（啟動時補開停機前未完成的期數） // 競速賽車場次排程（啟動時補開停機前未完成的場次）

	handler := srv.Routes()
	newServer := func(addr string) *http.Server {
		return &http.Server{
			Addr:              addr,
			Handler:           handler,
			ReadHeaderTimeout: 5 * time.Second,
			ReadTimeout:       time.Duration(cfg.Server.ReadTimeoutSec) * time.Second,
			WriteTimeout:      time.Duration(cfg.Server.WriteTimeoutSec) * time.Second,
			IdleTimeout:       60 * time.Second,
			MaxHeaderBytes:    16 << 10,
			TLSConfig:         &tls.Config{MinVersion: tls.VersionTLS12},
		}
	}
	httpSrv := newServer(cfg.Server.Addr)

	servers := []*http.Server{httpSrv}

	serve := func(s *http.Server, useTLS bool) {
		log.Info("server start", "addr", s.Addr, "tls", useTLS)
		var err error
		if useTLS {
			err = s.ListenAndServeTLS(cfg.Server.TLSCertFile, cfg.Server.TLSKeyFile)
		} else {
			err = s.ListenAndServe()
		}
		if err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Error("listen", "addr", s.Addr, "err", err)
			os.Exit(1)
		}
	}

	hasCert := cfg.Server.TLSCertFile != "" && cfg.Server.TLSKeyFile != ""
	if hasCert && cfg.Server.TLSAddr != "" {
		// 同時提供：addr = HTTP（區網），tls_addr = HTTPS（對外）
		tlsSrv := newServer(cfg.Server.TLSAddr)
		servers = append(servers, tlsSrv)
		go serve(httpSrv, false)
		go serve(tlsSrv, true)
	} else {
		go serve(httpSrv, hasCert)
	}

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt, syscall.SIGTERM)
	<-stop
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	for _, s := range servers {
		_ = s.Shutdown(ctx)
	}
	log.Info("server stopped")
}
