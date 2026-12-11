-- V399：Console AI 同租户只读会话分享快照表（仅同租户已登录成员可访问，支持有效期与撤销）。

CREATE TABLE batch.console_ai_conversation_share (
    share_token         VARCHAR(64) NOT NULL,
    tenant_id           VARCHAR(64) NOT NULL,
    conversation_id     VARCHAR(128) NOT NULL,
    owner_user_id       VARCHAR(64) NOT NULL,
    title               VARCHAR(160) NOT NULL DEFAULT 'AI conversation',
    max_turn_no         BIGINT NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at          TIMESTAMPTZ NOT NULL,
    revoked_at          TIMESTAMPTZ,
    CONSTRAINT pk_console_ai_conversation_share PRIMARY KEY (tenant_id, share_token),
    CONSTRAINT fk_console_ai_share_conversation
        FOREIGN KEY (tenant_id, conversation_id)
        REFERENCES batch.console_ai_conversation (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_console_ai_share_turn_no CHECK (max_turn_no > 0),
    CONSTRAINT ck_console_ai_share_expiry CHECK (expires_at > created_at)
);

CREATE INDEX idx_console_ai_share_owner_conv
    ON batch.console_ai_conversation_share (tenant_id, conversation_id, owner_user_id, created_at DESC);
CREATE INDEX idx_console_ai_share_expiry
    ON batch.console_ai_conversation_share (expires_at);

ALTER TABLE batch.console_ai_conversation_share ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_conversation_share FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_conversation_share_tenant_isolation ON batch.console_ai_conversation_share
    USING (tenant_id = current_setting('app.tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true));

COMMENT ON TABLE batch.console_ai_conversation_share IS
    'Console AI 同租户只读分享快照；按租户 RLS 隔离，仅允许同租户已登录成员查看 max_turn_no 之前的历史轮次，支持到期自动失效与主动撤销。';
COMMENT ON COLUMN batch.console_ai_conversation_share.share_token IS
    '256 位密码学随机 URL 安全分享令牌。';
COMMENT ON COLUMN batch.console_ai_conversation_share.max_turn_no IS
    '创建分享时的最大轮次边界，防止创建者后续追加的私有提问泄露到历史分享链接。';
COMMENT ON COLUMN batch.console_ai_conversation_share.revoked_at IS
    '主动撤销时间；非空后分享链接立即失效。';
