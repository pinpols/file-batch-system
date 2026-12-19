package io.github.pinpols.batch.orchestrator.infrastructure;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.orchestrator.config.OrchestratorKafkaConsumerConfiguration;

/**
 * Orchestrator 优雅停机状态。
 *
 * <p>用于两类场景：
 *
 * <ul>
 *   <li>应用关闭时自动进入 drain，拒绝新 launch / 新 dispatch。
 *   <li>运维手工先切 drain，再由网关摘流量。
 * </ul>
 */
@Slf4j
@Component
public class OrchestratorGracefulShutdown
        implements ApplicationListener<ContextClosedEvent>, ApplicationEventPublisherAware {

    private static final int DRAINING_BIT = Integer.MIN_VALUE;
    private static final int IN_FLIGHT_MASK = Integer.MAX_VALUE;

    private final KafkaListenerEndpointRegistry listenerRegistry;
    // 最高位表示 draining，低 31 位表示在途 launch 计数；准入、退出、开启排空与状态读取均在单一原子字上线性化，消除排空准入并发竞态。
    private final AtomicInteger state = new AtomicInteger(0);
    private volatile Instant drainingSince;
    private volatile String reason;

    // R3-P1-1：可选依赖,经 ApplicationEventPublisherAware 框架回调注入(非 @Autowired field)。
    // 容器内 Spring 调 setApplicationEventPublisher 注入;单测 new 该类时不调用 → 保持 null,
    // 下方所有用法均已 null 守护。
    private ApplicationEventPublisher eventPublisher;

    /** 对外稳定的 drain 状态契约。 */
    public record DrainStatus(
            boolean draining, Instant drainingSince, String reason, int inFlightLaunches, boolean drained) {}

    public OrchestratorGracefulShutdown(KafkaListenerEndpointRegistry listenerRegistry) {
        this.listenerRegistry = listenerRegistry;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.eventPublisher = applicationEventPublisher;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        try {
            startDraining("context-closed");
        } catch (RuntimeException ex) {
            // 上下文正在关闭时，即使 listener 尚未注册或 pause 失败，也不能阻止 Spring 继续关闭容器。
            String causeSummary = SwallowedExceptionLogger.summary(ex);
            log.error(
                    "failed to pause trigger launch listener during shutdown; Spring will close it with the context: {}",
                    causeSummary,
                    ex);
            beginDrainState("context-closed");
            publishReadiness(ReadinessState.REFUSING_TRAFFIC);
        }
    }

    public synchronized void startDraining(String source) {
        if (isDraining()) {
            return;
        }
        beginDrainState(source);
        try {
            triggerLaunchListener().pause();
        } catch (RuntimeException ex) {
            clearDrainFlag();
            drainingSince = null;
            reason = "drain-pause-failed";
            throw ex;
        }
        log.info("Orchestrator graceful shutdown initiated: draining=true, source={}", source);
        // 状态先拒绝新 launch，再请求 Kafka pause；已进入 listener 的消息由消费端延迟重投。
        publishReadiness(ReadinessState.REFUSING_TRAFFIC);
    }

    public synchronized void stopDraining(String source) {
        if (!isDraining()) {
            return;
        }
        triggerLaunchListener().resume();
        clearDrainFlag();
        drainingSince = null;
        reason = source;
        log.info("Orchestrator drain cancelled: source={}", source);
        publishReadiness(ReadinessState.ACCEPTING_TRAFFIC);
    }

    private MessageListenerContainer triggerLaunchListener() {
        MessageListenerContainer listener = listenerRegistry.getListenerContainer(
                OrchestratorKafkaConsumerConfiguration.TRIGGER_LAUNCH_LISTENER_ID);
        if (listener == null) {
            throw new IllegalStateException("Trigger launch Kafka listener is not registered");
        }
        return listener;
    }

    private void beginDrainState(String source) {
        drainingSince = BatchDateTimeSupport.utcNow();
        reason = source;
        state.updateAndGet(current -> current | DRAINING_BIT);
    }

    private void clearDrainFlag() {
        state.updateAndGet(current -> current & IN_FLIGHT_MASK);
    }

    private void publishReadiness(ReadinessState state) {
        if (eventPublisher == null) {
            return;
        }
        try {
            AvailabilityChangeEvent.publish(eventPublisher, this, state);
        } catch (RuntimeException ex) {
            ReadinessState failedState = state;
            String causeSummary = SwallowedExceptionLogger.summary(ex);
            log.warn("publish readiness state {} failed (non-fatal): {}", failedState, causeSummary);
        }
    }

    public boolean isDraining() {
        return (state.get() & DRAINING_BIT) != 0;
    }

    /**
     * 原子检查排空状态并登记在途 launch；若已进入排空则返回 {@code false} 且不增加在途计数。
     */
    public boolean tryEnterLaunch() {
        while (true) {
            int current = state.get();
            if ((current & DRAINING_BIT) != 0) {
                return false;
            }
            int inFlight = current & IN_FLIGHT_MASK;
            if (inFlight == IN_FLIGHT_MASK) {
                throw new IllegalStateException("inFlightLaunches overflow");
            }
            if (state.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    public void enterLaunch() {
        state.updateAndGet(current -> {
            int inFlight = current & IN_FLIGHT_MASK;
            if (inFlight == IN_FLIGHT_MASK) {
                throw new IllegalStateException("inFlightLaunches overflow");
            }
            return (current & DRAINING_BIT) | (inFlight + 1);
        });
    }

    public void exitLaunch() {
        state.updateAndGet(current -> {
            int inFlight = current & IN_FLIGHT_MASK;
            return inFlight > 0 ? (current & DRAINING_BIT) | (inFlight - 1) : current;
        });
    }

    public int inFlightLaunches() {
        return state.get() & IN_FLIGHT_MASK;
    }

    public DrainStatus status() {
        int snapshot = state.get();
        boolean isDraining = (snapshot & DRAINING_BIT) != 0;
        int inFlight = snapshot & IN_FLIGHT_MASK;
        return new DrainStatus(isDraining, drainingSince, reason, inFlight, isDraining && inFlight == 0);
    }
}
