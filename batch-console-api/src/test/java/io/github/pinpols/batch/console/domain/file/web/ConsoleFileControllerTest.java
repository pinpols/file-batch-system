package io.github.pinpols.batch.console.domain.file.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.ResponseMeta;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.contract.response.file.ConsolePresignDownloadResponse;
import io.github.pinpols.batch.console.domain.file.application.ConsoleFileApplicationService;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileChunkUploadResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileChunksStatusResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileOperationResponse;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleApiExceptionHandler;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@DisplayName("文件控制器: 归档、预签名下载与内容上传的接口行为")
@ExtendWith(MockitoExtension.class)
class ConsoleFileControllerTest {

    @Mock
    private ConsoleFileApplicationService applicationService;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ConsoleResponseFactory responseFactory = new ConsoleResponseFactory(requestMetadataResolver);
        ConsoleApiExceptionHandler exceptionHandler = ConsoleApiExceptionHandler.forStandaloneTest(responseFactory);

        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));

        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleFileController(applicationService, responseFactory))
                .setControllerAdvice(exceptionHandler)
                .setValidator(validator)
                .build();
    }

    @Test
    @DisplayName("缺少幂等键请求头时返回 400 且不进入业务处理")
    void shouldReturn400WhenIdempotencyHeaderMissing() throws Exception {
        mockMvc.perform(post("/api/console/files/archive")
                        .contentType(APPLICATION_JSON)
                        .content("""
                    {"tenantId":"t1","fileId":1,"reason":"ok"}
                    """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_IDEMPOTENCY_KEY"));

        verifyNoInteractions(applicationService);
    }

    @Test
    @DisplayName("归档成功返回统一响应与操作状态")
    void shouldArchiveAndReturnCommonResponseOnSuccess() throws Exception {
        when(applicationService.archive(any(), anyString())).thenReturn(new ConsoleFileOperationResponse("OK"));

        mockMvc.perform(post("/api/console/files/archive")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-001")
                        .contentType(APPLICATION_JSON)
                        .content("""
                    {"tenantId":"t1","fileId":1,"reason":"ok"}
                    """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.status").value("OK"));
    }

    @Test
    @DisplayName("预签名下载成功返回统一响应与审批单号")
    void shouldPresignDownloadAndReturnCommonResponseOnSuccess() throws Exception {
        when(applicationService.presignDownload(any(), anyString()))
                .thenReturn(new ConsolePresignDownloadResponse("appr-001", null));

        mockMvc.perform(post("/api/console/files/presign-download")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-002")
                        .contentType(APPLICATION_JSON)
                        .content("""
                    {"tenantId":"t1","fileId":1,"reason":"ok"}
                    """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.approvalNo").value("appr-001"));
    }

    @Test
    @DisplayName("上传内容成功返回统一响应与上传状态")
    void shouldUploadContentAndReturnCommonResponseOnSuccess() throws Exception {
        when(applicationService.uploadContent(anyString(), any(), any(), anyString()))
                .thenReturn(new ConsoleFileOperationResponse("UPLOADED"));
        MockMultipartFile file = new MockMultipartFile("file", "a.csv", "text/csv", "id,name\n1,A\n".getBytes());

        mockMvc.perform(multipart("/api/console/files/{fileId}/content", 1L)
                        .file(file)
                        .param("tenantId", "t1")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-003")
                        .with(request -> {
                            request.setMethod("PUT");
                            return request;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.status").value("UPLOADED"));
    }

    @Test
    @DisplayName("分片状态查询、单片上传与合并接口返回统一成功响应")
    void shouldExposeChunkedUploadEndpoints() throws Exception {
        when(applicationService.listUploadedChunks("t1", 9L))
                .thenReturn(new ConsoleFileChunksStatusResponse(9L, List.of(0, 1)));
        when(applicationService.uploadChunk(eq("t1"), eq(9L), eq(2), eq(3), any()))
                .thenReturn(new ConsoleFileChunkUploadResponse(9L, 2, 4L, "CHUNK_UPLOADED"));
        when(applicationService.completeChunks(eq("t1"), eq(9L), any()))
                .thenReturn(new ConsoleFileOperationResponse("UPLOADED"));

        mockMvc.perform(get("/api/console/files/{fileId}/chunks", 9L).param("tenantId", "t1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.uploadedChunks[0]").value(0));

        MockMultipartFile chunk = new MockMultipartFile("file", "part2", "application/octet-stream", "data".getBytes());
        mockMvc.perform(multipart("/api/console/files/{fileId}/chunks/{chunkIndex}", 9L, 2)
                        .file(chunk)
                        .param("tenantId", "t1")
                        .param("totalChunks", "3")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-chunk-2")
                        .with(request -> {
                            request.setMethod("PUT");
                            return request;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.chunkIndex").value(2));

        mockMvc.perform(post("/api/console/files/{fileId}/chunks/complete", 9L)
                        .param("tenantId", "t1")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-chunk-done")
                        .contentType(APPLICATION_JSON)
                        .content("""
                    {"totalChunks":3,"contentType":"text/csv"}
                    """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UPLOADED"));
    }
}
