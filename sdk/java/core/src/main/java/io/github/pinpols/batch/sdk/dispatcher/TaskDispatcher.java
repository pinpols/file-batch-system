package io.github.pinpols.batch.sdk.dispatcher;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.MDC;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.sdk.client.BatchPlatformClient;
import io.github.pinpols.batch.sdk.client.BatchPlatformClientConfig;
import io.github.pinpols.batch.sdk.idempotent.Idempotent;
import io.github.pinpols.batch.sdk.idempotent.SdkIdempotencyStore;
import io.github.pinpols.batch.sdk.idempotent.SdkIdempotentHandler;
import io.github.pinpols.batch.sdk.internal.ExceptionLogSummary;
import io.github.pinpols.batch.sdk.internal.PlatformHttpClient;
import io.github.pinpols.batch.sdk.internal.PlatformHttpException;
import io.github.pinpols.batch.sdk.internal.SdkEmptyValues;
import io.github.pinpols.batch.sdk.internal.SdkJsonMapperFactory;
import io.github.pinpols.batch.sdk.internal.ThrottledLogger;
import io.github.pinpols.batch.sdk.retry.RetryOn;
import io.github.pinpols.batch.sdk.retry.SdkRetryableHandler;
import io.github.pinpols.batch.sdk.task.CancellationSignal;
import io.github.pinpols.batch.sdk.task.ProgressReporter;
import io.github.pinpols.batch.sdk.task.SdkDependencyResultReference;
import io.github.pinpols.batch.sdk.task.SdkErrorCode;
import io.github.pinpols.batch.sdk.task.SdkSchedulingContext;
import io.github.pinpols.batch.sdk.task.SdkTaskContext;
import io.github.pinpols.batch.sdk.task.SdkTaskHandler;
import io.github.pinpols.batch.sdk.task.SdkTaskResult;
import io.github.pinpols.batch.sdk.task.SdkTaskTypeDescriptor;

/**
 * 任务派发器 — Kafka consumer 收到 {@link TaskDispatchMessage} 后:claim → execute handler → report。
 *
 * <p>关键设计:
 *
 * <ul>
 *   <li>**固定线程池**({@link BatchPlatformClientConfig#getMaxConcurrentTasks()} 大小),防 worker 进程被无限并发拖垮
 *   <li>handler 抛任何异常都被 catch + 转 {@link SdkTaskResult#fail(Throwable)} + report failure →
 *       orchestrator 推 FAILED
 *   <li>找不到 handler 的 taskType → report failure "no handler for taskType=X" + log ERROR(诊断用)
 *   <li>graceful shutdown:`stop()` 不接新消息,等当前 in-flight 任务完成(timeout 30s)再关线程池
 * </ul>
 *
 * <p>容量信号覆盖 queued、claiming 和 running 三个阶段，而不是只统计已经 claim 的任务：平台或网络变慢时，线程可能全部堵在 claim，
 * 此时如果仍持续提交 Kafka 消息，offset 会先于实际执行被提交，进程重启后平台也无法通过 lease 找回这些任务。因而容量不足必须返回 retry，
 * 让 consumer 保留 offset；只有完成 report 或明确放弃后才释放 permit。
 */
@Slf4j
public class TaskDispatcher {

    private final BatchPlatformClientConfig config;
    private final PlatformHttpClient httpClient;
    private final Map<String, SdkTaskHandler> handlers;
    private final ExecutorService executor;

    private static final String KEY_ERROR_CODE = "errorCode";
    private static final String KEY_WORKER_ID = "workerId";
    private static final String KEY_PARTITION_INVOCATION_ID = "partitionInvocationId";
    private static final String KEY_MESSAGE = "message";
    private static final ObjectMapper RESULT_SUMMARY_MAPPER = SdkJsonMapperFactory.create();
    private static final ObjectMapper CLAIM_PAYLOAD_MAPPER = SdkJsonMapperFactory.create();
    private static final TypeReference<Map<String, Object>> CLAIM_PAYLOAD_TYPE = new TypeReference<>() {};

    /**
     * P0 backpressure 关键约束:把「已提交到 executor 但尚未跑完」的消息计入容量。{@link Executors#newFixedThreadPool}
     * 的工作队列无界,单看 {@link #inFlight}(CLAIM 成功后才加)在平台 5xx / claim 慢 / HTTP 阻塞时无法限流——worker 线程全部阻塞在
     * claim,inFlight 始终低,consumer 仍会持续把消息写入无界队列并提交 offset;一旦进程崩溃,这些 「已提交 offset 但从未 CLAIM」的任务没有
     * lease,orchestrator 的 lease-timeout 重投无法覆盖(TaskTimeoutEnforcer 只扫 task_status='RUNNING')。故在
     * {@link #onMessage} 提交前 {@code tryAcquire} 一个 permit,涵盖 queued+claiming+running; 无 permit 直接
     * {@code RETRY_LATER}(不提交 offset),permit 在 runnable 完整跑完后释放。
     */
    private final Semaphore capacity;

    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    // 执行占位早于 CLAIM；与续租集合分开，避免为尚未认领的任务续租。
    private final Set<Long> activeDispatches = ConcurrentHashMap.newKeySet();

