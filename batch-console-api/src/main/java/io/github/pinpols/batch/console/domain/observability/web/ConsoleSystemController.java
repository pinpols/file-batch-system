package io.github.pinpols.batch.console.domain.observability.web;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.application.contract.response.ConsoleSystemStatusResponse;
import io.github.pinpols.batch.console.application.contract.response.CronPreviewResponse;
import io.github.pinpols.batch.console.application.contract.response.MaintenanceStatusResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleMaintenanceApplicationService;
import io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService;
import io.github.pinpols.batch.console.domain.observability.application.CronPreviewService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;

/** Console 系统级接口：维护状态公开，其他工具遵循正式角色授权。 */
@RestController
@RequestMapping("/api/console/system")
@RequiredArgsConstructor
public class ConsoleSystemController {

    private final ConsoleMaintenanceApplicationService maintenanceService;
    private final ConsoleSystemStatusService systemStatusService;
    private final CronPreviewService cronPreviewService;

    /**
     * 维护状态探活。前端启动 + 30s 轮询调用,据此切换全局 banner / 降级页。
     *
     * <p>注意:本端点在维护期间仍然返回 200(由 {@code MaintenanceModeFilter} 白名单放行),否则前端无法探测恢复时机。
     */
    @GetMapping("/maintenance")
    public CommonResponse<MaintenanceStatusResponse> maintenanceStatus() {
        return CommonResponse.success(maintenanceService.status());
    }

    /**
     * 平台服务状态总览：聚合控制面、执行器集群、基础设施与维护状态，对全部已登录角色只读开放。
     *
     * <p>维护期间同样由 {@code MaintenanceModeFilter} 白名单放行，便于用户在维护/故障期间查看实时恢复进展。
     */
    @GetMapping("/status")
    @PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
    public CommonResponse<ConsoleSystemStatusResponse> systemStatus(
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "refresh", defaultValue = "false") boolean refresh) {
        return CommonResponse.success(systemStatusService.status(tenantId, refresh));
    }

    /**
     * Cron 表达式预览:校验 + 计算下 N 次执行时刻(ISO-8601 UTC)。
     *
     * <p>由服务使用 Quartz 解析,与实际调度引擎同一份代码。FE `CronExprInput` 输入防抖
     * 300ms 后调用,展示「最近 3 次执行」。
     *
     * <p>时区使用 {@code batch.timezone.default-zone}(默认 Asia/Shanghai),与 trigger 模块的 scheduler 默认配置对齐。
     *
     * @param expr Quartz 6/7 字段表达式(秒 分 时 日 月 星期 [年])
     * @param count 返回时刻数,默认 3,上限 20
     */
    @GetMapping("/cron-preview")
    @PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
    public CommonResponse<CronPreviewResponse> cronPreview(
            @RequestParam("expr") String expr, @RequestParam(value = "count", required = false) Integer count) {
        return CommonResponse.success(cronPreviewService.preview(expr, count));
    }
}
