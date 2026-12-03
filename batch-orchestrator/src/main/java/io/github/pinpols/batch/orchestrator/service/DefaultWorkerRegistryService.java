package io.github.pinpols.batch.orchestrator.service;

import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.dto.SdkProtocolVersions;
import io.github.pinpols.batch.common.dto.SdkVersions;
import io.github.pinpols.batch.common.dto.WorkerHeartbeatDto;
import io.github.pinpols.batch.common.dto.WorkerTaskTypeDescriptorDto;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.WorkerRegistryStatus;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.security.SensitiveDataValidator;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.error.OperationFailure;
import io.github.pinpols.batch.orchestrator.application.error.OperationFailure.Kind;
import io.github.pinpols.batch.orchestrator.application.ratelimit.RateLimitAction;
import io.github.pinpols.batch.orchestrator.application.ratelimit.TenantActionRateLimiter;
import io.github.pinpols.batch.orchestrator.config.WorkerRegistryProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkerRegistryEntity;
import io.github.pinpols.batch.orchestrator.domain.param.CustomTaskTypeUpsertParam;
import io.github.pinpols.batch.orchestrator.domain.param.TouchHeartbeatParam;
import io.github.pinpols.batch.orchestrator.domain.value.JsonbString;
import io.github.pinpols.batch.orchestrator.infrastructure.progress.PipelineStageProgressCache;
import io.github.pinpols.batch.orchestrator.mapper.CustomTaskTypeRegistryMapper;
import io.github.pinpols.batch.orchestrator.mapper.SystemParameterMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkerRegistryMapper;

/**
 * Worker 注册表服务端入口：register（新建/重连）/ heartbeat（续活）/ updateStatus / deactivate。
 *
 * <p>关键不变量：
 *
 * <ul>
 *   <li><b>DRAINING / DECOMMISSIONED 状态不可被心跳重置为 ONLINE</b>——见 {@link #resolveHeartbeatStatus}。
 *       反向同样成立：ONLINE 不被心跳自报的 DRAINING 回写，否则 resume 后会被下一次心跳覆盖。 否则
 *       {@link
 *       io.github.pinpols.batch.orchestrator.application.service.DefaultWorkerDrainGovernanceService}
 *       正在执行的 drain / decommission 会被 worker 端的周期心跳悄悄回滚。
 *   <li><b>heartbeat 未注册时自动降级到 register</b>——回退首次 register 请求丢失的竞态，worker 不会因为 register 漏发就永远心跳无主。
 *   <li><b>幂等 upsert</b>：register 对已存在记录走 {@code withHeartbeat} 更新而不是报错，允许 worker 重启后 重新 register
 *       同一 workerCode。
 * </ul>
 */
@Slf4j
@Service("orchestratorWorkerRegistryService")
@RequiredArgsConstructor
public class DefaultWorkerRegistryService implements WorkerRegistryServerService {

    /** 租户级最低 SDK 主版本门禁的 system_parameter 键。console 在该键写最低版本字符串(如 {@code "1.0.0"} / {@code "2"})。 */
    private static final String MIN_SDK_VERSION_PARAM_KEY = "worker.min_sdk_version";

    private final WorkerRegistryMapper workerRegistryMapper;
    private final CustomTaskTypeRegistryMapper customTaskTypeRegistryMapper;
    private final PipelineStageProgressCache pipelineStageProgressCache;
    private final SystemParameterMapper systemParameterMapper;
    private final WorkerRegistryProperties workerRegistryProperties;
    private final TenantActionRateLimiter tenantActionRateLimiter;

