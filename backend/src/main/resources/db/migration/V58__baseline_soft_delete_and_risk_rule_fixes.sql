-- Round 3 (JSAICCSKCX-158, 162, 168):
-- 1. baseline_templates 增加软删除字段，并将 template_name 唯一约束改为仅针对未删除记录的部分唯一索引
-- 2. risk_rules 将 rule_code 唯一约束改为仅针对未删除记录的部分唯一索引（允许软删除后复用编码新建）
-- 3. RULE_CROSS_ZONE（跨区域连续服务）按 SRS V2.0.1 默认置为停用（enabled = FALSE）

ALTER TABLE baseline_templates ADD COLUMN IF NOT EXISTS deleted BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE baseline_templates ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS idx_baseline_templates_deleted ON baseline_templates (deleted);

DO $$
DECLARE
    con_name TEXT;
BEGIN
    SELECT c.conname INTO con_name
    FROM pg_constraint c
    JOIN pg_class t ON t.oid = c.conrelid
    JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = ANY(c.conkey)
    WHERE t.relname = 'baseline_templates'
      AND c.contype = 'u'
      AND a.attname = 'template_name'
    LIMIT 1;
    IF con_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE baseline_templates DROP CONSTRAINT %I', con_name);
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_baseline_templates_active_name
    ON baseline_templates (template_name)
    WHERE deleted = FALSE;

DO $$
DECLARE
    con_name TEXT;
BEGIN
    SELECT c.conname INTO con_name
    FROM pg_constraint c
    JOIN pg_class t ON t.oid = c.conrelid
    JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = ANY(c.conkey)
    WHERE t.relname = 'risk_rules'
      AND c.contype = 'u'
      AND a.attname = 'rule_code'
    LIMIT 1;
    IF con_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE risk_rules DROP CONSTRAINT %I', con_name);
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_risk_rules_active_code
    ON risk_rules (rule_code)
    WHERE deleted = FALSE;

UPDATE risk_rules
SET enabled = FALSE,
    updated_at = CURRENT_TIMESTAMP
WHERE rule_code = 'RULE_CROSS_ZONE'
  AND deleted = FALSE
  AND enabled = TRUE;
