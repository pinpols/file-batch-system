package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.orchestrator.config.SensorProperties;
import io.github.pinpols.batch.orchestrator.config.SensorProperties.KafkaTopicGrant;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;

@DisplayName("WAIT 传感器配置校验器:格式、传感类型与超时策略边界")
class WorkflowWaitSensorSpecValidatorTest {

    private WorkflowWaitSensorSpecValidator validator;

    @BeforeEach
    void setUp() {
        SensorProperties properties = new SensorProperties();
        properties.setKafkaTopicGrants(List.of(new KafkaTopicGrant("events", Set.of("ta", "tb"))));
        validator = new WorkflowWaitSensorSpecValidator(properties);
    }

    @Test
    @DisplayName("共享主题只接受明确列出的租户，拒绝未授权租户、空身份和相似主题")
    void shouldRequireExactGrant_whenValidatingKafkaOffset() {
        String spec = """
                {"topic":"events","partition":0,"minOffset":1}
                """;
        WorkflowNodeEntity node = wait("KAFKA_OFFSET", spec);
        node.setTenantId("tb");
        assertThat(codes(node)).isEmpty();
        node.setTenantId("tc");
        assertThat(codes(node)).contains("V16-c");
        node.setTenantId(null);
        assertThat(codes(node)).contains("V16-c");
        assertThat(codes(wait("KAFKA_OFFSET", spec.replace("events", "events.private"))))
                .contains("V16-c");
    }

    @Test
    @DisplayName("非 WAIT 节点不执行传感器专属校验")
    void shouldIgnoreNonWaitNode() {
        assertThat(validator.validate(node("TASK", "not-json"))).isEmpty();
    }

    @Test
    @DisplayName("无效 JSON 返回 V16,空参数或缺失类型返回 V16-a")
    void shouldReportInvalidOrMissingSensorType() {
        assertThat(codes(node("WAIT", "{"))).contains("V16");
        assertThat(codes(node("WAIT", " "))).contains("V16-a");
        assertThat(codes(node("WAIT", "{}"))).contains("V16-a");
    }

    @Test
    @DisplayName("未知传感类型立即返回 V16-b")
    void shouldRejectUnknownSensorType() {
        assertThat(codes(node("WAIT", "{\"sensor_type\":\"UNKNOWN\"}"))).containsExactly("V16-b");
    }

    @Test
    @DisplayName("各传感类型按自己的必填字段校验")
    void shouldValidateTypeSpecificFields() {
        assertThat(codes(wait("FILE_ARRIVAL", "{}"))).contains("V16-c");
        assertThat(codes(wait("HTTP_POLL", "{\"url\":\"https://example.test\"}")))
                .contains("V16-c");
        assertThat(codes(wait("KAFKA_OFFSET", "{\"topic\":\"events\"}"))).contains("V16-c");
        assertThat(codes(wait("DB_ROW_EXISTS", "{\"schema\":\"biz\"}"))).contains("V16-c");

        assertThat(codes(wait("FILE_ARRIVAL", "{\"pattern\":\"daily-*\",\"maxAgeSeconds\":60}")))
                .isEmpty();
        assertThat(codes(wait(
                        "FILE_ARRIVAL",
                        "{\"pattern\":\"daily-*\",\"maxAgeSeconds\":60,"
                                + "\"fileGroupCode\":\"SETTLEMENT\",\"requireCompleteGroup\":true,"
                                + "\"bizDate\":\"2026-05-07\"}")))
                .isEmpty();
        assertThat(codes(wait(
                        "FILE_ARRIVAL",
                        "{\"pattern\":\"daily-*\",\"maxAgeSeconds\":60,"
                                + "\"fileGroupCode\":\"SETTLEMENT\",\"requireCompleteGroup\":true,"
                                + "\"bindWorkflowBizDate\":true}")))
                .isEmpty();
        assertThat(codes(wait(
                        "FILE_ARRIVAL",
                        "{\"pattern\":\"daily-*\",\"maxAgeSeconds\":60,"
                                + "\"fileGroupCode\":\"SETTLEMENT\",\"requireCompleteGroup\":true}")))
                .contains("V16-c");
        assertThat(codes(wait(
                        "FILE_ARRIVAL",
                        "{\"pattern\":\"daily-*\",\"maxAgeSeconds\":60," + "\"requireCompleteGroup\":true}")))
                .contains("V16-c");
        assertThat(codes(wait(
                        "FILE_ARRIVAL", "{\"pattern\":\"daily-*\",\"maxAgeSeconds\":60,\"bizDate\":\"yesterday\"}")))
                .contains("V16-c");
        assertThat(codes(wait("HTTP_POLL", "{\"url\":\"https://example.test\",\"matchExpr\":\"ok\"}")))
                .isEmpty();
        assertThat(codes(wait("KAFKA_OFFSET", "{\"topic\":\"events\",\"partition\":0,\"minOffset\":1}")))
                .isEmpty();
        assertThat(codes(wait("DB_ROW_EXISTS", "{\"schema\":\"biz\",\"sql\":\"select 1\"}")))
                .isEmpty();
    }

