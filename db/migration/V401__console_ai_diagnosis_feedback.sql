-- V401：Console AI 诊断 Harness 有效性反馈表（H10 / H11）。
-- 仅保存受控枚举评级、有限原因码与脱敏快照引用，不采集业务原文或自由文本；强制租户 RLS 隔离。

CREATE TABLE batch.console_ai_diagnosis_feedback (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    operator_id     VARCHAR(64) NOT NULL,
    scenario        VARCHAR(32) NOT NULL,
    target_type     VARCHAR(32) NOT NULL,
    snapshot_ref    VARCHAR(32) NOT NULL,
    rating          VARCHAR(16) NOT NULL,
    reason_code     VARCHAR(32) NOT NULL,
    model_invoked   BOOLEAN NOT NULL DEFAULT FALSE,
    degraded        BOOLEAN NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_console_ai_diag_feedback_op_snap UNIQUE (tenant_id, operator_id, snapshot_ref),
    CONSTRAINT ck_console_ai_diag_feedback_rating CHECK (rating IN ('HELPFUL', 'NOT_HELPFUL')),
    CONSTRAINT ck_console_ai_diag_feedback_reason CHECK (
        reason_code IN (
            'ACCURATE_ROOT_CAUSE',
            'USEFUL_CHECK_ORDER',
            'MISSED_EVIDENCE',
            'INCORRECT_RANKING',
            'STALE_SNAPSHOT',
            'OTHER'
        )
    )
);

CREATE INDEX idx_console_ai_diag_feedback_tenant_created
    ON batch.console_ai_diagnosis_feedback (tenant_id, created_at DESC);

ALTER TABLE batch.console_ai_diagnosis_feedback ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_diagnosis_feedback FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_diagnosis_feedback_tenant_isolation ON batch.console_ai_diagnosis_feedback
    USING (tenant_id = current_setting('app.tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.tenant_id', true));

COMMENT ON TABLE batch.console_ai_diagnosis_feedback IS
    'Console AI 诊断有效性反馈表；仅记录受控场景/对象枚举、脱敏 snapshot_ref 与有限原因码，不存业务原文，按租户 RLS 隔离。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.scenario IS
    '诊断场景枚举（JOB_FAILED / JOB_STUCK / WORKFLOW_RUN / DEAD_LETTER / FILE_PIPELINE / CONFIG_RELEASE_DIFF / DAILY_HANDOVER）。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.target_type IS
    '诊断目标类型枚举（JOB_INSTANCE / WORKFLOW_RUN / DEAD_LETTER / FILE_RECORD / CONFIG_RELEASE / DAILY_REPORT）。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.model_invoked IS
    '本次诊断是否实际触发了受控外部模型排序调用（false 表示纯模板事实卡或零调用短路）。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.degraded IS
    '本次诊断是否发生降级回退至确定性模板事实卡。';
