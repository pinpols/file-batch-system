package io.github.pinpols.batch.console.domain.rbac.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;

import io.github.pinpols.batch.console.application.rbac.ConsoleTenantApplicationService;
import io.github.pinpols.batch.console.application.rbac.ConsoleTenantReadinessService;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.CreateTenantRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.UpdateTenantRequest;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

/** 租户接口：共享 Worker 池回退开关从请求传递到应用服务。 */
@ExtendWith(MockitoExtension.class)
@DisplayName("租户接口: 共享 Worker 池回退开关传递")
class ConsoleTenantControllerSharedFallbackTest {

    @Mock
    private ConsoleTenantApplicationService tenantService;

    @Mock
    private ConsoleTenantReadinessService readinessService;

    @Mock
    private ConsoleResponseFactory responseFactory;

    @InjectMocks
    private ConsoleTenantController controller;

    @Test
    @DisplayName("创建租户时把回退开关传给应用服务")
    void shouldPassFallbackFlagOnCreate() {
        CreateTenantRequest request = new CreateTenantRequest();
        request.setTenantId("t1");
        request.setTenantName("T1");
        request.setUsername("admin");
        request.setPassword("secret");
        request.setAllowSharedWorkerFallback(Boolean.FALSE);
        Authentication authentication = mock(Authentication.class);
        when(authentication.getName()).thenReturn("admin");

        controller.create(request, authentication);

        verify(tenantService)
                .provisionTenant(argThat(command -> Boolean.FALSE.equals(command.allowSharedWorkerFallback())), any());
    }

    @Test
    @DisplayName("更新租户时把回退开关传给应用服务")
    void shouldPassFallbackFlagOnUpdate() {
        UpdateTenantRequest request = new UpdateTenantRequest();
        request.setTenantName("T1");
        request.setDescription("desc");
        request.setAllowSharedWorkerFallback(Boolean.TRUE);

        controller.update("t1", request);

        verify(tenantService).updateTenant(eq("t1"), eq("T1"), eq("desc"), eq(Boolean.TRUE));
    }
}
