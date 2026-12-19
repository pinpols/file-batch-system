package io.github.pinpols.batch.console.domain.job.mapper;

import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.job.query.BatchDayQuery;
import io.github.pinpols.batch.console.domain.job.view.BatchDayJobSummaryView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayScheduledOccurrenceFireView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayScheduledOccurrenceView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayView;
import io.github.pinpols.batch.console.domain.job.view.OpenBatchDayWindowView;

public interface BatchDayMapper {

    String setTenantContext(@Param("tenantId") String tenantId);

    List<BatchDayView> selectByQuery(BatchDayQuery parameters);

    long countByQuery(
            @Param("tenantId") String tenantId,
            @Param("calendarCode") String calendarCode,
            @Param("fromBizDate") LocalDate fromBizDate,
            @Param("toBizDate") LocalDate toBizDate);

    BatchDayView selectWindow(
            @Param("tenantId") String tenantId,
            @Param("calendarCode") String calendarCode,
            @Param("bizDate") LocalDate bizDate);

    List<BatchDayScheduledOccurrenceView> selectScheduledOccurrences(
            @Param("tenantId") String tenantId,
            @Param("calendarCode") String calendarCode,
            @Param("bizDate") LocalDate bizDate);

    List<BatchDayScheduledOccurrenceFireView> selectScheduledOccurrenceFires(
            @Param("tenantId") String tenantId,
            @Param("calendarCode") String calendarCode,
            @Param("bizDate") LocalDate bizDate);

    List<BatchDayJobSummaryView> selectJobSummaries(
            @Param("tenantId") String tenantId,
            @Param("calendarCode") String calendarCode,
            @Param("bizDate") LocalDate bizDate);

    List<String> selectFailedJobCodes(
            @Param("tenantId") String tenantId,
            @Param("calendarCode") String calendarCode,
            @Param("bizDate") LocalDate bizDate);

    OpenBatchDayWindowView selectLatestOpenWindow(@Param("tenantId") String tenantId);

    long countOpenBatchDays(@Param("tenantId") String tenantId);

    long countUninstantiatedScheduledOccurrences(
            @Param("tenantId") String tenantId, @Param("bizDate") LocalDate bizDate);
}
