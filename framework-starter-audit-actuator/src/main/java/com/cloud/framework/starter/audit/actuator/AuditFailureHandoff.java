package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.AuditRecord;
import java.time.Instant;
import java.util.Map;

/**
 * Application-owned durable handoff. Return only after an independent commit or equivalent
 * acknowledgement. Deduplicate with the primary writer by delivery ID. Never replay business code.
 */
@FunctionalInterface
public interface AuditFailureHandoff {
    String DELIVERY_ID = "auditDeliveryId";

    void accept(Failure failure);

    enum Stage { COMPLETION, WRITE }

    /**
     * WRITE carries the original frozen payload. COMPLETION has no output and must be reconciled.
     * The outcome is null only when the return condition could not be evaluated.
     */
    record Failure(String deliveryId, Stage stage, Instant timestamp, String principal,
            String resourceType, String action, AuditRecord.Outcome outcome, Map<String, Object> payload) {
        @Override
        public String toString() {
            return "AuditFailure[stage=" + stage + "]";
        }
    }
}