    @Override
    @Transactional
    public WorkerRegistryEntity register(WorkerHeartbeatDto request) {
        if (!tenantActionRateLimiter.tryConsume(
                request == null ? null : request.tenantId(), RateLimitAction.WORKER_REGISTER)) {
            throw new OperationFailure(Kind.RATE_LIMITED, "worker register rate limit exceeded");
        }
        rejectMissingWorkerGroup(request);
        rejectUnsupportedProtocolVersion(request);
        rejectOutdatedSdkVersion(request);
        WorkerRegistryEntity registry =
                workerRegistryMapper.selectByTenantAndWorkerCode(request.tenantId(), request.workerCode());
        String expectedStatus = registry == null ? null : registry.status();
        WorkerRegistryEntity registration = registrationSnapshot(request, registry);
        WorkerRegistryEntity saved = persistRegistration(registration, expectedStatus);
        persistRegistrationCapabilities(request);
        return saved;
    }

    private WorkerRegistryEntity registrationSnapshot(WorkerHeartbeatDto request, WorkerRegistryEntity registry) {
        String newStatus = resolveRegisterStatus(request, registry);
        // 首次注册用本机时钟，忽略 worker 上报的 heartbeatAt，避免 NTP 漂移写入 heartbeat_at。
        Instant heartbeatAt = BatchDateTimeSupport.utcNow();
        Integer newLoad =
                request.currentLoad() != null ? request.currentLoad() : (registry == null ? 0 : registry.currentLoad());
        Integer newMaxConcurrent = request.maxConcurrent() != null
                ? request.maxConcurrent()
                : (registry == null ? WorkerRegistryEntity.DEFAULT_MAX_CONCURRENT : registry.maxConcurrent());
        JsonbString newTags;
        if (request.capabilityTags() != null) {
            String capabilityTagsJson = JsonUtils.toJson(request.capabilityTags());
            newTags = JsonbString.of(capabilityTagsJson);
        } else {
            newTags = registry == null ? null : registry.capabilityTags();
        }
        JsonbString newTaskCapabilities;
        if (request.taskCapabilities() != null) {
            String taskCapabilitiesJson = JsonUtils.toJson(request.taskCapabilities());
            newTaskCapabilities = JsonbString.of(taskCapabilitiesJson);
        } else {
            newTaskCapabilities = registry == null ? null : registry.taskCapabilities();
        }

        if (registry == null) {
            // 缺口②:仅对新 worker_code 做 per-tenant 数量配额校验(opt-in,默认 max<=0 不限);
            // 幂等重注册已存在的 worker_code 走 else 分支,永不被配额拦截。
            rejectIfTenantWorkerQuotaExceeded(request.tenantId());
            WorkerRegistryEntity created = WorkerRegistryEntity.builder()
                    .tenantId(request.tenantId())
                    .workerCode(request.workerCode())
                    .workerGroup(request.workerGroup())
                    .capabilityTags(newTags)
                    .status(newStatus)
                    .heartbeatAt(heartbeatAt)
                    .currentLoad(newLoad)
                    .maxConcurrent(newMaxConcurrent)
                    .hostName(request.hostName())
                    .hostIp(request.hostIp())
                    .processId(request.processId())
                    .port(request.port())
                    .buildId(request.buildId())
                    .sdkVersion(request.sdkVersion())
                    .workerPoolCode(resolveWorkerPoolCode(request))
                    .taskCapabilities(newTaskCapabilities)
                    .build();
            return created;
        }
        // SDK-P5-3:register 刷新运行指纹(worker 重启可能换 host / 升 SDK 版本);request 未带的字段 mapper 端 coalesce
        // 保留旧值。
        return registry.withHeartbeat(newStatus, heartbeatAt, newLoad, newTags, newMaxConcurrent)
                .withFingerprint(
                        request.hostName(),
                        request.hostIp(),
                        request.processId(),
                        request.port(),
                        request.buildId(),
                        request.sdkVersion())
                .withWorkerPoolCode(resolveWorkerPoolCode(request))
                .withTaskCapabilities(newTaskCapabilities);
    }

