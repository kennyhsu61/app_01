package config

import (
	"errors"
	"fmt"
	"math"
	"os"

	"gopkg.in/yaml.v3"
)

type Config struct {
	Server     ServerConfig     `yaml:"server"`
	MySQL      MySQLConfig      `yaml:"mysql"`
	Redis      RedisConfig      `yaml:"redis"`
	Security   SecurityConfig   `yaml:"security"`
	GameServer GameServerConfig `yaml:"gameserver"`
	Lottery    LotteryConfig    `yaml:"lottery"`
	Race       RaceConfig       `yaml:"race"`
	Keno       KenoConfig       `yaml:"keno"`
}

// KenoConfig Keno 彩票：01~80 開 20 個號碼。每期 cycle_sec 秒：投注 bet_sec → 開獎動畫 draw_sec。
// 賠率含本金：中獎派彩 = 投注金額 x 賠率。
type KenoConfig struct {
	Enabled  bool `yaml:"enabled"`
	CycleSec int  `yaml:"cycle_sec"`
	BetSec   int  `yaml:"bet_sec"`
	DrawSec  int  `yaml:"draw_sec"`
	MinBet   int  `yaml:"min_bet"`
	MaxBet   int  `yaml:"max_bet"`
	// 選號玩法賠率表：星數 → 中幾個 → 倍數（中 0 個也可以設定）
	Paytable       map[int]map[int]float64 `yaml:"paytable"`
	OddsBigSmall   float64                 `yaml:"odds_big_small"`    // 大、小（20 個號碼總和 >810 / <810）
	OddsSumTie     float64                 `yaml:"odds_sum_tie"`      // 總和 = 810
	OddsOddEven    float64                 `yaml:"odds_odd_even"`     // 單、雙（單數號碼個數多 / 雙數多）
	OddsOddEvenTie float64                 `yaml:"odds_odd_even_tie"` // 各 10 個
	OddsUpDown     float64                 `yaml:"odds_up_down"`      // 上（01~40 多）、下（41~80 多）
	OddsUpDownTie  float64                 `yaml:"odds_up_down_tie"`  // 各 10 個
	OddsSuper      float64                 `yaml:"odds_super"`        // 超級號：猜第 20 顆
}

// RaceConfig 競速賽車（8 台車）。每場 cycle_sec 秒：投注 bet_sec → 準備（起跑燈）prep_sec → 競賽 race_sec → 結果
// 賠率含本金：中獎派彩 = 投注金額 x 賠率
type RaceConfig struct {
	Enabled    bool    `yaml:"enabled"`
	CycleSec   int     `yaml:"cycle_sec"`
	BetSec     int     `yaml:"bet_sec"`
	PrepSec    int     `yaml:"prep_sec"`
	RaceSec    int     `yaml:"race_sec"`
	MinBet     int     `yaml:"min_bet"`
	MaxBet     int     `yaml:"max_bet"`
	OddsWin    float64 `yaml:"odds_win"`    // 獨贏：猜第 1 名
	OddsExacta float64 `yaml:"odds_exacta"` // 連贏：猜第 1、2 名（順序須正確）
}

// LotteryConfig 每日彩票（1~balls 開 6 個號碼）
// payout_includes_stake=true：賠率為含本金的總派彩倍數，中獎派彩 = 投注金額 x 賠率（例如 1 賠 3：壓 100 中獎拿回 300）
// payout_includes_stake=false：賠率為淨贏倍數，中獎派彩 = 投注金額 x (賠率 + 1)
type LotteryConfig struct {
	Enabled             bool `yaml:"enabled"`
	Balls               int  `yaml:"balls"` // 號碼數量（1~balls）
	PayoutIncludesStake bool `yaml:"payout_includes_stake"`
	DrawHour            int  `yaml:"draw_hour"` // 台灣時間（UTC+8）幾點開獎
	DrawMinute          int  `yaml:"draw_minute"`
	CloseBeforeMin      int  `yaml:"close_before_min"` // 開獎前幾分鐘停止投注
	MinBet              int  `yaml:"min_bet"`
	MaxBet              int  `yaml:"max_bet"`
	CatchUpDays         int  `yaml:"catch_up_days"` // 服務停機後補開最多幾天
	// 賠率可有兩位小數（例如 2.5）
	OddsPick1       float64 `yaml:"odds_pick1"`
	OddsPick2       float64 `yaml:"odds_pick2"`
	OddsPick3       float64 `yaml:"odds_pick3"`
	OddsOddEven     float64 `yaml:"odds_odd_even"`      // 單、雙
	OddsOddEvenTie  float64 `yaml:"odds_odd_even_tie"`  // 單雙的「和」（3:3）
	OddsBigSmall    float64 `yaml:"odds_big_small"`     // 大、小
	OddsBigSmallTie float64 `yaml:"odds_big_small_tie"` // 大小的「和」（3:3）
}

