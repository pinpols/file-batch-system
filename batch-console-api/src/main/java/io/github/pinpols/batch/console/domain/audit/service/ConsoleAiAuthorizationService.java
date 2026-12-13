package io.github.pinpols.batch.console.domain.audit.service;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.shared.security.ConsoleCapabilityProvider;

/** 控制台 AI 功能授权：按配置校验当前登录用户/角色是否允许使用 AI 助手。 */
@Service
@RequiredArgsConstructor
public class ConsoleAiAuthorizationService implements ConsoleCapabilityProvider {

    public static final String AI_ASSISTANT_USE = "AI_ASSISTANT_USE";

    private final ConsoleAiProperties properties;

    /** 未配置在白名单则抛出 FORBIDDEN。 */
    public void assertAllowed() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!isAuthenticatedPrincipal(authentication)) {
            throw BizException.of(
                    ResultCode.FORBIDDEN,
                    ResultCode.FORBIDDEN.detailKey(),
                    CommonErrorMessages.AI_ASSISTANT_REQUIRES_AUTHENTICATED_USER);
        }
        if (!properties.isEnabled()
                || !isIdentityAllowed(authentication.getName(), authorities(authentication.getAuthorities()))) {
            throw BizException.of(
                    ResultCode.FORBIDDEN,
                    ResultCode.FORBIDDEN.detailKey(),
                    CommonErrorMessages.AI_ASSISTANT_ACCESS_NOT_GRANTED);
        }
    }

    /** 校验图片上传角色护栏：先满足 AI 基础访问权限，再核对图片允许角色白名单。 */
    public void assertImageUploadAllowed() {
        assertAllowed();
        if (!isImageUploadAllowed()) {
            throw BizException.of(
                    ResultCode.FORBIDDEN,
                    ResultCode.FORBIDDEN.detailKey(),
                    CommonErrorMessages.AI_ASSISTANT_ACCESS_NOT_GRANTED);
        }
    }

    /** 当前登录主体是否被允许自由上传图片附件（未配置图片角色白名单时沿用基础 AI 权限）。 */
    public boolean isImageUploadAllowed() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!isAuthenticatedPrincipal(authentication)) {
            return false;
        }
        Set<String> userAuthorities = authorities(authentication.getAuthorities());
        if (!properties.isEnabled() || !isIdentityAllowed(authentication.getName(), userAuthorities)) {
            return false;
        }
        List<String> allowedImageAuthorities = properties.getImage().getAllowedAuthorities();
        if (EmptyValues.isEmpty(allowedImageAuthorities)) {
            return true;
        }
        return allowedImageAuthorities.stream().anyMatch(userAuthorities::contains);
    }

    @Override
    public Set<String> resolveCapabilities(String username, Set<String> authorities) {
        return properties.isEnabled() && isIdentityAllowed(username, authorities) ? Set.of(AI_ASSISTANT_USE) : Set.of();
    }

    private static boolean isAuthenticatedPrincipal(Authentication authentication) {
        return authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)
                && EmptyValues.hasText(authentication.getName());
    }

    private boolean isIdentityAllowed(String username, Set<String> authorities) {
        if (EmptyValues.isBlank(username)) {
            return false;
        }
        Set<String> safeAuthorities = EmptyValues.isEmpty(authorities) ? Set.of() : authorities;
        List<String> allowedUsers = properties.getAllowedUsers();
        boolean allowedByUser = EmptyValues.isNotEmpty(allowedUsers)
                && allowedUsers.stream().anyMatch(user -> Objects.equals(user, username));
        List<String> allowedAuthorities = properties.getAllowedAuthorities();
        boolean allowedByAuthority = EmptyValues.isNotEmpty(allowedAuthorities)
                && allowedAuthorities.stream().anyMatch(safeAuthorities::contains);
        return allowedByUser || allowedByAuthority;
    }

    private Set<String> authorities(Collection<? extends GrantedAuthority> grantedAuthorities) {
        if (EmptyValues.isEmpty(grantedAuthorities)) {
            return Set.of();
        }
        return grantedAuthorities.stream()
                .filter(Objects::nonNull)
                .map(GrantedAuthority::getAuthority)
                .filter(EmptyValues::hasText)
                .collect(Collectors.toSet());
    }
}
