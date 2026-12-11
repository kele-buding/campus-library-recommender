-- =====================================================================
-- V2（角色 C / C-W4-1）：馆藏分析与相似推荐常用查询索引（H2 同构）
-- =====================================================================

CREATE INDEX IF NOT EXISTS idx_loan_student_id ON loan (student_id);
CREATE INDEX IF NOT EXISTS idx_reservation_student_id ON reservation (student_id);
