package io.github.pinpols.batch.console.domain.audit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;

/**
 * 守护 AI 助手鉴权 4 条决策路径:
 *
 * <ol>
 *   <li>未登录 / Anonymous → FORBIDDEN
 *   <li>用户名命中 allowedUsers → 放行
 *   <li>authority 命中 allowedAuthorities → 放行
 *   <li>两个白名单都不命中 → FORBIDDEN
 * </ol>
 */
@DisplayName("AI 助手鉴权服务: 登录态与白名单决策路径及能力下发")
class ConsoleAiAuthorizationServiceTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private ConsoleAiAuthorizationService newService(List<String> allowedUsers, List<String> allowedAuthorities) {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedUsers(allowedUsers);
        properties.setAllowedAuthorities(allowedAuthorities);
        return new ConsoleAiAuthorizationService(properties);
    }

    @Test
    @DisplayName("未登录 (SecurityContext empty) → FORBIDDEN")
    void assertAllowed_noAuthentication_throwsForbidden() {
        ConsoleAiAuthorizationService service = newService(List.of("admin"), List.of("ROLE_ADMIN"));
        assertThatThrownBy(service::assertAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex ->
                        Assertions.assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    @Test
    @DisplayName("匿名认证令牌按未登录处理并拒绝访问")
    void assertAllowed_anonymousToken_throwsForbidden() {
        SecurityContextHolder.getContext()
                .setAuthentication(new AnonymousAuthenticationToken(
                        "key", "anonymous", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        ConsoleAiAuthorizationService service = newService(List.of("admin"), List.of("ROLE_ADMIN"));
        assertThatThrownBy(service::assertAllowed).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("用户名命中 allowedUsers → 放行(即使 authority 不命中)")
    void assertAllowed_userMatched_passes() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "alice", null, List.of(new SimpleGrantedAuthority("ROLE_TENANT_USER"))));
        ConsoleAiAuthorizationService service = newService(List.of("alice"), List.of("ROLE_ADMIN")); // authority 不在白名单
        assertThatCode(service::assertAllowed).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("authority 命中 allowedAuthorities → 放行(即使 username 不命中)")
    void assertAllowed_authorityMatched_passes() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "bob", null, List.of(new SimpleGrantedAuthority("ROLE_AUDITOR"))));
        ConsoleAiAuthorizationService service = newService(List.of("alice"), List.of("ROLE_AUDITOR")); // user 不在白名单
        assertThatCode(service::assertAllowed).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("两个白名单都不命中 → FORBIDDEN")
    void assertAllowed_neitherMatched_throwsForbidden() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "charlie", null, List.of(new SimpleGrantedAuthority("ROLE_TENANT_USER"))));
        ConsoleAiAuthorizationService service =
                newService(List.of("alice", "bob"), List.of("ROLE_ADMIN", "ROLE_AUDITOR"));
        assertThatThrownBy(service::assertAllowed).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("空白名单 + 任何用户都登录态 → 仍 FORBIDDEN(默认拒绝,不是'空 = 允许全部')")
    void assertAllowed_emptyWhitelists_throwsForbidden() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "anyone", null, List.of(new SimpleGrantedAuthority("ROLE_TENANT_USER"))));
        ConsoleAiAuthorizationService service = newService(List.of(), List.of());
        assertThatThrownBy(service::assertAllowed).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("功能已启用且白名单命中时返回 AI_ASSISTANT_USE 能力")
    void resolveCapabilities_enabledAndAllowed_returnsCapability() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedUsers(List.of());
        properties.setAllowedAuthorities(List.of("ROLE_AUDITOR"));
        ConsoleAiAuthorizationService service = new ConsoleAiAuthorizationService(properties);

        assertThat(service.resolveCapabilities("auditor", Set.of("ROLE_AUDITOR")))
                .containsExactly(ConsoleAiAuthorizationService.AI_ASSISTANT_USE);
    }

    @Test
    @DisplayName("功能关闭时不下发 AI 能力")
    void resolveCapabilities_disabled_returnsEmpty() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setAllowedUsers(List.of("admin"));
        ConsoleAiAuthorizationService service = new ConsoleAiAuthorizationService(properties);

        assertThat(service.resolveCapabilities("admin", Set.of("ROLE_ADMIN"))).isEmpty();
    }

    @Test
    @DisplayName("功能未启用时即使命中白名单也拒绝访问")
    void assertAllowed_disabledRejectsWhitelistedUser() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken("admin", null, List.of()));
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setAllowedUsers(List.of("admin"));

        assertThatThrownBy(new ConsoleAiAuthorizationService(properties)::assertAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    @Test
    @DisplayName("已认证主体无任何权限且不在用户白名单时返回空权限集并拒绝访问")
    void shouldRejectAuthenticatedUserWithEmptyAuthorities_whenNotInUserAllowlist() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedUsers(List.of("admin"));
        properties.setAllowedAuthorities(List.of("ROLE_ADMIN"));
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken("guest", null, List.of()));

        ConsoleAiAuthorizationService service = new ConsoleAiAuthorizationService(properties);
        assertThatThrownBy(service::assertAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    @Test
    @DisplayName("图片上传角色白名单:运维角色放行，只读角色拒绝")
    void assertImageUploadAllowed_checksRoleWhitelist() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedAuthorities(List.of("ROLE_OPERATOR", "ROLE_VIEWER"));
        ConsoleAiAuthorizationService service = new ConsoleAiAuthorizationService(properties);

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "op", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR"))));
        assertThat(service.isImageUploadAllowed()).isTrue();
        assertThatCode(service::assertImageUploadAllowed).doesNotThrowAnyException();

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "viewer", null, List.of(new SimpleGrantedAuthority("ROLE_VIEWER"))));
        assertThat(service.isImageUploadAllowed()).isFalse();
        assertThatThrownBy(service::assertImageUploadAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    @Test
    @DisplayName("图片上传角色白名单为空或未登录时按默认规则判定")
    void isImageUploadAllowed_handlesEmptyWhitelistAndUnauthenticated() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedAuthorities(List.of("ROLE_VIEWER"));
        properties.getImage().setAllowedAuthorities(List.of());
        ConsoleAiAuthorizationService service = new ConsoleAiAuthorizationService(properties);

        assertThat(service.isImageUploadAllowed()).isFalse();

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "viewer", null, List.of(new SimpleGrantedAuthority("ROLE_VIEWER"))));
        assertThat(service.isImageUploadAllowed()).isTrue();
    }

    @Test
    @DisplayName("空白主体或未认证令牌即使携带高权限角色也必须 fail-closed 拒绝")
    void shouldRejectBlankPrincipalAndUnauthenticatedToken_whenEvaluatingAccess() {
        ConsoleAiAuthorizationService service = newService(List.of("admin"), List.of("ROLE_ADMIN"));

        UsernamePasswordAuthenticationToken blankPrincipalToken =
                new UsernamePasswordAuthenticationToken("   ", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(blankPrincipalToken);
        assertThatThrownBy(service::assertAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
        assertThat(service.isImageUploadAllowed()).isFalse();
        assertThat(service.resolveCapabilities("   ", Set.of("ROLE_ADMIN"))).isEmpty();

        UsernamePasswordAuthenticationToken unauthenticatedToken =
                UsernamePasswordAuthenticationToken.unauthenticated("admin", null);
        SecurityContextHolder.getContext().setAuthentication(unauthenticatedToken);
        assertThatThrownBy(service::assertAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
        assertThat(service.isImageUploadAllowed()).isFalse();
    }

    @Test
    @DisplayName("服务端账户角色实时撤销或账号禁用时，即使持有旧 SecurityContext 快照也立即拒绝或降权")
    void shouldEnforceLiveRoleRevocationAndAccountDisableEvenWithCapturedSecurityContext() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedAuthorities(List.of("ROLE_ADMIN"));

        AtomicReference<ConsoleAiAuthorizationService.LiveAccountAuthorities> liveState = new AtomicReference<>(
                new ConsoleAiAuthorizationService.LiveAccountAuthorities(true, Set.of("ROLE_ADMIN")));

        ConsoleAiAuthorizationService service =
                new ConsoleAiAuthorizationService(properties, username -> Optional.ofNullable(liveState.get()));

        // 模拟请求阶段捕获的旧 SecurityContext（含 ROLE_ADMIN）
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "admin-1", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));

        assertThatCode(service::assertAllowed).doesNotThrowAnyException();
        assertThat(service.isCurrentUserAdmin()).isTrue();
        assertThat(service.checkLiveAdminOverride()).contains(Boolean.TRUE);

        // 排队期间数据库将 admin-1 降权为 ROLE_AUDITOR（未改 SecurityContext）
        liveState.set(new ConsoleAiAuthorizationService.LiveAccountAuthorities(true, Set.of("ROLE_AUDITOR")));
        assertThat(service.isCurrentUserAdmin()).isFalse();
        assertThat(service.checkLiveAdminOverride()).contains(Boolean.FALSE);
        assertThatThrownBy(service::assertAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));

        // 排队期间数据库禁用账号，同样立即拒绝
        liveState.set(new ConsoleAiAuthorizationService.LiveAccountAuthorities(false, Set.of("ROLE_ADMIN")));
        assertThat(service.isCurrentUserAdmin()).isFalse();
        assertThatThrownBy(service::assertAllowed)
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }
}
