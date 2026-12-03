package io.github.pinpols.batch.orchestrator.infrastructure.lineage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.WorkflowRunStatus;
import io.github.pinpols.batch.common.http.OutboundAddressPolicy;
import io.github.pinpols.batch.common.http.OutboundHttpContent;
import io.github.pinpols.batch.common.http.OutboundHttpRequest;
import io.github.pinpols.batch.common.http.OutboundHttpResponse;
import io.github.pinpols.batch.common.http.OutboundHttpTransport;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.config.OpenLineageProperties;
import io.github.pinpols.batch.orchestrator.infrastructure.http.OrchestratorOutboundTransport;
import io.github.pinpols.batch.orchestrator.mapper.OpenLineageDatasetMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

/**
 * OpenLineage 血缘 emitter。在可靠 Kafka 消费者收到 workflow 终态事件后，同步 POST 一条 OpenLineage
 * RunEvent；仅 HTTP 2xx 才允许消费者提交 offset。
 *
 * <p><b>不引 openlineage-java 客户端</b>:SB4 + JDK 21 兼容性未验,且事件格式是文档化的 JSON,用 Jackson 生成 spec-compliant
 * payload，再交给平台统一出站 transport。后续要 facets / Marquez 深度集成再换官方 client。
 *
 * <p>runId 由 workflow_run id 确定性派生(name-based UUID),将来补 START 事件时与 COMPLETE 同 runId 成对。
 */
@Slf4j
@Component
public class OpenLineageEmitter {

    private static final String SCHEMA_URL = "https://openlineage.io/spec/2-0-2/OpenLineage.json#/$defs/RunEvent";
    private static final String METRIC = "openlineage.emit";

    private final OpenLineageProperties props;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final ObjectProvider<OpenLineageDatasetMapper> datasetMapperProvider;
    private final OutboundHttpTransport httpTransport;
    private final boolean enabled;

    public OpenLineageEmitter(
            OpenLineageProperties props,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<OpenLineageDatasetMapper> datasetMapperProvider,
            @OrchestratorOutboundTransport OutboundHttpTransport httpTransport) {
        this.props = props;
        this.meterRegistryProvider = meterRegistryProvider;
        this.datasetMapperProvider = datasetMapperProvider;
        this.httpTransport = httpTransport;
        if (props.isEnabled() && !props.getEndpoint().isBlank()) {
            this.enabled = true;
            log.info(
                    "OpenLineageEmitter enabled: endpoint={}, namespace={}", props.getEndpoint(), props.getNamespace());
        } else {
            this.enabled = false;
        }
    }

    /**
     * 可靠消费者使用的同步发送入口。只有端点返回 2xx 才正常返回；调用方据此提交 Kafka offset。
     *
     * @throws IllegalStateException 配置未就绪、HTTP 非 2xx 或传输失败
     */
    public void emitWorkflowTerminalReliably(WorkflowRunEntity run, String terminalStatus, Instant finishedAt) {
        boolean lineageEmissionIsUnavailable = !enabled || run == null || terminalStatus == null;
        if (lineageEmissionIsUnavailable) {
            throw new IllegalStateException("OpenLineage endpoint is not configured");
        }
        try {
            List<OpenLineageDatasetRow> inputDatasets = datasetsFor(run);
            Map<String, Object> runEvent = buildRunEvent(run, terminalStatus, finishedAt, inputDatasets);
            String body = JsonUtils.toJson(runEvent);
            String endpoint = props.getEndpoint();
            Duration connectTimeout = Duration.ofMillis(props.getConnectTimeoutMs());
            Duration requestTimeout = Duration.ofMillis(props.getRequestTimeoutMs());
            OutboundHttpContent httpContent = new OutboundHttpContent(body, "application/json; charset=utf-8");
            OutboundHttpRequest request = OutboundHttpRequest.post(
                    endpoint, Map.of(), httpContent, connectTimeout, requestTimeout, OutboundAddressPolicy.TRUSTED);
            OutboundHttpResponse response = httpTransport.execute(request);
            if (!response.isSuccessful()) {
                recordLineageMetric("http_error", terminalStatus);
                throw new IllegalStateException("OpenLineage endpoint returned HTTP " + response.statusCode());
            }
            recordLineageMetric("success", terminalStatus);
        } catch (IOException ex) {
            recordLineageMetric("error", terminalStatus);
            throw new IllegalStateException("OpenLineage delivery failed", ex);
        }
    }

