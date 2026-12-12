package io.github.pinpols.batch.orchestrator.application.service.workflow;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.DictEnum;
import io.github.pinpols.batch.common.enums.SensorTimeoutAction;
import io.github.pinpols.batch.common.enums.SensorType;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.validation.FileArrivalChannelCode;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorSpecs;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowValidationResult.ValidationIssue;
import io.github.pinpols.batch.orchestrator.config.SensorProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;

/** 校验工作流 WAIT 节点携带的传感器专属配置。 */
@Component
@RequiredArgsConstructor
final class WorkflowWaitSensorSpecValidator {

    private final SensorProperties sensorProperties;

    private static final String V16C = "V16-c";
    private static final String V16D = "V16-d";
    private static final TypeReference<Map<String, Object>> SENSOR_MAP_TYPE = new TypeReference<>() {};
    private static final Set<String> SENSOR_TYPES = DictEnum.codes(SensorType.class);
    private static final Set<String> SENSOR_TIMEOUT_ACTIONS = DictEnum.codes(SensorTimeoutAction.class);

    List<ValidationIssue> validate(WorkflowNodeEntity node) {
        if (!WorkflowNodeType.WAIT.code().equalsIgnoreCase(node.getNodeType())) {
            return List.of();
        }
        List<ValidationIssue> errors = new ArrayList<>();
        validateSensorSpec(node, errors);
        return List.copyOf(errors);
    }

    private void validateSensorSpec(WorkflowNodeEntity node, List<ValidationIssue> errors) {
        Map<String, Object> params;
        try {
            params = EmptyValues.hasText(node.getNodeParams())
                    ? JsonUtils.fromJson(node.getNodeParams(), SENSOR_MAP_TYPE)
                    : Map.of();
        } catch (Exception e) {
            String failureMessage = e.getMessage();
            String validationMessage = "WAIT node_params JSON parse failed: " + failureMessage;
            String nodeCode = node.getNodeCode();
            errors.add(issue("V16", validationMessage, nodeCode));
            return;
        }
        if (params == null) params = Map.of();

        String sensorType = asString(params.get("sensor_type"));
        if (!EmptyValues.hasText(sensorType)) {
            errors.add(issue("V16-a", "WAIT node missing sensor_type", node.getNodeCode()));
            return;
        }
        if (!SENSOR_TYPES.contains(sensorType)) {
            String validationMessage = "WAIT sensor_type invalid: " + sensorType + " (allowed: " + SENSOR_TYPES + ")";
            errors.add(issue("V16-b", validationMessage, node.getNodeCode()));
            return;
        }

        Optional<Map<String, Object>> spec = stringKeyedMap(params.get("sensor_spec"));
        if (!spec.isPresent()) {
            errors.add(issue(V16C, "WAIT sensor_spec missing or not an object", node.getNodeCode()));
        } else {
            validateSensorSpecByType(sensorType, spec.orElseThrow(), node, errors);
        }

        Long parsedTimeoutSeconds = SensorSpecs.longValue(params, "timeout_seconds");
        long timeout = Objects.requireNonNullElse(parsedTimeoutSeconds, 0L);
        Long parsedPollIntervalSeconds = SensorSpecs.longValue(params, "poll_interval_seconds");
        long pollInterval = Objects.requireNonNullElse(parsedPollIntervalSeconds, 0L);
        if (timeout <= 0) {
            errors.add(issue(V16D, "WAIT timeout_seconds must be a positive integer", node.getNodeCode()));
        }
        if (pollInterval <= 0) {
            errors.add(issue(V16D, "WAIT poll_interval_seconds must be a positive integer", node.getNodeCode()));
        }
        boolean sensorTimeoutDoesNotAllowPolling = timeout > 0 && pollInterval > 0 && timeout <= pollInterval;
        if (sensorTimeoutDoesNotAllowPolling) {
            errors.add(
                    issue(V16D, "WAIT timeout_seconds must be greater than poll_interval_seconds", node.getNodeCode()));
        }

        String onTimeout = asString(params.get("on_timeout"));
        if (!EmptyValues.hasText(onTimeout)) {
            errors.add(issue("V16-e", "WAIT on_timeout missing", node.getNodeCode()));
        } else if (!SENSOR_TIMEOUT_ACTIONS.contains(onTimeout)) {
            String validationMessage =
                    "WAIT on_timeout invalid: " + onTimeout + " (allowed: " + SENSOR_TIMEOUT_ACTIONS + ")";
            errors.add(issue("V16-e", validationMessage, node.getNodeCode()));
        }
    }

    private void validateSensorSpecByType(
            String sensorType, Map<String, Object> spec, WorkflowNodeEntity node, List<ValidationIssue> errors) {
        SensorSpecValidator validator = sensorSpecValidators(node.getTenantId()).get(sensorType);
        if (validator != null) {
            validator.validate(spec, node.getNodeCode(), errors);
        }
    }

    private Map<String, SensorSpecValidator> sensorSpecValidators(String tenantId) {
        return Map.of(
                SensorType.FILE_ARRIVAL.code(), this::validateFileArrivalSensorSpec,
                SensorType.HTTP_POLL.code(), this::validateHttpPollSensorSpec,
                SensorType.KAFKA_OFFSET.code(),
                        (spec, nodeCode, errors) -> validateKafkaOffsetSensorSpec(spec, nodeCode, tenantId, errors),
                SensorType.DB_ROW_EXISTS.code(), this::validateDbRowExistsSensorSpec);
    }

