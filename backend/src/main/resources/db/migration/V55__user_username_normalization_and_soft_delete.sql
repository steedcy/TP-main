-- JSAICCSKCX-147 / JSAICCSKCX-148:
-- 1. 扩展 users.status 约束以支持软删除状态 DELETED（保留行以维系 operation_logs 外键）
-- 2. 移除区分大小写的 users_username_key 唯一约束
-- 3. 清理存量非删除行的大小写/空格重复用户名（非最早行追加 _dup_<id>，长度 ≤ 32）并归一化
-- 4. 建立部分唯一索引，确保软删除后允许复用相同用户名重新新建

ALTER TABLE users DROP CONSTRAINT IF EXISTS chk_users_status;
ALTER TABLE users ADD CONSTRAINT chk_users_status
    CHECK (status IN ('ACTIVE', 'INACTIVE', 'LOCKED', 'DELETED'));

ALTER TABLE users DROP CONSTRAINT IF EXISTS users_username_key;

WITH ranked AS (
    SELECT id,
           username,
           ROW_NUMBER() OVER (PARTITION BY LOWER(TRIM(username)) ORDER BY id ASC) AS rn
    FROM users
    WHERE status <> 'DELETED'
)
UPDATE users u
SET username = LEFT(LOWER(TRIM(r.username)), GREATEST(1, 32 - LENGTH('_dup_' || r.id::text))) || '_dup_' || r.id::text,
    updated_at = CURRENT_TIMESTAMP
FROM ranked r
WHERE u.id = r.id
  AND r.rn > 1;

UPDATE users
SET username = LOWER(TRIM(username)),
    updated_at = CURRENT_TIMESTAMP
WHERE status <> 'DELETED'
  AND username <> LOWER(TRIM(username));

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_username_active_lower_trim
    ON users (LOWER(TRIM(username)))
    WHERE status <> 'DELETED';
