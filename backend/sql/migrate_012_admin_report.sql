-- 管理後台查詢用索引：依時間查詢注單、結算報表、玩家建立日期、儲值審核時間
ALTER TABLE lottery_bets ADD KEY idx_created (created_at);
ALTER TABLE race_bets ADD KEY idx_created (created_at);
ALTER TABLE keno_bets ADD KEY idx_created (created_at);
ALTER TABLE users ADD KEY idx_created (created_at);
ALTER TABLE deposit_requests ADD KEY idx_reviewed (status, reviewed_at);