    private void validateFileArrivalSensorSpec(
            Map<String, Object> spec, String nodeCode, List<ValidationIssue> errors) {
        Object channelCode = spec.get("channelCode");
        if (!FileArrivalChannelCode.isValid(channelCode)) {
            errors.add(issue(
                    V16C, "FILE_ARRIVAL sensor_spec.channelCode must be a string up to 128 characters", nodeCode));
        }
        Object patternValue = spec.get("pattern");
        String pattern = asString(patternValue);
        if (!EmptyValues.hasText(pattern)) {
            errors.add(issue(V16C, "FILE_ARRIVAL sensor_spec.pattern required", nodeCode));
        }
        Long parsedMaxAge = SensorSpecs.longValue(spec, "maxAgeSeconds");
        long age = Objects.requireNonNullElse(parsedMaxAge, 0L);
        if (age <= 0) {
            errors.add(issue(V16C, "FILE_ARRIVAL sensor_spec.maxAgeSeconds required", nodeCode));
        }
        if (Boolean.TRUE.equals(spec.get("requireCompleteGroup"))) {
            Object fileGroupCodeValue = spec.get("fileGroupCode");
            String fileGroupCode = asString(fileGroupCodeValue);
            if (!EmptyValues.hasText(fileGroupCode)) {
                errors.add(issue(
                        V16C,
                        "FILE_ARRIVAL sensor_spec.fileGroupCode required when requireCompleteGroup=true",
                        nodeCode));
            }
        }
        String bizDate = asString(spec.get("bizDate"));
        boolean completeGroupHasNoBusinessDateBinding = Boolean.TRUE.equals(spec.get("requireCompleteGroup"))
                && !EmptyValues.hasText(bizDate)
                && !Boolean.TRUE.equals(spec.get("bindWorkflowBizDate"));
        if (completeGroupHasNoBusinessDateBinding) {
            errors.add(issue(
                    V16C,
                    "FILE_ARRIVAL sensor_spec.bizDate or bindWorkflowBizDate required when requireCompleteGroup=true",
                    nodeCode));
        }
        if (Boolean.TRUE.equals(spec.get("bindWorkflowBizDate")) && EmptyValues.hasText(bizDate)) {
            errors.add(
                    issue(V16C, "FILE_ARRIVAL sensor_spec configure either bizDate or bindWorkflowBizDate", nodeCode));
        }
        if (EmptyValues.hasText(bizDate)) {
            try {
                LocalDate.parse(bizDate);
            } catch (DateTimeParseException invalidDate) {
                errors.add(issue(V16C, "FILE_ARRIVAL sensor_spec.bizDate must be ISO-8601", nodeCode));
            }
        }
    }

    private void validateHttpPollSensorSpec(Map<String, Object> spec, String nodeCode, List<ValidationIssue> errors) {
        Object urlValue = spec.get("url");
        String url = asString(urlValue);
        if (!EmptyValues.hasText(url)) {
            errors.add(issue(V16C, "HTTP_POLL sensor_spec.url required", nodeCode));
        }
        Object matchExpressionValue = spec.get("matchExpr");
        String matchExpression = asString(matchExpressionValue);
        if (!EmptyValues.hasText(matchExpression)) {
            errors.add(issue(V16C, "HTTP_POLL sensor_spec.matchExpr required", nodeCode));
        }
    }

    private void validateKafkaOffsetSensorSpec(
            Map<String, Object> spec, String nodeCode, String tenantId, List<ValidationIssue> errors) {
        if (!(spec.get("topic") instanceof String topic) || !EmptyValues.hasText(topic)) {
            errors.add(issue(V16C, "KAFKA_OFFSET sensor_spec.topic required", nodeCode));
        } else if (!sensorProperties.allowsKafkaTopic(tenantId, topic)) {
            errors.add(issue(V16C, "KAFKA_OFFSET topic not allowed for tenant", nodeCode));
        }
        Integer partition = SensorSpecs.intValue(spec, "partition");
        if (partition == null || partition < 0) {
            errors.add(
                    issue(V16C, "KAFKA_OFFSET sensor_spec.partition must be a non-negative 32-bit integer", nodeCode));
        }
        Long minimumOffset = SensorSpecs.longValue(spec, "minOffset");
        if (minimumOffset == null || minimumOffset < 0) {
            errors.add(issue(V16C, "KAFKA_OFFSET sensor_spec.minOffset must be a non-negative integer", nodeCode));
        }
    }

    private void validateDbRowExistsSensorSpec(
            Map<String, Object> spec, String nodeCode, List<ValidationIssue> errors) {
        Object schemaValue = spec.get("schema");
        String schema = asString(schemaValue);
        if (!EmptyValues.hasText(schema)) {
            errors.add(issue(V16C, "DB_ROW_EXISTS sensor_spec.schema required", nodeCode));
        }
        Object sqlValue = spec.get("sql");
        String sql = asString(sqlValue);
        if (!EmptyValues.hasText(sql)) {
            errors.add(issue(V16C, "DB_ROW_EXISTS sensor_spec.sql required", nodeCode));
        }
    }

    @FunctionalInterface
    private interface SensorSpecValidator {
        void validate(Map<String, Object> spec, String nodeCode, List<ValidationIssue> errors);
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static Optional<Map<String, Object>> stringKeyedMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Optional.empty();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                return Optional.empty();
            }
            result.put(key, entry.getValue());
        }
        return Optional.of(result);
    }

    private static ValidationIssue issue(String code, String message, String nodeCode) {
        return ValidationIssue.builder()
                .code(code)
                .severity(ValidationIssue.SEVERITY_ERROR)
                .nodeCode(nodeCode)
                .message(message)
                .build();
    }
}
