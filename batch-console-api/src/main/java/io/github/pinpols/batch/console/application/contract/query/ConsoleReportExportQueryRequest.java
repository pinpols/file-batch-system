package io.github.pinpols.batch.console.application.contract.query;

import java.time.Instant;

import lombok.Data;
import lombok.EqualsAndHashCode;

import io.github.pinpols.batch.common.validation.ValidTenantId;

import jakarta.validation.constraints.Size;

/**
 * 报表中心通用导出查询参数。
 *
 * <p>只保留各导出端点公开的查询字段，应用层再转换为对应上下文的查询请求，避免 web 层直接依赖其它上下文的查询 DTO。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ConsoleReportExportQueryRequest extends PageQueryRequest {

    @ValidTenantId
    private String tenantId;

    /** 日期起止（ISO date），用于作业实例与告警事件导出。 */
    @Size(max = 32, message = "startDate too long (max 32)")
    private String startDate;

    @Size(max = 32, message = "endDate too long (max 32)")
    private String endDate;

    /** 时间起止（ISO datetime），用于操作审计导出。 */
    private Instant startTime;

    private Instant endTime;

    @Size(max = 128, message = "workflowCode too long (max 128)")
    private String workflowCode;

    @Size(max = 32, message = "runStatus too long (max 32)")
    private String runStatus;
}