    private void persistRegistrationCapabilities(WorkerHeartbeatDto request) {
        if (request.replayCapabilities() != null) {
            String replayCapabilitiesJson = JsonUtils.toJson(request.replayCapabilities());
            int updatedRows = workerRegistryMapper.updateReplayCapabilities(
                    request.tenantId(), request.workerCode(), replayCapabilitiesJson);
            if (updatedRows != 1) {
                throw new IllegalStateException(
                        "Worker replay capability catalogue was not persisted for the registered worker");
            }
        }
        // ADR-035 §2:SDK 自托管 worker 通过 workerGroup="sdk-self-hosted" 识别,标到列上让
        // console "我的 Worker" 页过滤。幂等。
        if ("sdk-self-hosted".equals(request.workerGroup())) {
            workerRegistryMapper.markSelfHosted(request.tenantId(), request.workerCode());
        }
        upsertDeclaredTaskTypes(request);
    }

    /**
     * 缺口②:per-tenant worker 数量配额。仅在注册<b>新</b> worker_code 时调用。{@code maxPerTenant <= 0} 视为不限(opt-in,
     * 默认不生效);当前活跃数(非 DECOMMISSIONED)已达上限时拒绝注册,防注册风暴撑满 worker_registry。
     */
    private void rejectIfTenantWorkerQuotaExceeded(String tenantId) {
        int max = workerRegistryProperties.getMaxPerTenant();
        if (max <= 0) {
            return;
        }
        int current = workerRegistryMapper.countByTenant(tenantId);
        if (current >= max) {
            throw BizException.of(ResultCode.VALIDATION_ERROR, "error.worker.too_many_workers", current, max);
        }
    }

    /**
     * worker_group 是 {@code worker_registry} 的 NOT NULL 列、且是 SDK 自托管 worker 的选取键(ADR-035 §2)。
     * 缺失时**入口早拒为 400**,而不是让 null 落库撞 NOT NULL 约束抛 500 —— 后者会让漏发该字段的客户端拿到 500 后无限重试、把 orchestrator
     * 日志量失控(契约:客户端入参缺失应 4xx 非 5xx)。heartbeat 对未注册 worker 会降级走 register,故本校验同时覆盖两条路径。
     */
    private void rejectMissingWorkerGroup(WorkerHeartbeatDto request) {
        String workerGroup = request == null ? null : request.workerGroup();
        if (EmptyValues.isBlank(workerGroup)) {
            throw BizException.of(ResultCode.VALIDATION_ERROR, "error.worker.missing_worker_group");
        }
    }

    /**
     * SDK 协议门禁:worker register 携带的 {@code protocolVersion} 主版本若不在平台支持集合内,直接拒绝注册(400)。
     *
     * <p>向后兼容:{@code protocolVersion} 为空(老 SDK / 非 SDK 平台 worker)按 legacy
     * 放行;present-but-unsupported(如 {@code "v3"})才拒。支持集合权威源 {@link
     * SdkProtocolVersions#SUPPORTED_MAJOR_VERSIONS}(镜像 sdk-shared-constants.yaml),与 console-api
     * 兼容告警({@code WorkerCompatibilityEvaluator})同源,互补:此处是注册准入硬门禁, 后者是运行期只读可见性提示。
     */
    private void rejectUnsupportedProtocolVersion(WorkerHeartbeatDto request) {
        String protocolVersion = request.protocolVersion();
        if (EmptyValues.isBlank(protocolVersion)) {
            return;
        }
        if (!SdkProtocolVersions.isSupportedMajor(protocolVersion)) {
            throw BizException.of(
                    ResultCode.VALIDATION_ERROR,
                    "error.worker.unsupported_protocol_version",
                    protocolVersion,
                    SdkProtocolVersions.SUPPORTED_MAJOR_VERSIONS);
        }
    }

