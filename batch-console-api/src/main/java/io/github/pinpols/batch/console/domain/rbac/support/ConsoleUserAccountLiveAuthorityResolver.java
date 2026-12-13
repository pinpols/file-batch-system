package io.github.pinpols.batch.console.domain.rbac.support;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserAccountEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.shared.security.ConsoleLiveAuthorityResolver;

/** 基于 RBAC 账户表的服务端实时权限解析适配器。 */
@Component
@RequiredArgsConstructor
public class ConsoleUserAccountLiveAuthorityResolver implements ConsoleLiveAuthorityResolver {

    private final ConsoleUserAccountMapper userAccountMapper;

    @Override
    public Optional<LiveAccountAuthorities> resolve(String username) {
        if (EmptyValues.isBlank(username)) {
            return Optional.empty();
        }
        return userAccountMapper
                .findByUsernameIgnoreCase(username)
                .map(ConsoleUserAccountLiveAuthorityResolver::toLiveAuthorities);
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
}
