package io.github.pinpols.batch.orchestrator.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.orchestrator.config.OrchestratorKafkaConsumerConfiguration;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;

@DisplayName("OrchestratorDrainService 排空用例测试: 覆盖在途计数、启停排空与拒绝新启动")
class OrchestratorDrainServiceTest {

    private OrchestratorDrainService drainService;

    @BeforeEach
    void setUp() {
        KafkaListenerEndpointRegistry registry = mock(KafkaListenerEndpointRegistry.class);
        MessageListenerContainer listener = mock(MessageListenerContainer.class);
        when(registry.getListenerContainer(OrchestratorKafkaConsumerConfiguration.TRIGGER_LAUNCH_LISTENER_ID))
                .thenReturn(listener);
        OrchestratorGracefulShutdown gracefulShutdown = new OrchestratorGracefulShutdown(registry);
        drainService = new OrchestratorDrainService(gracefulShutdown);
    }

    @Test
    @DisplayName("在途启动计数与排空状态映射准确反映 draining、inFlightLaunches 与 drained")
    void shouldTrackInFlightLaunchesAndMapDrainStatus() {
        drainService.ensureAcceptingLaunches();
        drainService.enterLaunch();

        OrchestratorDrainService.DrainStatus enabled = drainService.enable();
        assertThat(enabled.draining()).isTrue();
        assertThat(enabled.inFlightLaunches()).isEqualTo(1);
        assertThat(enabled.drained()).isFalse();
        assertThatThrownBy(() -> drainService.ensureAcceptingLaunches()).isInstanceOf(BizException.class);

        drainService.exitLaunch();
        OrchestratorDrainService.DrainStatus drained = drainService.status();
        assertThat(drained.draining()).isTrue();
        assertThat(drained.inFlightLaunches()).isZero();
        assertThat(drained.drained()).isTrue();

        OrchestratorDrainService.DrainStatus disabled = drainService.disable();
        assertThat(disabled.draining()).isFalse();
        assertThat(disabled.inFlightLaunches()).isZero();
        assertThat(disabled.drained()).isFalse();
    }

    @Test
    @DisplayName("原子准入 acquireLaunchAdmission 在未排空时登记在途，已排空时抛出状态冲突不污染计数")
    void shouldAcquireLaunchAdmissionAtomicallyAndRejectWhenDraining() {
        drainService.acquireLaunchAdmission();
        assertThat(drainService.status().inFlightLaunches()).isEqualTo(1);

        drainService.enable();
        assertThatThrownBy(() -> drainService.acquireLaunchAdmission()).isInstanceOf(BizException.class);
        assertThat(drainService.status().inFlightLaunches()).isEqualTo(1);
        assertThat(drainService.status().drained()).isFalse();

        drainService.exitLaunch();
        assertThat(drainService.status().drained()).isTrue();
    }
}
