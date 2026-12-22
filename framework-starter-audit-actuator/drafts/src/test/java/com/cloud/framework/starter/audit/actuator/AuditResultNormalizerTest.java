package com.cloud.framework.starter.audit.actuator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.BaseException;
import com.cloud.framework.kernel.error.FrameworkError;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class AuditResultNormalizerTest {
    @Test
    void shouldUseTheOriginalValueAsSuccessfulData() {
        Map<String, Long> data = Map.of("snapshotVersion", 13L);

        NormalizedResult result = AuditResultNormalizer.returned(data);

        assertNull(result.error());
        assertSame(data, result.data());
    }

    @Test
    void shouldTreatAnEmptyReturnOrSuccessfulResultAsSuccess() {
        NormalizedResult emptyReturn = AuditResultNormalizer.returned(null);
        NormalizedResult emptyResult = AuditResultNormalizer.returned(Result.success());

        assertNull(emptyReturn.error());
        assertNull(emptyReturn.data());
        assertEquals(emptyReturn, emptyResult);
    }

    @Test
    void shouldPreferASuccessfulResultToTheHttpStatus() {
        Object data = new Object();
        Result<Object> result = Result.success(data);

        NormalizedResult outcome = AuditResultNormalizer.returned(result);
        NormalizedResult responseOutcome = AuditResultNormalizer.returned(ResponseEntity.status(HttpStatus.CONFLICT).body(result));

        assertNull(outcome.error());
        assertSame(data, outcome.data());
        assertEquals(outcome, responseOutcome);
    }

    @Test
    void shouldPreferAFailedResultToTheHttpStatus() {
        Result<Void> result = Result.failure("409", "Revision changed");

        NormalizedResult outcome = AuditResultNormalizer.returned(result);
        NormalizedResult responseOutcome = AuditResultNormalizer.returned(ResponseEntity.ok(result));

        assertNull(outcome.data());
        assertEquals(result.code(), outcome.error().getErrorCode());
        assertEquals(result.message(), outcome.error().getErrorMessage());
        assertEquals(outcome, responseOutcome);
    }

    @Test
    void shouldUseBothBaseExceptionAccessors() {
        BaseException failure = new AuditTestException();

        NormalizedResult outcome = AuditResultNormalizer.failed(failure);

        assertNull(outcome.data());
        assertEquals(failure.getErrorCode(), outcome.error().getErrorCode());
        assertEquals(failure.getErrorMessage(), outcome.error().getErrorMessage());
    }

    @Test
    void shouldUseTheFrameworkErrorForAnUnexpectedException() {
        NormalizedResult outcome = AuditResultNormalizer.failed(new IllegalStateException("private diagnostic"));

        assertSame(FrameworkError.INTERNAL_ERROR, outcome.error());
        assertNull(outcome.data());
    }

    @Test
    void shouldUseAnOrdinaryTwoHundredSeriesResponseBodyAsData() {
        Object body = new Object();

        NormalizedResult outcome = AuditResultNormalizer.returned(ResponseEntity.status(HttpStatus.CREATED).body(body));

        assertNull(outcome.error());
        assertSame(body, outcome.data());
    }

    @Test
    void shouldTreatNoContentAsSuccessWithEmptyData() {
        NormalizedResult outcome = AuditResultNormalizer.returned(ResponseEntity.noContent().build());

        assertNull(outcome.error());
        assertNull(outcome.data());
    }

    @ParameterizedTest
    @EnumSource(value = HttpStatus.class, names = {"FOUND", "NOT_FOUND", "INTERNAL_SERVER_ERROR"})
    void shouldUseTheNonSuccessfulHttpStatusForAnOrdinaryBody(HttpStatus status) {
        NormalizedResult outcome = AuditResultNormalizer.returned(ResponseEntity.status(status).body("response text"));

        assertNull(outcome.data());
        assertEquals(Integer.toString(status.value()), outcome.error().getErrorCode());
        assertEquals(status.getReasonPhrase(), outcome.error().getErrorMessage());
    }

    @Test
    void shouldUseTheNonSuccessfulHttpStatusForAnEmptyResponse() {
        NormalizedResult outcome = AuditResultNormalizer.returned(ResponseEntity.notFound().build());

        assertNull(outcome.data());
        assertEquals("404", outcome.error().getErrorCode());
        assertEquals(HttpStatus.NOT_FOUND.getReasonPhrase(), outcome.error().getErrorMessage());
    }

    @Test
    void shouldUseTheUnknownHttpErrorMessageWhenTheStatusHasNoStandardReason() {
        NormalizedResult outcome = AuditResultNormalizer.returned(ResponseEntity.status(599).build());

        assertNull(outcome.data());
        assertEquals("599", outcome.error().getErrorCode());
        assertEquals("Unknown HTTP Error", outcome.error().getErrorMessage());
    }

    @Test
    @Audit(resourceType = "DRAFT")
    void shouldExposeTheDefaultErrorFieldsToTheExtractor() throws NoSuchMethodException {
        Audit audit = AuditResultNormalizerTest.class.getDeclaredMethod("shouldExposeTheDefaultErrorFieldsToTheExtractor")
                .getAnnotation(Audit.class);
        NormalizedResult outcome = AuditResultNormalizer.returned(Result.failure("409", "Revision changed"));

        Map<String, Object> fields = AuditFieldExtractor.extract(
                outcome.error(), AuditFieldExtractor.compile(audit.output().onError()));

        assertEquals(Map.of("errorCode", "409", "errorMessage", "Revision changed"), fields);
    }

    private static final class AuditTestException extends BaseException {
        private AuditTestException() {
            super(FrameworkError.ILLEGAL_STATE, "private diagnostic");
        }

        @Override
        public String getErrorCode() {
            return FrameworkError.ILLEGAL_ARGUMENT.getErrorCode();
        }

        @Override
        public String getErrorMessage() {
            return "Message supplied by the error accessor";
        }
    }
}
