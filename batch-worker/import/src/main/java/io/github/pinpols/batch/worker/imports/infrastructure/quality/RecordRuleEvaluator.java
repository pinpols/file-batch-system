package io.github.pinpols.batch.worker.imports.infrastructure.quality;

import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.ERROR_CODE_NULL;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.KEY_ALLOWED_VALUES;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.KEY_ERROR_CODE;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.KEY_MAX;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.KEY_MIN;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.KEY_REQUIRED;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.booleanValue;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.containsIgnoreCase;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.decimalValue;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.defaultErrorCode;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.defaultText;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.enabled;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.firstNonNull;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.integerValue;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.stringList;
import static io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationCoercions.stringValue;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.imports.domain.ImportValidationErrorCode;

/** 记录级别校验:null 字段 / 字段规则(required, length, regex, allowed, range)/ 唯一字段。 */
@Component
@RequiredArgsConstructor
public class RecordRuleEvaluator {

    private final ValidationConfigSupport configSupport;

    public Map<Long, ValidationIssue> evaluate(
            ValidationSession session, List<Map<String, Object>> rows, long recordBase) {
        if (EmptyValues.isEmpty(rows)) {
            return Map.of();
        }
        Map<String, Object> nullCheck = configSupport.firstMap(session.ruleSet(), "nullCheck", "null_check");
        Map<String, Object> fieldRules = configSupport.firstMap(session.ruleSet(), "fieldRules", "field_rules");
        List<String> uniqueFields = uniqueFields(session.ruleSet());
        Set<String> appliedChecks = session.appliedChecks();
        recordAppliedChecks(appliedChecks, nullCheck, fieldRules, uniqueFields);
        Map<Long, ValidationIssue> recordIssues = session.recordIssues();
        Map<String, Set<String>> seenValues = session.seenValues();
        LinkedHashMap<Long, ValidationIssue> chunkIssues = new LinkedHashMap<>();
        for (int index = 0; index < rows.size(); index++) {
            long recordNo = recordBase + index;
            Map<String, Object> row = rows.get(index);
            ValidationIssue issue = evaluateRow(recordNo, row, nullCheck, fieldRules, uniqueFields, seenValues);
            if (issue != null) {
                recordIssues.putIfAbsent(recordNo, issue);
                chunkIssues.putIfAbsent(recordNo, issue);
            }
        }
        return chunkIssues;
    }

    private void recordAppliedChecks(
            Set<String> appliedChecks,
            Map<String, Object> nullCheck,
            Map<String, Object> fieldRules,
            List<String> uniqueFields) {
        if (!nullCheck.isEmpty() && enabled(nullCheck)) {
            appliedChecks.add("null_check");
        }
        if (!fieldRules.isEmpty()) {
            appliedChecks.add("field_rule_check");
        }
        if (!uniqueFields.isEmpty()) {
            appliedChecks.add("unique_check");
        }
    }

    private ValidationIssue evaluateRow(
            long recordNo,
            Map<String, Object> row,
            Map<String, Object> nullCheck,
            Map<String, Object> fieldRules,
            List<String> uniqueFields,
            Map<String, Set<String>> seenValues) {
        ValidationIssue issue = validateNullFields(nullCheck, recordNo, row);
        if (issue == null) {
            issue = validateFieldRules(recordNo, row, fieldRules);
        }
        if (issue == null) {
            issue = validateUniqueFields(recordNo, row, uniqueFields, seenValues);
        }
        return issue;
    }

    private ValidationIssue validateNullFields(Map<String, Object> nullCheck, long recordNo, Map<String, Object> row) {
        if (nullCheck.isEmpty() || !enabled(nullCheck)) {
            return null;
        }
        Object configuredFields = firstNonNull(nullCheck.get("fields"), nullCheck.get("requiredFields"));
        List<String> requiredFields = stringList(configuredFields);
        for (String field : requiredFields) {
            Object rawValue = row.get(field);
            String value = stringValue(rawValue);
            if (!EmptyValues.hasText(value)) {
                return new ValidationIssue(recordNo, ERROR_CODE_NULL, field + " must not be null", row);
            }
        }
        return null;
    }

    private ValidationIssue validateFieldRules(long recordNo, Map<String, Object> row, Map<String, Object> fieldRules) {
        if (fieldRules.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, Object> entry : fieldRules.entrySet()) {
            String field = entry.getKey();
            Map<String, Object> rule = configSupport.toMap(entry.getValue());
            if (rule.isEmpty()) {
                continue;
            }
            ValidationIssue issue = validateOneField(field, rule, recordNo, row);
            if (issue != null) {
                return issue;
            }
        }
        return null;
    }

