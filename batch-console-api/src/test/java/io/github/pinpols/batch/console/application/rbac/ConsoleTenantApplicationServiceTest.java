package io.github.pinpols.batch.console.application.rbac;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;

import io.github.pinpols.batch.console.application.config.ConsoleTenantConfigCopyService;
import io.github.pinpols.batch.console.application.ops.ConsoleTriggerProxyService;
import io.github.pinpols.batch.console.domain.file.mapper.FilePipelineMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTenantResponse;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.support.ConsolePasswordHasher;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowRunMapper;

/** 租户应用服务：共享 Worker 池回退开关的持久化与响应投影。 */
@ExtendWith(MockitoExtension.class)
@DisplayName("租户应用服务: 共享 Worker 池回退开关")
class ConsoleTenantApplicationServiceTest {

    @Mock
    private TenantMapper tenantMapper;

    @Mock
    private ConsoleUserAccountMapper userAccountMapper;

    @Mock
    private ConsolePasswordHasher passwordHasher;

    @Mock
    private JobInstanceMapper jobInstanceMapper;

    @Mock
    private FilePipelineMapper filePipelineMapper;

    @Mock
    private WorkflowRunMapper workflowRunMapper;

    @Mock
    private ConsoleTriggerProxyService triggerProxyService;

    @Mock
    private ConsoleTenantConfigCopyService configCopyService;

    @Mock
    private ConsoleTenantReadinessService readinessService;

    @Mock
    private ConsoleTenantGuard tenantGuard;

    @Mock
    private Environment environment;

    @InjectMocks
    private ConsoleTenantApplicationService service;

    @Test
    @DisplayName("更新租户时持久化回退开关并在响应中回读")
    void shouldPersistSharedWorkerFallbackOnUpdate() {
        when(tenantMapper.update("t1", "T1", "desc", Boolean.FALSE)).thenReturn(1);
        when(tenantMapper.selectByTenantId("t1"))
                .thenReturn(new TenantRow(1L, "t1", "T1", "ACTIVE", "desc", "admin", null, null, Boolean.FALSE));

        ConsoleTenantResponse response = service.updateTenant("t1", "T1", "desc", Boolean.FALSE);

        verify(tenantMapper).update("t1", "T1", "desc", Boolean.FALSE);
        assertThat(response.allowSharedWorkerFallback()).isFalse();
    }
}
