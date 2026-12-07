-- 移除无法关闭深度思考的 MiniMax/MiniMax-M4，保留其余 4 个规划模型（qwen4-max -> kimi-k3.1-pro -> deepseek-v4.1-flash -> gpt-6.1-sol）
UPDATE system_settings
SET setting_value = COALESCE((
    SELECT jsonb_agg(elem ORDER BY ord)::text
    FROM jsonb_array_elements(setting_value::jsonb) WITH ORDINALITY AS t(elem, ord)
    WHERE COALESCE(elem->>'model', '') <> 'MiniMax/MiniMax-M4'
), setting_value),
updated_by = 'system',
updated_at = CURRENT_TIMESTAMP
WHERE setting_key = 'planning.models.json'
  AND setting_value LIKE '%MiniMax/MiniMax-M4%';