    private ValidationIssue validateOneField(
            String field, Map<String, Object> rule, long recordNo, Map<String, Object> row) {
        Object rawValue = row.get(field);
        String value = stringValue(rawValue);
        String configuredErrorCode = stringValue(rule.get(KEY_ERROR_CODE));
        String fallbackErrorCode = defaultErrorCode(field, rule);
        String errorCode = defaultText(configuredErrorCode, fallbackErrorCode);
        String explicitMessage = stringValue(rule.get("errorMessage"));
        Object requiredSetting = firstNonNull(rule.get(KEY_REQUIRED), rule.get("notNull"));
        boolean required = booleanValue(requiredSetting, false);
        if (required && !EmptyValues.hasText(value)) {
            String message = defaultText(explicitMessage, field + " is required");
            return new ValidationIssue(recordNo, errorCode, message, row);
        }
        if (!EmptyValues.hasText(value)) {
            return null;
        }
        Integer minLength = integerValue(rule.get("minLength"));
        if (minLength != null && value.length() < minLength) {
            String message = defaultText(explicitMessage, field + " length must be >= " + minLength);
            return new ValidationIssue(recordNo, errorCode, message, row);
        }
        Integer maxLength = integerValue(rule.get("maxLength"));
        if (maxLength != null && value.length() > maxLength) {
            String message = defaultText(explicitMessage, field + " length must be <= " + maxLength);
            return new ValidationIssue(recordNo, errorCode, message, row);
        }
        Object patternSetting = firstNonNull(rule.get("regex"), rule.get("pattern"));
        String pattern = stringValue(patternSetting);
        if (EmptyValues.hasText(pattern) && !value.matches(pattern)) {
            String message = defaultText(explicitMessage, field + " does not match pattern " + pattern);
            return new ValidationIssue(recordNo, errorCode, message, row);
        }
        Object allowedValuesSetting = firstNonNull(rule.get(KEY_ALLOWED_VALUES), rule.get("enum"));
        List<String> allowedValues = stringList(allowedValuesSetting);
        if (!allowedValues.isEmpty() && !containsIgnoreCase(allowedValues, value)) {
            String message = defaultText(explicitMessage, field + " value is not allowed: " + value);
            return new ValidationIssue(recordNo, errorCode, message, row);
        }
        BigDecimal numberValue = decimalValue(value);
        BigDecimal minValue = decimalValue(rule.get(KEY_MIN));
        boolean numberIsBelowMinimum = minValue != null && numberValue != null && numberValue.compareTo(minValue) < 0;
        if (numberIsBelowMinimum) {
            String message = defaultText(explicitMessage, field + " must be >= " + minValue);
            return new ValidationIssue(recordNo, errorCode, message, row);
        }
        BigDecimal maxValue = decimalValue(rule.get(KEY_MAX));
        boolean numberExceedsMaximum = maxValue != null && numberValue != null && numberValue.compareTo(maxValue) > 0;
        if (numberExceedsMaximum) {
            String message = defaultText(explicitMessage, field + " must be <= " + maxValue);
            return new ValidationIssue(recordNo, errorCode, message, row);
        }
        return null;
    }

    private ValidationIssue validateUniqueFields(
            long recordNo, Map<String, Object> row, List<String> uniqueFields, Map<String, Set<String>> seenValues) {
        for (String field : uniqueFields) {
            Object rawValue = row.get(field);
            String value = stringValue(rawValue);
            if (!EmptyValues.hasText(value)) {
                continue;
            }
            Set<String> seen = seenValues.computeIfAbsent(field, ignored -> new LinkedHashSet<>());
            String normalized = value.toUpperCase(Locale.ROOT);
            if (!seen.add(normalized)) {
                String errorCode = "customerNo".equals(field)
                        ? ImportValidationErrorCode.DUPLICATE.code()
                        : ImportValidationErrorCode.UNIQUE.code();
                return new ValidationIssue(recordNo, errorCode, "duplicate " + field + ": " + value, row);
            }
        }
        return null;
    }

    private List<String> uniqueFields(Map<String, Object> ruleSet) {
        Map<String, Object> uniqueCheck = configSupport.firstMap(ruleSet, "uniqueCheck", "unique_check");
        List<String> directFields = stringList(firstNonNull(ruleSet.get("uniqueFields"), ruleSet.get("unique_fields")));
        if (!uniqueCheck.isEmpty()) {
            directFields = stringList(firstNonNull(uniqueCheck.get("fields"), directFields));
        }
        return directFields;
    }
}
