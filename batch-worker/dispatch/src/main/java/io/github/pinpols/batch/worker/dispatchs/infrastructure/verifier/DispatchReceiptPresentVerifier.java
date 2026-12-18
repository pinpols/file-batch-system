package io.github.pinpols.batch.worker.dispatchs.infrastructure.verifier;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.enums.JobType;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.verifier.ContentVerifier;
import io.github.pinpols.batch.worker.core.verifier.VerifyContext;
import io.github.pinpols.batch.worker.core.verifier.VerifyResult;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.DispatchRuntimeKeys;

/**
 * ADR-030 示例 verifier：DISPATCH 任务必须有回执标识。
 *
 * <p>判定逻辑：DISPATCH task 在 worker 提交远端通道（API / NAS / OSS / SFTP）后，必须返回 {@code receiptCode}（或同义的
 * {@code externalRequestId}）；二者皆缺 → 记 {@code DISPATCH_RECEIPT_MISSING} 失败，避免"任务成功但下游无凭证可追踪"。
 *
 * <p>对应的输出 key 与 {@code docs/agent-baseline.md §Workflow 节点参数 DSL 规范} 中 DISPATCH worker 输出 schema 一致（receiptCode
 * / externalRequestId）。
 */
@Component
public class DispatchReceiptPresentVerifier implements ContentVerifier {

    @Override
    public String code() {
        return "DISPATCH_RECEIPT_PRESENT";
    }

    @Override
    public Set<JobType> appliesTo() {
        return Set.of(JobType.DISPATCH);
    }

    @Override
    public VerifyResult verify(VerifyContext context) {
        String receiptCode = stringValue(context.property(DispatchRuntimeKeys.RECEIPT_CODE));
        String externalRequestId = stringValue(context.property(DispatchRuntimeKeys.EXTERNAL_REQUEST_ID));
        if (EmptyValues.hasText(receiptCode) || EmptyValues.hasText(externalRequestId)) {
            return VerifyResult.pass();
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put(DispatchRuntimeKeys.CHANNEL_CODE, context.property(DispatchRuntimeKeys.CHANNEL_CODE));
        evidence.put(PipelineRuntimeKeys.FILE_ID, context.property(PipelineRuntimeKeys.FILE_ID));
        return VerifyResult.fail(
                "DISPATCH_RECEIPT_MISSING",
                "DISPATCH task reported success but no receiptCode/externalRequestId returned",
                evidence);
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }
}