// GameServerConfig 遊戲平台 API（online=1 的遊戲由此取得進入網址）
type GameServerConfig struct {
	Agent      int    `yaml:"agent"`
	Key        string `yaml:"key"`
	API        string `yaml:"api"`
	Lang       string `yaml:"lang"`
	TimeoutSec int    `yaml:"timeout_sec"`
	// 上分可選金額（APP 只能從這些選項中選擇，後端同樣檢查）
	DepositOptions []int `yaml:"deposit_options"`
}

type ServerConfig struct {
	Addr              string `yaml:"addr"`
	TrustProxyHeaders bool   `yaml:"trust_proxy_headers"`
	ReadTimeoutSec    int    `yaml:"read_timeout_sec"`
	WriteTimeoutSec   int    `yaml:"write_timeout_sec"`
	TLSCertFile       string `yaml:"tls_cert_file"`
	TLSKeyFile        string `yaml:"tls_key_file"`
	// TLSAddr 設定時：addr 維持 HTTP（區網測試用），另外在 TLSAddr 提供 HTTPS（對外用）
	TLSAddr string `yaml:"tls_addr"`
}

type MySQLConfig struct {
	Host               string `yaml:"host"`
	Port               int    `yaml:"port"`
	User               string `yaml:"user"`
	Password           string `yaml:"password"`
	Database           string `yaml:"database"`
	TLS                string `yaml:"tls"`         // "", "true", "skip-verify", "preferred"
	TLSCAFile          string `yaml:"tls_ca_file"` // 自簽憑證的 CA（MySQL 的 ca.pem）
	MaxOpenConns       int    `yaml:"max_open_conns"`
	MaxIdleConns       int    `yaml:"max_idle_conns"`
	ConnMaxLifetimeMin int    `yaml:"conn_max_lifetime_min"`
}

type RedisConfig struct {
	Addr      string `yaml:"addr"`
	Password  string `yaml:"password"`
	DB        int    `yaml:"db"`
	PoolSize  int    `yaml:"pool_size"`
	KeyPrefix string `yaml:"key_prefix"`
	TLS       bool   `yaml:"tls"`
}

type SecurityConfig struct {
	JWTSecret           string `yaml:"jwt_secret"`
	JWTIssuer           string `yaml:"jwt_issuer"`
	AccessTokenTTLMin   int    `yaml:"access_token_ttl_min"`
	RefreshTokenTTLDays int    `yaml:"refresh_token_ttl_days"`

	Argon2Time       uint32 `yaml:"argon2_time"`
	Argon2MemoryKB   uint32 `yaml:"argon2_memory_kb"`
	Argon2Threads    uint8  `yaml:"argon2_threads"`
	MaxConcurrentKDF int    `yaml:"max_concurrent_kdf"`

	PowTTLSec         int `yaml:"pow_ttl_sec"`
	PowBaseDifficulty int `yaml:"pow_base_difficulty"`
	PowHighDifficulty int `yaml:"pow_high_difficulty"`

	FailWindowMin           int `yaml:"fail_window_min"`
	FailEscalateThreshold   int `yaml:"fail_escalate_threshold"`
	IPFailEscalateThreshold int `yaml:"ip_fail_escalate_threshold"`
	AccountLockThreshold    int `yaml:"account_lock_threshold"`
	AccountLockMin          int `yaml:"account_lock_min"`

	ChallengePerIPPerMin int `yaml:"challenge_per_ip_per_min"`
	LoginPerIPPerMin     int `yaml:"login_per_ip_per_min"`
	RegisterPerIPPerHour int `yaml:"register_per_ip_per_hour"`
	RefreshPerIPPerMin   int `yaml:"refresh_per_ip_per_min"`

	MaxBiometricCredentials     int `yaml:"max_biometric_credentials"`
	BiometricChallengeTTLSec    int `yaml:"biometric_challenge_ttl_sec"`
	CredentialFailLockThreshold int `yaml:"credential_fail_lock_threshold"`

	PinFailLimit int    `yaml:"pin_fail_limit"` // PIN 連續錯誤達此次數即停用
	PinPepper    string `yaml:"pin_pepper"`     // PIN 雜湊用的伺服器密鑰；空白則由 jwt_secret 衍生（更換會使所有 PIN 失效）
}

