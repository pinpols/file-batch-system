package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserAccountEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.shared.security.ConsoleLiveAuthorityResolver.LiveAccountAuthorities;

@DisplayName("RBAC 账户表实时权限解析适配器: 空白用户名短路、账号缺失、角色拆分与禁用态透传")
class ConsoleUserAccountLiveAuthorityResolverTest {

    @Test
    @DisplayName("空白用户名直接返回 empty 且不访问数据库")
    void shouldReturnEmptyWithoutQueryingMapperWhenUsernameIsBlank() {
        ConsoleUserAccountMapper mapper = mock(ConsoleUserAccountMapper.class);
        ConsoleUserAccountLiveAuthorityResolver resolver = new ConsoleUserAccountLiveAuthorityResolver(mapper);

        assertThat(resolver.resolve(null)).isEmpty();
        assertThat(resolver.resolve("   ")).isEmpty();
        verifyNoInteractions(mapper);
    }

    @Test
    @DisplayName("账号存在时解析启用态与逗号分隔角色集合，不存在时返回 empty")
    void shouldResolveEnabledFlagAndParsedAuthoritiesFromUserAccountEntity() {
        ConsoleUserAccountMapper mapper = mock(ConsoleUserAccountMapper.class);
        ConsoleUserAccountEntity entity = new ConsoleUserAccountEntity();
        entity.setUsername("admin-1");
        entity.setEnabled(true);
        entity.setAuthoritiesCsv(" ROLE_ADMIN , ROLE_AUDITOR , ");
        when(mapper.findByUsernameIgnoreCase("admin-1")).thenReturn(Optional.of(entity));
        when(mapper.findByUsernameIgnoreCase("missing")).thenReturn(Optional.empty());

        ConsoleUserAccountLiveAuthorityResolver resolver = new ConsoleUserAccountLiveAuthorityResolver(mapper);

        Optional<LiveAccountAuthorities> found = resolver.resolve("admin-1");
        assertThat(found).isPresent();
        assertThat(found.get().enabled()).isTrue();
        assertThat(found.get().authorities()).containsExactlyInAnyOrder("ROLE_ADMIN", "ROLE_AUDITOR");
        assertThat(resolver.resolve("missing")).isEmpty();
    }
}
