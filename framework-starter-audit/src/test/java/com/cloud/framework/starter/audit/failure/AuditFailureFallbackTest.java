package com.cloud.framework.starter.audit.failure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.cloud.framework.audit.AuditPolicy;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AuditFailureFallbackTest {

    @Test
    void shouldInvokeHandlerOncePerFailureEvenWhenDiagnosticsFail() {
        var fallback = new AuditFailureFallback();
        var failure = new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "writer", null);
        var calls = new AtomicInteger();
        AuditFailureHandler broken = reported -> {
            assertSame(failure, reported);
            calls.incrementAndGet();
            throw new IllegalStateException("broken handler");
        };
        for (int i = 0; i < 100; i++) {
            fallback.report(broken, failure);
        }
        assertEquals(100, calls.get());
    }
}
