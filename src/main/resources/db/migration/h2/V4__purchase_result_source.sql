-- 旧结果缺少来源信息，不能将其作为真实 FunctionGraph 的返回值展示。
ALTER TABLE purchase_result ADD COLUMN mock_mode BOOLEAN NOT NULL DEFAULT TRUE;
