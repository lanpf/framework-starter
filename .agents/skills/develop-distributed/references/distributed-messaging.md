# Distributed Messaging Rules

## Publication and ordering

- **MESSAGE-OUTBOX-PORT-001** **[REQUIRED][TOPIC]** — Application submits integration events only through `IntegrationEventOutbox`, without direct RabbitMQ templates or broker APIs.
- **MESSAGE-OUTBOX-TRANSACTION-001** **[REQUIRED][TOPIC]** — Commit business state and outbox rows atomically in the same local transaction; direct publication must not replace reliable outbox semantics.
- **MESSAGE-OUTBOX-SIGNAL-001** **[REQUIRED][TOPIC]** — Trigger an outbox publication signal only after transaction commit.
- **MESSAGE-CONTRACT-FIELDS-001** **[REQUIRED][TOPIC]** — Require nonblank `eventId`, `eventType`, `aggregateType` and `aggregateId` strings and a non-null Instant `occurredAt`. The creator ensures globally unique `eventId` values.
- **MESSAGE-CONTRACT-HEADERS-001** **[REQUIRED][TOPIC]** — Preserve the four original identity values in `x-event-id`, `x-event-type`, `x-aggregate-type` and `x-aggregate-id` using `IntegrationEventHeaders`. Carry `occurredAt` only in the payload.
- **MESSAGE-CONTRACT-MODEL-001** **[REQUIRED][TOPIC]** — Never directly serialize domain entities as integration events; use the distinct domain/integration type boundary defined by service layering.
- **MESSAGE-PUBLICATION-VALIDATION-001** **[REQUIRED][TOPIC]** — Validate before sending or appending to outbox. Reject null or empty batches and null elements. Validate the entire batch before any send or write, including in overrides. Without effective cascaded method validation, adapters call `IntegrationEventValidator.validate` or `validateBatch`.
- **MESSAGE-PUBLISH-BATCH-001** **[REQUIRED][TOPIC]** — `IntegrationEventPublisher.publishAll` sends sequentially in input order. Stop and propagate send exceptions. Earlier sends are not rolled back. Account for partial success and duplicate delivery on retry.
- **MESSAGE-BATCH-001** **[REQUIRED][TOPIC]** — Group `IntegrationEventOutbox.appendAll` batches by aggregate. Before writing, adapters check that `aggregateType` and `aggregateId` both match across the batch. Preserve input order and batch sequence. Generic `validateBatch` checks structure and fields only. Generic publishing has no single-aggregate restriction.
- **MESSAGE-PARTITION-001** **[REQUIRED][TOPIC]** — Use a stable aggregate ID as the `PartitionedOperations` key when aggregate ordering is needed. The contract cannot depend on global ordering.
- **MESSAGE-DESTINATION-CONFIG-001** **[REQUIRED][TOPIC]** — Configure and validate destinations, partition counts, weights, and routing algorithms centrally at startup; business code must not create unmanaged destinations dynamically.
- **MESSAGE-PARTITION-MIGRATION-001** **[REQUIRED][TOPIC]** — Before changing a partition count or routing algorithm, assess in-flight messages and ordering impact and define a migration plan.
- **MESSAGE-EVOLUTION-001** **[REQUIRED][TOPIC]** — Preserve backward compatibility with defaults for additions and versioned migrations for removals, renames or semantic changes. Preserve wire event types on class renames or migrate them explicitly. Assess outbox, in-flight, queued and replayed events before tightening validation.

## Consumption and delay

- **MESSAGE-IDEMPOTENCY-001** **[REQUIRED][TOPIC]** — Design consumers for at-least-once delivery and deduplicate by event ID or a stable business idempotency key; never assume a broker, outbox, or listener delivers once.
- **MESSAGE-LOCAL-IDEMPOTENCY-ATOMIC-001** **[REQUIRED][TOPIC]** — Commit completed-consumption deduplication and local business writes atomically in the same transaction; never mark consumed before separate fallible writes.
- **MESSAGE-EXTERNAL-IDEMPOTENCY-001** **[REQUIRED][TOPIC]** — For nontransactional external effects, use a recoverable idempotency protocol preventing missed processing or duplicated side effects on retries.
- **MESSAGE-ACK-COMMIT-001** **[REQUIRED][TOPIC]** — Acknowledge only after business processing and local transaction success.
- **MESSAGE-CONSUMER-RETRY-001** **[REQUIRED][TOPIC]** — On consumer failure, use classified bounded retries and backoff.
- **MESSAGE-CONSUMER-DEADLETTER-001** **[REQUIRED][TOPIC]** — Route unrecoverable messages or those exceeding retry thresholds to dead-letter or manual handling.
- **MESSAGE-LISTENER-001** **[REQUIRED][TOPIC]** — Listeners deserialize, validate, enter idempotency control, and must not swallow failures before acknowledgement; their layer responsibility follows the interfaces rules.
- **MESSAGE-DELAY-PURPOSE-001** **[REQUIRED][TOPIC]** — Use delayed messages only for error-tolerant retries, reminders, and auxiliary flows, never as precise timers or the sole guarantee of a core-business deadline.
- **MESSAGE-DELAY-STATE-001** **[REQUIRED][TOPIC]** — On delayed-message arrival recheck state and idempotency; expired or completed work must not repeat side effects.
- **MESSAGE-DELAY-PORT-001** **[REQUIRED][TOPIC]** — Use `DelayedOperations` with an explicit delay and keep RabbitMQ delayed-topology details out of business code.
- **MESSAGE-DELAY-QUORUM-001** **[REQUIRED][TOPIC]** — When at-least-once delayed delivery is required, use a quorum configuration supporting that semantics.
- **MESSAGE-DELAY-PARAMETER-001** **[REQUIRED][TOPIC]** — Validate delay levels, tick, and maximum TTL against supported ranges at startup.
- **MESSAGE-METRICS-001** **[REQUIRED][TOPIC]** — Monitor publication confirms/returns, outbox backlog, retries, consumer lag, and dead-letter counts.
- **MESSAGE-TRACE-CONTEXT-001** **[REQUIRED][TOPIC]** — Trace message processing with event ID, aggregate ID, and destination.
