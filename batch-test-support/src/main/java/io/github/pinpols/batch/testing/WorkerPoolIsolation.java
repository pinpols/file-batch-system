package io.github.pinpols.batch.testing;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import javax.sql.DataSource;

/**
 * 同一测试上下文里后启动的 Worker，会和已强杀进程留下的 ONLINE 注册行一起参加选路。
 * 选择器按当前负载优先，空闲残留池会把派发钉到自己的直达 topic。目标池上线后，把同组其他 ONLINE 池标为 OFFLINE。
 */
public final class WorkerPoolIsolation {

    private static final String OFFLINE_OTHER_ONLINE_POOLS = """
            update batch.worker_registry set status = 'OFFLINE'
            where tenant_id = ? and worker_group = ? and status = 'ONLINE'
              and coalesce(worker_pool_code, worker_code) <> ?
            """;

    private WorkerPoolIsolation() {}

    /** 把同组里除目标池以外仍为 ONLINE 的注册标为 OFFLINE，并返回更新行数。 */
    public static int offlineOtherOnlinePools(
            DataSource dataSource, String tenantId, String workerGroup, String workerPoolCode) {
        if (dataSource == null) {
            throw new IllegalStateException("worker pool isolation requires a platform DataSource");
        }
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(OFFLINE_OTHER_ONLINE_POOLS)) {
            statement.setString(1, tenantId);
            statement.setString(2, workerGroup);
            statement.setString(3, workerPoolCode);
            int updated = statement.executeUpdate();
            // 调用方若尚在事务中，提交后选择器的下一次读取才能看到 OFFLINE。
            if (!connection.getAutoCommit()) {
                connection.commit();
            }
            return updated;
        } catch (SQLException exception) {
            throw new IllegalStateException("failed to isolate worker pool " + workerPoolCode, exception);
        }
    }
}
