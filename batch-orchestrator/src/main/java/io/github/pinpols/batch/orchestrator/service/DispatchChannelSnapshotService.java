package io.github.pinpols.batch.orchestrator.service;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.FrozenDispatchChannelSnapshot;
import io.github.pinpols.batch.common.enums.ConfigVersionPolicy;
import io.github.pinpols.batch.common.enums.DispatchTaskKeys;
import io.github.pinpols.batch.common.enums.JobType;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.service.SecretPayloadProtector;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.plan.BundlePlanParams;
import io.github.pinpols.batch.orchestrator.mapper.DispatchChannelSnapshotMapper;

/** 按 Job 固定分发通道行，防止后续执行静默读取更新后的配置。 */
@Service
@RequiredArgsConstructor
public class DispatchChannelSnapshotService {

    private static final Set<String> CHANNEL_KEYS = Set.of(
            "channelCode", "channel_code", "targetRef", "targetChannelCode", "bundleTargetRef", "dispatchChannelCode");

    private final DispatchChannelSnapshotMapper channelSnapshots;
    private final SecretPayloadProtector secretPayloadProtector;

    public Map<String, Object> pin(String tenantId, String jobType, Map<String, Object> effectiveParams) {
        Map<String, Object> pinned = withoutCallerSnapshots(effectiveParams);
        if (!JobType.DISPATCH.code().equals(jobType)
                && !JobType.BUNDLE_DISPATCH.code().equals(jobType)) {
            return pinned;
        }
        boolean bundleDispatch = JobType.BUNDLE_DISPATCH.code().equals(jobType);
        Set<String> requestedChannels =
                bundleDispatch ? BundlePlanParams.dispatchChannelCodes(pinned) : channelCodes(pinned);
        String selectedChannel = bundleDispatch ? null : DispatchChannelSelection.explicitChannel(pinned);
        if (selectedChannel != null) {
            requestedChannels.add(selectedChannel);
        }
        if (EmptyValues.isEmpty(Objects.requireNonNull(requestedChannels))) {
            return pinned;
        }
        Map<String, String> snapshots = captureLatest(tenantId, requestedChannels);
        requireConfiguredChannels(bundleDispatch, selectedChannel, requestedChannels, snapshots);
        if (EmptyValues.isNotEmpty(snapshots)) {
            pinned.put(FrozenDispatchChannelSnapshot.COLLECTION_KEY, snapshots);
        }
        return pinned;
    }

