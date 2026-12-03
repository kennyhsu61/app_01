-- 遊戲公司：日後可接入多家遊戲公司，進入遊戲時依 company 呼叫對應公司的 API
-- 目前所有遊戲都是 tigame（使用 config.yaml 的 gameserver 設定）
ALTER TABLE games ADD COLUMN company VARCHAR(32) NOT NULL DEFAULT 'tigame' COMMENT '遊戲公司代碼（tigame=目前的遊戲平台）' AFTER id;
ALTER TABLE games ADD KEY idx_company (company);
UPDATE games SET company = 'tigame';
