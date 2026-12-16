package io.github.pinpols.batch.console.domain.audit.mapper;

import java.time.OffsetDateTime;
import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiDiagnosisFeedbackEntity;
import io.github.pinpols.batch.console.domain.audit.view.ConsoleAiDiagnosisFeedbackReasonStatView;
import io.github.pinpols.batch.console.domain.audit.view.ConsoleAiDiagnosisFeedbackScenarioStatView;

/** Console AI 诊断反馈表 MyBatis Mapper（受租户 RLS 隔离）。 */
public interface ConsoleAiDiagnosisFeedbackMapper {

    String setTenantContext(@Param("tenantId") String tenantId);

    int upsert(ConsoleAiDiagnosisFeedbackEntity entity);

    List<ConsoleAiDiagnosisFeedbackScenarioStatView> selectScenarioStats(
            @Param("tenantId") String tenantId,
            @Param("fromTime") OffsetDateTime fromTime,
            @Param("toTime") OffsetDateTime toTime);

    List<ConsoleAiDiagnosisFeedbackReasonStatView> selectReasonStats(
            @Param("tenantId") String tenantId,
            @Param("fromTime") OffsetDateTime fromTime,
            @Param("toTime") OffsetDateTime toTime);
}
