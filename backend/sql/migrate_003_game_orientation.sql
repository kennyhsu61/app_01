-- 遊戲畫面方向：0=自動（跟隨手機旋轉） 1=直向 2=橫向
ALTER TABLE games ADD COLUMN orientation TINYINT NOT NULL DEFAULT 0 COMMENT '畫面方向 0=自動 1=直向 2=橫向' AFTER online;