    @Test
    @DisplayName("Kafka 分区和偏移量必须是可表示的非负整数")
    void shouldRejectInvalidKafkaOffsetNumbers() {
        for (String spec : List.of(
                "{\"topic\":\"events\",\"partition\":4294967296,\"minOffset\":1}",
                "{\"topic\":\"events\",\"partition\":-1,\"minOffset\":1}",
                "{\"topic\":\"events\",\"partition\":1.5,\"minOffset\":1}",
                "{\"topic\":\"events\",\"partition\":0,\"minOffset\":-1}",
                "{\"topic\":\"events\",\"partition\":0,\"minOffset\":1.5}")) {
            assertThat(codes(wait("KAFKA_OFFSET", spec))).as(spec).contains("V16-c");
        }
        assertThat(codes(wait("KAFKA_OFFSET", "{\"topic\":\"events\",\"partition\":0,\"minOffset\":0}")))
                .isEmpty();
    }

    @Test
    @DisplayName("文件到达最大年龄为小数时图校验拒绝")
    void shouldRejectFractionalFileMaxAge() {
        assertThat(codes(wait("FILE_ARRIVAL", "{\"pattern\":\"*.csv\",\"maxAgeSeconds\":1.5}")))
                .contains("V16-c");
    }

    @Test
    @DisplayName("文件到达渠道编码允许省略，填写时必须是长度有效的字符串")
    void shouldValidateOptionalFileChannelCode() {
        assertThat(codes(wait("FILE_ARRIVAL", "{\"pattern\":\"*.csv\",\"maxAgeSeconds\":60}")))
                .isEmpty();
        assertThat(codes(wait(
                        "FILE_ARRIVAL", "{\"pattern\":\"*.csv\",\"maxAgeSeconds\":60,\"channelCode\":\"bank_in\"}")))
                .isEmpty();
        assertThat(codes(wait("FILE_ARRIVAL", "{\"pattern\":\"*.csv\",\"maxAgeSeconds\":60,\"channelCode\":12}")))
                .contains("V16-c");
        String tooLongCode = "a".repeat(129);
        String invalidSpec = "{\"pattern\":\"*.csv\",\"maxAgeSeconds\":60,\"channelCode\":\"" + tooLongCode + "\"}";
        assertThat(codes(wait("FILE_ARRIVAL", invalidSpec))).contains("V16-c");
    }

    @Test
    @DisplayName("传感器对象、超时窗口与超时动作缺失或无效时返回对应错误")
    void shouldReportMalformedSensorSpecAndTimeoutSettings() {
        assertThat(codes(node("WAIT", """
        {"sensor_type":"FILE_ARRIVAL","sensor_spec":[],"timeout_seconds":0,
         "poll_interval_seconds":"bad","on_timeout":""}
        """))).contains("V16-c", "V16-d", "V16-e");
        assertThat(codes(node("WAIT", """
        {"sensor_type":"FILE_ARRIVAL","sensor_spec":{"pattern":"x","maxAgeSeconds":1},
         "timeout_seconds":5,"poll_interval_seconds":5,"on_timeout":"INVALID"}
        """))).contains("V16-d", "V16-e");
        assertThat(codes(node("WAIT", """
        {"sensor_type":"FILE_ARRIVAL","sensor_spec":{"pattern":"x","maxAgeSeconds":1},
         "timeout_seconds":"10","poll_interval_seconds":"2","on_timeout":"FAIL"}
        """))).isEmpty();
    }

    @Test
    @DisplayName("WAIT 超时和轮询间隔必须是完整且可表示的整数秒")
    void shouldRejectFractionalAndOverflowWaitDurations() {
        for (String durations : List.of(
                "\"timeout_seconds\":120.5,\"poll_interval_seconds\":30",
                "\"timeout_seconds\":120,\"poll_interval_seconds\":30.5",
                "\"timeout_seconds\":18446744073709551736,\"poll_interval_seconds\":30")) {
            String params = "{\"sensor_type\":\"FILE_ARRIVAL\","
                    + "\"sensor_spec\":{\"pattern\":\"x\",\"maxAgeSeconds\":1},"
                    + durations + ",\"on_timeout\":\"FAIL\"}";
            assertThat(codes(node("WAIT", params))).as(durations).contains("V16-d");
        }
    }

    private List<String> codes(WorkflowNodeEntity node) {
        return validator.validate(node).stream()
                .map(WorkflowValidationResult.ValidationIssue::code)
                .toList();
    }

    private static WorkflowNodeEntity wait(String sensorType, String spec) {
        return node("WAIT", """
        {"sensor_type":"%s","sensor_spec":%s,"timeout_seconds":30,
         "poll_interval_seconds":5,"on_timeout":"SKIP_DOWNSTREAM"}
        """.formatted(sensorType, spec));
    }

    private static WorkflowNodeEntity node(String type, String params) {
        WorkflowNodeEntity node = new WorkflowNodeEntity();
        node.setTenantId("ta");
        node.setNodeType(type);
        node.setNodeCode("WAIT_TEST");
        node.setNodeParams(params);
        return node;
    }
}
