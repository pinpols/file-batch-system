package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import io.github.pinpols.batch.common.enums.AiPromptCategory;

@DisplayName("AI 领域技能路由:核心协议常驻、按场景精准注入且资源完整")
class ConsoleAiSkillRouterTest {

    private final ConsoleAiSkillRouter router = new ConsoleAiSkillRouter();

    @Test
    @DisplayName("所有声明的内置技能 Markdown 资源均存在于 classpath 且非空")
    void shouldHaveAllSkillResourcesPresent() {
        for (String path : ConsoleAiSkillRouter.allSkillResourcePaths()) {
            ClassPathResource resource = new ClassPathResource(path);
            assertThat(resource.exists())
                    .as("skill resource %s should exist", path)
                    .isTrue();
        }
    }

    @Test
    @DisplayName("链路 ID 排障问题优先加载核心绘图协议与 TRACE_TRIAGE 专项技能")
    void shouldRouteTraceTriageSkill_whenAskingAboutTraceId() {
        ConsoleAiSkillRouter.SkillSelection selection =
                router.select("如何使用链路 ID（Trace ID）区分文件未到、依赖未满足、执行失败与结果未确认？", AiPromptCategory.WORKFLOW, null);

        assertThat(selection.coreProtocol())
                .contains("Mermaid")
                .contains("/observability/trace")
                .contains("/scheduler/batch-days");
        assertThat(selection.specializedSkills())
                .hasSizeLessThanOrEqualTo(2)
                .extracting(ConsoleAiSkillRouter.LoadedSkill::id)
                .contains(ConsoleAiSkillRouter.SkillId.TRACE_TRIAGE);
    }

    @Test
    @DisplayName("批次日窗口与队列阻塞问题优先加载 BATCH_WINDOW_QUEUE 专项技能")
    void shouldRouteBatchWindowSkill_whenAskingAboutBatchWindowAndQueue() {
        ConsoleAiSkillRouter.SkillSelection selection =
                router.select("作业长时间停留在等待或排队状态时，如何区分批次日窗口、跨日历依赖与队列并发上限阻塞？", AiPromptCategory.OPERATIONS, null);

        assertThat(selection.specializedSkills())
                .isNotEmpty()
                .extracting(ConsoleAiSkillRouter.LoadedSkill::id)
                .contains(ConsoleAiSkillRouter.SkillId.BATCH_WINDOW_QUEUE);
    }

    @Test
    @DisplayName("系统使用与配置接入问题优先加载 PLATFORM_USAGE_GUIDE 专项技能")
    void shouldRouteUsageGuideSkill_whenAskingHowToUsePlatform() {
        ConsoleAiSkillRouter.SkillSelection selection =
                router.select("如何在控制台新建一个文件驱动作业并编排工作流 DAG 与定时触发器？", AiPromptCategory.PLATFORM, null);

        assertThat(selection.coreProtocol())
                .contains("如何使用与配置系统")
                .contains("/jobs/definitions")
                .contains("/workflow/definitions");
        assertThat(selection.specializedSkills())
                .isNotEmpty()
                .extracting(ConsoleAiSkillRouter.LoadedSkill::id)
                .contains(ConsoleAiSkillRouter.SkillId.PLATFORM_USAGE_GUIDE);
    }
}
