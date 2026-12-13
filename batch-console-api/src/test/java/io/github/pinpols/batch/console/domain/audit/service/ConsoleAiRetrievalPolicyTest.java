package io.github.pinpols.batch.console.domain.audit.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AI 检索路由与预算裁剪策略:场景跳过、整轮输入预算与工具输出封顶")
class ConsoleAiRetrievalPolicyTest {

    @Test
    @DisplayName("寒暄与极短确认追问直接跳过知识检索")
    void shouldSkipRetrieval_whenPromptIsShortSmallTalkOrBlank() {
        List<String> prompts = List.of("", "   ", "你好", "谢谢", "好的收到", "明白了", "ok", "thanks");
        for (String prompt : prompts) {
            ConsoleAiRetrievalPolicy.RetrievalDecision decision = ConsoleAiRetrievalPolicy.decide(prompt, false);
            assertThat(decision.shouldRetrieve()).as("prompt=%s", prompt).isFalse();
        }
        assertThat(ConsoleAiRetrievalPolicy.decide("你好", false).reason())
                .isEqualTo(ConsoleAiRetrievalPolicy.SKIP_SHORT_SMALL_TALK);
        assertThat(ConsoleAiRetrievalPolicy.decide("   ", false).reason())
                .isEqualTo(ConsoleAiRetrievalPolicy.SKIP_BLANK_PROMPT);
    }

    @Test
    @DisplayName("已绑定实时对象快照且仅查实时状态或日志时跳过知识检索")
    void shouldSkipRetrieval_whenLiveObjectSnapshotBoundAndQueryingStateOnly() {
        ConsoleAiRetrievalPolicy.RetrievalDecision statusDecision =
                ConsoleAiRetrievalPolicy.decide("看看当前状态和最新日志", true);
        ConsoleAiRetrievalPolicy.RetrievalDecision alertDecision =
                ConsoleAiRetrievalPolicy.decide("查看这个实例的相关告警和详情", true);

        assertThat(statusDecision.shouldRetrieve()).isFalse();
        assertThat(statusDecision.reason()).isEqualTo(ConsoleAiRetrievalPolicy.SKIP_LIVE_OBJECT_STATUS_ONLY);
        assertThat(alertDecision.shouldRetrieve()).isFalse();
        assertThat(alertDecision.reason()).isEqualTo(ConsoleAiRetrievalPolicy.SKIP_LIVE_OBJECT_STATUS_ONLY);
    }

    @Test
    @DisplayName("明确列出近期失败、未决告警或队列快照的纯列表查询跳过知识检索")
    void shouldSkipRetrieval_whenPromptIsPureLiveListQuery() {
        List<String> queries =
                List.of("列出近期失败作业实例", "当前有哪些未决告警", "查看队列水位快照", "list recent failed jobs", "get open alerts");
        for (String query : queries) {
            ConsoleAiRetrievalPolicy.RetrievalDecision decision = ConsoleAiRetrievalPolicy.decide(query, false);
            assertThat(decision.shouldRetrieve()).as("query=%s", query).isFalse();
            assertThat(decision.reason()).isEqualTo(ConsoleAiRetrievalPolicy.SKIP_LIVE_LIST_QUERY_ONLY);
        }
    }

    @Test
    @DisplayName("涉及错误码、表名、排障、规则、DQ 草稿或概念咨询时放行知识检索")
    void shouldAllowRetrieval_whenPromptHasKnowledgeOrTroubleshootingIntent() {
        List<String> queries = List.of(
                "ERR_TIMEOUT 是什么意思？",
                "batch_job_instance 状态机如何流转",
                "这次为什么卡住",
                "如何配置作业重试和死信规则",
                "帮我生成订单表对账 DQ 规则草稿",
                "Outbox 投递积压怎么排查",
                "列出近期失败作业并解释 WAITING_DEPENDENCY 含义");
        for (String query : queries) {
            ConsoleAiRetrievalPolicy.RetrievalDecision decision = ConsoleAiRetrievalPolicy.decide(query, false);
            assertThat(decision.shouldRetrieve()).as("query=%s", query).isTrue();
        }
        // 已绑定对象快照但询问根因或修复步骤时仍应放行知识检索
        ConsoleAiRetrievalPolicy.RetrievalDecision boundWhy = ConsoleAiRetrievalPolicy.decide("这个实例为什么失败了，怎么修复？", true);
        assertThat(boundWhy.shouldRetrieve()).isTrue();

        // 短概念问题与已绑定对象快照的操作指引问题不得被误判跳过
        assertThat(ConsoleAiRetrievalPolicy.decide("SLA是什么", false).shouldRetrieve())
                .isTrue();
        for (String guidance : List.of("如何查看作业状态？", "如何查看日志？", "告警怎么关闭？")) {
            ConsoleAiRetrievalPolicy.RetrievalDecision decision = ConsoleAiRetrievalPolicy.decide(guidance, true);
            assertThat(decision.shouldRetrieve()).as("guidance=%s", guidance).isTrue();
        }
    }

