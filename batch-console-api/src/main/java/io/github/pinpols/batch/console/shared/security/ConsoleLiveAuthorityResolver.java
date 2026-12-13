package io.github.pinpols.batch.console.shared.security;

import java.util.Optional;
import java.util.Set;

/**
 * 控制台服务端实时账户状态与角色解析共享端口。
 *
 * <p>位于 {@code shared.security} 以避免 {@code domain.audit} 等业务上下文直接依赖 {@code domain.rbac} 持久层。
 */
@FunctionalInterface
public interface ConsoleLiveAuthorityResolver {

    Optional<LiveAccountAuthorities> resolve(String username);

    /** 服务端实时账户启用状态与已授予角色集合。 */
    record LiveAccountAuthorities(boolean enabled, Set<String> authorities) {}
}
