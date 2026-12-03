package io.github.pinpols.batch.console.domain.notification.service;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.NotificationProperties;

/**
 * EMAIL（SMTP）通知发送器，{@link NotificationSender} 的可插拔实现，由 {@link NotificationSenderRegistry} 按
 * channelType 路由。基于 Spring {@link JavaMailSender}（{@code spring-boot-starter-mail}）发送纯文本邮件。
 *
 * <p><b>容错装配</b>：JavaMailSender bean 仅在配置了 {@code spring.mail.*} 时由 Spring Boot 自动装配；未配置时不存在。 因此本
 * sender 用 {@link ObjectProvider} 注入而非直接注入 {@link JavaMailSender}，无 SMTP 配置时不让应用启动失败， 仅在 {@link
 * #send} 时返回 {@code failure("mail not configured")}（不抛异常，与其余 sender 一致折叠失败）。
 *
 * <p><b>config_json 字段约定</b>（无正式 schema）：{@code to}（逗号分隔收件人，必填）、{@code subject}（可选， 缺省按 eventType
 * 生成）、{@code from}（可选，缺省由 SMTP 默认发件人决定）。
 *
 * <p><b>日志净化</b>：失败/告警日志只打收件人数量，绝不打收件人地址明文。
 */
@Slf4j
@Component
public class EmailNotificationSender implements NotificationSender {

    private static final String CHANNEL_TYPE_EMAIL = "EMAIL";

    private static final String CONFIG_KEY_TO = "to";
    private static final String CONFIG_KEY_SUBJECT = "subject";
    private static final String CONFIG_KEY_FROM = "from";

    /** 邮件正文最大字符数，超出截断（payloadJson 可能很大，避免超长正文）。 */
    private static final int MAX_BODY_LENGTH = 8192;

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final ObjectMapper objectMapper;
    private final NotificationProperties notificationProperties;

    public EmailNotificationSender(
            ObjectProvider<JavaMailSender> mailSenderProvider,
            ObjectMapper objectMapper,
            NotificationProperties notificationProperties) {
        this.mailSenderProvider = mailSenderProvider;
        this.objectMapper = objectMapper;
        this.notificationProperties = notificationProperties;
    }

    @Override
    public String channelType() {
        return CHANNEL_TYPE_EMAIL;
    }

    @Override
    public WebhookDeliveryResult send(NotificationMessage message) {
        Map<String, Object> config = parseConfig(message.configJson());

        String configuredRecipients = str(config, CONFIG_KEY_TO);
        String[] declared = parseRecipients(configuredRecipients);
        if (declared.length == 0) {
            return WebhookDeliveryResult.failure(null, "missing email recipients");
        }
        // 域名白名单:配置非空时,只向白名单域名收件人发送,挡邮件轰炸/外泄到非受信邮箱。
        String[] recipients = filterAllowedRecipients(declared);
        if (recipients.length == 0) {
            String sanitizedChannelCode = LogSanitizer.value(message.channelCode());
            log.warn(
                    "EMAIL all recipients blocked by domain allowlist; skipping: channelCode={}, declared={}",
                    sanitizedChannelCode,
                    declared.length);
            return WebhookDeliveryResult.failure(null, "no allowed email recipients");
        }

        JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
        if (mailSender == null) {
            String sanitizedChannelCode = LogSanitizer.value(message.channelCode());
            log.warn(
                    "EMAIL channel selected but JavaMailSender not configured; skipping:"
                            + " channelCode={}, recipients={}",
                    sanitizedChannelCode,
                    recipients.length);
            return WebhookDeliveryResult.failure(null, "mail not configured");
        }

        SimpleMailMessage mailMessage = buildMailMessage(message, config, recipients);

        try {
            doSend(mailSender, mailMessage);
            return WebhookDeliveryResult.ok();
        } catch (MailException ex) {
            String sanitizedChannelCode = LogSanitizer.value(message.channelCode());
            log.warn(
                    "EMAIL delivery failed: channelCode={}, recipients={}, cause={}",
                    sanitizedChannelCode,
                    recipients.length,
                    ex.getClass().getSimpleName());
            return WebhookDeliveryResult.failure(null, ex.getClass().getSimpleName());
        }
    }

