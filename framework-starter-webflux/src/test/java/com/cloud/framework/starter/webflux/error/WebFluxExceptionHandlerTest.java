package com.cloud.framework.starter.webflux.error;

import com.cloud.framework.core.request.RequestError;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.BizError;
import com.cloud.framework.kernel.error.BizException;
import com.cloud.framework.kernel.error.ErrorCodeNamespace;
import com.cloud.framework.kernel.error.ErrorCodePrefix;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.error.TechError;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.ValidatorFactory;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class WebFluxExceptionHandlerTest {
    private final WebFluxExceptionHandler handler = new WebFluxExceptionHandler();

    @Test
    void shouldTreatUnattributedViolationsAsServerFailuresWithoutLeakingValues() {
        ResponseEntity<Result<Void>> response = handler.validationFailure(new ConstraintViolationException("sensitive rejected value", Set.of()));
        assertEquals(500, response.getStatusCode().value());
        assertEquals(FrameworkError.INTERNAL_ERROR.errorCode(), response.getBody().code());
        assertEquals(FrameworkError.INTERNAL_ERROR.errorMessage(), response.getBody().message());
        assertNull(response.getBody().data());
    }

    @Test
    void shouldPreserveBusinessErrorCodesAndHttpStatuses() {
        var exception = new TestBusinessException();
        assertEquals(exception.getErrorCode(), handler.failure(exception).getBody().code());
        ResponseEntity<Result<Void>> response = handler.httpFailure(new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "internal detail"));
        assertEquals(415, response.getStatusCode().value());
        assertEquals(RequestError.REQUEST_REJECTED.errorMessage(), response.getBody().message());
    }

    @Test
    void shouldReturnStableFrameworkFailureWithoutDiagnosticDetails() {
        ResponseEntity<Result<Void>> response = handler.failure(FrameworkException.illegalState("internal detail"));
        assertEquals(500, response.getStatusCode().value());
        assertEquals(FrameworkError.ILLEGAL_STATE.errorCode(), response.getBody().code());
        assertEquals(FrameworkError.ILLEGAL_STATE.errorMessage(), response.getBody().message());
    }

    @Test
    void shouldUseTheFrameworkCodeCapturedByTheException() {
        AtomicInteger localCode = new AtomicInteger(20);
        TechError error = new TechError() {
            @Override
            public String name() { return "TEST_ERROR"; }

            @Override
            public ErrorCodePrefix getPrefix() { return RequestError.REQUEST_INVALID.getPrefix(); }

            @Override
            public int getLocalCode() { return localCode.get(); }

            @Override
            public String getMessage() { return RequestError.REQUEST_INVALID.getMessage(); }
        };
        FrameworkException exception = new FrameworkException(error, "internal detail");
        localCode.set(22);

        ResponseEntity<Result<Void>> response = handler.failure(exception);

        assertEquals("100020", response.getBody().code());
        assertEquals(RequestError.REQUEST_INVALID.errorMessage(), response.getBody().message());
    }

    @Test
    void shouldHideUnexpectedFailureDetails() {
        ResponseEntity<Result<Void>> response = handler.failure(new IllegalStateException("internal failure"));
        assertEquals(500, response.getStatusCode().value());
        assertEquals(FrameworkError.INTERNAL_ERROR.errorCode(), response.getBody().code());
        assertEquals(FrameworkError.INTERNAL_ERROR.errorMessage(), response.getBody().message());
    }

    @Test
    void shouldTreatInvalidReturnValuesAsServerFailures() throws Exception {
        try (ValidatorFactory factory = jakarta.validation.Validation.byDefaultProvider().configure()
                .messageInterpolator(new org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator())
                .buildValidatorFactory()) {
            Set<ConstraintViolation<InvalidResponse>> violations = factory.getValidator().forExecutables().validateReturnValue(
                    new InvalidResponse(), InvalidResponse.class.getMethod("value"), null);
            ResponseEntity<Result<Void>> response = handler.validationFailure(new ConstraintViolationException(violations));
            assertEquals(500, response.getStatusCode().value());
            assertEquals(FrameworkError.INTERNAL_ERROR.errorCode(), response.getBody().code());
        }
    }

    public static class InvalidResponse {
        @jakarta.validation.constraints.NotNull
        public String value() { return null; }
    }

    enum TestBusinessError implements BizError {
        REJECTED;

        @Override
        public ErrorCodePrefix getPrefix() { return new ErrorCodePrefix(ErrorCodeNamespace.SERVICE, 0); }

        @Override
        public int getLocalCode() { return 1; }

        @Override
        public String getMessage() { return "业务拒绝"; }
    }

    static final class TestBusinessException extends BizException {
        private TestBusinessException() { super(TestBusinessError.REJECTED); }
    }
}
