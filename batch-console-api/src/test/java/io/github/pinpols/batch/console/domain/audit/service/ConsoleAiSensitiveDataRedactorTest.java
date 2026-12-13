package io.github.pinpols.batch.console.domain.audit.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AI 敏感信息脱敏器:L4 机密、L3 个人敏感数据与业务字段保真")
class ConsoleAiSensitiveDataRedactorTest {

    @Test
    @DisplayName("L4 机密:脱敏 Bearer、API Key、JWT、JDBC 口令、私钥头与键值密钥")
    void shouldRedactAllL4Secrets() {
        String syntheticOpenAiKey = String.join("-", "sk", "live1234567890abcd");
        String syntheticAliyunKey = String.join("-", "ak", "prod9876543210");
        String syntheticGithubKey = String.join("_", "ghp", "0123456789abcdef");
        String syntheticJwt = String.join(
                ".", "eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiJ1c2VyMSJ9", "SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c");
        String pemHeader = String.join(" ", "-----BEGIN", "RSA PRIVATE KEY-----");
        String pemFooter = String.join(" ", "-----END", "RSA PRIVATE KEY-----");
        String raw = """
                Authorization: Bearer abcdef1234567890._~+
                openai=%s
                aliyun=%s
                github=%s
                jwt=%s
                db=jdbc:postgresql://batch_user:SuperSecret!23@db.internal:5432/batch
                %s
                MIIEpAIBAAKCAQEA...
                %s
                password=TopSecret!99 passwd:MyPass123 api_key=my_secret_key_88 access-key=ak_val_99
                """.formatted(
                        syntheticOpenAiKey, syntheticAliyunKey, syntheticGithubKey, syntheticJwt, pemHeader, pemFooter);

        String redacted = ConsoleAiSensitiveDataRedactor.redact(raw);

        assertThat(redacted)
                .doesNotContain("abcdef1234567890")
                .doesNotContain("sk-live1234567890abcd")
                .doesNotContain("ak-prod9876543210")
                .doesNotContain("ghp_0123456789abcdef")
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .doesNotContain("SuperSecret!23")
                .doesNotContain("BEGIN RSA PRIVATE KEY")
                .doesNotContain("MIIEpAIBAAKCAQEA")
                .doesNotContain("TopSecret!99")
                .doesNotContain("MyPass123")
                .doesNotContain("my_secret_key_88")
                .doesNotContain("ak_val_99")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
    }

    @Test
    @DisplayName("L3 个人敏感数据:脱敏 18 位身份证、银行卡号、11 位手机号与邮箱")
    void shouldRedactL3PiiPatterns() {
        String raw =
                "idCard=11010119900307123X card=6222021234567890123 phone=13812345678 email=ops.user@corp.example.com";

        String redacted = ConsoleAiSensitiveDataRedactor.redact(raw);

        assertThat(redacted)
                .doesNotContain("11010119900307123X")
                .doesNotContain("6222021234567890123")
                .doesNotContain("13812345678")
                .doesNotContain("ops.user@corp.example.com")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_PII);
    }

    @Test
    @DisplayName("正常业务码、租户标识、实例 ID 与 UTC 时间戳不被误杀")
    void shouldPreserveNormalBusinessIdentifiersAndTimestamps() {
        String normal = "status=JOB_FAILED endpoint=ep-20261213-abc instanceId=12345 "
                + "tenant=tenant-alpha time=2026-12-13T08:30:45Z code=ERR_DOWNSTREAM_TIMEOUT";

        String redacted = ConsoleAiSensitiveDataRedactor.redact(normal);

        assertThat(redacted).isEqualTo(normal);
    }

    @Test
    @DisplayName("空值、空串与重复脱敏保持幂等")
    void shouldHandleNullEmptyAndBeIdempotent() {
        assertThat(ConsoleAiSensitiveDataRedactor.redact(null)).isNull();
        assertThat(ConsoleAiSensitiveDataRedactor.redact("")).isEmpty();

        String once = ConsoleAiSensitiveDataRedactor.redact("password=TopSecret!99 phone=13812345678");
        String twice = ConsoleAiSensitiveDataRedactor.redact(once);
        assertThat(twice).isEqualTo(once);
    }

    @Test
    @DisplayName("组合凭据字段与含空格的引号值均完整脱敏，同时不误杀 max_tokens 等计数键")
    void shouldRedactCompoundCredentialKeysAndQuotedValuesWithSpacesWithoutFalsePositives() {
        String input = "access_token=sampleValue refresh_token=refresh999 client_secret=\"sec syntheticTail\" "
                + "password=\"example syntheticTail\" db_password='single quoted tail' "
                + "{\"access_token\": \"json token with space\", \"max_tokens\": 3072, \"promptTokens\": 128}";

        String redacted = ConsoleAiSensitiveDataRedactor.redact(input);

        assertThat(redacted)
                .doesNotContain("sampleValue")
                .doesNotContain("refresh999")
                .doesNotContain("syntheticTail")
                .doesNotContain("single quoted tail")
                .doesNotContain("json token with space")
                .contains("access_token=" + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET)
                .contains("password=\"" + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET + "\"")
                .contains("db_password='" + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET + "'")
                .contains("\"max_tokens\": 3072")
                .contains("\"promptTokens\": 128");
    }

    @Test
    @DisplayName("未闭合 PEM 私钥与截断引号凭据在普通脱敏通道整段脱敏，不泄露正文")
    void shouldRedactUnclosedPrivateKeyAndUnclosedQuotedSecretInBulkRedaction() {
        String pemHeader = String.join(" ", "-----BEGIN", "RSA PRIVATE KEY-----");
        String unclosedPem = "日志截断前缀 " + pemHeader + "\nMIIEpAIBAAKCAQEA_SYNTHETIC_BODY_LINE_1\nLINE_2_TAIL";

        String redactedPem = ConsoleAiSensitiveDataRedactor.redact(unclosedPem);
        assertThat(redactedPem)
                .isEqualTo("日志截断前缀 " + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET)
                .doesNotContain("BEGIN RSA PRIVATE KEY")
                .doesNotContain("SYNTHETIC_BODY_LINE_1")
                .doesNotContain("LINE_2_TAIL");

        String unclosedQuoted = "log prefix password=\"SYNTHETIC_TRUNCATED_SECRET_BODY_1234567890";
        String redactedQuoted = ConsoleAiSensitiveDataRedactor.redact(unclosedQuoted);
        assertThat(redactedQuoted)
                .isEqualTo("log prefix password=\"" + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET + "\"")
                .doesNotContain("SYNTHETIC_TRUNCATED_SECRET_BODY");
    }
}
