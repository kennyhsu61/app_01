-- 賠率支援兩位小數（例如「和」1 賠 2.5）
ALTER TABLE lottery_bets MODIFY COLUMN odds DECIMAL(10,2) NOT NULL COMMENT '投注當下的賠率（可有兩位小數）';