    /**
     * 租户级最低 SDK 版本门禁(opt-in):worker register 自报的 {@code sdkVersion} 主版本若 <b>低于</b> 该租户在 {@code
     * batch.system_parameter}(key={@value #MIN_SDK_VERSION_PARAM_KEY})配置的最低主版本,拒绝注册(400 + i18n 引导升级)。
     *
     * <p>默认放行(向后兼容):
     *
     * <ul>
     *   <li>该租户未配该 key → 不门禁(opt-in,不破坏现有 worker)。
     *   <li>{@code sdkVersion} 空 / 空白 → 放行(legacy / 非 SDK worker,对齐协议门禁的 legacy 放行)。
     *   <li>配置值或上报值解析不出主版本(脏值)→ 放行 + log warn(不因脏配置 / 脏上报误杀注册)。
     * </ul>
     *
     * <p>只比主版本(对齐协议门禁与 console {@code WorkerCompatibilityEvaluator},均为主版本),解析复用 {@link
     * SdkVersions#parseMajor}。
     */
    private void rejectOutdatedSdkVersion(WorkerHeartbeatDto request) {
        String reportedSdkVersion = request.sdkVersion();
        if (EmptyValues.isBlank(reportedSdkVersion)) {
            return;
        }
        String requiredMinVersion =
                systemParameterMapper.selectParamValue(request.tenantId(), MIN_SDK_VERSION_PARAM_KEY);
        if (EmptyValues.isBlank(requiredMinVersion)) {
            return;
        }
        Integer requiredMajor = SdkVersions.parseMajor(requiredMinVersion);
        if (requiredMajor == null) {
            log.warn(
                    "Could not parse the major version from tenant {} setting {}=\"{}\"; skipping the minimum SDK version gate",
                    request.tenantId(),
                    MIN_SDK_VERSION_PARAM_KEY,
                    requiredMinVersion);
            return;
        }
        Integer reportedMajor = SdkVersions.parseMajor(reportedSdkVersion);
        if (reportedMajor == null) {
            String workerCodeForLog = LogSanitizer.value(request.workerCode());
            String reportedSdkVersionForLog = LogSanitizer.value(reportedSdkVersion);
            log.warn(
                    "Could not parse the major version from worker {} sdkVersion=\"{}\"; skipping the minimum SDK version gate",
                    workerCodeForLog,
                    reportedSdkVersionForLog);
            return;
        }
        if (reportedMajor < requiredMajor) {
            throw BizException.of(
                    ResultCode.VALIDATION_ERROR,
                    "error.worker.sdk_version_too_old",
                    reportedSdkVersion,
                    requiredMinVersion);
        }
    }

    /**
     * SDK Phase 3 M3.1:把 register 上报的 {@code taskTypes[].descriptor} upsert 到 {@code
     * custom_task_type_registry}(source=SDK_DECLARED)。heartbeat 不带 taskTypes(null),仅 register 刷新。
     * descriptor 全文序列化为 JSON 存 JSONB;code 以 SDK 端 {@code SdkTaskHandler.taskType()} 为权威(SDK 装配已对齐)。
     */
    private void upsertDeclaredTaskTypes(WorkerHeartbeatDto request) {
        List<WorkerTaskTypeDescriptorDto> taskTypes = request.taskTypes();
        if (EmptyValues.isEmpty(taskTypes)) {
            return;
        }
        for (WorkerTaskTypeDescriptorDto descriptor : taskTypes) {
            if (descriptor == null) {
                continue;
            }
            String taskTypeCode = descriptor.code();
            if (EmptyValues.isBlank(taskTypeCode)) {
                continue;
            }
            // Lane C:在持久化前对 descriptor.defaults / inputSchema 做凭据静态拒入,
            // 拒了就让整次 register 抛 BizException(400),阻止凭据落入 custom_task_type_registry JSONB。
            // code 来自上报载荷，不能拼入对外错误文案；拒入原因只保留固定上下文。
            String ctxLabel = "sdk.taskType.descriptor";
            SensitiveDataValidator.rejectIfContainsSensitiveKeys(descriptor.defaults(), ctxLabel);
            SensitiveDataValidator.rejectIfContainsSensitiveKeys(descriptor.inputSchema(), ctxLabel);
            customTaskTypeRegistryMapper.upsertDeclared(CustomTaskTypeUpsertParam.builder()
                    .tenantId(request.tenantId())
                    .taskTypeCode(taskTypeCode)
                    .displayName(descriptor.displayName())
                    .descriptor(JsonUtils.toJson(descriptor))
                    .descriptorVersion(descriptor.version())
                    .declaredByWorkerCode(request.workerCode())
                    .build());
        }
    }