    /**
     * Lane J:高频路径(claim 5xx 重试、平台态门控、4xx 持续等)log 节流;同 key 在 60s 内只放行第一条, 其余抑制并计数,下次放行附 suppressed
     * 计数。窗口选 60s 是「日志可读性 + 保留运维线索」之间的折中。
     */
    private final ThrottledLogger throttledLog = ThrottledLogger.create(log, Duration.ofSeconds(60));

    /**
     * SDK-P4-1:in-flight task 的取消信号表。{@link LeaseRenewalScheduler} 读到 renew response 的 {@code
     * cancelRequested=true} 或 lease 被回收(404/410)时,经 {@link #markCancelled(Long)} 翻转;handler 在长循环里调
     * {@code ctx.isCancelled()} 感知,主动停。
     */
    private final Map<Long, CancellationSignal> cancellations = new ConcurrentHashMap<>();

    /**
     * SDK-P4-2:in-flight task 的进度上报槽表。handler 经 {@code ctx.reportProgress(..)} 写最新快照;{@link
     * LeaseRenewalScheduler} 每次续租 tick 经 {@link #progressSnapshot(Long)} 读出,作为 renew 请求体的 {@code
     * details} 捎给平台。task 结束随 cancellations 一起清理。
     */
    private final Map<Long, ProgressReporter> progressReporters = new ConcurrentHashMap<>();

    /**
     * taskId → partitionInvocationId 内存映射。CLAIM 成功后存入当前响应的权威调用标识，renew/report 必须带上(平台 R3-P1-10/R3-P0-5 对分区任务强制该不变量:缺失 → renew 返 false→409→ 不续租→lease
     * 超时→分区任务被重派双跑;report 缺失则 late-invocation CAS 防覆盖守卫被跳过)。task 结束随其它槽表一起清。
     */
    private final Map<Long, String> partitionInvocations = new ConcurrentHashMap<>();

    /** P0 hardening:stop() 后置 true,onMessage 拒新消息(Zeebe JobWorker.close 模式)。 */
    private final AtomicBoolean draining = new AtomicBoolean(false);

    /**
     * CLAIM 鉴权失效、持续契约错误或执行线程 Error 后拒绝新派发，等待宿主重启。
     * 与 {@link #draining} 的主动停止不同，fatal 不随平台恢复指令清除；消息保留消费位点等待恢复。
     */
    private final TaskDispatcherRetryCoordinator retryCoordinator;

    /**
     * SDK Phase 2 §2.4:平台指令驱动的 4 态状态机。心跳回包(见 {@link HeartbeatDirective})每次 tick 更新此态; {@code PAUSED}
     * / {@code DRAINING} 时 {@link #onMessage} 拒新任务,{@link KafkaTaskConsumer} 据此 pause partition(不丢
     * offset,可恢复)。区别于 {@link #draining}(本地主动 stop)/ retry coordinator fatal(不可恢复鉴权失效)。
     */
    private final AtomicReference<WorkerRuntimeState> platformState = new AtomicReference<>(WorkerRuntimeState.NORMAL);

    /** MDC keys 公开给测试断言。 */
    static final String MDC_TRACE_ID = "traceId";

    static final String MDC_TENANT_ID = "tenantId";
    static final String MDC_TASK_ID = "taskId";

    /** 当前正在执行的 taskId 快照 — 给 {@link LeaseRenewalScheduler} 读。 */
    public Set<Long> inFlightTaskIds() {
        return Set.copyOf(inFlight);
    }

    /** 当前 in-flight 任务数 — 给 {@link HeartbeatScheduler} 读。 */
    public int inFlightCount() {
        return inFlight.size();
    }

    /**
     * SDK Phase 2 §2.4:心跳回包驱动状态机。由 {@link HeartbeatScheduler} 每次 tick 调用,把平台指令映射到 {@link
     * WorkerRuntimeState};态变化时 log INFO(运维可见 console 暂停 / 排空的秒级生效)。
     */
    public void applyPlatformDirective(HeartbeatDirective directive) {
        if (directive == null) return;
        WorkerRuntimeState next = directive.toRuntimeState();
        WorkerRuntimeState prev = platformState.getAndSet(next);
        if (prev != next) {
            log.info(
                    "platform directive: worker runtime state {} -> {} (platformStatus={}, shouldDrain={})",
                    prev,
                    next,
                    directive.platformStatus(),
                    directive.shouldDrain());
        }
    }

    /** 当前平台指令态 — 给 {@link KafkaTaskConsumer} backpressure 与测试读。 */
    public WorkerRuntimeState platformState() {
        return platformState.get();
    }

    /** 平台是否允许认领新任务(NORMAL / DEGRADED 是,PAUSED / DRAINING 否)。 */
    public boolean platformAcceptsNewTasks() {
        return platformState.get().acceptsNewTasks();
    }

    public TaskDispatcher(
            BatchPlatformClientConfig config, Map<String, SdkTaskHandler> handlers, PlatformHttpClient httpClient) {
        this(config, handlers, httpClient, null);
    }

