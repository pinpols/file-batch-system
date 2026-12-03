package io.github.pinpols.batch.orchestrator.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.DispatchTaskKeys;
import io.github.pinpols.batch.common.enums.JobType;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.plan.BundlePlanParams;
import io.github.pinpols.batch.orchestrator.domain.view.DispatchSecretBindingView;
import io.github.pinpols.batch.orchestrator.mapper.DispatchSecretBindingMapper;

/** 在 launch 时为本实例引用到的 Dispatch 渠道固定密钥版本号，不复制密钥材料。 */
@Component
@RequiredArgsConstructor
public class DispatchSecretSnapshotResolver {

    private static final Set<String> CHANNEL_KEYS = Set.of(
            "channelCode", "channel_code", "targetRef", "targetChannelCode", "bundleTargetRef", "dispatchChannelCode");

    private final DispatchSecretBindingMapper bindingMapper;

    public Map<String, Object> pin(String tenantId, String jobType, Map<String, Object> effectiveParams) {
        Map<String, Object> trustedParams = withoutCallerBindings(effectiveParams);
        if (!JobType.DISPATCH.code().equals(jobType)
                && !JobType.BUNDLE_DISPATCH.code().equals(jobType)) {
            return trustedParams;
        }
        boolean bundleDispatch = JobType.BUNDLE_DISPATCH.code().equals(jobType);
        String selectedChannel = bundleDispatch ? null : DispatchChannelSelection.explicitChannel(trustedParams);
        Set<String> channelCodes;
        if (bundleDispatch) {
            channelCodes = BundlePlanParams.dispatchChannelCodes(trustedParams);
        } else {
            channelCodes = new LinkedHashSet<>();
            collectChannels(trustedParams, channelCodes);
        }
        if (EmptyValues.isEmpty(channelCodes)) {
            return trustedParams;
        }

        Map<String, Object> pinned = new LinkedHashMap<>(trustedParams);
        Map<String, Object> bindings = loadTrustedBindings(tenantId, channelCodes, bundleDispatch, selectedChannel);
        if (EmptyValues.isNotEmpty(bindings)) {
            pinned.put(DispatchTaskKeys.SECRET_BINDINGS, bindings);
        }
        return pinned;
    }

    private Map<String, Object> loadTrustedBindings(
            String tenantId, Set<String> channelCodes, boolean bundleDispatch, String selectedChannel) {
        Map<String, Object> bindings = new LinkedHashMap<>();
        for (DispatchSecretBindingView binding :
                bindingMapper.selectCurrentByChannels(tenantId, new ArrayList<>(channelCodes))) {
            if (binding.secretVersionId() == null || binding.versionNo() == null) {
                // 递归候选可能仅存在于业务元数据；仅明确目标或无明确目标时沿原语义阻断。
                if (!bundleDispatch && selectedChannel != null && !selectedChannel.equals(binding.channelCode())) {
                    continue;
                }
                throw BizException.of(
                        ResultCode.CREDENTIAL_REF_UNRESOLVED,
                        ResultCode.CREDENTIAL_REF_UNRESOLVED.detailKey(),
                        binding.channelCode());
            }
            Map<String, Object> reference = new LinkedHashMap<>();
            reference.put("secretRef", binding.secretRef());
            reference.put("secretVersionId", binding.secretVersionId());
            reference.put("versionNo", binding.versionNo());
            bindings.put(binding.channelCode(), reference);
        }
        return bindings;
    }

    private Map<String, Object> withoutCallerBindings(Map<String, Object> effectiveParams) {
        if (effectiveParams == null || !effectiveParams.containsKey(DispatchTaskKeys.SECRET_BINDINGS)) {
            return effectiveParams == null ? Map.of() : effectiveParams;
        }
        Map<String, Object> sanitized = new LinkedHashMap<>(effectiveParams);
        sanitized.remove(DispatchTaskKeys.SECRET_BINDINGS);
        return sanitized;
    }

    private void collectChannels(Object value, Set<String> channels) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                Object nested = entry.getValue();
                if (CHANNEL_KEYS.contains(key) && nested != null) {
                    String checkedChannel = String.valueOf(nested);
                    if (EmptyValues.isNotBlank(checkedChannel)) {
                        String channel = String.valueOf(nested);
                        channels.add(channel.trim());
                    }
                }
                collectChannels(nested, channels);
            }
            return;
        }
        if (value instanceof Iterable<?> values) {
            for (Object item : values) {
                collectChannels(item, channels);
            }
        }
    }
}
