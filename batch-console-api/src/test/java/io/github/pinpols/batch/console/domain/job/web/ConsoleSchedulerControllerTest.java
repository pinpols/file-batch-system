package io.github.pinpols.batch.console.domain.job.web;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.pinpols.batch.common.dto.ResponseMeta;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.contract.response.ops.ConsoleSchedulerCommandResponse;
import io.github.pinpols.batch.console.application.contract.response.ops.ConsoleTriggerActionResponse;
import io.github.pinpols.batch.console.application.ops.ConsoleTriggerProxyService;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleApiExceptionHandler;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/** P2: ConsoleSchedulerController status / pause-all / resume-all 透传。 */
@DisplayName("调度器控制器: 运行状态查询与全局暂停恢复的转发")
@ExtendWith(MockitoExtension.class)
class ConsoleSchedulerControllerTest {

    @Mock
    private ConsoleTriggerProxyService proxy;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ConsoleResponseFactory responseFactory = new ConsoleResponseFactory(requestMetadataResolver);
        ConsoleApiExceptionHandler exceptionHandler = ConsoleApiExceptionHandler.forStandaloneTest(responseFactory);
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));
        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleSchedulerController(proxy, responseFactory))
                .setControllerAdvice(exceptionHandler)
                .build();
    }

    @Test
    @DisplayName("查询调度器运行状态并回包, 字段名与生产接口对齐")
    void shouldReturnSchedulerState_whenStatusQueried() throws Exception {
        // 下游 TriggerManagementController 真实返回键为 status（非 state），DTO 对齐生产 wire。
        when(proxy.schedulerStatus()).thenReturn(new ConsoleSchedulerCommandResponse("RUNNING"));
        mockMvc.perform(get("/api/console/scheduler/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));
    }

    @Test
    @DisplayName("全局暂停与全局恢复分别下发, 两次调用各自触达下游")
    void shouldPauseAllAndResumeAll_whenBothRequested() throws Exception {
        when(proxy.schedulerPauseAll()).thenReturn(new ConsoleSchedulerCommandResponse("ALL_PAUSED"));
        when(proxy.schedulerResumeAll()).thenReturn(new ConsoleSchedulerCommandResponse("ALL_RESUMED"));
        mockMvc.perform(post("/api/console/scheduler/pause-all")).andExpect(status().isOk());
        mockMvc.perform(post("/api/console/scheduler/resume-all")).andExpect(status().isOk());
        verify(proxy).schedulerPauseAll();
        verify(proxy).schedulerResumeAll();
    }

    @Test
    @DisplayName("租户粒度暂停与恢复按 tenantId 下发")
    void shouldPauseTenantAndResumeTenant_whenRequested() throws Exception {
        when(proxy.pauseByTenant("ta")).thenReturn(new ConsoleTriggerActionResponse("ta", null, "TENANT_PAUSED"));
        when(proxy.resumeByTenant("ta")).thenReturn(new ConsoleTriggerActionResponse("ta", null, "TENANT_RESUMED"));

        mockMvc.perform(post("/api/console/scheduler/pause-tenant").param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantId").value("ta"))
                .andExpect(jsonPath("$.data.status").value("TENANT_PAUSED"));

        mockMvc.perform(post("/api/console/scheduler/resume-tenant").param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantId").value("ta"))
                .andExpect(jsonPath("$.data.status").value("TENANT_RESUMED"));

        verify(proxy).pauseByTenant("ta");
        verify(proxy).resumeByTenant("ta");
    }
}
