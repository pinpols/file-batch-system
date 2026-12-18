package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.enums.TaskStatus;
import io.github.pinpols.batch.common.enums.WorkflowRunStatus;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy;

@DisplayName("AI 知识库检索:排序结果、降级开关与语料一致性")
class ConsoleAiKnowledgeBaseTest {

    /** 词袋伪嵌入:同一文本里出现的词散列进 64 维,词重叠越多余弦越高 —— 足以确定性验证检索排序。 */
    private static float[] bagOfWords(String text) {
        float[] vector = new float[64];
        for (String token : text.toLowerCase().split("\\W+")) {
            if (!token.isBlank()) {
                vector[Math.floorMod(token.hashCode(), 64)] += 1f;
            }
        }
        return vector;
    }

    @SuppressWarnings("unchecked")
    private EmbeddingModel fakeEmbeddingModel() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(model.embed(anyString())).thenAnswer(inv -> bagOfWords(inv.getArgument(0)));
        when(model.embed(anyList()))
                .thenAnswer(inv -> ((List<String>) inv.getArgument(0))
                        .stream().map(ConsoleAiKnowledgeBaseTest::bagOfWords).toList());
        return model;
    }

    private ObjectProvider<EmbeddingModel> providerOf(EmbeddingModel model) {
        ObjectProvider<EmbeddingModel> provider = mockEmbeddingProvider();
        when(provider.getIfAvailable()).thenReturn(model);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<EmbeddingModel> mockEmbeddingProvider() {
        return (ObjectProvider<EmbeddingModel>) mock(ObjectProvider.class);
    }

    private ConsoleAiProperties propertiesWithRag(boolean enabled) {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.getRag().setEnabled(enabled);
        properties.getRag().setMinScore(0.0);
        properties.getRag().setTopK(3);
        return properties;
    }

    @Test
    @DisplayName("知识文档源名:合法 Markdown 可读取,路径穿越与非白名单字符返回空")
    void shouldLoadKnowledgeDocumentSafely() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "../secret.md"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "..secret.md"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "/etc/passwd"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "/abs/06-failure-root-causes.md"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "subdir/06-failure-root-causes.md"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "06-failure-root-causes.txt"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "application.yml"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "   ")).isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, null)).isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(null, "06-failure-root-causes.md"))
                .isEmpty();
        assertThat(ConsoleAiKnowledgeBase.loadDocument(properties, "06-failure-root-causes.md"))
                .isPresent()
                .get()
                .satisfies(document -> {
                    assertThat(document.source()).isEqualTo("06-failure-root-causes.md");
                    assertThat(document.title()).isNotBlank();
                    assertThat(document.content()).isNotBlank();
                });
    }

    @Test
    @DisplayName("RAG 关闭或空查询时返回空结果，且 EmbeddingModel 零向量出站调用")
    void shouldAvoidOutboundEmbeddingCalls_whenRagDisabledOrQueryBlank() {
        EmbeddingModel disabledModel = mock(EmbeddingModel.class);
        ConsoleAiKnowledgeBase disabledBase =
                new ConsoleAiKnowledgeBase(providerOf(disabledModel), propertiesWithRag(false));

        assertThat(disabledBase.retrieve("orchestrator outbox")).isEmpty();
        verifyNoInteractions(disabledModel);

        EmbeddingModel blankQueryModel = mock(EmbeddingModel.class);
        ConsoleAiKnowledgeBase enabledBase =
                new ConsoleAiKnowledgeBase(providerOf(blankQueryModel), propertiesWithRag(true));

        assertThat(enabledBase.retrieve(null)).isEmpty();
        assertThat(enabledBase.retrieve("")).isEmpty();
        assertThat(enabledBase.retrieve("   ")).isEmpty();
        verifyNoInteractions(blankQueryModel);
    }

    @Test
    @DisplayName("知识库仅索引受控 classpath 资源，不随用户输入动态加载外部路径")
    void shouldIndexOnlyControlledClasspathResources_whenQueryContainsExternalPaths() {
        ConsoleAiProperties properties = propertiesWithRag(true);
        assertThat(properties.getRag().getLocations())
                .isNotEmpty()
                .allSatisfy(location -> assertThat(location).startsWith("classpath:"));

        ObjectProvider<EmbeddingModel> emptyProvider = mockEmbeddingProvider();
        when(emptyProvider.getIfAvailable()).thenReturn(null);
        ConsoleAiKnowledgeBase base = new ConsoleAiKnowledgeBase(emptyProvider, properties);

        List<ConsoleAiKnowledgeBase.Snippet> snippets =
                base.retrieve("../application.yml file:///etc/passwd /etc/shadow", "classpath:application.yml");

        assertThat(snippets).allSatisfy(snippet -> {
            assertThat(snippet.source()).endsWith(".md");
            assertThat(snippet.source()).doesNotContain("..").doesNotContain("/");
        });
    }

    @Test
    @DisplayName("知识检索:域内查询返回按得分降序的片段,且来源为文档")
    void shouldReturnRankedSnippets_whenQueryInDomain() {
        ConsoleAiKnowledgeBase base =
                new ConsoleAiKnowledgeBase(providerOf(fakeEmbeddingModel()), propertiesWithRag(true));

        List<ConsoleAiKnowledgeBase.Snippet> snippets = base.retrieve("outbox event kafka claim report orchestrator");

        assertThat(snippets).isNotEmpty();
        assertThat(snippets).allSatisfy(s -> assertThat(s.source()).endsWith(".md"));
        assertThat(snippets).hasSizeLessThanOrEqualTo(3);
        // 降序排序
        for (int i = 1; i < snippets.size(); i++) {
            assertThat(snippets.get(i - 1).score())
                    .isGreaterThanOrEqualTo(snippets.get(i).score());
        }
        // 命中片段应包含与查询相关的内容
        assertThat(snippets).anySatisfy(s -> assertThat(s.text().toLowerCase()).contains("outbox"));
    }

    @Test
    @DisplayName("知识检索:告警分诊与数据质量两份语料均可命中")
    void shouldRetrieveCorpus_whenQueryingAlertTriageAndDataQuality() {
        ConsoleAiKnowledgeBase base =
                new ConsoleAiKnowledgeBase(providerOf(fakeEmbeddingModel()), propertiesWithRag(true));

        // 告警分诊语料(08)可检索
        assertThat(base.retrieve("alert severity CRITICAL occurrenceCount alertType status OPEN escalation triage"))
                .isNotEmpty();
        // DQ 规则草稿语料(09)可检索
        List<ConsoleAiKnowledgeBase.Snippet> dq =
                base.retrieve("data quality ruleType TABLE_LEVEL expression thresholdJson severity BLOCKER draft");
        assertThat(dq).isNotEmpty();
        assertThat(dq).anySatisfy(s -> assertThat(s.text()).contains("ruleType"));
    }

    @Test
    @DisplayName("检索开关关闭或路由决策跳过时返回空结果且零向量出站调用")
    void shouldReturnEmptyWithZeroEmbeddingCalls_whenDisabledOrSkippedByPolicy() {
        EmbeddingModel disabledEmbeddingModel = mock(EmbeddingModel.class);
        ConsoleAiKnowledgeBase disabledBase =
                new ConsoleAiKnowledgeBase(providerOf(disabledEmbeddingModel), propertiesWithRag(false));
        assertThat(disabledBase.retrieve("orchestrator outbox")).isEmpty();
        verifyNoInteractions(disabledEmbeddingModel);

        EmbeddingModel skippedEmbeddingModel = mock(EmbeddingModel.class);
        ConsoleAiKnowledgeBase enabledBase =
                new ConsoleAiKnowledgeBase(providerOf(skippedEmbeddingModel), propertiesWithRag(true));
        ConsoleAiRetrievalPolicy.RetrievalDecision skipDecision =
                ConsoleAiRetrievalPolicy.RetrievalDecision.skip(ConsoleAiRetrievalPolicy.SKIP_SHORT_SMALL_TALK);
        assertThat(enabledBase.retrieve("你好", null, skipDecision)).isEmpty();
        verifyNoInteractions(skippedEmbeddingModel);
    }

    @Test
    @DisplayName("嵌入模型不可用时自动降级为词法章节检索,命中系统权威语料并过滤无关问题")
    void shouldFallbackToLexicalRetrieval_whenEmbeddingModelMissing() {
        ObjectProvider<EmbeddingModel> empty = mockEmbeddingProvider();
        when(empty.getIfAvailable()).thenReturn(null);
        ConsoleAiKnowledgeBase base = new ConsoleAiKnowledgeBase(empty, propertiesWithRag(true));

        List<ConsoleAiKnowledgeBase.Snippet> outboxHits = base.retrieve("Outbox 事件投递积压与 Worker CLAIM 流程");
        assertThat(outboxHits).isNotEmpty();
        assertThat(outboxHits).allSatisfy(s -> assertThat(s.source()).endsWith(".md"));
        assertThat(outboxHits)
                .anySatisfy(s -> assertThat(s.text().toLowerCase()).contains("outbox"));

        List<ConsoleAiKnowledgeBase.Snippet> statusHits = base.retrieve("WAITING_DEPENDENCY 和 PARTIAL_FAILED 状态含义");
        assertThat(statusHits).isNotEmpty();
        assertThat(statusHits).anySatisfy(s -> assertThat(s.source()).isEqualTo("02-status-and-enums.md"));

        assertThat(base.retrieve("红烧肉怎么炖好吃")).isEmpty();
    }

    @Test
    @DisplayName("状态语料:覆盖作业实例、分区、任务与工作流运行的全部状态码")
    void shouldCoverAllRuntimeStatusCodes_whenStatusPackRead() throws IOException {
        String statusKnowledge = readKnowledge("ai-knowledge/02-status-and-enums.md");

        assertContainsAllCodes(statusKnowledge, JobInstanceStatus.values());
        assertContainsAllCodes(statusKnowledge, PartitionStatus.values());
        assertContainsAllCodes(statusKnowledge, TaskStatus.values());
        assertContainsAllCodes(statusKnowledge, WorkflowRunStatus.values());
    }

    @Test
    @DisplayName("治理语料:覆盖近期工程护栏关键词")
    void shouldCoverRecentGuardrails_whenGovernancePackRead() throws IOException {
        String concepts = readKnowledge("ai-knowledge/01-concepts.md");
        String operations = readKnowledge("ai-knowledge/05-operations.md");
        String governance = readKnowledge("ai-knowledge/10-engineering-governance.md");

        assertThat(concepts)
                .contains("BatchTaskExecutorRegistry")
                .contains("DispatchChannelGateway")
                .contains("channelType -> adapter");
        assertThat(operations)
                .contains("IMAGE_TAG")
                .contains("ALLOW_PARALLEL_TESTS=1")
                .contains("openai-compatible")
                .contains("BATCH_CONSOLE_AI_OPENAI_COMPATIBLE_CHAT_MODEL");
        assertThat(governance).contains("EmptyValues").contains("ai-knowledge/*.md");
    }

    @Test
    @DisplayName("租户角色禁止检索平台运维与工程治理语料(07-cluster-stuck / 10-engineering-governance)，平台角色正常命中")
    void shouldFilterPlatformOnlyKnowledgeSourcesForTenantRoles() {
        ConsoleAiKnowledgeBase lexicalOnly = new ConsoleAiKnowledgeBase(providerOf(null), propertiesWithRag(true));
        ConsoleAiKnowledgeBase hybrid =
                new ConsoleAiKnowledgeBase(providerOf(fakeEmbeddingModel()), propertiesWithRag(true));
        ConsoleAiRetrievalPolicy.RetrievalDecision retrieve = ConsoleAiRetrievalPolicy.RetrievalDecision.retrieve();

        for (ConsoleAiKnowledgeBase kb : List.of(lexicalOnly, hybrid)) {
            List<ConsoleAiKnowledgeBase.Snippet> tenantHits =
                    kb.retrieve("EmptyValues ai-knowledge 工程护栏 集群卡住", null, retrieve, false);
            assertThat(tenantHits)
                    .extracting(ConsoleAiKnowledgeBase.Snippet::source)
                    .doesNotContain("07-cluster-stuck.md", "10-engineering-governance.md");

            List<ConsoleAiKnowledgeBase.Snippet> platformHits =
                    kb.retrieve("EmptyValues ai-knowledge 工程护栏", null, retrieve, true);
            assertThat(platformHits)
                    .extracting(ConsoleAiKnowledgeBase.Snippet::source)
                    .contains("10-engineering-governance.md");
        }
    }

    private static String readKnowledge(String path) throws IOException {
        return new String(new ClassPathResource(path).getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private static void assertContainsAllCodes(String text, Enum<?>[] values) {
        List<String> codes = Arrays.stream(values).map(Enum::name).toList();
        assertThat(codes).isNotEmpty().allSatisfy(code -> assertThat(text).contains(code));
    }
}
