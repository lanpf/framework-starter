package com.cloud.framework.starter.outbox;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventValidator;
import com.cloud.framework.starter.outbox.error.OutboxError;
import java.util.List;

/** 在映射或发布之前校验整个批次，两个 Outbox 模式共用同一聚合边界。 */
public final class OutboxBatchValidator {
    private OutboxBatchValidator() {
    }

    public static void validate(List<? extends IntegrationEvent> events) {
        IntegrationEventValidator.validateBatch(events);
        IntegrationEvent first = events.get(0);
        for (IntegrationEvent event : events) {
            if (!first.getAggregateType().equals(event.getAggregateType())
                    || !first.getAggregateId().equals(event.getAggregateId())) {
                throw new FrameworkException(
                        OutboxError.BATCH_AGGREGATE_MISMATCH,
                        "Integration event outbox batch must belong to one aggregate."
                );
            }
        }
    }
}