    @Override
    @Transactional
    public WorkerRegistryEntity heartbeat(String workerCode, WorkerHeartbeatDto request) {
        if (request == null) {
            return null;
        }
        WorkerRegistryEntity registry =
                workerRegistryMapper.selectByTenantAndWorkerCode(request.tenantId(), workerCode);
        if (registry == null) {
            return register(request);
        }
        String newStatus = resolveHeartbeatStatus(request, registry.status());
        Integer newLoad = request.currentLoad() != null ? request.currentLoad() : registry.currentLoad();
        JsonbString newTags;
        if (request.capabilityTags() != null) {
            String capabilityTagsJson = JsonUtils.toJson(request.capabilityTags());
            newTags = JsonbString.of(capabilityTagsJson);
        } else {
            newTags = registry.capabilityTags();
        }
        // heartbeat_at 由 mapper xml 直接写为 DB current_timestamp（消除 worker 时钟漂移）。
        workerRegistryMapper.touchHeartbeat(TouchHeartbeatParam.builder()
                .tenantId(request.tenantId())
                .workerCode(workerCode)
                .nextStatus(newStatus)
                .preservedStatuses(
                        List.of(WorkerRegistryStatus.DECOMMISSIONED.code(), WorkerRegistryStatus.DRAINING.code()))
                .currentLoad(newLoad)
                .capabilityTags(newTags == null ? null : newTags.getValue())
                .build());
        // pipeline stage 行级进度(docs/design/pipeline-stage-progress-display.md):仅 LOAD/GENERATE
        // 在跑时非空,写 in-mem cache(不持久化,5min TTL,FE 经 Console 端点读)
        pipelineStageProgressCache.publish(request.tenantId(), workerCode, request.pipelineProgress());
        return workerRegistryMapper.selectByTenantAndWorkerCode(request.tenantId(), workerCode);
    }

    @Override
    @Transactional
    public void deactivate(String tenantId, String workerCode) {
        updateStatus(tenantId, workerCode, WorkerRegistryStatus.OFFLINE.code());
    }

