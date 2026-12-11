package io.github.pinpols.batch.console.domain.audit.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.ResponseMeta;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiImageApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiStreamRegistry;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiChatResponse;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleApiExceptionHandler;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@DisplayName("AI 助手控制器: 请求校验、流式应答与取消的归属校验")
@ExtendWith(MockitoExtension.class)
class ConsoleAiControllerTest {

    @Mock
    private ConsoleAiApplicationService applicationService;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ConsoleResponseFactory responseFactory = new ConsoleResponseFactory(requestMetadataResolver);
        ConsoleApiExceptionHandler exceptionHandler = ConsoleApiExceptionHandler.forStandaloneTest(responseFactory);

        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleAiController(
                        applicationService,
                        responseFactory,
                        mock(ConsoleAiAuthorizationService.class),
                        requestMetadataResolver,
                        new ConsoleAiProperties(),
                        mock(ConsoleAiImageApplicationService.class),
                        new ConsoleAiStreamRegistry(
                                mock(ConsoleAiAuthorizationService.class), requestMetadataResolver)))
                .setControllerAdvice(exceptionHandler)
                .setValidator(validator)
                .build();
    }

    @Test
    @DisplayName("知识库文档只读预览:白名单 Markdown 正常返回,非法路径返回 404")
    void shouldReturnKnowledgeDocumentAndRejectUnsafePath() throws Exception {
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-doc", "trace-doc", BatchDateTimeSupport.utcNow()));
        when(applicationService.knowledgeDocument("06-failure-root-causes.md"))
                .thenReturn(new ConsoleAiApplicationService.KnowledgeDocument(
                        "06-failure-root-causes.md", "失败根因", "# 失败根因"));
        mockMvc.perform(get("/api/console/ai/knowledge/06-failure-root-causes.md"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.source").value("06-failure-root-causes.md"))
                .andExpect(jsonPath("$.data.title").isNotEmpty())
                .andExpect(jsonPath("$.data.content").isNotEmpty());

        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-nf", "trace-nf", BatchDateTimeSupport.utcNow()));
        when(applicationService.knowledgeDocument("..secret.md"))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "error.common.not_found"));
        mockMvc.perform(get("/api/console/ai/knowledge/..secret.md")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("缺少幂等键请求头时返回 400 且不进入业务处理")
    void shouldReturn400WhenIdempotencyHeaderMissing() throws Exception {
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));
        mockMvc.perform(post("/api/console/ai/chat/stream")
                        .contentType(APPLICATION_JSON)
                        .content("""
                    {"tenantId":"t1","prompt":"列出今日失败的作业"}
                    """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_IDEMPOTENCY_KEY"));

        verifyNoInteractions(applicationService);
    }

    @Test
    @DisplayName("提示词为空白时返回 400 校验错误")
    void shouldReturn400WhenPromptIsBlank() throws Exception {
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));
        mockMvc.perform(post("/api/console/ai/chat/stream")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-001")
                        .contentType(APPLICATION_JSON)
                        .content("""
                    {"tenantId":"t1","prompt":""}
                    """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        verifyNoInteractions(applicationService);
    }

    @Test
    @DisplayName("旧版对话端点不再暴露并返回 404")
    void shouldNotExposeLegacyJsonChatEndpoint() throws Exception {
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));
        mockMvc.perform(post("/api/console/ai/chat")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-old")
                        .contentType(APPLICATION_JSON)
                        .content("""
                {"tenantId":"t1","prompt":"查询失败作业"}
                """))
                .andExpect(status().isNotFound());
        verifyNoInteractions(applicationService);
    }

    @Test
    @DisplayName("流式应答按增量与结束事件推送完整答案")
    void shouldStreamDeltasAndFinalAuditedAnswer() throws Exception {
        ConsoleAiApplicationService.PreparedStream prepared = mock(ConsoleAiApplicationService.PreparedStream.class);
        when(prepared.requestId()).thenReturn("req-stream");
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-stream", "trace-stream", "t1", "operator-a", null, null));
        when(applicationService.prepareStream(any(), anyString())).thenReturn(prepared);
        AiChatResponse chatResponse = new AiChatResponse();
        chatResponse.setRequestId("req-stream");
        chatResponse.setAnswer("hello world");
        when(prepared.execute(any())).thenAnswer(invocation -> {
            ConsoleAiApplicationService.StreamObserver observer = invocation.getArgument(0);
            observer.onDelta("hello ");
            observer.onDelta("world");
            return chatResponse;
        });

        MvcResult pending = mockMvc.perform(post("/api/console/ai/chat/stream")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-stream")
                        .contentType(APPLICATION_JSON)
                        .content("""
                {"tenantId":"t1","prompt":"explain job failure"}
                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        String stream = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(stream.contains("event:started")).isTrue();
        assertThat(stream.contains("event:delta")).isTrue();
        assertThat(stream.contains("event:completed")).isTrue();
        assertThat(stream.contains("hello world")).isTrue();
    }

    @Test
    @DisplayName("非会话归属人取消他人流式请求时返回 404")
    void shouldRejectCrossOperatorCancellation() throws Exception {
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));
        ConsoleAiApplicationService.PreparedStream prepared = mock(ConsoleAiApplicationService.PreparedStream.class);
        when(prepared.requestId()).thenReturn("req-stream");
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-stream", "trace-stream", "t1", "owner", null, null));
        when(applicationService.prepareStream(any(), anyString())).thenReturn(prepared);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(prepared.execute(any())).thenAnswer(invocation -> {
            entered.countDown();
            release.await(2, TimeUnit.SECONDS);
            return new AiChatResponse();
        });
        MvcResult pending = mockMvc.perform(post("/api/console/ai/chat/stream")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-stream")
                        .contentType(APPLICATION_JSON)
                        .content("""
                {"tenantId":"t1","prompt":"explain job failure"}
                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-cancel", "trace-cancel", "t1", "other", null, null));
        try {
            mockMvc.perform(post("/api/console/ai/chat/stream/req-stream/cancel")
                            .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-cancel"))
                    .andExpect(status().isNotFound());
        } finally {
            release.countDown();
            mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(pending));
        }
    }

    @Test
    @DisplayName("会话分页按当前租户与操作人范围返回")
    void shouldReturnOwnerScopedConversationPage() throws Exception {
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "tenant-a", "operator-a", null, null));
        when(applicationService.conversationPage("tenant-a", "operator-a", "cursor-1", 2))
                .thenReturn(PageResponse.cursor(List.of(), 2, null));

        mockMvc.perform(get("/api/console/ai/conversations/page")
                        .param("cursor", "cursor-1")
                        .param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pageSize").value(2))
                .andExpect(jsonPath("$.data.hasMore").value(false));

        verify(applicationService).conversationPage("tenant-a", "operator-a", "cursor-1", 2);
    }

    @Test
    @DisplayName("流式对话推送 status 阶段事件且不提前标记 hasEmitted")
    void shouldEmitStatusSseEventsWithoutMarkingTextEmitted() throws Exception {
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-status", "trace-status", "t1", "op1", null, null));
        ConsoleAiApplicationService.PreparedStream prepared = mock(ConsoleAiApplicationService.PreparedStream.class);
        when(prepared.requestId()).thenReturn("req-status");
        when(applicationService.prepareStream(any(), anyString())).thenReturn(prepared);
        when(prepared.execute(any())).thenAnswer(invocation -> {
            ConsoleAiApplicationService.StreamObserver observer = invocation.getArgument(0);
            observer.onStatus(new ConsoleAiApplicationService.StreamStatus(
                    "TOOL_CALL", "getWorkflowRunProgress", "WORKFLOW_RUN", "1024"));
            assertThat(observer.hasEmitted()).isFalse();
            observer.onStatus(
                    new ConsoleAiApplicationService.StreamStatus("MODEL_GENERATING", "generatingAnswer", null, null));
            observer.onDelta("诊断完成");
            assertThat(observer.hasEmitted()).isTrue();
            AiChatResponse response = new AiChatResponse();
            response.setRequestId("req-status");
            response.setAnswer("诊断完成");
            return response;
        });

        MvcResult asyncResult = mockMvc.perform(post("/api/console/ai/chat/stream")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-status")
                        .contentType(APPLICATION_JSON)
                        .content("""
                {"tenantId":"t1","prompt":"why stuck"}
                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        MvcResult completed = mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andReturn();

        String body = completed.getResponse().getContentAsString();
        assertThat(body)
                .contains("event:status")
                .contains("\"phase\":\"TOOL_CALL\"")
                .contains("\"step\":\"getWorkflowRunProgress\"")
                .contains("\"targetType\":\"WORKFLOW_RUN\"")
                .contains("\"targetId\":\"1024\"")
                .contains("\"phase\":\"MODEL_GENERATING\"")
                .contains("event:delta")
                .contains("event:completed");
    }

    @Test
    @DisplayName("会话分享创建、列表、跨同事只读查看与撤销均受租户与归属校验")
    void shouldCreateListReadAndRevokeConversationShare() throws Exception {
        Instant now = Instant.parse("2026-12-11T12:00:00Z");
        OffsetDateTime expiresAt = OffsetDateTime.ofInstant(now.plusSeconds(86400 * 7), ZoneOffset.UTC);
        when(requestMetadataResolver.responseMeta()).thenReturn(new ResponseMeta("req-s", "trace-s", now));
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-s", "trace-s", "tenant-a", "owner-1", null, null));

        ConsoleAiApplicationService.ConversationShareSummary summary =
                new ConsoleAiApplicationService.ConversationShareSummary(
                        "share-token-0123456789abcdef", "conv-1", "排查失败作业", "owner-1", 2L, now, expiresAt);
        when(applicationService.createShare("tenant-a", "owner-1", "conv-1", 7)).thenReturn(summary);
        when(applicationService.listShares("tenant-a", "owner-1", "conv-1")).thenReturn(List.of(summary));

        mockMvc.perform(post("/api/console/ai/conversations/conv-1/shares")
                        .contentType(APPLICATION_JSON)
                        .content("{\"expireDays\":7}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.shareToken").value("share-token-0123456789abcdef"))
                .andExpect(jsonPath("$.data.maxTurnNo").value(2));

        mockMvc.perform(get("/api/console/ai/conversations/conv-1/shares"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].shareToken").value("share-token-0123456789abcdef"));

        // 同租户另一位操作员可只读读取该分享快照
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-r", "trace-r", "tenant-a", "colleague-2", null, null));
        when(applicationService.sharedConversation("tenant-a", "share-token-0123456789abcdef"))
                .thenReturn(new ConsoleAiApplicationService.SharedConversationDetail(
                        "share-token-0123456789abcdef",
                        "tenant-a",
                        "排查失败作业",
                        "owner-1",
                        now,
                        expiresAt,
                        List.of(new ConsoleAiApplicationService.SharedTurnSummary(
                                1L, "为什么失败？", "定位到配置异常。", "COMPLETE", "APPROVED", "gpt-test", now, now))));

        mockMvc.perform(get("/api/console/ai/shares/share-token-0123456789abcdef"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sharedBy").value("owner-1"))
                .andExpect(jsonPath("$.data.turns[0].response").value("定位到配置异常。"));

        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-d", "trace-d", "tenant-a", "owner-1", null, null));
        mockMvc.perform(delete("/api/console/ai/conversations/conv-1/shares/share-token-0123456789abcdef"))
                .andExpect(status().isOk());

        verify(applicationService).revokeShare("tenant-a", "owner-1", "conv-1", "share-token-0123456789abcdef");
    }
}
