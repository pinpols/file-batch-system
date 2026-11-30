package io.github.pinpols.batch.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.MethodValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.enums.ResultCode;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;

@DisplayName("通用异常处理:数据库资源故障返回可重试语义")
class AbstractApiExceptionHandlerTest {

    private final TestHandler handler = new TestHandler();

    @Test
    @DisplayName("连接池耗尽映射为 503 + Retry-After,而不是 500")
    void shouldMapConnectionPoolExhaustionToRetryableServiceUnavailable() {
        CannotGetJdbcConnectionException exception = new CannotGetJdbcConnectionException(
                "Failed to obtain JDBC Connection", new SQLException("connection is not available"));

        ResponseEntity<CommonResponse<Void>> response = handler.handleDataAccessResourceFailure(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ResultCode.SERVICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("Bean Validation 绑定错误映射为 400 VALIDATION_ERROR 并拼接字段提示")
    void shouldMapMethodArgumentNotValidToBadRequest() throws Exception {
        Method targetMethod = SampleEndpoint.class.getDeclaredMethod("accept", String.class);
        MethodParameter parameter = new MethodParameter(targetMethod, 0);
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "query");
        bindingResult.addError(new FieldError("query", "tenantId", "tenantId must not be blank"));
        bindingResult.addError(new FieldError("query", "limit", "limit must be >= 1"));
        MethodArgumentNotValidException exception = new MethodArgumentNotValidException(parameter, bindingResult);

        ResponseEntity<CommonResponse<Void>> response = handler.handleBindException(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ResultCode.VALIDATION_ERROR);
        assertThat(response.getBody().message()).isEqualTo("tenantId must not be blank; limit must be >= 1");
    }

    @Test
    @DisplayName("ConstraintViolationException 与 HandlerMethodValidationException 统一映射为 400 VALIDATION_ERROR")
    void shouldMapConstraintAndHandlerMethodValidationToBadRequest() {
        ResponseEntity<CommonResponse<Void>> constraintResp =
                handler.handleConstraintViolation(new ConstraintViolationException("tenantId invalid", Set.of()));
        assertThat(constraintResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(constraintResp.getBody()).isNotNull();
        assertThat(constraintResp.getBody().code()).isEqualTo(ResultCode.VALIDATION_ERROR);
        assertThat(constraintResp.getBody().message()).isEqualTo("tenantId invalid");

        HandlerMethodValidationException methodValidationException = mock(HandlerMethodValidationException.class);
        MessageSourceResolvable error = mock(MessageSourceResolvable.class);
        when(error.getDefaultMessage()).thenReturn("limit must be positive");
        doReturn(List.of(error)).when(methodValidationException).getAllErrors();

        ResponseEntity<CommonResponse<Void>> methodResp =
                handler.handleHandlerMethodValidation(methodValidationException);
        assertThat(methodResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(methodResp.getBody()).isNotNull();
        assertThat(methodResp.getBody().code()).isEqualTo(ResultCode.VALIDATION_ERROR);
        assertThat(methodResp.getBody().message()).isEqualTo("limit must be positive");
    }

    @Test
    @DisplayName("普通绑定错误由校验处理器处理")
    void shouldResolvePlainBindExceptionToValidationHandler() {
        BindException exception = new BindException(new Object(), "query");
        ExceptionHandlerMethodResolver resolver = new ExceptionHandlerMethodResolver(TestHandler.class);

        Method resolvedMethod = resolver.resolveMethod(exception);

        assertThat(resolvedMethod).isNotNull();
        assertThat(resolvedMethod.getParameterTypes()).containsExactly(BindException.class);
    }

    @Test
    @DisplayName("控制器跨参数校验失败返回原始约束提示")
    void shouldIncludeCrossParameterValidationMessage() throws NoSuchMethodException {
        Method method = SampleEndpoint.class.getDeclaredMethod("accept", String.class);
        String message = "bizDateFrom must not be after bizDateTo";
        MessageSourceResolvable error = new DefaultMessageSourceResolvable(new String[] {"DateRange"}, message);
        MethodValidationResult result =
                MethodValidationResult.create(new SampleEndpoint(), method, List.of(), List.of(error));
        HandlerMethodValidationException exception = new HandlerMethodValidationException(result);

        ResponseEntity<CommonResponse<Void>> response = handler.handleHandlerMethodValidation(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ResultCode.VALIDATION_ERROR);
        assertThat(response.getBody().message()).isEqualTo(message);
    }

    @Test
    @DisplayName("代理层约束失败只返回约束提示")
    void shouldReturnConstraintMessageWithoutPropertyPath() {
        ConstraintViolation<?> violation = mock(ConstraintViolation.class);
        when(violation.getMessage()).thenReturn("tenantId must not be blank");
        ConstraintViolationException exception =
                new ConstraintViolationException("accept.tenantId: tenantId must not be blank", Set.of(violation));

        ResponseEntity<CommonResponse<Void>> response = handler.handleConstraintViolation(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ResultCode.VALIDATION_ERROR);
        assertThat(response.getBody().message()).isEqualTo("tenantId must not be blank");
    }

    @Test
    @DisplayName("未预期异常仍按 500 处理,不被数据库资源映射吞掉")
    void shouldKeepUnexpectedExceptionAsServerError() {
        ResponseEntity<CommonResponse<Void>> response = handler.handleException(new IllegalStateException("boom"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ResultCode.SYSTEM_ERROR);
    }

    private static final class TestHandler extends AbstractApiExceptionHandler {

        private TestHandler() {
            super(null);
        }

        @Override
        protected String modulePrefix() {
            return "test";
        }
    }

    private static final class SampleEndpoint {
        @SuppressWarnings("unused")
        void accept(String value) {}
    }
}
