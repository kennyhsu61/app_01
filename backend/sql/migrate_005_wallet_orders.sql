-- 上下分交易紀錄（每一筆對遊戲平台 s=2 上分 / s=3 下分的請求）
--   先寫入「處理中」再呼叫平台，平台沒有明確回應（逾時、斷線）時標記為「待確認」，需人工向平台核對，不可自動重送
CREATE TABLE IF NOT EXISTS wallet_orders (
  id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  order_id       VARCHAR(100)    NOT NULL COMMENT '送給平台的 orderid = agent + yyyyMMddHHmmssSSS + 帳號',
  user_id        BIGINT UNSIGNED NOT NULL,
  account        VARCHAR(32)     NOT NULL,
  op             TINYINT         NOT NULL COMMENT '2=上分 3=下分（同平台 s 值）',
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
  CONSTRAINT fk_wallet_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='上下分交易紀錄';
