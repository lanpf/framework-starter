package com.cloud.framework.starter.webmvc.error;

import com.cloud.framework.core.request.RequestError;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.BaseError;
import com.cloud.framework.kernel.error.BizException;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.TechException;
import com.cloud.framework.ratelimiter.RateLimiter;
import com.cloud.framework.ratelimiter.local.IntervalRateLimiter;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.ResponseEntity;
import org.springframework.util.CollectionUtils;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.method.MethodValidationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

/** Controller exception translation; Servlet filters and security retain their own boundaries. */
@Slf4j
@RestControllerAdvice
public class WebMvcExceptionHandler {

    private static final int MAX_SAMPLE_KEYS = 64;
    private static final Duration SAMPLE_INTERVAL = Duration.ofMinutes(1);
    private static final String INTERNAL_ERROR_CODE = FrameworkError.INTERNAL_ERROR.getErrorCode();

    // 两类日志独立占用容量，避免一侧满额时丢失另一侧的首条诊断。
    private final RateLimiter<FailureKey> technicalSamples = new IntervalRateLimiter<>(SAMPLE_INTERVAL, MAX_SAMPLE_KEYS);
    private final RateLimiter<FailureKey> unexpectedSamples = new IntervalRateLimiter<>(SAMPLE_INTERVAL, MAX_SAMPLE_KEYS);

    private void logTechnicalFailure(TechException failure) {
        var key = new FailureKey(failure.getErrorCode(), failure.getClass().getName());
        if (!technicalSamples.tryAcquire(key)) {
            return;
        }
        try {
            log.warn("Controller technical failure. code={} type={}", key.errorCode(), key.exceptionType());
        } catch (RuntimeException ignored) {
            // 日志后端故障不覆盖异常响应，也不退还许可或递归记录。
        }
    }

    private void logUnexpectedFailure(Exception failure) {
        var key = new FailureKey(INTERNAL_ERROR_CODE, failure.getClass().getName());
        if (!unexpectedSamples.tryAcquire(key)) {
            return;
        }
        try {
            log.error("Unhandled controller failure. code={} type={}", key.errorCode(), key.exceptionType());
        } catch (RuntimeException ignored) {
            // 日志后端故障不覆盖异常响应，也不退还许可或递归记录。
        }
    }

    private record FailureKey(String errorCode, String exceptionType) {
    }

    @ExceptionHandler({ConstraintViolationException.class, MethodValidationException.class})
    public ResponseEntity<Result<Void>> methodValidationFailure(Exception exception, HandlerMethod handler) {
        // 方法代理也可能位于内部服务。只接受当前处理方法的入参违规。
        if (exception instanceof MethodValidationException failure
                && (failure.hasErrors() || !failure.getCrossParameterValidationResults().isEmpty())
                && !failure.isForReturnValue()
                && handler.getBeanType().isInstance(failure.getTarget())
                && handler.getMethod().getName().equals(failure.getMethod().getName())
                && Arrays.equals(handler.getMethod().getParameterTypes(), failure.getMethod().getParameterTypes())) {
            return ResponseEntity.badRequest().body(Result.failure(RequestError.REQUEST_INVALID));
        }
        if (exception instanceof ConstraintViolationException failure
                && !CollectionUtils.isEmpty(failure.getConstraintViolations())
                && failure.getConstraintViolations().stream().allMatch(item -> isHandlerInput(item, handler))) {
            return ResponseEntity.badRequest().body(Result.failure(RequestError.REQUEST_INVALID));
        }
        return validationFailure(exception);
    }

    private static boolean isHandlerInput(ConstraintViolation<?> violation, HandlerMethod handler) {
        if (violation == null || !handler.getBeanType().isInstance(violation.getRootBean())) {
            return false;
        }
        var path = violation.getPropertyPath().iterator();
        if (!path.hasNext()) {
            return false;
        }
        Path.Node first = path.next();
        var method = handler.getMethod();
        if (first.getKind() != ElementKind.METHOD || !path.hasNext()
                || !method.getName().equals(first.getName())
                || !first.as(Path.MethodNode.class).getParameterTypes().equals(List.of(method.getParameterTypes()))) {
            return false;
        }
        ElementKind kind = path.next().getKind();
        return kind == ElementKind.PARAMETER || kind == ElementKind.CROSS_PARAMETER;
    }

    @ExceptionHandler({BindException.class, HandlerMethodValidationException.class})
    public ResponseEntity<Result<Void>> validationFailure(Exception exception) {
        // 只有 Web 绑定及 Controller 入参校验能确认错误来自请求。
        if (exception instanceof BindException
                || exception instanceof HandlerMethodValidationException handler && !handler.isForReturnValue()) {
            return ResponseEntity.badRequest().body(Result.failure(RequestError.REQUEST_INVALID));
        }
        logUnexpectedFailure(exception);
        return ResponseEntity.internalServerError().body(Result.failure(FrameworkError.INTERNAL_ERROR));
    }

    @ExceptionHandler({ErrorResponseException.class, HttpMessageNotReadableException.class, TypeMismatchException.class})
    public ResponseEntity<Result<Void>> httpFailure(Exception exception) {
        if (exception instanceof ErrorResponse response) {
            BaseError error = response.getStatusCode().is4xxClientError()
                    ? RequestError.REQUEST_REJECTED : FrameworkError.INTERNAL_ERROR;
            return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders()).body(Result.failure(error));
        }
        if (exception instanceof HttpMessageNotReadableException) {
            return ResponseEntity.badRequest().body(Result.failure(RequestError.REQUEST_MALFORMED));
        }
        return ResponseEntity.badRequest().body(Result.failure(RequestError.REQUEST_INVALID));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> failure(Exception exception) {
        if (exception instanceof TechException technical) {
            logTechnicalFailure(technical);
            return ResponseEntity.internalServerError().body(Result.failure(technical));
        }
        if (exception instanceof BizException business) {
            return ResponseEntity.ok(Result.failure(business));
        }
        // Several Servlet protocol exceptions implement ErrorResponse directly rather than extending ErrorResponseException.
        if (exception instanceof ErrorResponse) {
            return httpFailure(exception);
        }
        logUnexpectedFailure(exception);
        return ResponseEntity.internalServerError().body(Result.failure(FrameworkError.INTERNAL_ERROR));
    }
}