    /** 构建 spec-compliant OpenLineage RunEvent(COMPLETE / FAIL)。 */
    Map<String, Object> buildRunEvent(WorkflowRunEntity run, String terminalStatus, Instant finishedAt) {
        return buildRunEvent(run, terminalStatus, finishedAt, List.of());
    }

    private Map<String, Object> buildRunNode(WorkflowRunEntity run, Instant finishedAt) {
        Map<String, Object> nominalTime = new LinkedHashMap<>();
        if (run.getStartedAt() != null) {
            Instant startedAt = run.getStartedAt();
            String nominalStartTime = startedAt.toString();
            nominalTime.put("nominalStartTime", nominalStartTime);
        }
        if (finishedAt != null) {
            String nominalEndTime = finishedAt.toString();
            nominalTime.put("nominalEndTime", nominalEndTime);
        }

        Map<String, Object> runFacets = new LinkedHashMap<>();
        if (!nominalTime.isEmpty()) {
            nominalTime.put("_producer", props.getProducer());
            nominalTime.put(
                    "_schemaURL",
                    "https://openlineage.io/spec/facets/1-0-0/NominalTimeRunFacet.json#/$defs/NominalTimeRunFacet");
            runFacets.put("nominalTime", nominalTime);
        }

        Map<String, Object> runNode = new LinkedHashMap<>();
        runNode.put("runId", deterministicRunId(run.getId()));
        if (!runFacets.isEmpty()) {
            runNode.put("facets", runFacets);
        }

        return runNode;
    }

    private Map<String, Object> buildJobNode(WorkflowRunEntity run) {
        Map<String, Object> jobFacets = new LinkedHashMap<>();
        Map<String, Object> docFacet = new LinkedHashMap<>();
        docFacet.put("_producer", props.getProducer());
        docFacet.put(
                "_schemaURL",
                "https://openlineage.io/spec/facets/1-0-0/DocumentationJobFacet.json#/$defs/DocumentationJobFacet");
        docFacet.put(
                "description",
                "workflow_run id="
                        + run.getId()
                        + " tenant="
                        + run.getTenantId()
                        + " bizDate="
                        + run.getBizDate()
                        + " traceId="
                        + run.getTraceId());
        jobFacets.put("documentation", docFacet);

        Map<String, Object> jobNode = new LinkedHashMap<>();
        jobNode.put("namespace", props.getNamespace());
        jobNode.put("name", jobName(run));
        jobNode.put("facets", jobFacets);

        return jobNode;
    }

    /** 构建 spec-compliant OpenLineage RunEvent(COMPLETE / FAIL)。 */
    Map<String, Object> buildRunEvent(
            WorkflowRunEntity run, String terminalStatus, Instant finishedAt, List<OpenLineageDatasetRow> datasets) {
        boolean success = WorkflowRunStatus.SUCCESS.code().equals(terminalStatus)
                || WorkflowRunStatus.SUCCESS_DRY_RUN.code().equals(terminalStatus);
        Instant eventTime = finishedAt != null ? finishedAt : Instant.now();

        Map<String, Object> runNode = buildRunNode(run, finishedAt);
        Map<String, Object> jobNode = buildJobNode(run);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventType", success ? "COMPLETE" : "FAIL");
        String eventTimeText = eventTime.toString();
        event.put("eventTime", eventTimeText);
        event.put("run", runNode);
        event.put("job", jobNode);
        List<Map<String, Object>> inputDatasets = buildDatasets(datasets, true);
        event.put("inputs", inputDatasets);
        List<Map<String, Object>> outputDatasets = buildDatasets(datasets, false);
        event.put("outputs", outputDatasets);
        event.put("producer", props.getProducer());
        event.put("schemaURL", SCHEMA_URL);
        return event;
    }

