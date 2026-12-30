package com.cloud.framework.starter.audit.failure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.starter.audit.failure.AuditFailure.Stage;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

class DefaultAuditFailureHandlerTest {

    @Test
    void shouldCountEveryFailureWithoutHighCardinalityTags() {
        var meters = new SimpleMeterRegistry();
        try {
            var handler = new DefaultAuditFailureHandler(meters);
            for (int i = 0; i < 100; i++) {
                handler.handle(new AuditFailure(AuditPolicy.BEST_EFFORT, Stage.BEFORE_INVOKE,
                        "source" + i, new IllegalStateException("private-" + i)));
                handler.handle(new AuditFailure(AuditPolicy.REQUIRED, Stage.WRITE, "writer", null));
            }
            assertEquals(2, meters.getMeters().size());
            assertEquals(100, meters.get("framework.audit.failures")
                    .tags("policy", "best_effort", "stage", "before_invoke").counter().count());
            assertEquals(100, meters.get("framework.audit.failures")
                    .tags("policy", "required", "stage", "write").counter().count());
            assertNull(meters.find("framework.audit.blocked").counter());
        } finally {
            meters.close();
        }
    }

    @Test
    void shouldExposeOnlyBoundedTagsAcrossAllPoliciesAndStages() {
        var meters = new SimpleMeterRegistry();
        try {
            var handler = new DefaultAuditFailureHandler(meters);
            for (AuditPolicy policy : AuditPolicy.values()) {
                for (Stage stage : Stage.values()) {
                    for (int i = 0; i < 40; i++) {
                        handler.handle(new AuditFailure(policy, stage, "method-" + i,
                                new IllegalArgumentException("detail-" + i)));
                    }
                }
            }
            var failures = meters.get("framework.audit.failures").counters();
            assertEquals(6, failures.size());
            for (var counter : failures) {
                assertEquals(List.of("policy", "stage"), counter.getId().getTags().stream()
                        .map(tag -> tag.getKey()).sorted().toList());
                assertEquals(40, counter.count());
            }
            var blocked = meters.get("framework.audit.blocked").counter();
            assertEquals(1, blocked.getId().getTags().size());
            assertEquals("before_invoke", blocked.getId().getTag("stage"));
            assertEquals(40, blocked.count());
        } finally {
            meters.close();
        }
    }

    @Test
    void shouldStillCountBlocksWhenFailureCounterThrows() {
        var meters = new SimpleMeterRegistry();
        try {
            meters.config().onMeterAdded(meter -> {
                if (meter.getId().getName().equals("framework.audit.failures")) {
                    throw new IllegalStateException("unavailable");
                }
            });
            var handler = new DefaultAuditFailureHandler(meters);
            for (int i = 0; i < 10; i++) {
                handler.handle(new AuditFailure(AuditPolicy.REQUIRED, Stage.BEFORE_INVOKE, "method", null));
            }
            assertEquals(10, meters.get("framework.audit.blocked").tag("stage", "before_invoke").counter().count());
        } finally {
            meters.close();
        }
    }
}
