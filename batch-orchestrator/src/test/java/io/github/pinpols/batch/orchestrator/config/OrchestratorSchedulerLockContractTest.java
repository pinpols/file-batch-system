package io.github.pinpols.batch.orchestrator.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import org.springframework.scheduling.annotation.Scheduled;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * ARCH-20261113-04：守卫 Orchestrator 所有 {@link Scheduled} 定时任务必须声明 {@link SchedulerLock} 分布式锁，
 * 防止多副本部署下新增未加锁定时扫描引发并发冲突或重复触发。
 *
 * <p>仅明确按设计需每副本本地独立执行的循环允许登记在 {@link #PER_INSTANCE_LOCAL_LOOPS}；
 * {@code OutboxPollScheduler} 采用独立线程池与编程式 {@code LockingTaskExecutor}，不走 {@link Scheduled}。
 */
@DisplayName("Orchestrator 定时任务分布式锁守护: @Scheduled 必须声明 @SchedulerLock 或登记每副本本地循环")
class OrchestratorSchedulerLockContractTest {

    private static final String ORCHESTRATOR_BASE_PACKAGE = "io.github.pinpols.batch.orchestrator";

    /** 按设计必须在每个副本独立执行的本地循环（禁止加全局分布式锁）。 */
    private static final Set<String> PER_INSTANCE_LOCAL_LOOPS = Set.of(
            "OrchestratorConfigInvalidationSubscriber#reconcileRevisionGap", "RedisShardAssignmentProvider#heartbeat");

    @Test
    @DisplayName("所有 Orchestrator @Scheduled 方法必须具备 @SchedulerLock 或属于已登记的每副本本地循环")
    void shouldRequireSchedulerLockOnAllClusterScheduledMethods() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*")));

        int lockedCount = 0;
        Map<String, String> unlocked = new TreeMap<>();
        Set<String> matchedLocalLoops = new TreeSet<>();

        for (BeanDefinition candidate : scanner.findCandidateComponents(ORCHESTRATOR_BASE_PACKAGE)) {
            String className = candidate.getBeanClassName();
            if (className == null || className.endsWith("Test") || className.contains("$")) {
                continue;
            }
            Class<?> type =
                    Class.forName(className, false, OrchestratorSchedulerLockContractTest.class.getClassLoader());
            for (Method method : type.getDeclaredMethods()) {
                if (!AnnotatedElementUtils.hasAnnotation(method, Scheduled.class)) {
                    continue;
                }
                String methodKey = type.getSimpleName() + "#" + method.getName();
                if (AnnotatedElementUtils.hasAnnotation(method, SchedulerLock.class)) {
                    lockedCount++;
                    continue;
                }
                if (PER_INSTANCE_LOCAL_LOOPS.contains(methodKey)) {
                    matchedLocalLoops.add(methodKey);
                } else {
                    unlocked.put(methodKey, type.getName());
                }
            }
        }

        assertThat(lockedCount)
                .as("已声明 @SchedulerLock 的 Orchestrator @Scheduled 任务数不得退化")
                .isGreaterThanOrEqualTo(45);
        assertThat(unlocked)
                .as("发现未声明 @SchedulerLock 且未登记为每副本本地循环的 @Scheduled 方法")
                .isEmpty();
        assertThat(matchedLocalLoops)
                .as("PER_INSTANCE_LOCAL_LOOPS 中存在已失效条目，请同步清理")
                .containsExactlyInAnyOrderElementsOf(PER_INSTANCE_LOCAL_LOOPS);
    }
}