func defaults() *Config {
	c := &Config{}
	c.Server = ServerConfig{Addr: ":8080", ReadTimeoutSec: 10, WriteTimeoutSec: 15}
	c.MySQL = MySQLConfig{Host: "127.0.0.1", Port: 3306, Database: "game_member", MaxOpenConns: 50, MaxIdleConns: 10, ConnMaxLifetimeMin: 30}
	c.GameServer = GameServerConfig{Lang: "zh-tw", TimeoutSec: 10, DepositOptions: []int{50, 100, 200, 500, 1000, 5000}}
	c.Lottery = LotteryConfig{
		Enabled: true, Balls: 42, PayoutIncludesStake: true,
		DrawHour: 18, DrawMinute: 0, CloseBeforeMin: 30, MinBet: 10, MaxBet: 10000, CatchUpDays: 400,
		OddsPick1: 6, OddsPick2: 50, OddsPick3: 500,
		OddsOddEven: 3, OddsOddEvenTie: 2.5, OddsBigSmall: 3, OddsBigSmallTie: 2.5,
	}
	c.Race = RaceConfig{
		Enabled: true, CycleSec: 180, BetSec: 140, PrepSec: 10, RaceSec: 20,
		MinBet: 10, MaxBet: 10000, OddsWin: 7, OddsExacta: 49,
	}
	c.Keno = KenoConfig{
		Enabled: true, CycleSec: 300, BetSec: 270, DrawSec: 30, MinBet: 10, MaxBet: 10000,
		Paytable: map[int]map[int]float64{
			1:  {1: 3.5},
			2:  {2: 15},
			3:  {3: 40, 2: 2},
			4:  {4: 100, 3: 8, 2: 1},
			5:  {5: 500, 4: 25, 3: 3},
			6:  {6: 1500, 5: 80, 4: 9, 3: 1.5},
			7:  {7: 4000, 6: 250, 5: 25, 4: 3, 3: 1},
			8:  {8: 15000, 7: 800, 6: 80, 5: 10, 4: 2.5, 0: 1.5},
			9:  {9: 40000, 8: 2500, 7: 250, 6: 30, 5: 6, 4: 1.5, 0: 1.5},
			10: {10: 150000, 9: 8000, 8: 800, 7: 100, 6: 15, 5: 4, 0: 3},
		},
		OddsBigSmall: 1.95, OddsSumTie: 200, OddsOddEven: 2.2, OddsOddEvenTie: 4.3,
		OddsUpDown: 2.2, OddsUpDownTie: 4.3, OddsSuper: 70,
	}
	c.Redis = RedisConfig{Addr: "127.0.0.1:6379", PoolSize: 50, KeyPrefix: "gm:"}
	c.Security = SecurityConfig{
		JWTIssuer: "game-member-api", AccessTokenTTLMin: 15, RefreshTokenTTLDays: 30,
		Argon2Time: 3, Argon2MemoryKB: 64 * 1024, Argon2Threads: 2, MaxConcurrentKDF: 8,
		PowTTLSec: 120, PowBaseDifficulty: 18, PowHighDifficulty: 22,
		FailWindowMin: 60, FailEscalateThreshold: 3, IPFailEscalateThreshold: 20,
		AccountLockThreshold: 10, AccountLockMin: 15,
		ChallengePerIPPerMin: 30, LoginPerIPPerMin: 20, RegisterPerIPPerHour: 5, RefreshPerIPPerMin: 30,
		MaxBiometricCredentials: 3, BiometricChallengeTTLSec: 120, CredentialFailLockThreshold: 5,
		PinFailLimit: 5,
	}
	return c
}

