-- ==========================================================
--  會員登入系統  MySQL 8.0+ 資料表
--  字元集 utf8mb4；時間一律以 UTC 儲存（後端連線已設定 time_zone='+00:00'）
-- ==========================================================

CREATE DATABASE IF NOT EXISTS game_member
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE game_member;

-- ----------------------------------------------------------
-- 1. 會員
-- ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  account        VARCHAR(32)     NOT NULL COMMENT '登入帳號（一律小寫，4~20 碼英數底線）',
  password_hash  VARCHAR(255)    NOT NULL COMMENT 'Argon2id 雜湊（含 salt 與參數）',
  status         TINYINT         NOT NULL DEFAULT 1 COMMENT '1=正常 0=停用',
  role           TINYINT         NOT NULL DEFAULT 0 COMMENT '0=會員 1=管理員（可登入管理 APP 審核儲值）',
  register_ip    VARCHAR(45)     NOT NULL DEFAULT '' COMMENT '註冊 IP（支援 IPv6）',
  last_login_at  DATETIME(3)     NULL,
  last_login_ip  VARCHAR(45)     NOT NULL DEFAULT '',
  created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_account (account),
  KEY idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='會員';

-- ----------------------------------------------------------
-- 2. 指紋登入憑證（每帳號最多 3 組，由後端控制）
--    只儲存公鑰；私鑰存在手機 Android Keystore（硬體保護、不可匯出）
-- ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS biometric_credentials (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  credential_id  CHAR(32)        NOT NULL COMMENT '憑證 ID（隨機 128bit hex）',
  user_id        BIGINT UNSIGNED NOT NULL,
  name           VARCHAR(32)     NOT NULL COMMENT '使用者自訂名稱，例如：右手拇指',
  public_key     VARBINARY(600)  NOT NULL COMMENT 'EC P-256 公鑰（X.509 SubjectPublicKeyInfo DER）',
  device_id      VARCHAR(64)     NOT NULL COMMENT '綁定的裝置 ID',
  status         TINYINT         NOT NULL DEFAULT 1 COMMENT '1=有效 0=已移除',
  last_used_at   DATETIME(3)     NULL,
  revoked_at     DATETIME(3)     NULL,
  created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_credential_id (credential_id),
  KEY idx_user_status (user_id, status),
  CONSTRAINT fk_bio_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='指紋登入憑證';

-- ----------------------------------------------------------
-- 3. 登入 Session / Refresh Token（只存 SHA-256 雜湊）
-- ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS user_sessions (
  id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  session_id          CHAR(32)        NOT NULL COMMENT 'Session ID（同時寫入 JWT sid）',
  user_id             BIGINT UNSIGNED NOT NULL,
  refresh_token_hash  CHAR(64)        NOT NULL COMMENT 'Refresh Token secret 的 SHA-256',
  device_id           VARCHAR(64)     NOT NULL,
  login_method        VARCHAR(16)     NOT NULL COMMENT 'password / biometric / register',
  ip                  VARCHAR(45)     NOT NULL DEFAULT '',
  user_agent          VARCHAR(255)    NOT NULL DEFAULT '',
  expires_at          DATETIME(3)     NOT NULL,
  last_refresh_at     DATETIME(3)     NULL,
  revoked_at          DATETIME(3)     NULL,
  revoke_reason       VARCHAR(32)     NULL COMMENT 'logout / refresh_reuse / device_mismatch / user_disabled',
  created_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_session_id (session_id),
  KEY idx_user (user_id),
  KEY idx_expires (expires_at),
  CONSTRAINT fk_sess_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='登入 Session';

-- ----------------------------------------------------------
-- 4. 登入紀錄（風控稽核用，可定期歸檔）
-- ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS login_logs (
  id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id     BIGINT UNSIGNED NULL COMMENT '帳號不存在時為 NULL',
  account     VARCHAR(32)     NOT NULL,
  method      VARCHAR(16)     NOT NULL COMMENT 'password / biometric / register',
  success     TINYINT(1)      NOT NULL,
  reason      VARCHAR(32)     NOT NULL DEFAULT '' COMMENT 'no_user / bad_password / bad_signature / disabled',
  ip          VARCHAR(45)     NOT NULL DEFAULT '',
  device_id   VARCHAR(64)     NOT NULL DEFAULT '',
  user_agent  VARCHAR(255)    NOT NULL DEFAULT '',
  created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_user_time (user_id, created_at),
  KEY idx_account_time (account, created_at),
  KEY idx_ip_time (ip, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='登入紀錄';

-- ----------------------------------------------------------
-- 5. 遊戲清單（新增遊戲只需 INSERT，APP 不需改版）
-- ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS games (
  id          INT UNSIGNED  NOT NULL AUTO_INCREMENT,
  company     VARCHAR(32)   NOT NULL DEFAULT 'tigame' COMMENT '遊戲公司代碼（tigame=目前的遊戲平台）',
  game_id     INT           NULL COMMENT '遊戲 ID（遊戲平台 kind）',
  game_type   VARCHAR(32)   NULL COMMENT '1=百人遊戲 3=捕魚機遊戲 4=老虎機Slot',
  code        VARCHAR(32)   NOT NULL COMMENT '遊戲代碼',
  name        VARCHAR(64)   NOT NULL COMMENT '遊戲名稱',
  url         VARCHAR(512)  NOT NULL COMMENT '遊戲網址',
  icon_url    VARCHAR(512)  NOT NULL DEFAULT '' COMMENT '遊戲推廣圖網址（空白則 APP 使用內建圖）',
  sort_order  INT           NOT NULL DEFAULT 0,
  online      TINYINT       NULL COMMENT '0=未上線（用 url 進入） 1=已上線（由 gameserver API 取得網址）',
  orientation TINYINT       NOT NULL DEFAULT 0 COMMENT '畫面方向 0=自動 1=直向 2=橫向',
  status      TINYINT       NOT NULL DEFAULT 1 COMMENT '1=上架 0=下架',
  created_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_code (code),
  KEY idx_company (company)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='遊戲清單';

INSERT INTO games (game_id, game_type, code, name, url, icon_url, sort_order, online, status)
VALUES (1011, '1', 'stockwarrior', '當沖戰士', 'http://www.dev-game777.com/apps/stockwarrior/', '', 1, 0, 1)
ON DUPLICATE KEY UPDATE name = VALUES(name), url = VALUES(url);

-- ----------------------------------------------------------
-- 6. （建議）建立最小權限的 API 專用帳號，請修改密碼與來源主機
-- ----------------------------------------------------------
-- CREATE USER 'game_api'@'%' IDENTIFIED BY 'CHANGE_ME';
-- GRANT SELECT, INSERT, UPDATE ON game_member.* TO 'game_api'@'%';
-- FLUSH PRIVILEGES;

-- ----------------------------------------------------------
-- 7. （建議）定期清理過期資料，可放進排程
-- ----------------------------------------------------------
-- DELETE FROM user_sessions WHERE expires_at < UTC_TIMESTAMP() - INTERVAL 7 DAY;
-- DELETE FROM login_logs    WHERE created_at < UTC_TIMESTAMP() - INTERVAL 180 DAY;

-- ----------------------------------------------------------
-- 8. PIN 快速登入（同 migrate_002_pin.sql）
-- PIN 快速登入（每個帳號在每支裝置最多一組）
--   public_key：裝置金鑰（Android Keystore，不需指紋）—— 證明是同一支手機
--   pin_hash  ：Argon2id(HMAC-SHA256(伺服器 pepper, PIN)) —— PIN 只在伺服器驗證
--   連續錯誤達上限（預設 5 次）即刪除，需用密碼登入後重新設定
-- ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS pin_credentials (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  credential_id  CHAR(32)        NOT NULL COMMENT '憑證 ID（隨機 128bit hex）',
  user_id        BIGINT UNSIGNED NOT NULL,
  device_id      VARCHAR(64)     NOT NULL COMMENT '綁定的裝置 ID',
  public_key     VARBINARY(600)  NOT NULL COMMENT 'EC P-256 公鑰（X.509 SubjectPublicKeyInfo DER）',
  pin_hash       VARCHAR(255)    NOT NULL COMMENT 'Argon2id(HMAC(pepper, PIN))',
  fail_count     INT             NOT NULL DEFAULT 0 COMMENT '連續錯誤次數',
  last_used_at   DATETIME(3)     NULL,
  created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_credential_id (credential_id),
  UNIQUE KEY uk_user_device (user_id, device_id),
  CONSTRAINT fk_pin_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='PIN 快速登入';

-- ----------------------------------------------------------
-- 9. 上下分交易紀錄（同 migrate_005_wallet_orders.sql）
-- ----------------------------------------------------------
CREATE TABLE IF NOT EXISTS wallet_orders (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  order_id       VARCHAR(100)    NOT NULL COMMENT '送給平台的 orderid = agent + yyyyMMddHHmmssSSS + 帳號',
  user_id        BIGINT UNSIGNED NOT NULL,
  account        VARCHAR(32)     NOT NULL,
  op             TINYINT         NOT NULL COMMENT '2=上分 3=下分（同平台 s 值）',
  source         VARCHAR(20)     NOT NULL DEFAULT 'manual' COMMENT '交易來源',
  ref_id         BIGINT UNSIGNED NULL COMMENT '關聯 ID（彩票為 lottery_bets.id）',
  amount         DECIMAL(18,2)   NOT NULL,
  status         TINYINT         NOT NULL DEFAULT 0 COMMENT '0=處理中 1=成功 2=失敗 3=待確認',
  balance_after  DECIMAL(18,2)   NULL COMMENT '交易後查得的平台餘額',
  message        VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '平台回應摘要／失敗原因',
  ip             VARCHAR(45)     NOT NULL DEFAULT '',
  created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_order_id (order_id),
  KEY idx_user_created (user_id, created_at),
  KEY idx_status (status),
  KEY idx_source_ref (source, ref_id),
  CONSTRAINT fk_wallet_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='上下分交易紀錄';

-- ----------------------------------------------------------
-- 10. 每日彩票（同 migrate_007_lottery.sql）
-- ----------------------------------------------------------
-- 開獎紀錄：一天一期，期號 = 台灣日期 yyyyMMdd
CREATE TABLE IF NOT EXISTS lottery_draws (
  period       CHAR(8)      NOT NULL COMMENT '期號（台灣日期 yyyyMMdd）',
  draw_at      DATETIME(3)  NOT NULL COMMENT '預定開獎時間（UTC）',
  numbers      VARCHAR(32)  NOT NULL COMMENT '6 個開獎號碼，由小到大，逗號分隔',
  odd_count    TINYINT      NOT NULL COMMENT '單數個數',
  big_count    TINYINT      NOT NULL COMMENT '大（>25）個數',
  small_count  TINYINT      NOT NULL COMMENT '小（<25）個數',
  late         TINYINT      NOT NULL DEFAULT 0 COMMENT '1=開獎時服務未開啟，事後補開',
  drawn_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '實際產生號碼的時間',
  PRIMARY KEY (period)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='彩票開獎紀錄';

-- 投注紀錄
CREATE TABLE IF NOT EXISTS lottery_bets (
  id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id          BIGINT UNSIGNED NOT NULL,
  account          VARCHAR(32)     NOT NULL,
  period           CHAR(8)         NOT NULL COMMENT '期號',
  bet_type         VARCHAR(16)     NOT NULL COMMENT 'pick1 / pick2 / pick3 / odd_even / big_small',
  selection        VARCHAR(16)     NOT NULL COMMENT '選號（如 05,12）或 odd/even/big/small',
  amount           DECIMAL(18,2)   NOT NULL COMMENT '投注金額',
  odds             DECIMAL(10,2)   NOT NULL COMMENT '投注當下的賠率（可有兩位小數；派彩方式見 config lottery.payout_includes_stake）',
  status           TINYINT         NOT NULL DEFAULT 0 COMMENT '0=扣分處理中 1=已投注 2=已取消 3=投注失敗 4=未中獎 5=中獎 6=平局 7=取消處理中 8=待確認',
  payout           DECIMAL(18,2)   NOT NULL DEFAULT 0 COMMENT '應派彩金額（中獎=金額x(賠率+1)，平局=本金）',
  payout_status    TINYINT         NOT NULL DEFAULT 0 COMMENT '0=不需派彩 1=待派彩 2=已派彩 3=派彩待確認 4=派彩處理中',
  payout_attempts  INT             NOT NULL DEFAULT 0,
  bet_order_id     VARCHAR(100)    NULL COMMENT '扣分單號',
  refund_order_id  VARCHAR(100)    NULL COMMENT '取消退回單號',
  payout_order_id  VARCHAR(100)    NULL COMMENT '派彩單號',
  ip               VARCHAR(45)     NOT NULL DEFAULT '',
  created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  settled_at       DATETIME(3)     NULL,
  PRIMARY KEY (id),
  KEY idx_period_status (period, status),
  KEY idx_created (created_at),
  KEY idx_user (user_id, id),
  KEY idx_payout (payout_status),
  CONSTRAINT fk_lottery_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='彩票投注';

-- ----------------------------------------------------------
-- 11. 競速賽車（同 migrate_009_race.sql）
-- ----------------------------------------------------------
-- 競速賽車：8 台車，每場（預設 3 分鐘）有獨立 Round ID = 台灣日期 yyyyMMdd + 當天第幾場（4 碼）
CREATE TABLE IF NOT EXISTS race_rounds (
  round_id    CHAR(12)      NOT NULL COMMENT 'yyyyMMdd + 當天場次 0001~',
  start_at    DATETIME(3)   NOT NULL COMMENT '開始投注（UTC）',
  close_at    DATETIME(3)   NOT NULL COMMENT '停止投注、決定名次',
  race_at     DATETIME(3)   NOT NULL COMMENT '起跑（之後才公開結果）',
  finish_at   DATETIME(3)   NOT NULL COMMENT '比賽結束、結算派彩',
  track       TINYINT       NOT NULL COMMENT '1=城市 2=沙漠 3=夜間',
  seed        INT UNSIGNED  NOT NULL COMMENT '動畫用亂數種子（不影響名次）',
  status      TINYINT       NOT NULL DEFAULT 0 COMMENT '0=投注中 1=已決定名次 2=已結算',
  result      VARCHAR(32)   NULL COMMENT '名次順序的車號，例如 3,5,1,8,2,7,4,6',
  finish_ms   VARCHAR(128)  NULL COMMENT '依名次的完賽時間（毫秒）',
  late        TINYINT       NOT NULL DEFAULT 0 COMMENT '1=服務中斷，重新啟動後補開',
  drawn_at    DATETIME(3)   NULL,
  settled_at  DATETIME(3)   NULL,
  created_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (round_id),
  KEY idx_status (status),
  KEY idx_race_at (race_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='賽車場次';

CREATE TABLE IF NOT EXISTS race_bets (
  id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id          BIGINT UNSIGNED NOT NULL,
  account          VARCHAR(32)     NOT NULL,
  round_id         CHAR(12)        NOT NULL,
  bet_type         VARCHAR(16)     NOT NULL COMMENT 'win=獨贏（第 1 名） exacta=連贏（第 1-第 2 名，順序須正確）',
  selection        VARCHAR(8)      NOT NULL COMMENT 'win：車號 3；exacta：3-5',
  amount           DECIMAL(18,2)   NOT NULL,
  odds             DECIMAL(10,2)   NOT NULL COMMENT '投注當下賠率（含本金）',
  status           TINYINT         NOT NULL DEFAULT 0 COMMENT '0=扣分處理中 1=已投注 3=投注失敗 4=未中獎 5=中獎 8=待確認',
  payout           DECIMAL(18,2)   NOT NULL DEFAULT 0,
  payout_status    TINYINT         NOT NULL DEFAULT 0 COMMENT '0=不需派彩 1=待派彩 2=已派彩 3=派彩待確認 4=派彩處理中',
  payout_attempts  INT             NOT NULL DEFAULT 0,
  bet_order_id     VARCHAR(100)    NULL,
  payout_order_id  VARCHAR(100)    NULL,
  ip               VARCHAR(45)     NOT NULL DEFAULT '',
  created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  settled_at       DATETIME(3)     NULL,
  PRIMARY KEY (id),
  KEY idx_round_status (round_id, status),
  KEY idx_created (created_at),
  KEY idx_user (user_id, id),
  KEY idx_payout (payout_status),
  CONSTRAINT fk_race_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='賽車投注';

-- ----------------------------------------------------------
-- 12. Keno 彩票（同 migrate_010_keno.sql）
-- ----------------------------------------------------------
-- Keno 彩票：01~80 每期開出 20 個號碼，每 5 分鐘一期；期號 = 台灣日期 yyyyMMdd + 當天第幾期（4 碼）
CREATE TABLE IF NOT EXISTS keno_rounds (
  round_id    CHAR(12)      NOT NULL COMMENT 'yyyyMMdd + 當天期數 0001~',
  start_at    DATETIME(3)   NOT NULL COMMENT '開始投注（UTC）',
  close_at    DATETIME(3)   NOT NULL COMMENT '停止投注、產生開獎號碼（之後才公開）',
  done_at     DATETIME(3)   NOT NULL COMMENT '開獎動畫結束、結算派彩',
  status      TINYINT       NOT NULL DEFAULT 0 COMMENT '0=投注中 1=已開獎 2=已結算',
  numbers     VARCHAR(80)   NULL COMMENT '20 個開獎號碼（依開出順序，最後一個為超級號）',
  late        TINYINT       NOT NULL DEFAULT 0 COMMENT '1=服務中斷，重新啟動後補開',
  drawn_at    DATETIME(3)   NULL,
  settled_at  DATETIME(3)   NULL,
  created_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (round_id),
  KEY idx_status (status),
  KEY idx_close_at (close_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Keno 期數';

CREATE TABLE IF NOT EXISTS keno_bets (
  id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id          BIGINT UNSIGNED NOT NULL,
  account          VARCHAR(32)     NOT NULL,
  round_id         CHAR(12)        NOT NULL,
  bet_type         VARCHAR(16)     NOT NULL COMMENT 'pick=選號(1~10星) big_small=大小 odd_even=單雙 up_down=上下盤 super=超級號',
  selection        VARCHAR(40)     NOT NULL COMMENT 'pick：05,12,33；super：07；其他：big/small/odd/even/up/down/tie',
  amount           DECIMAL(18,2)   NOT NULL,
  odds             DECIMAL(12,2)   NOT NULL COMMENT '賠率（含本金）；選號為最高獎倍數，僅供顯示',
  paytable         VARCHAR(255)    NULL COMMENT '選號玩法下注當下的賠率表，例如 5:500,4:25,3:3',
  hits             TINYINT         NULL COMMENT '選號玩法中了幾個號碼',
  status           TINYINT         NOT NULL DEFAULT 0 COMMENT '0=扣分處理中 1=已投注 3=投注失敗 4=未中獎 5=中獎 8=待確認',
  payout           DECIMAL(18,2)   NOT NULL DEFAULT 0,
  payout_status    TINYINT         NOT NULL DEFAULT 0 COMMENT '0=不需派彩 1=待派彩 2=已派彩 3=派彩待確認 4=派彩處理中',
  payout_attempts  INT             NOT NULL DEFAULT 0,
  bet_order_id     VARCHAR(100)    NULL,
  payout_order_id  VARCHAR(100)    NULL,
  ip               VARCHAR(45)     NOT NULL DEFAULT '',
  created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  settled_at       DATETIME(3)     NULL,
  PRIMARY KEY (id),
  KEY idx_round_status (round_id, status),
  KEY idx_created (created_at),
  KEY idx_user (user_id, id),
  KEY idx_payout (payout_status),
  CONSTRAINT fk_keno_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Keno 投注';

-- ----------------------------------------------------------
-- 13. 主帳戶、帳戶明細、儲值申請（同 migrate_011_main_wallet.sql；users.role 已併入上方）
-- ----------------------------------------------------------
-- 主帳戶（每位會員一列；餘額不可為負）
CREATE TABLE IF NOT EXISTS wallets (
  user_id     BIGINT UNSIGNED NOT NULL,
  balance     DECIMAL(18,2)   NOT NULL DEFAULT 0,
  updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id),
  CONSTRAINT chk_wallet_balance CHECK (balance >= 0),
  CONSTRAINT fk_wallet_main_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='主帳戶點數';

-- 帳戶明細：主帳戶每一筆增減（與餘額變動在同一個交易內寫入）
CREATE TABLE IF NOT EXISTS wallet_ledger (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id        BIGINT UNSIGNED NOT NULL,
  type           VARCHAR(20)     NOT NULL COMMENT 'deposit / lottery_bet / lottery_cancel / lottery_win / race_bet / race_win / keno_bet / keno_win / tigame_in / tigame_out / tigame_refund',
  amount         DECIMAL(18,2)   NOT NULL COMMENT '增加為正、減少為負',
  balance_after  DECIMAL(18,2)   NOT NULL,
  ref_type       VARCHAR(20)     NOT NULL DEFAULT '' COMMENT 'deposit / lottery / race / keno / tigame',
  ref_id         VARCHAR(100)    NOT NULL DEFAULT '' COMMENT '關聯單號（注單 id、儲值單 id、轉點單號）',
  created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_user (user_id, id),
  KEY idx_ref (ref_type, ref_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='主帳戶明細';

-- 儲值申請：會員申請 → 管理員審核通過後加入主帳戶
CREATE TABLE IF NOT EXISTS deposit_requests (
  id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id           BIGINT UNSIGNED NOT NULL,
  account           VARCHAR(32)     NOT NULL,
  amount            DECIMAL(18,2)   NOT NULL,
  status            TINYINT         NOT NULL DEFAULT 0 COMMENT '0=待審核 1=已通過 2=已拒絕 3=已取消',
  note              VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '拒絕原因',
  ip                VARCHAR(45)     NOT NULL DEFAULT '',
  reviewer_id       BIGINT UNSIGNED NULL,
  reviewer_account  VARCHAR(32)     NULL,
  reviewer_ip       VARCHAR(45)     NULL,
  reviewed_at       DATETIME(3)     NULL,
  created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_status (status, id),
  KEY idx_reviewed (status, reviewed_at),
  KEY idx_user (user_id, id),
  CONSTRAINT fk_deposit_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='儲值申請';
