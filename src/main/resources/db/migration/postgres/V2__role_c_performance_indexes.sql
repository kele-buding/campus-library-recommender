-- =====================================================================
-- V2（角色 C / C-W4-1）：馆藏分析与相似推荐常用查询索引
-- =====================================================================

-- 本人借阅记录、相似推荐历史集合按 student_id 过滤/分组
CREATE INDEX IF NOT EXISTS idx_loan_student_id ON loan (student_id);

-- 本人预约历史按 student_id 查询
CREATE INDEX IF NOT EXISTS idx_reservation_student_id ON reservation (student_id);
