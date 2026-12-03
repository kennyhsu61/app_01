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
  KEY idx_user (user_id, id),
  KEY idx_payout (payout_status),
  CONSTRAINT fk_keno_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Keno 投注';
