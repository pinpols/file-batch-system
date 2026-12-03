package io.github.pinpols.batch.worker.dispatchs.infrastructure.channel;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.enums.FileReceiptPolicy;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.security.DnsResolveGuard;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.dispatchs.config.HttpDispatchChannelProperties;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.DispatchRuntimeKeys;

import jakarta.annotation.PreDestroy;
import okhttp3.Dns;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** HTTP/API 渠道分发适配器，支持 API 和 API_PUSH 类型渠道。 */
@Component
public class HttpDispatchChannelAdapter implements DispatchChannelAdapter {

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final OkHttpClient okHttpClient;
    private final BatchSecurityProperties securityProperties;

    public HttpDispatchChannelAdapter(
            HttpDispatchChannelProperties properties, BatchSecurityProperties securityProperties) {
        this.securityProperties = securityProperties;
        // 一次性把 OkHttpClient 构造好（含 callTimeout 回退 + 自定义 Dns）并复用：
        // 1) 每次 dispatch 调用 newBuilder().dns(...).build() 会让 connection / dispatcher /
        //    thread pool 被重建，复用价值归零，高并发下还会泄漏线程；
        // 2) 父 Client 缺 callTimeout 时，connect/read/write 各自不超时 ≠ 总时长不超时——
        //    比如 read 拉长导致总时长无界，必须显式 callTimeout 收敛。
        Dns guardedDns = new Dns() {
            @Override
            public List<InetAddress> lookup(String hostname) throws UnknownHostException {
                if (securityProperties.isBypassMode()) {
                    return SYSTEM.lookup(hostname);
                }
                // S-2.6: resolve-then-connect — 解析 + IP 安全校验合并在 Dns 接口实现里，
                // 由 OkHttp 在真正建连前回调，省去每请求重建 Client 的开销。
                return DnsResolveGuard.resolveAllAndValidate(hostname);
            }
        };
        this.okHttpClient = new OkHttpClient.Builder()
                .connectTimeout(properties.getConnectTimeoutMillis(), TimeUnit.MILLISECONDS)
                .readTimeout(properties.getReadTimeoutMillis(), TimeUnit.MILLISECONDS)
                .writeTimeout(properties.getWriteTimeoutMillis(), TimeUnit.MILLISECONDS)
                .callTimeout(properties.getCallTimeoutMillis(), TimeUnit.MILLISECONDS)
                .dns(guardedDns)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    @Override
    public boolean supports(String channelType) {
        if (channelType == null) {
            return false;
        }
        String u = channelType.toUpperCase(Locale.ROOT);
        return "API".equals(u) || "API_PUSH".equals(u);
    }

    @Override
    public DispatchResult dispatch(DispatchCommand command) {
        Map<String, Object> channelConfig = command.channelConfig();
        String endpoint = channelConfig.get("target_endpoint") == null
                ? null
                : String.valueOf(channelConfig.get("target_endpoint"));
        if (EmptyValues.isBlank(endpoint)) {
            return DispatchResult.failureWithoutReceipt("target endpoint missing");
        }
        String evidenceEndpoint = SecretMasking.maskEndpoint(endpoint);
        DispatchReceiptSupport.Receipt receipt =
                DispatchReceiptSupport.resolve(command, channelConfig, FileReceiptPolicy.SYNC.code());

        Request request = buildDispatchRequest(command, channelConfig, endpoint, receipt);
        boolean receiverIdempotencySupported = Boolean.TRUE.equals(channelConfig.get("receiver_idempotency_supported"));
        if (!securityProperties.isBypassMode()) {
            try {
                DnsResolveGuard.resolveAllAndValidate(request.url().host());
            } catch (Exception ex) {
                SwallowedExceptionLogger.warn(HttpDispatchChannelAdapter.class, "catch:Exception", ex);

                return new DispatchResult(
                        false,
                        receipt.externalRequestId(),
                        receipt.receiptCode(),
                        false,
                        false,
                        SwallowedExceptionLogger.summary(ex),
                        evidenceEndpoint);
            }
        }

        // S-2.6: 使用构造期注入的 DNS 校验结果及共享 Client 执行请求。
        try (Response response = okHttpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                String responseMessage = "dispatch api responded " + response.code();
                return failedResult(receipt, evidenceEndpoint, responseMessage, receiverIdempotencySupported);
            }

            return new DispatchResult(
                    true,
                    receipt.externalRequestId(),
                    receipt.receiptCode(),
                    receipt.acknowledged(),
                    receipt.pending(),
                    "dispatched via http adapter",
                    evidenceEndpoint);
        } catch (Exception ex) {
            SwallowedExceptionLogger.warn(HttpDispatchChannelAdapter.class, "catch:Exception", ex);

            return failedResult(
                    receipt, evidenceEndpoint, SwallowedExceptionLogger.summary(ex), receiverIdempotencySupported);
        }
    }

