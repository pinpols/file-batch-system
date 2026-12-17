package io.github.pinpols.batch.console.domain.governance.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.governance.entity.DeadLetterTaskEntity;
import io.github.pinpols.batch.console.domain.governance.query.DeadLetterTaskQuery;

public interface DeadLetterTaskMapper {

    List<DeadLetterTaskEntity> selectByQuery(DeadLetterTaskQuery query);

    long countByQuery(DeadLetterTaskQuery query);

    DeadLetterTaskEntity selectById(@Param("tenantId") String tenantId, @Param("id") Long id);
}
