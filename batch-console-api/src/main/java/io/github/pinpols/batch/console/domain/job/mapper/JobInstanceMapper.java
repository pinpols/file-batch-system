package io.github.pinpols.batch.console.domain.job.mapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.job.entity.JobInstanceEntity;
import io.github.pinpols.batch.console.domain.job.query.JobInstanceQuery;

public interface JobInstanceMapper {

    List<JobInstanceEntity> selectByQuery(JobInstanceQuery query);

    JobInstanceEntity selectById(@Param("tenantId") String tenantId, @Param("id") Long id);

    long countByQuery(JobInstanceQuery query);

    long countByStatuses(@Param("tenantId") String tenantId, @Param("statuses") List<String> statuses);

    long countByStatusesOnBizDate(
            @Param("tenantId") String tenantId,
            @Param("bizDate") LocalDate bizDate,
            @Param("statuses") List<String> statuses);

    long countSucceededPendingEffectiveOnBizDate(
            @Param("tenantId") String tenantId, @Param("bizDate") LocalDate bizDate);

    long countCompletedEffectiveOnBizDate(@Param("tenantId") String tenantId, @Param("bizDate") LocalDate bizDate);

    Double selectRecentAvgDurationSeconds(@Param("tenantId") String tenantId, @Param("since") Instant since);

    long countSlaBreaches(@Param("tenantId") String tenantId, @Param("activeStatuses") List<String> activeStatuses);

    List<JobInstanceEntity> selectByInstanceNos(
            @Param("tenantId") String tenantId, @Param("instanceNos") List<String> instanceNos);

    boolean existsNewerAttempt(
            @Param("tenantId") String tenantId,
            @Param("instanceId") Long instanceId,
            @Param("dedupKey") String dedupKey,
            @Param("runAttempt") Integer runAttempt);
}