    @Override
    @Transactional
    public WorkerRegistryEntity updateStatus(String tenantId, String workerCode, String status) {
        WorkerRegistryEntity registry = workerRegistryMapper.selectByTenantAndWorkerCode(tenantId, workerCode);
        if (registry == null) {
            return null;
        }
        String newStatus = resolveIncomingStatus(null, status, registry.status());
        int updated = workerRegistryMapper.updateStatusIfCurrent(tenantId, workerCode, registry.status(), newStatus);
        if (updated == 0) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.common.concurrent_modification");
        }
        return workerRegistryMapper.selectByTenantAndWorkerCode(tenantId, workerCode);
    }

    /**
     * 首次注册走幂等 insert；重注册以读取到的状态作为 CAS 前态刷新运行信息，避免覆盖并发 drain/decommission。
     */
    private WorkerRegistryEntity persistRegistration(WorkerRegistryEntity registry, String expectedStatus) {
        if (registry.id() == null) {
            workerRegistryMapper.insert(registry);
        } else {
            int updated = workerRegistryMapper.updateRegistrationIfCurrent(registry, expectedStatus);
            if (updated == 0) {
                // 读取到写入之间状态被并发 drain/decommission 推进：保留平台状态，不用本次注册覆盖它。
                // 这里只补可观测性，不重试成 ONLINE —— 那会把运维的排空决定悄悄撤销。
                log.warn(
                        "worker registration skipped by concurrent status change: tenantId={}, workerCode={},"
                                + " expectedStatus={}",
                        LogSanitizer.value(registry.tenantId()),
                        LogSanitizer.value(registry.workerCode()),
                        LogSanitizer.value(expectedStatus));
            }
        }
        return workerRegistryMapper.selectByTenantAndWorkerCode(registry.tenantId(), registry.workerCode());
    }

    /**
     * 注册代表新进程存活，不能继承上一代进程自报的停机标记。
     *
     * <p>平台发起的下线一定带 {@code drain_started_at}（见 drain 治理），这类 terminal 状态不因进程重启被清除；
     * 没有 drain 起始时间的 DRAINING / DECOMMISSIONED 只可能是上一代进程关机时自报的残留，按新注册复活为 ONLINE。
     */
    private String resolveRegisterStatus(WorkerHeartbeatDto request, WorkerRegistryEntity registry) {
        if (registry != null
                && registry.drainStartedAt() != null
                && (WorkerRegistryStatus.DRAINING.code().equals(registry.status())
                        || WorkerRegistryStatus.DECOMMISSIONED.code().equals(registry.status()))) {
            return registry.status();
        }
        return resolveIncomingStatus(
                request, WorkerRegistryStatus.ONLINE.code(), registry == null ? null : registry.status());
    }

    private String resolveHeartbeatStatus(WorkerHeartbeatDto request, String currentStatus) {
        if (WorkerRegistryStatus.DECOMMISSIONED.code().equals(currentStatus)) {
            return currentStatus;
        }
        if (WorkerRegistryStatus.DRAINING.code().equals(currentStatus)) {
            return currentStatus;
        }
        if (WorkerRegistryStatus.ONLINE.code().equals(currentStatus)) {
            // 排空只能由 drain / status 入口发起。worker 在收到过 DRAINING 指令后会把本地状态固定为
            // DRAINING 并持续上报，若心跳采纳，resume 拉回 ONLINE 后会被下一次心跳立刻覆盖。
            return currentStatus;
        }
        return resolveIncomingStatus(request, WorkerRegistryStatus.ONLINE.code(), currentStatus);
    }

    private String resolveWorkerPoolCode(WorkerHeartbeatDto request) {
        String requestedWorkerPoolCode = request.workerPoolCode();
        if (EmptyValues.isBlank(requestedWorkerPoolCode)) {
            return request.workerCode();
        }
        return requestedWorkerPoolCode;
    }

    private String resolveIncomingStatus(WorkerHeartbeatDto request, String defaultStatus, String currentStatus) {
        String requestedStatus = request == null ? null : request.status();
        // SDK 上报的是 worker 存活态(register/heartbeat 恒发 "RUNNING"),非注册表可用性枚举。
        // 仅当上报值是合法 WorkerRegistryStatus(ONLINE/OFFLINE/DRAINING/DECOMMISSIONED)才采纳,
        // 否则回落 defaultStatus(register/heartbeat 默认 ONLINE)/ currentStatus。
        // 防非枚举值(如 "RUNNING")直写违反 ck_worker_registry_status CHECK → 500
        // (契约 fixtures 01/03-06:请求 status=RUNNING → 存储/响应 ONLINE)。
        boolean requestedRegistryStatusIsValid =
                EmptyValues.isNotBlank(requestedStatus) && isValidRegistryStatus(requestedStatus);
        if (requestedRegistryStatusIsValid) {
            return requestedStatus;
        }
        if (EmptyValues.isBlank(defaultStatus)) {
            return currentStatus;
        }
        return defaultStatus;
    }

    private static boolean isValidRegistryStatus(String code) {
        for (WorkerRegistryStatus status : WorkerRegistryStatus.values()) {
            if (status.code().equals(code)) {
                return true;
            }
        }
        return false;
    }
}
