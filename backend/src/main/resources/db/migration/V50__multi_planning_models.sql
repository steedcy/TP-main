-- 扩展 system_settings.setting_value 为 TEXT，支持保存任意多个规划模型配置 JSON（含加密 API Key）
ALTER TABLE system_settings ALTER COLUMN setting_value TYPE TEXT;

-- 默认切换为按顺位自动故障切换（千问 4 模型优先 -> gpt-6.1-sol 第 5 顺位兜底）
INSERT INTO system_settings (setting_key, setting_value, updated_by, updated_at)
VALUES
    ('planning.active.mode', 'AUTO_FAILOVER', 'system', CURRENT_TIMESTAMP),
    ('planning.fallback.enabled', 'true', 'system', CURRENT_TIMESTAMP)
ON CONFLICT (setting_key) DO UPDATE SET
    setting_value = EXCLUDED.setting_value,
    updated_by = EXCLUDED.updated_by,
    updated_at = CURRENT_TIMESTAMP;
