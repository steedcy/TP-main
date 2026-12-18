-- BL-013 / SRS V2.0.1 / JSAICCSKCX-156：将通用协同服务任务族中文名称统一更名为“通用任务”（编码保持 GENERAL_SERVICE）
UPDATE task_definitions
SET task_name = '通用任务',
    updated_at = CURRENT_TIMESTAMP
WHERE definition_code = 'GENERAL_SERVICE';
