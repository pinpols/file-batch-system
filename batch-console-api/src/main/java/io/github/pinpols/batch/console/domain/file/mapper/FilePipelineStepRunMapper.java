package io.github.pinpols.batch.console.domain.file.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.file.query.FilePipelineStepRunQuery;
import io.github.pinpols.batch.console.domain.file.view.FilePipelineExecutionView;
import io.github.pinpols.batch.console.domain.file.view.FilePipelineInfoBatchView;
import io.github.pinpols.batch.console.domain.file.view.FilePipelineInfoView;
import io.github.pinpols.batch.console.domain.file.view.FilePipelineProgressStepView;
import io.github.pinpols.batch.console.domain.file.view.FilePipelineStepRunQueryView;

public interface FilePipelineStepRunMapper {
    String setTenantContext(@Param("tenantId") String tenantId);

    FilePipelineExecutionView selectExecution(
            @Param("tenantId") String tenantId, @Param("pipelineInstanceId") Long pipelineInstanceId);

    List<FilePipelineExecutionView> selectExecutionsByIds(
            @Param("tenantId") String tenantId, @Param("pipelineInstanceIds") List<Long> pipelineInstanceIds);

    List<FilePipelineProgressStepView> selectLatestProgressByPipelineInstance(
            @Param("tenantId") String tenantId, @Param("pipelineInstanceId") Long pipelineInstanceId);

    List<FilePipelineProgressStepView> selectLatestProgressByPipelineInstances(
            @Param("tenantId") String tenantId, @Param("pipelineInstanceIds") List<Long> pipelineInstanceIds);

    String selectTenantIdByPipelineInstanceId(@Param("pipelineInstanceId") Long pipelineInstanceId);

    List<FilePipelineStepRunQueryView> selectByQuery(FilePipelineStepRunQuery query);

    long countByQuery(FilePipelineStepRunQuery query);

    List<FilePipelineProgressStepView> selectProgressByPipelineInstance(
            @Param("tenantId") String tenantId, @Param("pipelineInstanceId") Long pipelineInstanceId);

    /** 返回流水线关联的文件信息；文件记录不存在时，文件名为 null。 */
    FilePipelineInfoView selectFileInfoByPipelineInstance(
            @Param("tenantId") String tenantId, @Param("pipelineInstanceId") Long pipelineInstanceId);

    List<FilePipelineInfoBatchView> selectFileInfosByPipelineInstances(
            @Param("tenantId") String tenantId, @Param("pipelineInstanceIds") List<Long> pipelineInstanceIds);
}