    /**
     * SDK-P5 auto-wrap:注册时自动探测 handler 上的 {@link Idempotent} / {@link RetryOn} 注解并织入装饰器,接入方无需手工
     * {@code wrap}。织入顺序固定为幂等缓存、开始确认、业务重试；缓存命中不触发外部动作的开始标记。
     * 只有当前调用证明可安全重复时才执行注解重试，成功后记一次幂等。
     *
     * @param idempotencyStore 声明式幂等所需的去重存储;若没有任何 handler 标 {@link Idempotent} 可传 {@code null},否则在此构造期
     *     fail-fast(见 {@link SdkIdempotentHandler#wrapAround})
     */
    public TaskDispatcher(
            BatchPlatformClientConfig config,
            Map<String, SdkTaskHandler> handlers,
            PlatformHttpClient httpClient,
            SdkIdempotencyStore idempotencyStore) {
        this.config = config;
        this.httpClient = httpClient;
        Map<String, SdkTaskHandler> decorated = new HashMap<>(handlers.size());
        handlers.forEach((type, handler) -> decorated.put(type, decorate(handler, idempotencyStore, httpClient)));
        this.handlers = Map.copyOf(decorated);
        this.retryCoordinator = new TaskDispatcherRetryCoordinator(config, httpClient, throttledLog);
        this.executor =
                Executors.newFixedThreadPool(config.getMaxConcurrentTasks(), namedThreadFactory("batch-sdk-dispatch"));
        // permit 数 == 线程数:提交即占 permit,跑满 max 后 onMessage 返回 RETRY_LATER → 不提交 offset + pause partition,
        // 无界工作队列因此永不堆积(submit 数被 permit 卡在 max 以内)。
        this.capacity = new Semaphore(config.getMaxConcurrentTasks());
    }

    /**
     * 按声明式注解给单个 handler 织入装饰器链。两个 {@code wrapAround} 的 {@code source} 都传原始 {@code h}(注解只在原始 class 上),
     * {@code delegate} 串起来形成 idempotent(startGuard(retry(h)))，缓存命中不写开始标记。
     */
    private static SdkTaskHandler decorate(SdkTaskHandler h, SdkIdempotencyStore store, PlatformHttpClient httpClient) {
        SdkTaskHandler chain = SdkRetryableHandler.wrapAround(h, h);
        // 已缓存结果直接返回；仅真正进入业务重试单元时才确认一次当前 invocation 的开始标记。
        chain = new ExecutionStartGuard(chain, httpClient);
        return SdkIdempotentHandler.wrapAround(h, chain, store);
    }

    private record ExecutionStartGuard(SdkTaskHandler delegate, PlatformHttpClient httpClient)
            implements SdkTaskHandler {
        @Override
        public String taskType() {
            return delegate.taskType();
        }

        @Override
        public boolean isSafeToReplay(SdkTaskContext ctx) {
            return delegate.isSafeToReplay(ctx);
        }

        @Override
        public SdkTaskResult execute(SdkTaskContext ctx) {
            if (!isSafeToReplay(ctx)) {
                Object rawInvocation = ctx.runtimeAttributes().get(KEY_PARTITION_INVOCATION_ID);
                if (!(rawInvocation instanceof String invocationId) || SdkEmptyValues.isBlank(invocationId)) {
                    throw new ExecutionStartNotConfirmedException(
                            "claimed non-idempotent execution has no current invocation", null);
                }
                Map<String, Object> body = Map.of(
                        MDC_TENANT_ID,
                        ctx.tenantId(),
                        KEY_WORKER_ID,
                        ctx.workerId(),
                        KEY_PARTITION_INVOCATION_ID,
                        invocationId);
                try {
                    httpClient.markNonIdempotentExecutionStarted(ctx.taskId(), body);
                } catch (IOException ex) {
                    throw new ExecutionStartNotConfirmedException(
                            "non-idempotent execution start was not confirmed", ex);
                }
            }
            return delegate.execute(ctx);
        }

        @Override
        public void cancel(String taskInstanceId) {
            delegate.cancel(taskInstanceId);
        }

        @Override
        public SdkTaskTypeDescriptor descriptor() {
            return delegate.descriptor();
        }
    }

    private static final class ExecutionStartNotConfirmedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private ExecutionStartNotConfirmedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** dispatcher 对单条派单消息的处理决定,由 Kafka consumer 决定是否提交 offset。 */
    public enum DispatchDecision {
        /** 已认领或确认无需再次认领，offset 可前移。 */
        SUBMITTED,
        /** 消息本身不可恢复,跳过并提交 offset,避免 poison message 卡住分区。 */
        DROP_TERMINAL,
        /**
         * 瞬时背压(容量满 / 平台 PAUSED / draining / executor 拒收):offset 不前移。Kafka consumer 据此 seek 回本条 + pause
         * 分区(**可恢复**),容量 / 平台 / HTTP 恢复后由 {@link
         * io.github.pinpols.batch.sdk.dispatcher.KafkaTaskConsumer#applyBackpressure()} resume,从原
         * offset 续消费,不丢任务。
         */
        RETRY_LATER,
        /**
         * 当前无法确认可提交的消息：保留 offset，暂缓对应分区并等待重试。
         */
        WITHHOLD
    }

