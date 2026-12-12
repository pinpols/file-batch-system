package io.github.pinpols.batch.worker.processes.cleanup;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.worker.core.infrastructure.WorkerStartupAuditContributor;
import io.github.pinpols.batch.worker.processes.mapper.platform.ProcessInvocationFenceMapper;

/** PROCESS worker 启动时输出 staging 孤儿风险快照。 */
@Component
@RequiredArgsConstructor
@SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection") // Mapper 由应用启动类的业务库 @MapperScan 注册。
public class ProcessStagingStartupAuditContributor implements WorkerStartupAuditContributor {

    private final ProcessInvocationFenceMapper platformMapper;
    private final ProcessStagingBusinessCleanupService businessCleanup;
    private final ProcessStagingGenerationCleanupFence cleanupFence;
    private final ProcessStagingCleanupProperties properties;

    @Override
    public String name() {
        return "process-staging";
    }

    @Override
    public WorkerStartupAuditResult audit() {
        Map<String, Object> details = new LinkedHashMap<>();
        int retentionHours = Math.max(1, properties.getRetentionHours());
        int reportedBatchSize = Math.max(ProcessStagingOrphanCleaner.MIN_BATCH_SIZE, properties.getBatchSize());
        details.put("cleanupEnabled", properties.isEnabled());
        details.put("partitionMaintenanceEnabled", properties.isPartitionMaintenanceEnabled());
        details.put("deletionEnabled", properties.isDeletionEnabled());
        details.put("retentionHours", retentionHours);
        details.put("batchSize", reportedBatchSize);
        int cleanupBatchSize = Math.max(ProcessStagingOrphanCleaner.MIN_BATCH_SIZE, properties.getBatchSize());
        StaleGenerationScan scan = scanStaleGenerations(retentionHours, cleanupBatchSize);
        details.put("candidateGenerationsPastRetention", scan.candidates());
        details.put("scannedGenerations", scan.scanned());
        details.put("generationScanTruncated", scan.truncated());
        details.put("oldestAgeSeconds", scan.oldestAgeSeconds());
        details.put("orphanRowsPastRetention", scan.orphanRows());
        boolean healthy = (scan.orphanRows() == 0 && !scan.truncated())
                || (properties.isEnabled() && properties.isDeletionEnabled());
        return healthy ? WorkerStartupAuditResult.healthy(details) : WorkerStartupAuditResult.unhealthy(details);
    }

    private StaleGenerationScan scanStaleGenerations(int retentionHours, int cleanupBatchSize) {
        long orphanRows = 0;
        long candidateGenerations = 0;
        long scannedGenerations = 0;
        long oldestAgeSeconds = 0;
        boolean scanTruncated = false;
        for (String tenantId : platformMapper.listCleanupTenants()) {
            long tenantCandidates = businessCleanup.countExpiredGenerations(tenantId, retentionHours);
            candidateGenerations += tenantCandidates;
            List<ProcessStagingGenerationCandidate> candidates =
                    businessCleanup.listExpired(tenantId, retentionHours, cleanupBatchSize, 0);
            scanTruncated |= tenantCandidates > candidates.size();
            for (ProcessStagingGenerationCandidate candidate : candidates) {
                ProcessStagingGenerationObservation observation =
                        cleanupFence.observeIfStale(candidate, retentionHours);
                orphanRows += observation.overdueRows();
                scannedGenerations++;
                if (observation.oldestRowAt() != null) {
                    long currentEpochMillis = BatchDateTimeSupport.utcEpochMillis();
                    long oldestRowEpochMillis = observation.oldestRowAt().toEpochMilli();
                    long ageSeconds = Math.max(0, (currentEpochMillis - oldestRowEpochMillis) / 1000);
                    oldestAgeSeconds = Math.max(oldestAgeSeconds, ageSeconds);
                }
            }
        }
        return new StaleGenerationScan(
                candidateGenerations, scannedGenerations, scanTruncated, oldestAgeSeconds, orphanRows);
    }

    private record StaleGenerationScan(
            long candidates, long scanned, boolean truncated, long oldestAgeSeconds, long orphanRows) {}
}
