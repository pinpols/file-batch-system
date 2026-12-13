package io.github.pinpols.batch.console.domain.audit.service;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserAccountEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.shared.security.ConsoleCapabilityProvider;

/**
 * 控制台 AI 功能授权：按配置校验当前登录用户/角色是否允许使用 AI 助手。
 *
 * <p>当服务端用户账户存储可用时，会在每次授权检查时同步核对账号启用态与数据库最新角色集合（与当前认证上下文取交集），
 * 防止异步流式排队或旧 Token 窗口期间已撤销的角色继续生效。
 */
@Service
public class ConsoleAiAuthorizationService implements ConsoleCapabilityProvider {

    public static final String AI_ASSISTANT_USE = "AI_ASSISTANT_USE";

    private final ConsoleAiProperties properties;
    private final LiveAuthorityResolver liveAuthorityResolver;

    /** 单测便捷构造器：仅基于当前 SecurityContext 认证快照做授权判定。 */
    public ConsoleAiAuthorizationService(ConsoleAiProperties properties) {
        this(properties, username -> Optional.empty());
    }

    /** 生产构造器：接入用户账户表以在同步与异步路径实时核验账号启用状态及最新角色。 */
    @Autowired
    public ConsoleAiAuthorizationService(
            ConsoleAiProperties properties, ObjectProvider<ConsoleUserAccountMapper> userAccountMapperProvider) {
        this(properties, createMapperResolver(userAccountMapperProvider));
    }