    /** 等待后台认领结果后返回位点决定；业务执行仍在工作线程中进行。 */
    public DispatchDecision onMessage(TaskDispatchMessage msg) {
        if (draining.get() || retryCoordinator.isFatal()) {
            // P0 hardening:已发起 stop 或 P1-2 fail-fast 后,不接新消息
            log.info(
                    "dispatcher {} , skipping new dispatch msg taskId={}, jobCode={}",
                    retryCoordinator.isFatal() ? "fatal" : "draining",
                    msg == null ? null : msg.taskId(),
                    msg == null ? null : msg.jobCode());
            return DispatchDecision.RETRY_LATER;
        }
        if (!platformState.get().acceptsNewTasks()) {
            // Phase 2 §2.4:平台 PAUSED / DRAINING — 拒新任务。正常路径下 KafkaTaskConsumer 已 pause partition
            // 不再投递,此处是防御性回退(pause 生效前可能有消息已在途)。高频路径走 throttledLog 避免重复日志。
            throttledLog.info(
                    "platform_state_" + platformState.get(),
                    "dispatcher platformState={}, skipping new dispatch msg taskId={}",
                    platformState.get(),
                    msg == null ? null : msg.taskId());
            return DispatchDecision.RETRY_LATER;
        }
        try {
            msg.validate();
        } catch (IllegalArgumentException ex) {
            log.warn("skipping invalid dispatch message: {}", ExceptionLogSummary.of(ex));
            return DispatchDecision.DROP_TERMINAL;
        }
        // Lane J §J1:租户自检 fail-safe。Kafka topic 模式 `batch.task.dispatch.<tenant>.*` + consumer group
        // + ACL 已隔离;若 consumer group 配置失误或 ACL 漂移导致拿到非本租户消息,这里 ERROR + WITHHOLD:
        // 不 ack offset 留给后续 redeliver / 人工介入,本进程不处理避免串任务。
        // 不提交该消息，consumer 仅暂停所属分区并等待重试。
        if (!config.getTenantId().equals(msg.tenantId())) {
            throttledLog.error(
                    "tenant_mismatch",
                    "foreign-tenant message withheld: configured={} got={} taskId={} — possible ACL drift or"
                            + " consumer group misconfiguration; offset will not be committed",
                    config.getTenantId(),
                    msg.tenantId(),
                    msg.taskId());
            return DispatchDecision.WITHHOLD;
        }
        // P0 backpressure:提交前占容量 permit(涵盖 queued+claiming+running)。占满 → 不提交,offset 不前移,
        // KafkaTaskConsumer 据 RETRY_LATER 做 seek+pause,平台/HTTP 恢复后从原 offset 续消费,不丢任务。
        if (!capacity.tryAcquire()) {
            throttledLog.info(
                    "capacity_full",
                    "dispatcher at capacity (max={}), retry later taskId={}",
                    config.getMaxConcurrentTasks(),
                    msg.taskId());
            return DispatchDecision.RETRY_LATER;
        }
        return submitForClaimDecision(msg);
    }

