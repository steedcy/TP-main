-- JSAICCSKCX-155 (BL-013 / SRS V2.0.1):
-- 1. 为 risk_rules 增加软删除字段 deleted / deleted_at，查询与评估仅加载未删除规则
-- 2. 新建 risk_rule_versions 历史快照表，并为现有 risk_rules 补录初始快照
-- 3. 新建 risk_rule_set_meta 全局单调递增规则集版本表（仅在新增、修改内容、启用历史版本或软删除时递增，启停不递增）

ALTER TABLE risk_rules ADD COLUMN IF NOT EXISTS deleted BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE risk_rules ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS idx_risk_rules_deleted ON risk_rules (deleted);

CREATE TABLE IF NOT EXISTS risk_rule_versions (
    id BIGSERIAL PRIMARY KEY,
    rule_code VARCHAR(64) NOT NULL,
    rule_version VARCHAR(16) NOT NULL,
    rule_content TEXT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    change_type VARCHAR(32) NOT NULL DEFAULT 'INIT',
    operator VARCHAR(64),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_risk_rule_versions_code_id ON risk_rule_versions (rule_code, id DESC);

INSERT INTO risk_rule_versions (rule_code, rule_version, rule_content, enabled, change_type, operator, created_at)
SELECT r.rule_code,
       r.rule_version,
       r.rule_content,
       r.enabled,
       'INIT',
       COALESCE(r.updated_by, 'SYSTEM'),
       COALESCE(r.updated_at, CURRENT_TIMESTAMP)
FROM risk_rules r
WHERE NOT EXISTS (
    SELECT 1 FROM risk_rule_versions v WHERE v.rule_code = r.rule_code
);

CREATE TABLE IF NOT EXISTS risk_rule_set_meta (
    id INTEGER PRIMARY KEY,
    current_version VARCHAR(16) NOT NULL DEFAULT 'V1.0',
    version_seq INTEGER NOT NULL DEFAULT 0,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

WITH seq_calc AS (
    SELECT COALESCE(SUM(
        CASE
            WHEN rule_version ~ '^V[0-9]+(\.[0-9]+)?$'
                THEN GREATEST(0, ROUND((CAST(REPLACE(rule_version, 'V', '') AS NUMERIC) - 1.0) * 10))::INTEGER
            ELSE 0
        END
        + CASE
            WHEN rule_code NOT IN ('RULE_ESCORT_SPECIAL_PASSENGER', 'RULE_CROSS_ZONE', 'RULE_RESOURCE_CRITICAL')
                THEN 1
            ELSE 0
        END
    ), 0)::INTEGER AS seq
    FROM risk_rules
)
INSERT INTO risk_rule_set_meta (id, current_version, version_seq, updated_at)
SELECT 1, 'V1.' || seq::TEXT, seq, CURRENT_TIMESTAMP
FROM seq_calc
ON CONFLICT (id) DO NOTHING;
