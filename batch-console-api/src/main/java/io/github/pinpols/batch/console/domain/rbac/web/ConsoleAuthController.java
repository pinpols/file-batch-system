package io.github.pinpols.batch.console.domain.rbac.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.observability.SseTicketService;
import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ChangeOwnPasswordRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleLoginRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthProfileResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleLoginPublicKeyResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleStreamTicketResponse;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleAuthApplicationService;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleUserAccountService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleJwtService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTokenCookieWriter;
import io.github.pinpols.batch.console.domain.rbac.support.DocsAccessPolicy;
import io.github.pinpols.batch.console.shared.audit.AuditAction;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 控制台认证 REST：签发 JWT、查询当前登录主体信息。 */
@RestController
@Validated
@RequestMapping("/api/console/auth")
@RequiredArgsConstructor
@SuppressWarnings("java:S2583")
public class ConsoleAuthController {

    private final ConsoleAuthApplicationService authApplicationService;
    private final ConsoleResponseFactory responseFactory;
    private final SseTicketService sseTicketService;
    private final ConsoleSecurityProperties securityProperties;
    private final ConsoleJwtService jwtService;
    private final ConsoleUserAccountService userAccountService;
    private final ConsoleTokenCookieWriter tokenCookieWriter;

    private static final String CONSOLE_TOKEN_COOKIE = ConsoleTokenCookieWriter.COOKIE_NAME;

    /**
     * 使用平台库中的控制台账号进行登录并签发 JWT。
     *
     * <p>ADR-030 §D7：token 走 HttpOnly cookie {@code batch_console_token}。P1-1 (pre-launch audit
     * 2026-05-18) 收尾:响应 body 不再带明文 accessToken,防止 JS / XSS 读取抵消 cookie 防护。
     *
     * <p>2026-05-18 加密路径:FE 走 axios interceptor 用 RSA-OAEP-SHA256 + AES-256-GCM 加密 body, 此处先 decrypt
     * 拿到 {@code {username,password}} 再走原 service。配置守护见 {@code
     * ConsoleSecurityProperties.LoginEncryption} + prod 强制 required=true。
     */
    @PostMapping("/login")
    @AuditAction(action = "auth.login", aggregateType = "auth", aggregateId = "#request.username", recordParams = false)
    public CommonResponse<ConsoleAuthTokenResponse> login(
            @RequestBody ConsoleLoginRequest request, HttpServletResponse response) {
        ConsoleAuthTokenResponse body = authApplicationService.login(request);
        tokenCookieWriter.write(body, response);
        return responseFactory.success(body.withoutToken());
    }

    /**
     * 返回 RSA 公钥（PEM）供 FE 加密 login body。配 {@code
     * batch.console.security.login-encryption.enabled=false} 时该端点返回 404,FE 走明文路径。
     */
    @GetMapping("/public-key")
    public CommonResponse<ConsoleLoginPublicKeyResponse> publicKey() {
        return responseFactory.success(authApplicationService.loginPublicKey());
    }

    /** 为当前已认证用户签发 JWT。 */
    @PostMapping("/token")
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<ConsoleAuthTokenResponse> token(Authentication authentication, HttpServletResponse response) {
        ConsoleAuthTokenResponse body = authApplicationService.issueToken(authentication);
        tokenCookieWriter.write(body, response);
        return responseFactory.success(body.withoutToken());
    }

    /**
     * 登出：把 cookie 设置成 Max-Age=0 立即失效（前端调用此端点替代手动清 localStorage）。
     *
     * <p>P0-3 (2026-05-18)：把当前 token 的 jti 加入 Redis revocation list,TTL = token 剩余生命; 防止"复制 cookie
     * 到别处继续用"——logout 后服务端立即拒绝该 token。
     */
    @PostMapping("/logout")
    @AuditAction(action = "auth.logout", aggregateType = "auth")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        String currentToken = extractTokenFromCookie(request);
        if (currentToken != null) {
            jwtService.revoke(currentToken);
        }
        response.addHeader(HttpHeaders.SET_COOKIE, expiredConsoleTokenCookie());
        return ResponseEntity.noContent().build();
    }

    private String expiredConsoleTokenCookie() {
        return ResponseCookie.from(CONSOLE_TOKEN_COOKIE, "")
                .httpOnly(true)
                // R7-A1-P2：与 buildTokenCookie 一致，由 cookie-secure 配置开关。
                .secure(securityProperties.isCookieSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(0)
                .build()
                .toString();
    }

    private String extractTokenFromCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (CONSOLE_TOKEN_COOKIE.equals(cookie.getName())) {
                String value = cookie.getValue();
                return EmptyValues.isBlank(value) ? null : value.trim();
            }
        }
        return null;
    }

    /**
     * 本人改密。
     *
     * <p>username 取自已认证 principal,不接受客户端指定;校验旧密码 → 写新密码 → 清除 must_change_password 提示标志 →
     * 踢旧会话(强制用新密码重登)。
     */
    @PostMapping("/change-password")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.changePassword", aggregateType = "auth", recordParams = false)
    public CommonResponse<Void> changePassword(
            @Validated @RequestBody ChangeOwnPasswordRequest request, Authentication authentication) {
        String username = resolveUsername(authentication);
        userAccountService.changeOwnPassword(username, request.getCurrentPassword(), request.getNewPassword());
        return responseFactory.success(null);
    }

    private String resolveUsername(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            return principal.username();
        }
        if (authentication == null || authentication.getName() == null) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.principal_missing");
        }
        return authentication.getName();
    }

    /** 当前用户画像（租户、角色、菜单）。 */
    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<ConsoleAuthProfileResponse> me(Authentication authentication) {
        return responseFactory.success(authApplicationService.profile(authentication));
    }

    // 轻量鉴权探针，专给 nginx auth_request / 反代鉴权用：登录且路径允许 → 204，未登录 → 401（走 entryPoint），
    // 普通租户角色访问内部研发/运维文档路径（非 user-guide / 静态资源）→ 403。
    // 不查 DB、不组菜单，避免 /docs/* 反代每次请求都拖累 /me。
    @GetMapping("/check")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> check(
            @RequestHeader(value = "X-Original-URI", required = false) String originalUri,
            Authentication authentication) {
        if (!DocsAccessPolicy.isAllowed(originalUri, authentication)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.noContent().build();
    }

    /** 签发一次性 SSE ticket（5min 有效，用于 EventSource 连接鉴权）。 */
    @PostMapping("/stream/ticket")
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<ConsoleStreamTicketResponse> streamTicket(Authentication authentication) {
        Object raw = authentication.getPrincipal();
        if (!(raw instanceof ConsolePrincipal principal)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.principal_missing");
        }
        // R4-P1-1：签发时带上当前 JWT 的真实角色集，消费端按此还原 ConsolePrincipal，
        // 不再从配置的 defaultAuthorities 回退（防止低权用户拿 ticket 后被提权）。
        String ticket = sseTicketService.issue(principal.username(), principal.tenantId(), principal.authorities());
        return responseFactory.success(new ConsoleStreamTicketResponse(ticket));
    }
}