    private DispatchDecision submitForClaimDecision(TaskDispatchMessage msg) {
        CompletableFuture<DispatchDecision> claimDecision = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    processInWorkerThread(msg, claimDecision);
                } finally {
                    claimDecision.complete(DispatchDecision.WITHHOLD);
                    capacity.release();
                }
            });
            return awaitClaimDecision(claimDecision);
        } catch (RejectedExecutionException ex) {
            capacity.release();
            log.warn("dispatcher executor rejected taskId={}, will retry later", msg.taskId(), ex);
            return DispatchDecision.RETRY_LATER;
        }
    }

    private DispatchDecision awaitClaimDecision(CompletableFuture<DispatchDecision> decision) {
        while (!decision.isDone() && !draining.get() && !retryCoordinator.isFatal()) {
            try {
                decision.get(100, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                // 周期检查停机状态，避免工作项尚未启动时阻塞消费线程。
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return DispatchDecision.WITHHOLD;
            } catch (ExecutionException failed) {
                return DispatchDecision.WITHHOLD;
            }
        }
        // 认领决定已经写入后，执行线程可能立刻因 Error 把调度器标成 fatal。
        // 已完成的位点决定必须原样返回，不能被随后看到的 fatal 改写成 WITHHOLD。
        if (decision.isDone() && !decision.isCompletedExceptionally()) {
            return decision.join();
        }
        return DispatchDecision.WITHHOLD;
    }

    /**
     * P0 backpressure 计数:当前「已提交到 executor 但未跑完」的消息数(queued + claiming + running),即被占用的容量 permit
     * 数。KafkaTaskConsumer 的 {@link
     * io.github.pinpols.batch.sdk.dispatcher.KafkaTaskConsumer#applyBackpressure()} 据此决定 pause/resume
     * —— 比单看 {@link #inFlightCount()}(只数 CLAIM 成功后的)更早、更准地反映真实在制工作量。
     */
    public int submittedCount() {
        return config.getMaxConcurrentTasks() - capacity.availablePermits();
    }

    /** 单消息处理:claim → execute → report。所有异常都被 catch。 */
    void processInWorkerThread(TaskDispatchMessage msg) {
        processInWorkerThread(msg, new CompletableFuture<>());
    }

    private void processInWorkerThread(TaskDispatchMessage msg, CompletableFuture<DispatchDecision> claimDecision) {
        Map<String, String> previousContext = MDC.getCopyOfContextMap();
        Long taskId = msg.taskId();
        if (!activeDispatches.add(taskId)) {
            log.info("duplicate dispatch ignored while task is already executing: taskId={}", taskId);
            claimDecision.complete(DispatchDecision.WITHHOLD);
            return;
        }
        try {
            // 已接纳的工作项可能晚于 Error 才开始；取得占位后重验，防止同一调用重新执行。
            if (retryCoordinator.isFatal()) {
                return;
            }
            setupMdc(msg);
            processCore(msg, claimDecision);
        } catch (Error executionError) {
            // 执行线程会被线程池重建；严重错误后必须暂停新派发，不能让同一调用再次产生效果。
            retryCoordinator.markExecutionFatal(executionError);
            throw executionError;
        } finally {
            claimDecision.complete(DispatchDecision.WITHHOLD);
            // 仅取得占位的调用可以清理；先释放租约上下文，再允许下一次调用接手。
            inFlight.remove(taskId);
            cancellations.remove(taskId);
            progressReporters.remove(taskId);
            partitionInvocations.remove(taskId);
            activeDispatches.remove(taskId);
            restoreMdc(previousContext);
        }
    }

    private void processCore(TaskDispatchMessage msg, CompletableFuture<DispatchDecision> claimDecision) {
        SdkTaskHandler handler = handlers.get(msg.taskType());
        // CLAIM — body 对齐 TaskController.TaskClaimRequest(tenantId/workerId/partitionInvocationId)
        String idemClaim = BatchPlatformClient.newIdempotencyKey();
        Map<String, Object> claimBody = new HashMap<>();
        claimBody.put(MDC_TENANT_ID, msg.tenantId());
        claimBody.put(KEY_WORKER_ID, config.getWorkerCode()); // ADR-035 §9:workerId==workerCode(P4 后 server 分配)
        String dispatchedInvocationId = extractPartitionInvocation(msg);
        if (dispatchedInvocationId != null) {
            claimBody.put(KEY_PARTITION_INVOCATION_ID, dispatchedInvocationId);
        }
        TaskDispatcherRetryCoordinator.ClaimResult claimResult =
                retryCoordinator.claimWithRetry(msg, idemClaim, claimBody);
        if (!claimResult.claimed()) {
            claimDecision.complete(
                    claimResult.commitSafe() ? DispatchDecision.DROP_TERMINAL : DispatchDecision.WITHHOLD);
            // 未认领不进入执行；外层拥有者 finally 统一释放本次占位和可能建立的上下文。
            return;
        }
        if (draining.get() || retryCoordinator.isFatal()) {
            claimDecision.complete(DispatchDecision.WITHHOLD);
            return;
        }
        claimDecision.complete(DispatchDecision.SUBMITTED);
        String partitionInvocationId = claimResult.response().partitionInvocationId();
        if (SdkEmptyValues.isBlank(partitionInvocationId)) {
            // 普通任务必须持有本次 CLAIM 的分区身份；安全动作也不能用消息中的旧身份执行。
            log.warn("claim returned no current invocation, execution stopped for taskId={}", msg.taskId());
            return;
        }
        partitionInvocations.put(msg.taskId(), partitionInvocationId);
        inFlight.add(msg.taskId());
        if (handler == null) {
            log.error(
                    "no SdkTaskHandler for taskType={} (registered: {}); reporting failure",
                    msg.taskType(),
                    handlers.keySet());
            reportFailure(msg, "no handler registered for taskType=" + msg.taskType(), null);
            return;
        }
        CancellationSignal cancellation = new CancellationSignal();
        cancellations.put(msg.taskId(), cancellation);
        ProgressReporter progress = new ProgressReporter();
        progressReporters.put(msg.taskId(), progress);

        SdkTaskResult result;
        try {
            result = executeClaimedTask(msg, handler, claimResult, cancellation, progress);
        } catch (ExecutionStartNotConfirmedException ex) {
            // 开始确认属于控制面所有权，拒绝或响应未知均不等于业务动作执行失败。
            log.warn("execution not started for taskId={}: {}", msg.taskId(), ExceptionLogSummary.of(ex));
            return;
        }
        reportTaskResult(msg, result);
    }

    /** CLAIM 的权威载荷只在认领成功后解码；业务异常转失败，致命 Error 仍向外传播。 */
    private SdkTaskResult executeClaimedTask(
            TaskDispatchMessage msg,
            SdkTaskHandler handler,
            TaskDispatcherRetryCoordinator.ClaimResult claimResult,
            CancellationSignal cancellation,
            ProgressReporter progress) {
        SdkTaskResult result;
        try {
            String tenantId = msg.tenantId();
            String jobCode = msg.jobCode();
            String taskInstanceId = msg.taskInstanceId();
            Long taskId = msg.taskId();
            String workerCode = config.getWorkerCode();
            PlatformHttpClient.TaskClaimResponse payloadResponse = claimResult.response();
            String claimPayload = payloadResponse.payload();
            Map<String, Object> effectiveConfig = parseClaimPayload(claimPayload);
            Map<String, Object> runtimeAttributes =
                    new HashMap<>(msg.runtimeAttributes() == null ? Map.of() : msg.runtimeAttributes());
            // Kafka 中的旧身份只能用于认领请求；执行、开始确认、续租和回报均使用 CLAIM 当前身份。
            runtimeAttributes.remove(KEY_PARTITION_INVOCATION_ID);
            String invocationId = partitionInvocations.get(taskId);
            if (!SdkEmptyValues.isBlank(invocationId)) {
                runtimeAttributes.put(KEY_PARTITION_INVOCATION_ID, invocationId);
            }
            SdkSchedulingContext schedulingContext = msg.schedulingContext();
            PlatformHttpClient.TaskClaimResponse dependencyResponse = claimResult.response();
            List<SdkDependencyResultReference> dependencyResultSnapshot = dependencyResponse.dependencyResultSnapshot();
            SdkTaskContext ctx = new SdkTaskContext(
                    tenantId,
                    jobCode,
                    taskInstanceId,
                    taskId,
                    workerCode,
                    effectiveConfig,
                    runtimeAttributes,
                    schedulingContext,
                    cancellation,
                    progress,
                    null,
                    dependencyResultSnapshot);
            if (cancellation.isCancelled()) {
                return SdkTaskResult.cancelled(Map.of());
            }
            Map<String, Object> executionIdentity = Map.of(
                    MDC_TENANT_ID, tenantId, KEY_WORKER_ID, workerCode, KEY_PARTITION_INVOCATION_ID, invocationId);
            try {
                boolean cancelled = httpClient.confirmExecutionStarted(taskId, executionIdentity);
                if (cancelled) {
                    cancellation.cancel();
                    return SdkTaskResult.cancelled(Map.of());
                }
            } catch (IOException exception) {
                throw new ExecutionStartNotConfirmedException("execution timing start was not confirmed", exception);
            }
            result = handler.execute(ctx);
            if (result == null) {
                log.warn(
                        "handler {} returned null SdkTaskResult, treating as failure",
                        handler.getClass().getName());
                result = SdkTaskResult.fail("handler returned null");
            }
        } catch (ExecutionStartNotConfirmedException ex) {
            throw ex;
        } catch (Throwable t) {
            // 业务异常转失败回写；Error 不应被伪装成业务失败，否则会掩盖 JVM/线程级故障。
            rethrowFatal(t);
            log.error(
                    "handler {} threw exception on taskId={}",
                    handler.getClass().getName(),
                    msg.taskId(),
                    t);
            result = SdkTaskResult.fail(t);
        }

        return result;
    }

    /** 回报重试结束后才移除续租与取消上下文，保留原有 lease 超时恢复边界。 */
    private void reportTaskResult(TaskDispatchMessage msg, SdkTaskResult result) {
        // REPORT — body 对齐 TaskExecutionReportDto(taskId/tenantId/workerId/success/message/outputs/...)
        String idemReport = BatchPlatformClient.newIdempotencyKey();
        try {
            Long reportTaskId = msg.taskId();
            Map<String, Object> reportBody = successReportBody(msg, result);
            retryCoordinator.reportWithRetry(reportTaskId, idemReport, reportBody);
            retryCoordinator.resetClientErrorStreak();
        } catch (PlatformHttpException httpEx) {
            // REPORT 失败:orchestrator 会因 lease 超时自动 retry 派单。非鉴权 4xx 计入连续错误,持续则 fail-fast(P7-2)。
            log.error(
                    "report failed (HTTP {}) for taskId={}, orchestrator will retry on lease timeout",
                    httpEx.statusCode(),
                    msg.taskId(),
                    httpEx);
            boolean shouldRecordReportClientError =
                    httpEx.isClientError() && !httpEx.isAuthError() && !httpEx.isConflict();
            if (shouldRecordReportClientError) {
                retryCoordinator.recordClientError(httpEx.statusCode(), msg.taskId(), "REPORT");
            }
        } catch (Exception reportEx) {
            // 传输层 / 其它错误:orchestrator lease 超时回退重派,记 error 给运维查。
            log.error("report failed for taskId={}, orchestrator will retry on lease timeout", msg.taskId(), reportEx);
        }
    }

    /** 解析数据库中的 CLAIM 载荷；非空载荷格式错误时，任务必须安全失败。 */
    private Map<String, Object> parseClaimPayload(String payload) throws IOException {
        if (SdkEmptyValues.isBlank(payload)) {
            return Map.of();
        }
        Map<String, Object> parsed = CLAIM_PAYLOAD_MAPPER.readValue(payload, CLAIM_PAYLOAD_TYPE);
        if (parsed == null) {
            throw new IllegalArgumentException("claimed task payload must be a JSON object");
        }
        return parsed;
    }

    /**
     * SDK-P4-1:平台请求取消(renew response {@code cancelRequested=true} / lease 被回收)时,由 {@link
     * LeaseRenewalScheduler} 调用翻转对应 task 的取消信号。task 不在 in-flight(已结束 / 未知)时静默忽略。
     *
     * @param reason 取消来源,仅日志用(如 "platform-cancel" / "lease-revoked")
     */
    public void markCancelled(Long taskId, String reason) {
        if (taskId == null) {
            return;
        }
        CancellationSignal signal = cancellations.get(taskId);
        if (signal != null && !signal.isCancelled()) {
            signal.cancel();
            log.info("task cancellation signalled: taskId={} reason={}", taskId, reason);
        }
    }

    /**
     * SDK-P4-2:读出某 in-flight task 最近一次 {@code ctx.reportProgress(..)} 的快照,给 {@link
     * LeaseRenewalScheduler} 作为续租 {@code details} 捎给平台。task 不在 in-flight 或从未上报 → 返回 null(续租体不带
     * details)。
     */
    public Map<String, Object> progressSnapshot(Long taskId) {
        if (taskId == null) {
            return null;
        }
        ProgressReporter reporter = progressReporters.get(taskId);
        return reporter == null ? null : reporter.latest();
    }

    /** 供 {@link LeaseRenewalScheduler} 续租时读取该 in-flight task 的 partitionInvocationId(claim 时留存)。 */
    public String partitionInvocation(Long taskId) {
        return taskId == null ? null : partitionInvocations.get(taskId);
    }

    /** 从 dispatch 消息的 runtimeAttributes 抽 partitionInvocationId(无则 null)。 */
    private static String extractPartitionInvocation(TaskDispatchMessage msg) {
        if (msg.runtimeAttributes() == null) {
            return null;
        }
        Object v = msg.runtimeAttributes().get(KEY_PARTITION_INVOCATION_ID);
        return v == null ? null : v.toString();
    }

    /** 把 partitionInvocationId 放进 renew/report body(无则不放,兼容非分区任务)。 */
    private void putPartitionInvocation(Map<String, Object> body, TaskDispatchMessage msg) {
        String pInv = partitionInvocations.get(msg.taskId());
        if (pInv == null) {
            pInv = extractPartitionInvocation(msg);
        }
        if (pInv != null) {
            body.put(KEY_PARTITION_INVOCATION_ID, pInv);
        }
    }

    private void reportFailure(TaskDispatchMessage msg, String message, Throwable error) {
        String idem = BatchPlatformClient.newIdempotencyKey();
        try {
            Map<String, Object> body = new HashMap<>();
            body.put(MDC_TASK_ID, msg.taskId());
            body.put(MDC_TENANT_ID, msg.tenantId());
            body.put(KEY_WORKER_ID, config.getWorkerCode());
            putPartitionInvocation(body, msg);
            body.put("success", false);
            body.put(KEY_MESSAGE, message);
            // errorCode 统一收敛到 protocol 常量 EXECUTION_FAILED(no-handler / dispatcher 级失败的默认分类),
            // 不再用异常类 SimpleName —— 否则平台按 errorCode 聚合告警时跨语言 SDK 碎片化(#P2 errorCode 词表统一)。
            String code = SdkErrorCode.EXECUTION_FAILED;
            body.put(KEY_ERROR_CODE, code);
            // result_summary 是 JSONB:发 {code,message} 对象(普通文本 → invalid input syntax for type json →
            // 500)。
            // 原异常类名保留在 resultSummary.message 里维持可诊断性(平台读 resultSummary;errorMessage 字段是红线,禁发)。
            String diagnostic = diagnosticMessage(message, error);
            String resultSummary = resultSummaryJson(code, diagnostic);
            body.put("resultSummary", resultSummary);
            retryCoordinator.reportWithRetry(msg.taskId(), idem, body);
        } catch (Exception ex) {
            log.error("reportFailure failed for taskId={}", msg.taskId(), ex);
        }
    }

    /**
     * 组装成功/业务失败的 report body(对齐 TaskExecutionReportDto)。result_summary 是 JSONB:发 {@code
     * {code,message}} 对象,普通文本会触发 invalid input syntax for type json → 500。
     */
    private Map<String, Object> successReportBody(TaskDispatchMessage msg, SdkTaskResult result) {
        Map<String, Object> body = new HashMap<>();
        body.put(MDC_TASK_ID, msg.taskId());
        body.put(MDC_TENANT_ID, msg.tenantId());
        body.put(KEY_WORKER_ID, config.getWorkerCode());
        putPartitionInvocation(body, msg); // 平台 R3-P0-5 late-report CAS 防覆盖守卫依赖该字段
        body.put("success", result.success());
        body.put(KEY_MESSAGE, result.message());
        body.put("outputs", result.output()); // 对齐 TaskExecutionReportDto.outputs
        String code = resolveErrorCode(result);
        // 失败时一律带 errorCode(protocol 常量或 handler 显式业务码);成功不下发(平台读 success=true)。
        if (!result.success()) {
            body.put(KEY_ERROR_CODE, code);
        }
        // 原异常类名保留在 resultSummary.message(平台读 resultSummary,不是 errorMessage —— 后者是红线字段禁发)。
        String diagnostic = diagnosticMessage(result.message(), result.error());
        String resultSummary = resultSummaryJson(code, diagnostic);
        body.put("resultSummary", resultSummary);
        return body;
    }

    /**
     * 解析 report 的 {@code errorCode}(#P2 词表统一,向 Go/TS/Rust 的 protocol 常量收敛)。优先级:
     *
     * <ol>
     *   <li>handler / atomic executor 经 {@code output['errorCode']} 显式给的业务/协议码(如 {@code CANCELLED} /
     *       {@code SECURITY_REJECTED})—— 以业务码为准
     *   <li>成功 → {@link SdkErrorCode#SUCCESS}
     *   <li>其余失败(含未捕获 handler 异常、业务 {@code fail(message)} 无码)→ {@link SdkErrorCode#EXECUTION_FAILED}
     *       规范回退,<b>不再</b>用异常类 SimpleName(那样跨语言 SDK 告警聚合碎片化)
     * </ol>
     */
    private static String resolveErrorCode(SdkTaskResult result) {
        Map<String, Object> output = result.output();
        if (output != null && output.get(KEY_ERROR_CODE) instanceof String s && !SdkEmptyValues.isBlank(s)) {
            return s;
        }
        if (result.success()) {
            return SdkErrorCode.SUCCESS;
        }
        return SdkErrorCode.EXECUTION_FAILED;
    }

    /**
     * 把原异常类名折进 resultSummary 的可读 message,维持可诊断性(errorCode 已收敛成 protocol 常量,类名信息不能丢)。 无异常时原样返回
     * message。
     */
    private static String diagnosticMessage(String message, Throwable error) {
        if (error == null) {
            return message;
        }
        String cls = error.getClass().getSimpleName();
        String base = message == null ? "" : message;
        if (base.contains(cls)) {
            return base;
        }
        if (SdkEmptyValues.isEmpty(base)) {
            return cls;
        }
        return base + " (" + cls + ")";
    }

    /**
     * 平台 {@code result_summary} 是 JSONB 列(mapper {@code #{resultSummary}::jsonb}):必须是合法 JSON,
     * 如果发送普通文本("boom")会触发 {@code invalid input syntax for type json} → report 500。统一序列化成 {@code
     * {code,message}} 对象(对齐内建 worker DefaultTaskExecutionWrapper 契约)。
     *
     * <p>把 {@code (code,message)} 序列化成 JSONB 列要求的合法 JSON 字符串。序列化失败时返回一个最小合法 JSON 对象(永不发普通文本,否则平台 JSONB 解析
     * 500)。
     */
    private static String resultSummaryJson(String code, String message) {
        try {
            Map<String, Object> summary = new HashMap<>();
            summary.put("code", code == null ? "UNKNOWN" : code);
            summary.put(KEY_MESSAGE, message == null ? "" : message);
            return RESULT_SUMMARY_MAPPER.writeValueAsString(summary);
        } catch (Exception e) {
            return "{\"code\":\"UNKNOWN\",\"message\":\"\"}";
        }
    }

    private static void rethrowFatal(Throwable throwable) {
        if (throwable instanceof Error error) {
            throw error;
        }
    }

    /** 优雅停 — 默认 30s 超时,内部转 {@link #stop(Duration)}。 */
    public void stop() {
        stop(Duration.ofSeconds(30));
    }

    /**
     * 优雅停 — 不接新任务(draining flag),等 in-flight 完成(超时由调用方给定),强制关。
     *
     * <p>P0 hardening(配合 {@link
     * io.github.pinpols.batch.sdk.client.BatchPlatformClient#stop(Duration)}): 超时未结束时打 WARN 并列出未完成的
     * in-flight task id,便于运维排查 K8s SIGKILL 前哪些任务被打断。
     */
    public void stop(Duration timeout) {
        draining.set(true); // P0 hardening:立刻拒新消息(Kafka 已 polled 出还没 dispatch 的会走 onMessage skip)
        long millis = Math.max(0L, timeout == null ? 0L : timeout.toMillis());
        log.info("TaskDispatcher draining + stopping, in-flight={}, timeoutMs={}", inFlight.size(), millis);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(millis, TimeUnit.MILLISECONDS)) {
                log.warn(
                        "TaskDispatcher drain timeout {}ms exceeded, forcing shutdown;"
                                + " unfinished inFlightTaskIds={}",
                        millis,
                        inFlightTaskIds());
                executor.shutdownNow();
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    /** P0 hardening — MDC trace 透传。 */
    private static void setupMdc(TaskDispatchMessage msg) {
        if (msg == null) return;
        if (msg.runtimeAttributes() != null) {
            Object trace = msg.runtimeAttributes().get(MDC_TRACE_ID);
            if (trace != null) MDC.put(MDC_TRACE_ID, trace.toString());
        }
        if (msg.tenantId() != null) MDC.put(MDC_TENANT_ID, msg.tenantId());
        if (msg.taskId() != null) MDC.put(MDC_TASK_ID, String.valueOf(msg.taskId()));
    }

    private static void restoreMdc(Map<String, String> previousContext) {
        if (SdkEmptyValues.isEmpty(previousContext)) {
            MDC.clear();
            return;
        }
        MDC.setContextMap(previousContext);
    }

    /** 暴露给测试 + 调用方:draining 状态(stop() 已发起,等待 in-flight 跑完)。 */
    public boolean isDraining() {
        return draining.get();
    }

    /** 暴露给测试 + 调用方:fatal 状态(401/403 触发,不可恢复)。 */
    public boolean isFatal() {
        return retryCoordinator.isFatal();
    }

    /** P7-2:当前连续(非鉴权、非 409)4xx 客户端错误计数,暴露给测试断言。 */
    int consecutiveClientErrors() {
        return retryCoordinator.consecutiveClientErrors();
    }

    private static ThreadFactory namedThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
