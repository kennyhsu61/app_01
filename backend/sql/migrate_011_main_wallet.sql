-- 主帳戶點數、帳戶明細、儲值申請、管理員角色
-- 賽車 / Keno / 彩票都使用主帳戶點數；TiGame 老虎機進入時把主帳戶點數全部轉入，離開時轉回

ALTER TABLE users ADD COLUMN role TINYINT NOT NULL DEFAULT 0 COMMENT '0=會員 1=管理員（可登入管理 APP 審核儲值）' AFTER status;
UPDATE users SET role = 1 WHERE account = 'kenny';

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
  KEY idx_user (user_id, id),
  CONSTRAINT fk_deposit_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='儲值申請';