    private Request buildDispatchRequest(
            DispatchCommand command,
            Map<String, Object> channelConfig,
            String endpoint,
            DispatchReceiptSupport.Receipt receipt) {
        Map<String, Object> requestPayload = new LinkedHashMap<>();
        requestPayload.put("tenantId", command.tenantId());
        requestPayload.put(PipelineRuntimeKeys.TRACE_ID, command.traceId());
        requestPayload.put(DispatchRuntimeKeys.EXTERNAL_REQUEST_ID, receipt.externalRequestId());
        requestPayload.put(PipelineRuntimeKeys.FILE_RECORD, command.fileRecord());
        requestPayload.put(DispatchRuntimeKeys.DISPATCH_PAYLOAD, command.payload());

        Request.Builder builder = new Request.Builder().url(endpoint);
        String requestPayloadJson = JsonUtils.toJson(requestPayload);
        RequestBody requestBody = RequestBody.create(requestPayloadJson, JSON);
        builder.post(requestBody);
        String idempotencyKey = idempotencyKey(receipt.externalRequestId());
        builder.header("Idempotency-Key", idempotencyKey);
        String ct = String.valueOf(channelConfig.getOrDefault("channel_type", ""));
        if ("API_PUSH".equalsIgnoreCase(ct)) {
            Object apiKey = channelConfig.get("api_push_api_key");
            String apiKeyPresenceText = apiKey == null ? null : String.valueOf(apiKey);
            if (apiKey != null && !EmptyValues.isBlank(Objects.requireNonNull(apiKeyPresenceText))) {
                String rawApiKey = String.valueOf(apiKey);
                String normalizedApiKey = rawApiKey.trim();
                builder.addHeader("X-Api-Key", normalizedApiKey);
            }
            Object authorization = channelConfig.get("authorization");
            String authorizationPresenceText = authorization == null ? null : String.valueOf(authorization);
            if (authorization != null && !EmptyValues.isBlank(Objects.requireNonNull(authorizationPresenceText))) {
                String rawAuthorization = String.valueOf(authorization);
                String normalizedAuthorization = rawAuthorization.trim();
                builder.addHeader("Authorization", normalizedAuthorization);
            }
        }
        return builder.build();
    }

    private static DispatchResult failedResult(
            DispatchReceiptSupport.Receipt receipt,
            String endpoint,
            String message,
            boolean receiverIdempotencySupported) {
        if (!receiverIdempotencySupported) {
            return DispatchResult.externalOutcomeUnknown(receipt.externalRequestId(), receipt.receiptCode(), message);
        }

        return new DispatchResult(
                false, receipt.externalRequestId(), receipt.receiptCode(), false, false, message, endpoint);
    }

    @PreDestroy
    void shutdown() {
        okHttpClient.dispatcher().cancelAll();
        okHttpClient.dispatcher().executorService().shutdown();
        okHttpClient.connectionPool().evictAll();
    }

    private static String idempotencyKey(String externalRequestId) {
        byte[] requestIdBytes = externalRequestId.getBytes(StandardCharsets.UTF_8);
        UUID deterministicId = UUID.nameUUIDFromBytes(requestIdBytes);
        return deterministicId.toString();
    }
}