    @Test
    @DisplayName("整轮输入在预算内时完整保留不触发裁剪")
    void shouldKeepFullPayload_whenWithinTurnInputBudget() {
        ConsoleAiRetrievalPolicy.TurnInputSections sections = new ConsoleAiRetrievalPolicy.TurnInputSections(
                "[tenantId]\nt1\n[sessionId]\ns1\n",
                "{\"page\":\"jobs\"}",
                "objectType=JOB_INSTANCE jobInstanceId=42 status=FAILED",
                List.of(new ConsoleAiRetrievalPolicy.HistoryTurn("旧问题", "旧回答")),
                "当前核心提问");

        ConsoleAiRetrievalPolicy.TurnInputBudgetResult result =
                ConsoleAiRetrievalPolicy.enforceTurnInputBudget(sections, 2000);

        assertThat(result.truncated()).isFalse();
        assertThat(result.payload())
                .contains("旧问题")
                .contains("objectType=JOB_INSTANCE")
                .contains("当前核心提问")
                .doesNotContain(ConsoleAiRetrievalPolicy.TURN_INPUT_TRUNCATED_MARKER);
    }

    @Test
    @DisplayName("整轮输入超限时优先裁剪历史轮次与上下文，保底保留当前提问与对象快照")
    void shouldTrimHistoryAndContextFirstAndPreservePromptAndSnapshot_whenOverBudget() {
        String longContext = "{\"detail\":\"" + "c".repeat(1500) + "\"}";
        String snapshot = "objectType=WORKFLOW_RUN workflowRunId=1024 runStatus=FAILED";
        List<ConsoleAiRetrievalPolicy.HistoryTurn> history = List.of(
                new ConsoleAiRetrievalPolicy.HistoryTurn("第一轮历史提问-" + "a".repeat(800), "第一轮回答-" + "b".repeat(800)),
                new ConsoleAiRetrievalPolicy.HistoryTurn("第二轮历史提问-" + "d".repeat(800), "第二轮回答-" + "e".repeat(800)));
        String currentPrompt = "请解释 workflowRunId=1024 当前失败节点如何恢复";
        ConsoleAiRetrievalPolicy.TurnInputSections sections = new ConsoleAiRetrievalPolicy.TurnInputSections(
                "[tenantId]\nt1\n[sessionId]\ns1\n", longContext, snapshot, history, currentPrompt);

        ConsoleAiRetrievalPolicy.TurnInputBudgetResult result =
                ConsoleAiRetrievalPolicy.enforceTurnInputBudget(sections, 600);

        assertThat(result.truncated()).isTrue();
        assertThat(result.payload().length()).isLessThanOrEqualTo(600);
        assertThat(result.payload())
                .contains(currentPrompt)
                .contains(snapshot)
                .contains(ConsoleAiRetrievalPolicy.TURN_INPUT_TRUNCATED_MARKER)
                .doesNotContain("第一轮历史提问");
    }

    @Test
    @DisplayName("整轮输入处于极小预算时仍优雅降级不抛异常")
    void shouldDegradeSafelyWithoutThrowing_whenBudgetIsExtremelySmall() {
        ConsoleAiRetrievalPolicy.TurnInputSections sections = new ConsoleAiRetrievalPolicy.TurnInputSections(
                "[tenantId]\nt1\n", "{\"k\":\"v\"}", "snapshot-data", List.of(), "请说明当前失败原因");

        ConsoleAiRetrievalPolicy.TurnInputBudgetResult result =
                ConsoleAiRetrievalPolicy.enforceTurnInputBudget(sections, 15);

        assertThat(result.truncated()).isTrue();
        assertThat(result.promptTruncated()).isTrue();
        assertThat(result.payload().length()).isLessThanOrEqualTo(15);
    }

    @Test
    @DisplayName("单次工具输出超限时确定性截断并追加预算裁剪标记")
    void shouldBoundToolSummaryAndAppendMarker_whenExceedingMaxChars() {
        String shortOutput = "id=1 status=FAILED";
        assertThat(ConsoleAiRetrievalPolicy.boundToolSummary(shortOutput, 400)).isEqualTo(shortOutput);

        String longOutput = "line-".repeat(300);
        String bounded = ConsoleAiRetrievalPolicy.boundToolSummary(longOutput, 400);

        assertThat(bounded.length()).isLessThanOrEqualTo(400);
        assertThat(bounded).endsWith(ConsoleAiRetrievalPolicy.TOOL_OUTPUT_TRUNCATED_MARKER);
    }
}
