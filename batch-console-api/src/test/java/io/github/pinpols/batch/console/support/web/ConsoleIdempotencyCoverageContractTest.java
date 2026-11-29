package io.github.pinpols.batch.console.support.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ARCH-20261113-01：守卫所有 Console 写接口（POST/PUT/PATCH/DELETE）的 {@link Idempotent} 声明覆盖率。
 *
 * <p>默认要求所有新增写接口在类级或方法级声明 {@link Idempotent}（缺失 {@code Idempotency-Key} 时 fail-closed 返回 400）。
 * 仅认证生命周期、只读预览、业务内建持久幂等或已冻结的历史 opt-in 写接口允许登记在 {@link #EXEMPT_MUTATING_METHODS} 中；
 * 任何新增未声明写接口或失效豁免条目都会直接阻断。
 */
@DisplayName("Console 写接口幂等覆盖守护: 新增写接口必须声明 @Idempotent")
class ConsoleIdempotencyCoverageContractTest {

    private static final String CONSOLE_BASE_PACKAGE = "io.github.pinpols.batch.console";

    /**
     * 经审计豁免显式 {@link Idempotent} 的写方法（格式：{@code SimpleClassName#methodName}）。
     *
     * <p>分类：
     *
     * <ul>
     *   <li>认证/会话生命周期：{@code ConsoleAuthController}
     *   <li>只读预览/查询（借用 POST 传体）：Replay preview、DryRun plan、TenantConfigInit preview/matrix、UserBatchProvisioning preview/patch
     *   <li>领域持久幂等 / 幂等订阅 / 遥测 / 非生产测试清理：TerminalNotification retry（自带 {@code requestId} 持久幂等）、Push subscribe/unsubscribe、Telemetry events、AdminTestData delete
     *   <li>历史 opt-in 兼容冻结（未在 OpenAPI 设为必填 header，传键时仍走拦截器去重）：AssetFreshnessPolicy、AdminMaintenance、AtomicTaskConfig、Oidc identities
     * </ul>
     */
    private static final Set<String> EXEMPT_MUTATING_METHODS = Set.of(
            // 认证与会话生命周期
            "ConsoleAuthController#changePassword",
            "ConsoleAuthController#login",
            "ConsoleAuthController#logout",
            "ConsoleAuthController#streamTicket",
            "ConsoleAuthController#token",
            // 只读预览 / 演练 / 草案校验
            "ConsoleBatchDayReplayController#preview",
            "ConsoleBatchDayReplayController#previewDateRange",
            "ConsoleDryRunPlanController#plan",
            "ConsoleTenantConfigInitController#tenantConfigMatrix",
            "ConsoleTenantConfigInitController#tenantCopyPreview",
            "ConsoleTenantConfigInitController#tenantOverlayPreview",
            "ConsoleUserBatchProvisioningController#patch",
            "ConsoleUserBatchProvisioningController#preview",
            // 领域内建持久幂等 / 幂等订阅 / 遥测 / 非生产测试数据清理
            "ConsoleAdminTestDataController#cleanup",
            "ConsoleAdminTestDataController#cleanupByExactIds",
            "ConsolePushController#subscribe",
            "ConsolePushController#unsubscribe",
            "ConsoleTelemetryController#receiveEvents",
            "ConsoleTerminalNotificationController#retry",
            // 历史 opt-in 写接口（传 Idempotency-Key 时仍由拦截器去重；为避免 OpenAPI breaking change 冻结于此）
            "ConsoleAdminMaintenanceController#update",
            "ConsoleAssetFreshnessPolicyController#create",
            "ConsoleAssetFreshnessPolicyController#setEnabled",
            "ConsoleAssetFreshnessPolicyController#update",
            "ConsoleAtomicTaskConfigController#create",
            "ConsoleOidcController#bind",
            "ConsoleOidcController#unbind");

    @Test
    @DisplayName("所有 Console 写接口必须声明 @Idempotent 或在已审计豁免清单中")
    void shouldRequireIdempotentAnnotationOnAllConsoleMutatingEndpoints() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*Controller$")));

        int coveredCount = 0;
        Map<String, String> uncovered = new TreeMap<>();
        Set<String> matchedExemptions = new TreeSet<>();

        for (BeanDefinition candidate : scanner.findCandidateComponents(CONSOLE_BASE_PACKAGE)) {
            String className = candidate.getBeanClassName();
            if (className == null || className.endsWith("Test") || className.contains("$")) {
                continue;
            }
            Class<?> controllerType =
                    Class.forName(className, false, ConsoleIdempotencyCoverageContractTest.class.getClassLoader());
            if (!AnnotatedElementUtils.hasAnnotation(controllerType, RestController.class)
                    || !isConsoleApiController(controllerType)) {
                continue;
            }
            boolean classAnnotated = AnnotatedElementUtils.hasAnnotation(controllerType, Idempotent.class);
            for (Method method : controllerType.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || !isMutatingEndpoint(method)) {
                    continue;
                }
                String methodKey = controllerType.getSimpleName() + "#" + method.getName();
                boolean methodAnnotated = AnnotatedElementUtils.hasAnnotation(method, Idempotent.class);
                if (classAnnotated || methodAnnotated) {
                    coveredCount++;
                    continue;
                }
                if (EXEMPT_MUTATING_METHODS.contains(methodKey)) {
                    matchedExemptions.add(methodKey);
                } else {
                    uncovered.put(methodKey, controllerType.getName());
                }
            }
        }

        assertThat(coveredCount).as("已声明 @Idempotent 的 Console 写接口数量不得退化").isGreaterThanOrEqualTo(175);
        assertThat(uncovered).as("发现未声明 @Idempotent 且未登记豁免的 Console 写接口").isEmpty();
        assertThat(matchedExemptions)
                .as("EXEMPT_MUTATING_METHODS 中存在已失效条目，请同步清理")
                .containsExactlyInAnyOrderElementsOf(EXEMPT_MUTATING_METHODS);
    }

    private static boolean isConsoleApiController(Class<?> controllerType) {
        RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(controllerType, RequestMapping.class);
        if (mapping == null) {
            return false;
        }
        for (String path : mapping.path()) {
            if (path.startsWith("/api/console")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMutatingEndpoint(Method method) {
        return AnnotatedElementUtils.hasAnnotation(method, PostMapping.class)
                || AnnotatedElementUtils.hasAnnotation(method, PutMapping.class)
                || AnnotatedElementUtils.hasAnnotation(method, PatchMapping.class)
                || AnnotatedElementUtils.hasAnnotation(method, DeleteMapping.class);
    }
}
