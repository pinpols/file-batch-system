package io.github.pinpols.batch.console.domain.notification.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.console.config.ConsolePushProperties;
import io.github.pinpols.batch.console.config.WebhookRelayProperties;
import io.github.pinpols.batch.console.domain.notification.entity.ConsolePushSubscriptionEntity;
import io.github.pinpols.batch.console.domain.notification.mapper.ConsolePushSubscriptionMapper;
import io.github.pinpols.batch.console.domain.notification.mapper.JobPushDeliveryMapper;
import io.github.pinpols.batch.console.domain.notification.param.JobPushDeliveryClaimParam;
import io.github.pinpols.batch.console.domain.notification.param.JobPushDeliveryFinishParam;
import io.github.pinpols.batch.console.domain.notification.support.ConsolePushSender;
import io.github.pinpols.batch.console.domain.notification.support.ConsolePushSender.DeliveryOutcome;
import io.github.pinpols.batch.console.domain.notification.support.ConsolePushSender.DeliveryResult;
import io.github.pinpols.batch.console.domain.notification.support.ConsolePushSender.PushPayload;
import io.github.pinpols.batch.console.domain.notification.view.JobPushDelivery;

/** 提交领取记录后才调用推送服务；外部 IO 期间不持有数据库事务。 */
@Service
@Slf4j
public class JobPushDeliveryService {

    /** 每轮最多扫描的租户数。 */
    private static final int TENANT_PAGE_SIZE = 100;

    /** 订阅端未就绪（NOT_READY）时的重新投递间隔秒数。 */
    private static final int NOT_READY_RETRY_DELAY_SECONDS = 30;

    /** 重试退避基数（秒）：第 n 次重试等待 5·2^n 秒。 */
    private static final long RETRY_BACKOFF_BASE_SECONDS = 5L;

    /** 退避指数上限，attempt 超过 8 后不再翻倍。 */
    private static final int MAX_RETRY_BACKOFF_EXPONENT = 8;

    /** 单次重试等待上限（30 分钟）。 */
    private static final long MAX_RETRY_DELAY_SECONDS = 1800L;

    private final JobPushDeliveryMapper deliveries;
    private final ConsolePushSubscriptionMapper subscriptions;
    private final ConsolePushSender sender;
    private final ConsolePushProperties properties;
    private final WebhookRelayProperties budgets;
    private final TransactionTemplate transactions;
    private String afterTenant = "";

    public JobPushDeliveryService(
            JobPushDeliveryMapper deliveries,
            ConsolePushSubscriptionMapper subscriptions,
            ConsolePushSender sender,
            ConsolePushProperties properties,
            WebhookRelayProperties budgets,
            @Qualifier("transactionManager") PlatformTransactionManager manager) {
        this.deliveries = deliveries;
        this.subscriptions = subscriptions;
        this.sender = sender;
        this.properties = properties;
        this.budgets = budgets;
        this.transactions = new TransactionTemplate(manager);
    }

    public synchronized void poll(BooleanSupplier stopping) {
        boolean pollingUnavailable = stopped(stopping)
                || !properties.isEnabled()
                || !properties.getJobNotify().isEnabled();
        if (pollingUnavailable) {
            return;
        }
        PollBudget budget = new PollBudget(Math.max(1, properties.getJobNotify().getBatchSize()));
        List<String> tenants = nextTenantPage(budget.remaining);
        for (String tenant : tenants) {
            boolean tenantScanShouldStop = stopped(stopping) || budget.remaining <= 0;
            if (tenantScanShouldStop) {
                return;
            }
            if (!scanTenantDeliveries(stopping, budget, tenant)) {
                return;
            }
        }
    }

    private List<String> nextTenantPage(int remaining) {
        List<String> tenants = deliveries.tenantPage(afterTenant, Math.min(TENANT_PAGE_SIZE, remaining));
        if (EmptyValues.isEmpty(Objects.requireNonNull(tenants))) {
            afterTenant = "";
            tenants = deliveries.tenantPage(afterTenant, Math.min(TENANT_PAGE_SIZE, remaining));
        }
        return tenants;
    }

    private boolean scanTenantDeliveries(BooleanSupplier stopping, PollBudget budget, String tenant) {
        afterTenant = tenant;
        try {
            Instant now = BatchDateTimeSupport.utcNow();
            int limit = budget.remaining;
            budget.remaining -= inTenant(tenant, () -> deliveries.reconcileStopped(tenant, now, maxAttempts(), limit));
            if (budget.remaining <= 0) {
                return false;
            }
            int candidates = budget.remaining;
            List<JobPushDelivery> pending = inTenant(tenant, () -> deliveries.pending(tenant, now, candidates));
            for (JobPushDelivery row : pending) {
                boolean deliveryScanShouldStop = stopped(stopping) || budget.remaining <= 0;
                if (deliveryScanShouldStop) {
                    return false;
                }
                budget.remaining--;
                deliver(row);
            }
        } catch (RuntimeException failure) {
            log.warn("Job Push scan interrupted tenant={} cause={}", tenant, SwallowedExceptionLogger.summary(failure));
        }
        return true;
    }

