package io.github.pinpols.batch.console.domain.file.view;

/** 批量查询流水线关联的文件信息投影（携带 pipelineInstanceId 供内存关联）。 */
public record FilePipelineInfoBatchView(Long pipelineInstanceId, Long fileId, String fileName) {
    public FilePipelineInfoView toInfoView() {
        return new FilePipelineInfoView(fileId, fileName);
    }
}
