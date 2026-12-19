package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@DisplayName("文档站两级路径访问策略: 指南全员放行、研发运维仅平台角色放行并拦截路径穿越")
class DocsAccessPolicyTest {

    private static final String DOCS_MOUNT = "/docs";

    @Test
    @DisplayName("未传 X-Original-URI 或非文档站路径时，所有已登录角色保持放行")
    void shouldAllowNonDocsOrMissingOriginalUriForAnyAuthenticatedRole() {
        Authentication tenantUser = auth(ConsoleRoles.TENANT_USER);

        assertThat(DocsAccessPolicy.isAllowed(null, tenantUser)).isTrue();
        assertThat(DocsAccessPolicy.isAllowed("   ", tenantUser)).isTrue();
        assertThat(DocsAccessPolicy.isAllowed("/api/console/jobs", tenantUser)).isTrue();
    }

    @Test
    @DisplayName("租户角色允许访问文档首页、产品使用指南与站点静态资源")
    void shouldAllowUserGuideAndStaticAssetsForTenantRoles() {
        Authentication tenantUser = auth(ConsoleRoles.TENANT_USER);
        Authentication tenantAdmin = auth(ConsoleRoles.TENANT_ADMIN);

        for (Authentication actor : List.of(tenantUser, tenantAdmin)) {
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/"), actor)).isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/?theme=dark"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/index.html"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/user-guide/"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/user-guide/ai-assistant"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/assets/app.abc123.js"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/hashmap.json"), actor))
                    .isTrue();
        }
    }

    @Test
    @DisplayName("租户角色访问后端架构、运维手册、压测报告与前端工程目录时返回拒绝")
    void shouldDenyInternalEngineeringAndOpsDocsForTenantRoles() {
        Authentication tenantUser = auth(ConsoleRoles.TENANT_USER);
        Authentication tenantAdmin = auth(ConsoleRoles.TENANT_ADMIN);

        for (Authentication actor : List.of(tenantUser, tenantAdmin)) {
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/backend/runbook/credential-matrix"), actor))
                    .isFalse();
            assertThat(DocsAccessPolicy.isAllowed(
                            docsUrl("/backend/verifications/launch-capacity-p0-p1-p2-2026-12-18"), actor))
                    .isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/architecture-diagrams/"), actor))
                    .isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/engineering/"), actor))
                    .isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/runbook/"), actor))
                    .isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal"), actor)).isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal/"), actor)).isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal/assets/@localSearchIndexroot.abc123.js"), actor))
                    .isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal/hashmap.json"), actor))
                    .isFalse();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal/backend/runbook/credential-matrix"), actor))
                    .isFalse();
        }
    }

    @Test
    @DisplayName("平台管理员与审计员允许访问全部文档路径")
    void shouldAllowAllDocsPathsForPlatformAdminAndAuditor() {
        Authentication admin = auth(ConsoleRoles.ADMIN);
        Authentication auditor = auth(ConsoleRoles.AUDITOR);

        for (Authentication actor : List.of(admin, auditor)) {
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/backend/runbook/credential-matrix"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/architecture-diagrams/"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/engineering/"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal/"), actor)).isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal/assets/@localSearchIndexroot.abc123.js"), actor))
                    .isTrue();
            assertThat(DocsAccessPolicy.isAllowed(docsUrl("/internal/backend/runbook/credential-matrix"), actor))
                    .isTrue();
        }
    }

    @Test
    @DisplayName("租户角色尝试路径穿越、单双次编码或反斜杠绕过白名单前缀时 fail-closed 拒绝")
    void shouldRejectTraversalAndEncodingBypassAttempts() {
        Authentication tenantUser = auth(ConsoleRoles.TENANT_USER);

        assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/user-guide/../../backend/runbook/"), tenantUser))
                .isFalse();
        assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/user-guide/%2e%2e/%2e%2e/backend/api/"), tenantUser))
                .isFalse();
        assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/user-guide/%252e%252e/engineering/"), tenantUser))
                .isFalse();
        assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/user-guide/..\\..\\backend/"), tenantUser))
                .isFalse();
        assertThat(DocsAccessPolicy.isAllowed(docsUrl("/frontend/user-guide/%ZZinvalid"), tenantUser))
                .isFalse();
    }

    private static String docsUrl(String subPath) {
        return DOCS_MOUNT + subPath;
    }

    private static Authentication auth(String role) {
        return new TestingAuthenticationToken("tester", "N/A", List.of(new SimpleGrantedAuthority(role)));
    }
}
