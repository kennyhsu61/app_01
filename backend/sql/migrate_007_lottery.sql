-- 每日彩票（49 選 6，每天台灣時間 18:00 開獎，開獎前 30 分鐘停止投注）

-- 上下分紀錄加上來源：manual=玩家上下分、lottery_bet=彩票投注扣分、lottery_cancel=取消投注退回、
--   lottery_win=中獎派彩、lottery_tie=平局退回本金
ALTER TABLE wallet_orders ADD COLUMN source VARCHAR(20) NOT NULL DEFAULT 'manual' COMMENT '交易來源' AFTER op;
ALTER TABLE wallet_orders ADD COLUMN ref_id BIGINT UNSIGNED NULL COMMENT '關聯 ID（彩票為 lottery_bets.id）' AFTER source;
ALTER TABLE wallet_orders ADD KEY idx_source_ref (source, ref_id);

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
  odds             INT             NOT NULL COMMENT '投注當下的賠率（淨贏倍數，派彩 = 金額 x (賠率+1)）',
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
  KEY idx_user (user_id, id),
  KEY idx_payout (payout_status),
  CONSTRAINT fk_lottery_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='彩票投注';
