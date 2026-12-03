-- ----------------------------------------------------------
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