// Load reads the YAML config. Secrets can be overridden by env vars:
// MYSQL_PASSWORD, REDIS_PASSWORD, JWT_SECRET.
func Load(path string) (*Config, error) {
	c := defaults()
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read config: %w", err)
	}
	if err := yaml.Unmarshal(b, c); err != nil {
		return nil, fmt.Errorf("parse config: %w", err)
	}
	if v := os.Getenv("MYSQL_PASSWORD"); v != "" {
		c.MySQL.Password = v
	}
	if v := os.Getenv("REDIS_PASSWORD"); v != "" {
		c.Redis.Password = v
	}
	if v := os.Getenv("GAMESERVER_KEY"); v != "" {
		c.GameServer.Key = v
	}
	if v := os.Getenv("JWT_SECRET"); v != "" {
		c.Security.JWTSecret = v
	}
	if len(c.Security.JWTSecret) < 32 || c.Security.JWTSecret == "CHANGE_ME_TO_A_RANDOM_64_CHAR_STRING_CHANGE_ME_TO_A_RANDOM_64CH" {
		return nil, errors.New("security.jwt_secret 必須設定為至少 32 字元的隨機字串")
	}
	if r := c.Race; r.Enabled {
		if r.CycleSec < 60 || 86400%r.CycleSec != 0 || r.BetSec < 10 || r.PrepSec < 3 || r.RaceSec < 10 ||
			r.BetSec+r.PrepSec+r.RaceSec > r.CycleSec {
			return nil, errors.New("race 時間設定錯誤：cycle_sec 需 >= 60 且能整除 86400，bet_sec + prep_sec + race_sec 不可超過 cycle_sec")
		}
		for name, v := range map[string]float64{"odds_win": r.OddsWin, "odds_exacta": r.OddsExacta} {
			if x := v * 100; v <= 1 || math.Abs(x-math.Round(x)) > 1e-6 {
				return nil, fmt.Errorf("race.%s 必須大於 1 且最多兩位小數（目前 %v）", name, v)
			}
		}
	}
	if k := c.Keno; k.Enabled {
		if k.CycleSec < 60 || 86400%k.CycleSec != 0 || k.BetSec < 10 || k.DrawSec < 10 || k.BetSec+k.DrawSec > k.CycleSec {
			return nil, errors.New("keno 時間設定錯誤：cycle_sec 需 >= 60 且能整除 86400，bet_sec + draw_sec 不可超過 cycle_sec")
		}
		odds := map[string]float64{
			"odds_big_small": k.OddsBigSmall, "odds_sum_tie": k.OddsSumTie, "odds_odd_even": k.OddsOddEven,
			"odds_odd_even_tie": k.OddsOddEvenTie, "odds_up_down": k.OddsUpDown, "odds_up_down_tie": k.OddsUpDownTie, "odds_super": k.OddsSuper,
		}
		for spots := 1; spots <= 10; spots++ {
			row, ok := k.Paytable[spots]
			if !ok || len(row) == 0 {
				return nil, fmt.Errorf("keno.paytable 缺少 %d 星", spots)
			}
			for hits, v := range row {
				if hits < 0 || hits > spots {
					return nil, fmt.Errorf("keno.paytable %d 星不可設定中 %d 個", spots, hits)
				}
				odds[fmt.Sprintf("paytable %d星中%d", spots, hits)] = v
			}
		}
		for name, v := range odds {
			if x := v * 100; v <= 0 || math.Abs(x-math.Round(x)) > 1e-6 {
				return nil, fmt.Errorf("keno.%s 必須大於 0 且最多兩位小數（目前 %v）", name, v)
			}
		}
	}
	if c.Lottery.Balls < 7 || c.Lottery.Balls > 99 {
		return nil, errors.New("lottery.balls 必須介於 7 ~ 99")
	}
	for name, v := range map[string]float64{
		"odds_pick1": c.Lottery.OddsPick1, "odds_pick2": c.Lottery.OddsPick2, "odds_pick3": c.Lottery.OddsPick3,
		"odds_odd_even": c.Lottery.OddsOddEven, "odds_odd_even_tie": c.Lottery.OddsOddEvenTie,
		"odds_big_small": c.Lottery.OddsBigSmall, "odds_big_small_tie": c.Lottery.OddsBigSmallTie,
	} {
		if x := v * 100; v <= 0 || v > 100000 || math.Abs(x-math.Round(x)) > 1e-6 {
			return nil, fmt.Errorf("lottery.%s 必須大於 0 且最多兩位小數（目前 %v）", name, v)
		}
	}
	if c.Security.PowBaseDifficulty < 8 || c.Security.PowHighDifficulty > 28 {
		return nil, errors.New("pow difficulty 必須介於 8~28")
	}
	return c, nil
}