    private List<OpenLineageDatasetRow> datasetsFor(WorkflowRunEntity run) {
        OpenLineageDatasetMapper mapper = datasetMapperProvider.getIfAvailable();
        if (mapper == null || run == null || !EmptyValues.hasText(run.getTenantId())) {
            return List.of();
        }
        try {
            return mapper.selectWorkflowDatasets(run.getTenantId(), run.getRelatedJobInstanceId(), run.getTraceId());
        } catch (RuntimeException ex) {
            recordLineageMetric("dataset_error", run.getRunStatus());
            SwallowedExceptionLogger.warn(OpenLineageEmitter.class, "catch:datasetLookup", ex);
            return List.of();
        }
    }

    private List<Map<String, Object>> buildDatasets(List<OpenLineageDatasetRow> rows, boolean input) {
        if (EmptyValues.isEmpty(rows)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        LinkedHashSet<Long> seen = new LinkedHashSet<>();
        for (OpenLineageDatasetRow row : rows) {
            boolean fileLineageReferenceIsMissingOrDuplicate =
                    row == null || row.fileId() == null || seen.contains(row.fileId());
            if (fileLineageReferenceIsMissingOrDuplicate) {
                continue;
            }
            boolean isInput = "INPUT".equals(row.fileCategory());
            if (input != isInput) {
                continue;
            }
            seen.add(row.fileId());
            Map<String, Object> dataset = buildDataset(row);
            result.add(dataset);
        }
        return Collections.unmodifiableList(result);
    }

    private Map<String, Object> buildDataset(OpenLineageDatasetRow row) {
        Map<String, Object> dataset = new LinkedHashMap<>();
        dataset.put("namespace", datasetNamespace(row));
        dataset.put("name", datasetName(row));
        dataset.put("facets", Map.of("bfsFile", bfsFileFacet(row)));
        return dataset;
    }

    private String datasetNamespace(OpenLineageDatasetRow row) {
        String storageType =
                EmptyValues.hasText(row.storageType()) ? row.storageType().toLowerCase(Locale.ROOT) : "file";
        if (EmptyValues.hasText(row.storageBucket())) {
            return storageType + "://" + row.storageBucket();
        }
        String tenantId = EmptyValues.hasText(row.tenantId()) ? row.tenantId() : "unknown";
        return props.getNamespace() + "/tenant/" + tenantId + "/" + storageType;
    }

    private String datasetName(OpenLineageDatasetRow row) {
        if (EmptyValues.hasText(row.storagePath())) {
            return row.storagePath();
        }
        if (EmptyValues.hasText(row.fileName())) {
            return row.fileName();
        }
        return "file_record:" + row.fileId();
    }

    private Map<String, Object> bfsFileFacet(OpenLineageDatasetRow row) {
        Map<String, Object> facet = new LinkedHashMap<>();
        facet.put("_producer", props.getProducer());
        facet.put(
                "_schemaURL",
                "https://github.com/pinpols/file-batch-system/openlineage/facets/BfsFileDatasetFacet.json");
        facet.put("fileId", row.fileId());
        facet.put("tenantId", row.tenantId());
        facet.put("fileCategory", row.fileCategory());
        facet.put("fileFormatType", row.fileFormatType());
        facet.put("fileStatus", row.fileStatus());
        facet.put("fileSizeBytes", row.fileSizeBytes() == null ? 0L : row.fileSizeBytes());
        facet.put("checksumType", row.checksumType());
        facet.put("checksumValue", row.checksumValue());
        facet.put("traceId", row.traceId());
        return facet;
    }

    private String jobName(WorkflowRunEntity run) {
        String tenant = run.getTenantId() == null ? "unknown" : run.getTenantId();
        return "workflow." + tenant + ".def" + run.getWorkflowDefinitionId();
    }

    static String deterministicRunId(Long workflowRunId) {
        String runIdSeed = "file-batch-system:workflow-run:" + workflowRunId;
        byte[] runIdSeedBytes = runIdSeed.getBytes(StandardCharsets.UTF_8);
        UUID deterministicRunId = UUID.nameUUIDFromBytes(runIdSeedBytes);
        return deterministicRunId.toString();
    }

    private void recordLineageMetric(String outcome, String terminalStatus) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        Counter.builder(METRIC)
                .tags(Tags.of("outcome", outcome, "status", terminalStatus))
                .register(registry)
                .increment();
    }
}
