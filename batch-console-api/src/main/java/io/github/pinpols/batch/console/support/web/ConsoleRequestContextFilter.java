package io.github.pinpols.batch.console.support.web;

import java.io.IOException;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.ApplicationNameProvider;
import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.logging.BatchMdc;
import io.github.pinpols.batch.common.logging.StructuredLogField;
import io.github.pinpols.batch.common.utils.CorrelationIds;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.IdGenerator;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityResponseWriter;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@RequiredArgsConstructor
public class ConsoleRequestContextFilter extends OncePerRequestFilter {

    public static final String REQUEST_METADATA_ATTRIBUTE = "consoleRequestMetadata";

    private final ConsoleSecurityResponseWriter responseWriter;
    private final ApplicationNameProvider applicationNameProvider;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String requestId = resolveCorrelationId(
                request, response, CommonConstants.DEFAULT_REQUEST_ID_HEADER, IdGenerator.newBusinessNo("req"));
        String traceId = resolveCorrelationId(
                request, response, CommonConstants.DEFAULT_TRACE_ID_HEADER, IdGenerator.newTraceId());
        response.setHeader(CommonConstants.DEFAULT_REQUEST_ID_HEADER, requestId);
        response.setHeader(CommonConstants.DEFAULT_TRACE_ID_HEADER, traceId);
        String operatorId = resolveOperatorId();
        String idempotencyKey = request.getHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER);
        // P1(2026-05-23 audit):与 ConsoleJwtService.hashClientIp 统一身份绑定来源,只取 RemoteAddr,
        // 不信任 X-Forwarded-For — 之前 XFF fallback 会让伪造 XFF 的请求与 JWT 绑定的 ipHash 不一致,
        // 同时让审计 ipHash 可被攻击者主动选定。
        // XFF 头改作 audit log 单独字段(MDC.xffHeaderValue)观察记录,不参与身份判断;
        // 真要走 trusted-proxy XFF,需在更前置的 ForwardedHeaderFilter 上统一处理。
        String clientIp = request.getRemoteAddr();
        String xffHeaderValue = request.getHeader(CommonConstants.DEFAULT_FORWARDED_FOR_HEADER);
        String tenantId = resolveTenantId(response, request.getHeader(CommonConstants.DEFAULT_TENANT_ID_HEADER));
        if (tenantId == null && response.isCommitted()) {
            return;
        }

        ConsoleRequestMetadata metadata =
                new ConsoleRequestMetadata(requestId, traceId, tenantId, operatorId, idempotencyKey, clientIp);
        request.setAttribute(REQUEST_METADATA_ATTRIBUTE, metadata);
        Map<String, String> previousContext = BatchMdc.snapshot();
        try {
            populateRequestMdc(metadata, xffHeaderValue);
            filterChain.doFilter(request, response);
        } finally {
            BatchMdc.restore(previousContext);
        }
    }

    private void populateRequestMdc(ConsoleRequestMetadata metadata, String xffHeaderValue) {
        BatchMdc.put(StructuredLogField.SERVICE, applicationNameProvider.name("batch-console-api"));
        BatchMdc.put(StructuredLogField.REQUEST_ID, metadata.requestId());
        BatchMdc.put(StructuredLogField.TRACE_ID, metadata.traceId());
        if (EmptyValues.isNotBlank(metadata.tenantId())) {
            BatchMdc.put(StructuredLogField.TENANT_ID, metadata.tenantId());
        }
        // AuditFieldsInterceptor 拦截 insert/update 时读 MDC operatorId 自动填 created_by/updated_by
        if (EmptyValues.isNotBlank(metadata.operatorId())) {
            BatchMdc.put(StructuredLogField.OPERATOR_ID, metadata.operatorId());
        }
        // P1(2026-05-23 audit):XFF 仅写入 audit 日志,不参与身份绑定;按 trusted-proxy 实际部署可观察伪造。
        if (EmptyValues.isNotBlank(xffHeaderValue)) {
            BatchMdc.put(StructuredLogField.XFF_HEADER_VALUE, xffHeaderValue);
        }
    }

    private static String resolveCorrelationId(
            HttpServletRequest request, HttpServletResponse response, String headerName, String fallback) {
        String existing = CorrelationIds.normalize(response.getHeader(headerName));
        if (existing != null) {
            return existing;
        }
        String requestedCorrelationId = request.getHeader(headerName);
        return CorrelationIds.normalize(requestedCorrelationId, fallback);
    }

    private String resolveTenantId(HttpServletResponse response, String requestedTenantId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            // 全局角色（ADMIN / AUDITOR / CONFIG_ADMIN）允许通过请求头指定目标租户
            if (ConsoleRoles.hasGlobalRole(principal.authorities())) {
                return (EmptyValues.isNotBlank(requestedTenantId)) ? requestedTenantId : principal.tenantId();
            }
            // 租户角色：严格匹配
            boolean requestedTenantIsDifferent = requestedTenantId != null
                    && !requestedTenantId.isBlank()
                    && !requestedTenantId.equals(principal.tenantId());
            if (requestedTenantIsDifferent) {
                try {
                    responseWriter.write(
                            response, HttpStatus.FORBIDDEN, ResultCode.FORBIDDEN, CommonErrorMessages.TENANT_MISMATCH);
                } catch (IOException exception) {
                    throw new IllegalStateException("failed to write tenant mismatch response", exception);
                }
                return null;
            }
            return principal.tenantId();
        }
        return requestedTenantId;
    }

    private String resolveOperatorId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null // empty-check: allow - Sonar S2259
                || !authentication.isAuthenticated()) {
            return null;
        }
        if (authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            return principal.username();
        }
        String name = authentication.getName();
        return "anonymousUser".equals(name) ? null : name;
    }
}
