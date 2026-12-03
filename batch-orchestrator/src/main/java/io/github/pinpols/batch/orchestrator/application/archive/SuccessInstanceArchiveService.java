package io.github.pinpols.batch.orchestrator.application.archive;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.config.SuccessInstanceArchiveProperties;
import io.github.pinpols.batch.orchestrator.domain.view.ArchiveIntegrityCandidateSummary;
import io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper;

/**
 * P3-3 archive 系列：终态 job_instance 运行树归档业务层。
 *
 * <p>本类在同一事务复制冷表并按依赖清理热表。独立清理脚本不复制冷表，不能视为相同操作。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SuccessInstanceArchiveService {

    private final SuccessInstanceArchiveMapper archiveMapper;
    private final SuccessInstanceArchiveProperties properties;
    private final ArchiveIntegrityAlertService integrityAlertService;

    /** 单次归档：选 batchSize 个 instance id，级联删所有依赖。 */
    @Transactional
    public ArchiveBatchResult archiveOnce() {
        if (!properties.isEnabled()) {
            return ArchiveBatchResult.disabled();
        }
        archiveMapper.disableJitForCurrentTransaction();
        Instant cutoff = retentionCutoff();
        reportIntegrityIssues(cutoff);
        return archiveBatch(cutoff);
    }

    /** 执行调度轮级别的全量引用诊断；后续归档批次不重复扫描积压。 */
    @Transactional(readOnly = true)
    public void reportIntegrityIssues() {
        if (!properties.isEnabled()) {
            return;
        }
        archiveMapper.disableJitForCurrentTransaction();
        reportIntegrityIssues(retentionCutoff());
    }

    /** 单个有界归档批次，不重复运行调度轮级别的全量引用诊断。 */
    @Transactional
    public ArchiveBatchResult archiveNextBatch() {
        if (!properties.isEnabled()) {
            return ArchiveBatchResult.disabled();
        }
        archiveMapper.disableJitForCurrentTransaction();
        Instant cutoff = retentionCutoff();
        return archiveBatch(cutoff);
    }

    private Instant retentionCutoff() {
        int retention = Math.max(1, properties.getRetentionDays());
        return BatchDateTimeSupport.utcNow().minus(Duration.ofDays(retention));
    }

    private void reportIntegrityIssues(Instant cutoff) {
        List<ArchiveIntegrityCandidateSummary> integrityIssues =
                archiveMapper.selectInvalidArchiveReferenceSummaries(cutoff);
        if (!EmptyValues.isEmpty(Objects.requireNonNull(integrityIssues))) {
            integrityAlertService.emitSuccessInstanceArchiveIssues(cutoff, integrityIssues);
        }
    }

    private ArchiveBatchResult archiveBatch(Instant cutoff) {
        int retention = Math.max(1, properties.getRetentionDays());
        int batchSize = Math.max(1, properties.getBatchSize());
        List<Long> ids = archiveMapper.selectArchivableInstanceIds(cutoff, batchSize);
        if (ids.isEmpty()) {
            return ArchiveBatchResult.empty(cutoff);
        }
        List<Long> pipelineIds = archiveMapper.selectPipelineInstanceIdsForUpdate(ids);
        archiveMapper.lockRuntimeTreeRows(ids);
        ArchivedRuntimeTree archived = copyRuntimeTree(ids, pipelineIds);
        DeletedRuntimeTree deleted = removeArchivedRuntimeTree(ids, pipelineIds);
        reportRuntimeTreeArchive(cutoff, retention, archived, deleted);
        return new ArchiveBatchResult(true, cutoff, ids.size(), (int) deleted.instances());
    }

    private ArchivedRuntimeTree copyRuntimeTree(List<Long> ids, List<Long> pipelineIds) {
        // 先复制到冷表；任一步失败都会回滚事务，避免只删热表丢历史。
        archiveMapper.selectDataQualityCheckIdsForUpdate(ids);
        long archivedQualityChecks = archiveMapper.archiveDataQualityChecksByInstanceIds(ids);
        if (archiveMapper.countDataQualityCheckArchiveMismatches(ids) > 0) {
            throw new IllegalStateException("Data quality check archive copy verification failed; hot data retained");
        }
        long archivedInstances = archiveMapper.archiveJobInstancesByIds(ids);
        if (archiveMapper.countJobInstanceArchiveMismatches(ids) > 0) {
            throw new IllegalStateException("Job instance archive copy verification failed; hot data retained");
        }
        long archivedPartitions = archiveMapper.archiveJobPartitionsByInstanceIds(ids);
        long archivedJobTasks = archiveMapper.archiveJobTasksByInstanceIds(ids);
        if (archiveMapper.countJobTaskArchiveMismatches(ids) > 0) {
            throw new IllegalStateException("Job task archive copy verification failed; hot data retained");
        }
        long archivedStepInstances = archiveMapper.archiveJobStepInstancesByInstanceIds(ids);
        long archivedPipelineInstances = archiveMapper.archivePipelineInstancesByInstanceIds(ids);
        long archivedPipelineProgress = archivePipelineCheckpoints(pipelineIds);
        long archivedPipelineStepRuns = archiveMapper.archivePipelineStepRunsByInstanceIds(ids);
        long archivedFileRecords = archiveMapper.archiveFileRecordsByInstanceIds(ids);
        long archivedFileDispatchRecords = archiveMapper.archiveFileDispatchRecordsByInstanceIds(ids);
        long archivedWorkflowRuns = archiveMapper.archiveWorkflowRunsByInstanceIds(ids);
        long archivedWorkflowNodeRuns = archiveMapper.archiveWorkflowNodeRunsByInstanceIds(ids);
        long archivedExecutionLogs = archiveMapper.archiveJobExecutionLogsByInstanceIds(ids);
        long archivedCompensations = archiveMapper.archiveCompensationCommandsByInstanceIds(ids);
        if (archiveMapper.countRuntimeTreeArchiveMismatches(ids) > 0) {
            throw new IllegalStateException("Runtime tree archive copy verification failed; hot data retained");
        }
        return new ArchivedRuntimeTree(
                archivedQualityChecks,
                archivedInstances,
                archivedPartitions,
                archivedJobTasks,
                archivedStepInstances,
                archivedPipelineInstances,
                archivedPipelineProgress,
                archivedPipelineStepRuns,
                archivedFileRecords,
                archivedFileDispatchRecords,
                archivedWorkflowRuns,
                archivedWorkflowNodeRuns,
                archivedExecutionLogs,
                archivedCompensations);
    }

    private DeletedRuntimeTree removeArchivedRuntimeTree(List<Long> ids, List<Long> pipelineIds) {
        // 归档后清除热表运行树及其告警幂等 claim，避免 claim 脱离源实例长期增长。
        // 级联清理顺序按当前外键依赖安排，与独立清理脚本的执行范围不同。
        // FK 依赖：job_execution_log.job_partition_id 在 V119 之前没有 ON DELETE CASCADE，必须在
        // deleteJobPartitionsByInstanceIds 之前删完执行日志，否则 partition 删除会被 FK 阻塞。
        long qualityChecks = archiveMapper.deleteDataQualityChecksByInstanceIds(ids);
        long stepInstances = archiveMapper.deleteJobStepInstancesByInstanceIds(ids);
        long jobTasks = archiveMapper.deleteJobTasksByInstanceIds(ids);
        if (!EmptyValues.isEmpty(Objects.requireNonNull(pipelineIds))) {
            archiveMapper.deletePipelineProgressByPipelineIds(pipelineIds);
        }
        long pipelineStepRuns = archiveMapper.deletePipelineStepRunsByInstanceIds(ids);
        archiveMapper.nullifyPipelineInstanceFileIdByInstanceIds(ids);
        long fileDispatchRecords = archiveMapper.deleteFileDispatchRecordsByInstanceIds(ids);
        long pipelineInstances = archiveMapper.deletePipelineInstancesByInstanceIds(ids);
        long executionLogs = archiveMapper.deleteJobExecutionLogsByInstanceIds(ids);
        long partitions = archiveMapper.deleteJobPartitionsByInstanceIds(ids);
        long workflowNodeRuns = archiveMapper.deleteWorkflowNodeRunsByInstanceIds(ids);
        long workflowRuns = archiveMapper.deleteWorkflowRunsByInstanceIds(ids);
        long compensations = archiveMapper.deleteCompensationCommandsByInstanceIds(ids);
        long monitoringClaims = archiveMapper.deleteJobMonitoringAlertClaimsByInstanceIds(ids);
        archiveMapper.nullifyParentInstanceIdByParentIds(ids);
        long instances = archiveMapper.deleteJobInstancesByIds(ids);
        return new DeletedRuntimeTree(
                qualityChecks,
                stepInstances,
                jobTasks,
                pipelineStepRuns,
                fileDispatchRecords,
                pipelineInstances,
                executionLogs,
                partitions,
                workflowNodeRuns,
                workflowRuns,
                compensations,
                monitoringClaims,
                instances);
    }

    private void reportRuntimeTreeArchive(
            Instant cutoff, int retention, ArchivedRuntimeTree archived, DeletedRuntimeTree deleted) {
        log.info(
                "success-instance archive tick: cutoff={}, retention={}d, archivedInstances={},"
                        + " archivedPartitions={}, archivedStepInstances={}, archivedJobTasks={},"
                        + " archivedPipelineInstances={}, archivedPipelineProgress={}, archivedPipelineStepRuns={}, archivedFileRecords={},"
                        + " archivedFileDispatch={}, archivedWorkflowRuns={}, archivedWorkflowNodeRuns={},"
                        + " archivedExecutionLogs={}, archivedCompensations={}, instances={}, partitions={},"
                        + " stepInstances={}, jobTasks={}, pipelineInstances={}, pipelineStepRuns={},"
                        + " fileDispatch={}, workflowRuns={}, workflowNodeRuns={}, executionLogs={},"
                        + " compensations={}, monitoringClaims={}, archivedQualityChecks={}, qualityChecks={}",
                cutoff,
                retention,
                archived.archivedInstances(),
                archived.archivedPartitions(),
                archived.archivedStepInstances(),
                archived.archivedJobTasks(),
                archived.archivedPipelineInstances(),
                archived.archivedPipelineProgress(),
                archived.archivedPipelineStepRuns(),
                archived.archivedFileRecords(),
                archived.archivedFileDispatchRecords(),
                archived.archivedWorkflowRuns(),
                archived.archivedWorkflowNodeRuns(),
                archived.archivedExecutionLogs(),
                archived.archivedCompensations(),
                deleted.instances(),
                deleted.partitions(),
                deleted.stepInstances(),
                deleted.jobTasks(),
                deleted.pipelineInstances(),
                deleted.pipelineStepRuns(),
                deleted.fileDispatchRecords(),
                deleted.workflowRuns(),
                deleted.workflowNodeRuns(),
                deleted.executionLogs(),
                deleted.compensations(),
                deleted.monitoringClaims(),
                archived.archivedQualityChecks(),
                deleted.qualityChecks());
    }

    private record ArchivedRuntimeTree(
            long archivedQualityChecks,
            long archivedInstances,
            long archivedPartitions,
            long archivedJobTasks,
            long archivedStepInstances,
            long archivedPipelineInstances,
            long archivedPipelineProgress,
            long archivedPipelineStepRuns,
            long archivedFileRecords,
            long archivedFileDispatchRecords,
            long archivedWorkflowRuns,
            long archivedWorkflowNodeRuns,
            long archivedExecutionLogs,
            long archivedCompensations) {}

    private record DeletedRuntimeTree(
            long qualityChecks,
            long stepInstances,
            long jobTasks,
            long pipelineStepRuns,
            long fileDispatchRecords,
            long pipelineInstances,
            long executionLogs,
            long partitions,
            long workflowNodeRuns,
            long workflowRuns,
            long compensations,
            long monitoringClaims,
            long instances) {}

    private int archivePipelineCheckpoints(List<Long> pipelineIds) {
        if (EmptyValues.isEmpty(Objects.requireNonNull(pipelineIds))) {
            return 0;
        }
        archiveMapper.selectPipelineProgressIdsForUpdate(pipelineIds);
        int archived = archiveMapper.archivePipelineProgressByPipelineIds(pipelineIds);
        if (archiveMapper.countPipelineCheckpointArchiveMismatches(pipelineIds) > 0) {
            throw new IllegalStateException("Pipeline checkpoint archive copy verification failed; hot data retained");
        }
        return archived;
    }

    public record ArchiveBatchResult(boolean executed, Instant cutoff, int candidates, int instancesDeleted) {

        public static ArchiveBatchResult disabled() {
            return new ArchiveBatchResult(false, null, 0, 0);
        }

        public static ArchiveBatchResult empty(Instant cutoff) {
            return new ArchiveBatchResult(true, cutoff, 0, 0);
        }

        public boolean hasMore(int batchSize) {
            return executed && candidates >= batchSize;
        }
    }
}