    private void requireConfiguredChannels(
            boolean bundleDispatch,
            String selectedChannel,
            Set<String> requestedChannels,
            Map<String, String> snapshots) {
        if (selectedChannel != null && !snapshots.containsKey(selectedChannel)) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.file_channel.not_found", selectedChannel);
        }
        if (!bundleDispatch || snapshots.size() == requestedChannels.size()) {
            return;
        }
        for (String channelCode : requestedChannels) {
            if (!snapshots.containsKey(channelCode)) {
                throw BizException.of(ResultCode.NOT_FOUND, "error.file_channel.not_found", channelCode);
            }
        }
    }

    public ReplayDispatchSelection captureForWorkflowReplay(ReplayDispatchCaptureRequest request) {
        if (request == null) {
            throw invalidSnapshot();
        }
        String jobType = request.jobType();
        Map<String, Object> effectiveParams = request.effectiveParams();
        ConfigVersionPolicy policy = request.policy();
        Map<String, Object> originalEffectiveParams = request.originalEffectiveParams();
        Map<String, Object> selectedSecretBindings = request.selectedSecretBindings();
        if (!JobType.DISPATCH.code().equals(jobType)) {
            return new ReplayDispatchSelection(Map.of(), Map.of(), null);
        }
        if (policy == ConfigVersionPolicy.USE_SPECIFIED_VERSION) {
            throw unavailableConfiguration();
        }
        Map<String, Object> selectedParams = selectedReplayParams(policy, originalEffectiveParams, effectiveParams);
        Map<String, Object> selectedParamsWithoutCallerSnapshots = withoutCallerSnapshots(selectedParams);
        Set<String> requestedChannels = channelCodes(selectedParamsWithoutCallerSnapshots);
        String selectedChannel = DispatchChannelSelection.explicitChannel(selectedParamsWithoutCallerSnapshots);
        if (selectedChannel != null) {
            requestedChannels.add(selectedChannel);
        }
        if (EmptyValues.isEmpty(Objects.requireNonNull(requestedChannels))) {
            throw unavailableConfiguration();
        }
        Set<?> originalChannels = replayOriginalChannels(request, requestedChannels, selectedChannel);
        ReplayChannelCapture capture = new ReplayChannelCapture(
                new LinkedHashMap<>(),
                new LinkedHashMap<>(),
                new LinkedHashMap<>(copyStringMap(selectedSecretBindings)));
        for (String channelCode : requestedChannels) {
            if (policy == ConfigVersionPolicy.USE_ORIGINAL_CONFIG && !originalChannels.contains(channelCode)) {
                continue;
            }
            captureReplayChannel(request, capture, channelCode, selectedChannel);
        }
        validateSecretBindings(capture.decodedSnapshots(), capture.secretBindings());
        Map<String, String> protectedSnapshots = Map.copyOf(capture.protectedSnapshots());
        Map<String, Object> secretBindings = Collections.unmodifiableMap(capture.secretBindings());
        return new ReplayDispatchSelection(protectedSnapshots, secretBindings, JobType.DISPATCH.code());
    }

    private Set<?> replayOriginalChannels(
            ReplayDispatchCaptureRequest request, Set<String> requestedChannels, String selectedChannel) {
        Set<?> originalChannels = Set.of();
        if (request.policy() == ConfigVersionPolicy.USE_ORIGINAL_CONFIG) {
            Object rawSnapshots = request.originalEffectiveParams().get(FrozenDispatchChannelSnapshot.COLLECTION_KEY);
            if (!(rawSnapshots instanceof Map<?, ?> snapshots)
                    || !replayChannelsMatch(requestedChannels, selectedChannel, snapshots.keySet())) {
                throw unavailableConfiguration();
            }
            originalChannels = snapshots.keySet();
        }
        return originalChannels;
    }

    private void captureReplayChannel(
            ReplayDispatchCaptureRequest request,
            ReplayChannelCapture capture,
            String channelCode,
            String selectedChannel) {
        String protectedSnapshot = request.policy() == ConfigVersionPolicy.USE_ORIGINAL_CONFIG
                ? originalSnapshot(channelCode, request.originalEffectiveParams())
                : captureLatestOne(request.tenantId(), channelCode);
        if (EmptyValues.isBlank(protectedSnapshot) && selectedChannel != null && !selectedChannel.equals(channelCode)) {
            return;
        }
        FrozenDispatchChannelSnapshot snapshot = reveal(protectedSnapshot, request.tenantId(), channelCode);
        boolean alternateChannel = selectedChannel != null && !selectedChannel.equals(channelCode);
        if (!snapshot.enabled()) {
            discardDisabledReplayChannel(capture.secretBindings(), channelCode, snapshot, alternateChannel);
            return;
        }
        Map<String, Object> configJson = map(snapshot.configuration().get("config_json"));
        Object secretRef = configJson.get("secret_ref");
        boolean alternateChannelRequiresUnselectedSecret = alternateChannel
                && secretRef instanceof String text
                && !EmptyValues.isBlank(text)
                && !request.selectedSecretBindings().containsKey(channelCode);
        if (alternateChannelRequiresUnselectedSecret) {
            return;
        }
        capture.protectedSnapshots().put(channelCode, protectedSnapshot);
        capture.decodedSnapshots().put(channelCode, snapshot);
    }

    private void discardDisabledReplayChannel(
            Map<String, Object> secretBindings,
            String channelCode,
            FrozenDispatchChannelSnapshot snapshot,
            boolean alternateChannel) {
        if (!alternateChannel) {
            throw unavailableConfiguration();
        }
        if (!secretBindings.containsKey(channelCode)) {
            return;
        }
        Object binding = secretBindings.get(channelCode);
        if (binding == null) {
            throw invalidSnapshot();
        }
        validateSecretBindings(Map.of(channelCode, snapshot), Map.of(channelCode, binding));
        secretBindings.remove(channelCode);
    }

    private record ReplayChannelCapture(
            Map<String, String> protectedSnapshots,
            Map<String, FrozenDispatchChannelSnapshot> decodedSnapshots,
            Map<String, Object> secretBindings) {}

    public Map<String, Object> pinWorkflowReplay(
            String tenantId,
            String jobType,
            Map<String, Object> effectiveParams,
            Map<String, String> protectedSnapshots,
            Map<String, Object> secretBindings) {
        Map<String, Object> pinned = withoutCallerSnapshots(effectiveParams);
        pinned.remove(DispatchTaskKeys.SECRET_BINDINGS);
        Map<String, String> approvedSnapshots = protectedSnapshots == null ? Map.of() : Map.copyOf(protectedSnapshots);
        Map<String, Object> approvedBindings = copyStringMap(secretBindings);
        if (!JobType.DISPATCH.code().equals(jobType)) {
            requireNoDispatchBindings(approvedSnapshots, approvedBindings);
            return pinned;
        }

        requireApprovedReplayChannels(pinned, approvedSnapshots);
        Map<String, FrozenDispatchChannelSnapshot> decodedSnapshots =
                revealApprovedChannels(tenantId, approvedSnapshots);
        validateSecretBindings(decodedSnapshots, approvedBindings);
        pinned.put(FrozenDispatchChannelSnapshot.COLLECTION_KEY, approvedSnapshots);
        if (!EmptyValues.isEmpty(Objects.requireNonNull(approvedBindings))) {
            pinned.put(DispatchTaskKeys.SECRET_BINDINGS, approvedBindings);
        }
        return pinned;
    }

    private void requireNoDispatchBindings(Map<String, String> snapshots, Map<String, Object> bindings) {
        if (!EmptyValues.isEmpty(Objects.requireNonNull(snapshots))
                || !EmptyValues.isEmpty(Objects.requireNonNull(bindings))) {
            throw invalidSnapshot();
        }
    }

    private void requireApprovedReplayChannels(Map<String, Object> pinned, Map<String, String> approvedSnapshots) {
        Set<String> requestedChannels = channelCodes(pinned);
        String selectedChannel = DispatchChannelSelection.explicitChannel(pinned);
        if (selectedChannel != null) {
            requestedChannels.add(selectedChannel);
        }
        if (EmptyValues.isEmpty(Objects.requireNonNull(requestedChannels))
                || !replayChannelsMatch(requestedChannels, selectedChannel, approvedSnapshots.keySet())) {
            throw invalidSnapshot();
        }
    }

    private Map<String, FrozenDispatchChannelSnapshot> revealApprovedChannels(
            String tenantId, Map<String, String> approvedSnapshots) {
        Map<String, FrozenDispatchChannelSnapshot> decodedSnapshots = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : approvedSnapshots.entrySet()) {
            String channelCode = entry.getKey();
            FrozenDispatchChannelSnapshot snapshot = reveal(entry.getValue(), tenantId, entry.getKey());
            decodedSnapshots.put(channelCode, snapshot);
        }
        return decodedSnapshots;
    }

    private boolean replayChannelsMatch(Set<String> candidates, String selected, Set<?> snapshots) {
        if (selected == null) {
            return candidates.equals(snapshots);
        }
        return snapshots.contains(selected) && candidates.containsAll(snapshots);
    }

    private Map<String, Object> withoutCallerSnapshots(Map<String, Object> effectiveParams) {
        Map<String, Object> pinned =
                effectiveParams == null ? new LinkedHashMap<>() : new LinkedHashMap<>(effectiveParams);
        pinned.remove(FrozenDispatchChannelSnapshot.COLLECTION_KEY);
        return pinned;
    }

    private Map<String, String> captureLatest(String tenantId, Set<String> channelCodes) {
        Map<String, String> snapshots = new LinkedHashMap<>();
        for (String channelCode : channelCodes) {
            String protectedSnapshot = captureLatestOne(tenantId, channelCode);
            if (EmptyValues.isNotBlank(protectedSnapshot)) {
                snapshots.put(channelCode, protectedSnapshot);
            }
        }
        return snapshots;
    }

    private String captureLatestOne(String tenantId, String channelCode) {
        String snapshotJson = channelSnapshots.selectCurrentChannelSnapshotJson(tenantId, channelCode);
        if (EmptyValues.isBlank(snapshotJson)) {
            return null;
        }
        Map<String, Object> row = readMap(snapshotJson);
        FrozenDispatchChannelSnapshot snapshot = FrozenDispatchChannelSnapshot.capture(row);
        snapshot.requireIdentity(tenantId, channelCode);
        String serializedSnapshot = JsonUtils.toJson(snapshot);
        return secretPayloadProtector.protect(serializedSnapshot);
    }

    private String originalSnapshot(String channelCode, Map<String, Object> originalEffectiveParams) {
        Map<String, Object> original = originalEffectiveParams == null ? Map.of() : originalEffectiveParams;
        Object rawSnapshots = original.get(FrozenDispatchChannelSnapshot.COLLECTION_KEY);
        if (!(rawSnapshots instanceof Map<?, ?> snapshots)) {
            throw unavailableConfiguration();
        }
        Object rawSnapshot = snapshots.get(channelCode);
        if (!(rawSnapshot instanceof String protectedSnapshot) || EmptyValues.isBlank(protectedSnapshot)) {
            throw unavailableConfiguration();
        }
        return protectedSnapshot;
    }

    private FrozenDispatchChannelSnapshot reveal(String protectedSnapshot, String tenantId, String channelCode) {
        try {
            if (EmptyValues.isBlank(protectedSnapshot)) {
                throw invalidSnapshot();
            }
            String plaintext = secretPayloadProtector.revealEncrypted(protectedSnapshot);
            FrozenDispatchChannelSnapshot snapshot =
                    JsonUtils.fromJsonStrict(plaintext, FrozenDispatchChannelSnapshot.class);
            if (snapshot == null) {
                throw invalidSnapshot();
            }
            snapshot.requireIdentity(tenantId, channelCode);
            return snapshot;
        } catch (RuntimeException invalidProtectedSnapshot) {
            throw invalidSnapshot();
        }
    }

    private void validateSecretBindings(
            Map<String, FrozenDispatchChannelSnapshot> snapshots, Map<String, Object> secretBindings) {
        if (!snapshots.keySet().containsAll(secretBindings.keySet())) {
            throw invalidSnapshot();
        }
        for (Map.Entry<String, FrozenDispatchChannelSnapshot> entry : snapshots.entrySet()) {
            Map<String, Object> configuration = entry.getValue().configuration();
            Map<String, Object> configJson = map(configuration.get("config_json"));
            Object rawSecretRef = configJson.get("secret_ref");
            Object rawBinding = secretBindings.get(entry.getKey());
            if (rawSecretRef instanceof String secretRef && !EmptyValues.isBlank(secretRef)) {
                Map<String, Object> binding = map(rawBinding);
                if (!secretRef.equals(binding.get("secretRef"))) {
                    throw invalidSnapshot();
                }
                if (positiveLongOrZero(binding.get("secretVersionId")) <= 0) {
                    throw invalidSnapshot();
                }
                if (positiveLongOrZero(binding.get("versionNo")) <= 0) {
                    throw invalidSnapshot();
                }
            } else if (rawBinding != null) {
                throw invalidSnapshot();
            }
        }
    }

    private Set<String> channelCodes(Map<String, Object> parameters) {
        Set<String> channels = new LinkedHashSet<>();
        collectChannels(parameters, channels);
        return channels;
    }

    private void collectChannels(Object value, Set<String> channels) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                Object nested = entry.getValue();
                if (CHANNEL_KEYS.contains(key) && nested instanceof String channel && !EmptyValues.isBlank(channel)) {
                    channels.add(channel.trim());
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

    private Map<String, Object> readMap(String json) {
        try {
            Map<String, Object> parsed = JsonUtils.fromJson(json, new TypeReference<>() {});
            if (parsed == null) {
                throw invalidSnapshot();
            }
            return copyStringMap(parsed);
        } catch (RuntimeException invalidJson) {
            throw invalidSnapshot();
        }
    }

    private Map<String, Object> copyStringMap(Map<?, ?> source) {
        if (source == null) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (!(key instanceof String text)) {
                throw invalidSnapshot();
            }
            copy.put(text, value);
        });
        return Collections.unmodifiableMap(copy);
    }

    private Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private long positiveLongOrZero(Object value) {
        try {
            String numericText = String.valueOf(value);
            BigDecimal numericValue = new BigDecimal(numericText);
            return numericValue.longValueExact();
        } catch (ArithmeticException | NumberFormatException invalidNumber) {
            return 0;
        }
    }

    private static Map<String, Object> selectedReplayParams(
            ConfigVersionPolicy policy,
            Map<String, Object> originalEffectiveParams,
            Map<String, Object> effectiveParams) {
        if (policy == ConfigVersionPolicy.USE_ORIGINAL_CONFIG) {
            if (originalEffectiveParams == null) {
                return Map.of();
            }
            return originalEffectiveParams;
        }
        return effectiveParams;
    }

    private BizException unavailableConfiguration() {
        return BizException.of(ResultCode.STATE_CONFLICT, "error.workflow.replay_source_snapshot_invalid");
    }

    private BizException invalidSnapshot() {
        return BizException.of(ResultCode.STATE_CONFLICT, "error.workflow.execution_snapshot_invalid");
    }

    public record ReplayDispatchSelection(
            Map<String, String> protectedSnapshots, Map<String, Object> secretBindings, String pluginId) {}

    public record ReplayDispatchCaptureRequest(
            String tenantId,
            String jobType,
            Map<String, Object> effectiveParams,
            ConfigVersionPolicy policy,
            Map<String, Object> originalEffectiveParams,
            Map<String, Object> selectedSecretBindings) {

        public ReplayDispatchCaptureRequest {
            boolean dispatchCaptureContextIncomplete = EmptyValues.isBlank(tenantId)
                    || EmptyValues.isBlank(jobType)
                    || effectiveParams == null
                    || policy == null;
            if (dispatchCaptureContextIncomplete) {
                throw new IllegalArgumentException("invalid dispatch replay capture request");
            }
            effectiveParams = Collections.unmodifiableMap(new LinkedHashMap<>(effectiveParams));
            originalEffectiveParams = originalEffectiveParams == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(originalEffectiveParams));
            selectedSecretBindings = selectedSecretBindings == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(selectedSecretBindings));
        }
    }
}