    private static final class PollBudget {
        private int remaining;

        private PollBudget(int remaining) {
            this.remaining = remaining;
        }
    }

    private void deliver(JobPushDelivery row) {
        Instant now = BatchDateTimeSupport.utcNow();
        UUID tokenId = UUID.randomUUID();
        String token = tokenId.toString();
        Integer claimResult = inTenant(row.tenantId(), () -> {
            Instant leaseExpiresAt = now.plus(Duration.ofMinutes(2));
            int maxAttempts = maxAttempts();
            JobPushDeliveryClaimParam claimParam =
                    new JobPushDeliveryClaimParam(row, token, now, leaseExpiresAt, maxAttempts);
            return deliveries.claim(claimParam);
        });
        if (!Integer.valueOf(1).equals(claimResult)) {
            return;
        }
        try {
            Optional<ConsolePushSubscriptionEntity> device = inTenant(
                    row.tenantId(), () -> subscriptions.findByTenantAndId(row.tenantId(), row.subscriptionId()));
            DeliveryResult result;
            boolean pushDeviceSubscriptionDoesNotMatch = !device.isPresent()
                    || !row.operatorId().equals(device.get().getUsername())
                    || !row.subscriptionFingerprint().equals(JobPushIntakeService.fingerprint(device.get()));
            if (pushDeviceSubscriptionDoesNotMatch) {
                result = new DeliveryResult(DeliveryOutcome.GONE, null);
            } else {
                ConsolePushSubscriptionEntity subscription = device.get();
                PushPayload payload = JsonUtils.fromJson(row.payloadJson(), PushPayload.class);
                result = sender.sendToSubscription(subscription, payload);
            }
            boolean retry = result.outcome() == DeliveryOutcome.RETRYABLE_FAILURE && row.attempt() + 1 < maxAttempts();
            boolean notReady = result.outcome() == DeliveryOutcome.NOT_READY;
            Instant next = null;
            if (notReady) {
                next = BatchDateTimeSupport.utcNow().plusSeconds(NOT_READY_RETRY_DELAY_SECONDS);
            } else if (retry) {
                Instant retryScheduledAt = BatchDateTimeSupport.utcNow();
                int boundedBackoffExponent = Math.min(row.attempt(), MAX_RETRY_BACKOFF_EXPONENT);
                long retryDelaySeconds =
                        Math.min(MAX_RETRY_DELAY_SECONDS, RETRY_BACKOFF_BASE_SECONDS << boundedBackoffExponent);
                next = retryScheduledAt.plusSeconds(retryDelaySeconds);
            }
            String status =
                    switch (result.outcome()) {
                        case ACCEPTED -> "ACCEPTED";
                        case GONE -> "GONE";
                        case NOT_READY -> "PENDING";
                        case RETRYABLE_FAILURE -> retry ? "PENDING" : "EXHAUSTED";
                        case PERMANENT_FAILURE, UNKNOWN -> "EXHAUSTED";
                    };
            String error = result.outcome() == DeliveryOutcome.ACCEPTED
                    ? null
                    : result.outcome().name() + ": provider status=" + result.httpStatus();
            Instant nextAttemptAt = next;
            int completed = inTenant(row.tenantId(), () -> {
                JobPushDeliveryFinishParam finishParam = new JobPushDeliveryFinishParam(
                        row, token, status, error, result.httpStatus(), nextAttemptAt, notReady);
                return deliveries.finish(finishParam);
            });
            if (completed == 0) log.info("Job Push completion fenced tenant={} id={}", row.tenantId(), row.id());
        } catch (RuntimeException failure) {
            // 推送服务可能已接收请求，但本地完成记录失败。保留领取记录供 UNKNOWN 状态协调。
            log.warn(
                    "Job Push attempt interrupted tenant={} id={} cause={}",
                    row.tenantId(),
                    row.id(),
                    SwallowedExceptionLogger.summary(failure));
        }
    }

    private int maxAttempts() {
        return Math.max(1, budgets.getAbsoluteMaxAttempts());
    }

    private static boolean stopped(BooleanSupplier stopping) {
        return stopping.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    private <T> T inTenant(String tenant, Supplier<T> action) {
        return RlsTenantContextHolder.runWithTenant(
                tenant,
                () -> transactions.execute(status -> {
                    deliveries.bindTenant(tenant);
                    return action.get();
                }));
    }
}
