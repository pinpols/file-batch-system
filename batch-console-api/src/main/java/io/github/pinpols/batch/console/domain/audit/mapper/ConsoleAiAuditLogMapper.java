package io.github.pinpols.batch.console.domain.audit.mapper;

import java.time.OffsetDateTime;
import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiAuditLogEntity;
import io.github.pinpols.batch.console.domain.audit.query.ConsoleAiAuditLogQuery;
import io.github.pinpols.batch.console.domain.audit.view.ConsoleAiAuditDecisionCountView;

public interface ConsoleAiAuditLogMapper {

    String setTenantContext(@Param("tenantId") String tenantId);

    int insert(ConsoleAiAuditLogEntity entity);

    List<ConsoleAiAuditLogEntity> selectByQuery(ConsoleAiAuditLogQuery query);

    long countByQuery(ConsoleAiAuditLogQuery query);

    List<ConsoleAiAuditDecisionCountView> selectMonthlyDecisionCounts(
            @Param("tenantId") String tenantId,
            @Param("fromTime") OffsetDateTime fromTime,
            @Param("toTime") OffsetDateTime toTime);

    int deleteBefore(@Param("cutoff") OffsetDateTime cutoff);
}
