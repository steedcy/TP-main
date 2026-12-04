-- 规划模型服务调用完整审计日志表：记录每次目标理解、计划生成、局部重规划的完整脱敏输入、
-- 原始响应、规划理由(planRationale)、命中模型、耗时、Token 及调用状态，关联任务与时间线事件。
CREATE TABLE planning_model_call_logs (
    id BIGSERIAL PRIMARY KEY,
    request_id VARCHAR(128) NOT NULL,
    task_id BIGINT,
    task_code VARCHAR(64),
    task_event_id BIGINT,
    call_type VARCHAR(32) NOT NULL,
    provider VARCHAR(32),
    model_name VARCHAR(128),
    system_prompt TEXT,
    request_payload TEXT,
    raw_response TEXT,
    parsed_response TEXT,
    plan_rationale TEXT,
    status VARCHAR(32) NOT NULL,
    result_code VARCHAR(32),
    error_message TEXT,
    elapsed_ms BIGINT,
    input_tokens INT,
    output_tokens INT,
    total_tokens INT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_pmcl_task_id_created ON planning_model_call_logs(task_id, created_at ASC);
CREATE INDEX idx_pmcl_task_event_id ON planning_model_call_logs(task_event_id);
CREATE INDEX idx_pmcl_created_at ON planning_model_call_logs(created_at DESC);
CREATE INDEX idx_pmcl_call_type ON planning_model_call_logs(call_type);
CREATE INDEX idx_pmcl_status ON planning_model_call_logs(status);
CREATE INDEX idx_pmcl_model_name ON planning_model_call_logs(model_name);
CREATE INDEX idx_pmcl_task_code ON planning_model_call_logs(task_code);