    private SimpleMailMessage buildMailMessage(
            NotificationMessage message, Map<String, Object> config, String[] recipients) {
        SimpleMailMessage mailMessage = new SimpleMailMessage();
        mailMessage.setTo(recipients);
        String configuredSubject = str(config, CONFIG_KEY_SUBJECT);
        String subject = resolveSubject(configuredSubject, message);
        mailMessage.setSubject(subject);
        String body = buildBody(message);
        mailMessage.setText(body);
        String from = str(config, CONFIG_KEY_FROM);
        if (EmptyValues.isNotBlank(from)) {
            mailMessage.setFrom(from);
        }
        return mailMessage;
    }

    /** 抽出实际发送动作便于单测覆盖（子类可重写 / mock JavaMailSender）。 */
    protected void doSend(JavaMailSender mailSender, SimpleMailMessage message) {
        mailSender.send(message);
    }

    private String resolveSubject(String configured, NotificationMessage message) {
        if (EmptyValues.isNotBlank(configured)) {
            return configured;
        }
        String eventType = message.payload() == null ? null : message.payload().eventType();
        return "[batch] " + (EmptyValues.isBlank(eventType) ? "notification" : eventType);
    }

    private String buildBody(NotificationMessage message) {
        String eventType = message.payload() == null ? null : message.payload().eventType();
        StringBuilder body = new StringBuilder();
        body.append("eventType: ")
                .append(eventType == null ? "UNKNOWN" : eventType)
                .append('\n');
        String payloadJson = message.payloadJson();
        if (EmptyValues.isNotBlank(payloadJson)) {
            body.append(truncate(payloadJson));
        }
        return body.toString();
    }

    private String truncate(String text) {
        if (text.length() <= MAX_BODY_LENGTH) {
            return text;
        }
        return text.substring(0, MAX_BODY_LENGTH) + "...[truncated]";
    }

    private String[] parseRecipients(String to) {
        if (EmptyValues.isBlank(to)) {
            return new String[0];
        }
        return Arrays.stream(to.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .toArray(String[]::new);
    }

    /** 按域名白名单过滤收件人;白名单为空 = 不限制。 */
    private String[] filterAllowedRecipients(String[] recipients) {
        List<String> allowed = notificationProperties.getEmailAllowedDomains();
        if (EmptyValues.isEmpty(allowed)) {
            return recipients;
        }
        return Arrays.stream(recipients)
                .filter(r -> isDomainAllowed(r, allowed))
                .toArray(String[]::new);
    }

    private static boolean isDomainAllowed(String address, List<String> allowedDomains) {
        int at = address.lastIndexOf('@');
        if (at < 0 || at == address.length() - 1) {
            return false;
        }
        String rawDomain = address.substring(at + 1);
        String trimmedDomain = rawDomain.trim();
        String domain = trimmedDomain.toLowerCase(Locale.ROOT);
        for (String allowed : allowedDomains) {
            if (allowed == null) {
                continue;
            }
            String trimmedAllowedDomain = allowed.trim();
            String normalizedAllowedDomain = trimmedAllowedDomain.toLowerCase(Locale.ROOT);
            if (domain.equals(normalizedAllowedDomain)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> parseConfig(String configJson) {
        if (EmptyValues.isBlank(configJson)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed =
                    objectMapper.readValue(configJson, new TypeReference<Map<String, Object>>() {});
            return parsed == null ? Map.of() : parsed;
        } catch (RuntimeException | JsonProcessingException ex) {
            log.warn(
                    "EMAIL channel config_json parse failed; treating as empty config: cause={}",
                    ex.getClass().getSimpleName());
            return Map.of();
        }
    }

    private static String str(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : value.toString();
    }
}
