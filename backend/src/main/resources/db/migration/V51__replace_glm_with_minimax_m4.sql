-- 将已持久化的规划模型列表中的第 3 顺位 ZHIPU/GLM-5.4 替换为 MiniMax/MiniMax-M4（顺位与加密密钥不变）
UPDATE system_settings
SET setting_value = REPLACE(
        REPLACE(
            REPLACE(setting_value, '"qwen-zhipu-glm-5-4"', '"qwen-minimax-m4"'),
            '千问 ZHIPU/GLM-5.4', '千问 MiniMax/MiniMax-M4'
        ),
        'ZHIPU/GLM-5.4', 'MiniMax/MiniMax-M4'
    ),
    updated_by = 'system',
    updated_at = CURRENT_TIMESTAMP
WHERE setting_key = 'planning.models.json'
  AND setting_value LIKE '%ZHIPU/GLM-5.4%';