    /** 可测试构造器：显式注入服务端实时角色解析器，用于验证异步撤权与角色降级。 */
    public ConsoleAiAuthorizationService(ConsoleAiProperties properties, LiveAuthorityResolver liveAuthorityResolver) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.liveAuthorityResolver =
                liveAuthorityResolver == null ? username -> Optional.empty() : liveAuthorityResolver;
    }

    /** 未配置在白名单或服务端实时权限已撤销则抛出 FORBIDDEN。 */
    public void assertAllowed() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!isAuthenticatedPrincipal(authentication)) {
            throw BizException.of(
                    ResultCode.FORBIDDEN,
                    ResultCode.FORBIDDEN.detailKey(),
                    CommonErrorMessages.AI_ASSISTANT_REQUIRES_AUTHENTICATED_USER);
        }
        EffectivePrincipal effective = resolveEffectivePrincipal(authentication);
        if (!effective.enabled()
                || !properties.isEnabled()
                || !isIdentityAllowed(effective.username(), effective.authorities())) {
            throw BizException.of(
                    ResultCode.FORBIDDEN,
                    ResultCode.FORBIDDEN.detailKey(),
                    CommonErrorMessages.AI_ASSISTANT_ACCESS_NOT_GRANTED);
        }
    }

    /** 判断当前已认证主体结合服务端最新角色后是否仍具备管理员权限（ROLE_ADMIN）。 */
    public boolean isCurrentUserAdmin() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!isAuthenticatedPrincipal(authentication)) {
            return false;
        }
        EffectivePrincipal effective = resolveEffectivePrincipal(authentication);
        return effective.enabled() && effective.authorities().contains(ConsoleRoles.ADMIN);
    }

    /**
     * 若服务端账户存储存在当前主体记录，则返回实时管理员判定；未命中本地账户存储（或测试 mock 默认）返回 empty，
     * 由调用方继续依据当前 SecurityContext 角色集合判定。
     */
    public Optional<Boolean> checkLiveAdminOverride() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!isAuthenticatedPrincipal(authentication)) {
            return Optional.of(Boolean.FALSE);
        }
        Optional<LiveAccountAuthorities> live;
        try {
            live = liveAuthorityResolver.resolve(authentication.getName());
        } catch (RuntimeException ex) {
            return Optional.of(Boolean.FALSE);
        }
        if (live == null || live.isEmpty()) { // empty-check: allow - Optional absence means non-local principal
            return Optional.empty();
        }
        LiveAccountAuthorities account = live.get();
        if (!account.enabled()) {
            return Optional.of(Boolean.FALSE);
        }
        Set<String> liveAuthorities = account.authorities() == null ? Set.of() : account.authorities();
        return Optional.of(liveAuthorities.contains(ConsoleRoles.ADMIN));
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
        EffectivePrincipal effective = resolveEffectivePrincipal(authentication);
        if (!effective.enabled()
                || !properties.isEnabled()
                || !isIdentityAllowed(effective.username(), effective.authorities())) {
            return false;
        }
        List<String> allowedImageAuthorities = properties.getImage().getAllowedAuthorities();
        if (EmptyValues.isEmpty(allowedImageAuthorities)) {
            return true;
        }
        return allowedImageAuthorities.stream().anyMatch(effective.authorities()::contains);
    }

    @Override
    public Set<String> resolveCapabilities(String username, Set<String> authorities) {
        if (EmptyValues.isBlank(username) || !properties.isEnabled()) {
            return Set.of();
        }
        Set<String> effectiveAuthorities = intersectWithLiveAuthorities(username, authorities);
        if (effectiveAuthorities == null) {
            return Set.of();
        }
        return isIdentityAllowed(username, effectiveAuthorities) ? Set.of(AI_ASSISTANT_USE) : Set.of();
    }

    private EffectivePrincipal resolveEffectivePrincipal(Authentication authentication) {
        String username = authentication.getName();
        Set<String> tokenAuthorities = authorities(authentication.getAuthorities());
        Set<String> effectiveAuthorities = intersectWithLiveAuthorities(username, tokenAuthorities);
        if (effectiveAuthorities == null) {
            return new EffectivePrincipal(username, false, Set.of());
        }
        return new EffectivePrincipal(username, true, effectiveAuthorities);
    }

    /**
     * 若服务端账户存储中存在该用户：账号禁用返回 {@code null}；否则返回服务端最新角色与令牌角色的交集（防止提权并使撤权立即生效）。
     * 若账户不在本地账户表（如 OIDC/测试主体），保留原认证角色集合。
     */
    private Set<String> intersectWithLiveAuthorities(String username, Set<String> tokenAuthorities) {
        Set<String> safeTokenAuthorities = EmptyValues.isEmpty(tokenAuthorities) ? Set.of() : tokenAuthorities;
        Optional<LiveAccountAuthorities> live;
        try {
            live = liveAuthorityResolver.resolve(username);
        } catch (RuntimeException ex) {
            // 实时权限查询异常时 fail-closed，避免权限存储故障放行已撤权主体。
            return null;
        }
        if (live == null || live.isEmpty()) { // empty-check: allow - Optional absence means non-local principal
            return safeTokenAuthorities;
        }
        LiveAccountAuthorities account = live.get();
        if (!account.enabled()) {
            return null;
        }
        Set<String> liveAuthorities = account.authorities() == null ? Set.of() : account.authorities();
        return safeTokenAuthorities.stream()
                .filter(liveAuthorities::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static LiveAuthorityResolver createMapperResolver(ObjectProvider<ConsoleUserAccountMapper> mapperProvider) {
        if (mapperProvider == null) {
            return username -> Optional.empty();
        }
        return username -> {
            ConsoleUserAccountMapper mapper = mapperProvider.getIfAvailable();
            if (mapper == null || EmptyValues.isBlank(username)) {
                return Optional.empty();
            }
            return mapper.findByUsernameIgnoreCase(username).map(ConsoleAiAuthorizationService::toLiveAuthorities);
        };
    }

    private static LiveAccountAuthorities toLiveAuthorities(ConsoleUserAccountEntity entity) {
        Set<String> parsed = EmptyValues.isBlank(entity.getAuthoritiesCsv())
                ? Set.of()
                : Arrays.stream(entity.getAuthoritiesCsv().split(","))
                        .map(String::trim)
                        .filter(EmptyValues::hasText)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        return new LiveAccountAuthorities(entity.isEnabled(), parsed);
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

    /** 服务端实时账户状态与角色快照解析端口。 */
    @FunctionalInterface
    public interface LiveAuthorityResolver {
        Optional<LiveAccountAuthorities> resolve(String username);
    }

    /** 服务端实时账户启用状态与已授予角色集合。 */
    public record LiveAccountAuthorities(boolean enabled, Set<String> authorities) {}

    private record EffectivePrincipal(String username, boolean enabled, Set<String> authorities) {}
}
