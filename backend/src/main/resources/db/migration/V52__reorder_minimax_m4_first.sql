-- 将已持久化规划模型列表中的 MiniMax/MiniMax-M4 调整为第 1 顺位（其余模型保持原有顺位与加密密钥不变）
UPDATE system_settings
SET setting_value = (
    SELECT jsonb_agg(elem ORDER BY CASE WHEN elem->>'model' = 'MiniMax/MiniMax-M4' THEN 0 ELSE ord END)::text
    FROM jsonb_array_elements(setting_value::jsonb) WITH ORDINALITY AS t(elem, ord)
),
updated_by = 'system',
updated_at = CURRENT_TIMESTAMP
WHERE setting_key = 'planning.models.json'
  AND setting_value LIKE '%MiniMax/MiniMax-M4%';
