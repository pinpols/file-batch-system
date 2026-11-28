-- 配置审批引用同租户的发布版本。发布状态变化保留审批，物理清理按子表先于父表执行。

CREATE UNIQUE INDEX uq_config_release_tenant_id_id
    ON batch.config_release (tenant_id, id);

ALTER TABLE batch.config_approval
    ADD CONSTRAINT fk_config_approval_release_tenant
        FOREIGN KEY (tenant_id, release_id)
        REFERENCES batch.config_release (tenant_id, id)
        ON DELETE RESTRICT
        NOT VALID;

ALTER TABLE batch.config_approval
    VALIDATE CONSTRAINT fk_config_approval_release_tenant;

COMMENT ON CONSTRAINT fk_config_approval_release_tenant ON batch.config_approval IS
    '配置审批绑定同租户发布版本。审批存续期间保留其发布记录。';
