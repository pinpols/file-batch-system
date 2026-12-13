-- V400：为 Console AI 轮次表增加独立授权来源字段（auth_scope / resource_type / resource_id），
-- 避免复用 context_version 协议版本，支撑历史回放、续问与同租户分享的实时权限及对象级复核。

ALTER TABLE batch.console_ai_turn
    ADD COLUMN auth_scope VARCHAR(32),
    ADD COLUMN resource_type VARCHAR(32),
    ADD COLUMN resource_id VARCHAR(64);

ALTER TABLE batch.console_ai_turn
    ADD CONSTRAINT ck_console_ai_turn_auth_scope
        CHECK (auth_scope IS NULL OR auth_scope IN ('PUBLIC', 'TENANT', 'ADMIN'));

COMMENT ON COLUMN batch.console_ai_turn.auth_scope IS
    '轮次最小授权来源范围（PUBLIC=公开帮助文档，TENANT=同租户普通业务，ADMIN=管理员专属诊断；NULL 表示历史未标记轮次，非管理员读取时 fail-closed）。';
COMMENT ON COLUMN batch.console_ai_turn.resource_type IS
    '轮次绑定的白名单业务对象类型（WORKFLOW_RUN / JOB_INSTANCE / DEAD_LETTER），用于读取历史与分享时二次复核对象可见性。';
COMMENT ON COLUMN batch.console_ai_turn.resource_id IS
    '轮次绑定的业务对象 ID（仅服务端授权复核使用，不直接外发外部模型）。';
