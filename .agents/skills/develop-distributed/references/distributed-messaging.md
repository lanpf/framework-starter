# Distributed Messaging Rules

## Contents

- [Events and publication](#events-and-publication)
- [Partitioned message construction](#partitioned-message-construction)
- [Outbox snapshots and recovery](#outbox-snapshots-and-recovery)
- [Partitioning and ordering](#partitioning-and-ordering)
- [Consumption and reliability](#consumption-and-reliability)
- [Delayed messages](#delayed-messages)

## Events and publication

- **MESSAGE-OUTBOX-PORT-001** **[REQUIRED][TOPIC]** — Application submits integration events only through `IntegrationEventOutbox`, without direct RabbitMQ templates or broker APIs.
- **MESSAGE-OUTBOX-TRANSACTION-001** **[REQUIRED][TOPIC]** — Commit business state and outbox rows atomically in the same local transaction; direct publication must not replace reliable outbox semantics.
- **MESSAGE-OUTBOX-SIGNAL-001** **[REQUIRED][TOPIC]** — Trigger an outbox publication signal only after transaction commit.
- **MESSAGE-CONTRACT-FIELDS-001** **[REQUIRED][TOPIC]** — Require nonblank `eventId`, `eventType`, `aggregateType`, `aggregateId`, a non-null Instant `occurredAt` and non-null `payload` on `IntegrationEvent<T>`. Creators provide globally unique event IDs and explicit stable business event types independent of Java class names.
- **MESSAGE-PAYLOAD-001** **[REQUIRED][TOPIC]** — `payload()` carries business data. Declare `@NotNull @Valid` on the interface default getter `getPayload()` for cascading validation. Use the `DefaultIntegrationEvent<T>` record or an application implementation.
- **MESSAGE-BATCH-CAPABILITY-001** **[DEFAULT][TOPIC]** — Prefer a native batch operation when it satisfies the contract. Avoid loops sending singleton lists to a batch API.
- **MESSAGE-CONTRACT-HEADERS-001** **[REQUIRED][TOPIC]** — Use `IntegrationEventHeaders` to preserve original values in `x-event-id`, `x-event-type`, `x-aggregate-type`, `x-aggregate-id`. Keep `occurredAt` in the event body only. Do not automatically promote business data or extension fields to headers.
- **MESSAGE-CONTRACT-MODEL-001** **[REQUIRED][TOPIC]** — Never serialize domain entities directly as events or payloads. Allow application-specific top-level metadata and keep API event types separate from domain events.
- **MESSAGE-PUBLICATION-VALIDATION-001** **[REQUIRED][TOPIC]** — Reject null events, null or empty batches and null elements. Enforce method validation and cascade through the entire batch, events and payloads before any send, write or ignored count. Overrides and replacements honor the same contract. Plain Java callers must arrange actual validation.
- **MESSAGE-PUBLISH-BATCH-001** **[REQUIRED][TOPIC]** — Declare both `publish` and `publishAll` on `IntegrationEventPublisher`. Submit in input order and propagate failures. Allow partial success after sending starts. Already sent messages are not recalled. Handle duplicates on retry. No cross-partition atomicity or global consumption order is implied.
- **MESSAGE-BATCH-001** **[REQUIRED][TOPIC]** — Apply `@SingleAggregateType` to batch parameters of `IntegrationEventPublisher.publishAll` and `IntegrationEventOutbox.appendAll`. Require one `aggregateType`. Allow different `aggregateId`, `eventType` and payload types. Preserve Outbox input order and batch sequence.
- **MESSAGE-EVOLUTION-001** **[REQUIRED][TOPIC]** — Evolve published events compatibly. Give additions compatible defaults and migrate removals, renames or changes of meaning. Assess stored Outbox rows, in-flight messages, backlogs and replay before tightening validation. Unpublished contracts without existing data need no compatibility layer.

## Partitioned message construction

- **MESSAGE-ABSTRACTION-001** **[REQUIRED][TOPIC]** — Use `IntegrationEventPublisher` for business event publishing and `PartitionedOperations` for partitioned adapters and reliable Outbox delivery. Keep broker APIs out of generic contracts. Do not introduce a separate frozen event model or publisher.
- **MESSAGE-PORT-VALIDATION-001** **[REQUIRED][TOPIC]** — Use declarative validation for integration event publication, Outbox append, partitioned and delayed sends. Validate batch containers and elements, cascading only by contract. Selectors use `Require`. Validate supplier results separately from supplier presence.
- **MESSAGE-SOURCE-001** **[REQUIRED][TOPIC]** — Use only source type parameter `T` on the core `PartitionedOperations.convertAndSend` and `convertAndSendBatch` methods. Extract the body using `Function<? super T, ?> payloadSupplier`. Convenience overloads delegate with `Function.identity()` when the source is the body.
- **MESSAGE-SUPPLIER-001** **[REQUIRED][TOPIC]** — Pass the same original source to `payloadSupplier`, `headersSupplier` and `partitionArgSupplier`. Reject null sources, bodies and partition arguments. A null header result means no custom headers.
- **MESSAGE-SUPPLIER-002** **[REQUIRED][TOPIC]** — Per send attempt, invoke each supplier at most once per input position. Finish extraction, result checks, routing and all feasible pre-conversion for the entire batch before sending. Preparation failures must send nothing.
- **MESSAGE-BINARY-001** **[REQUIRED][TOPIC]** — Transmit `byte[]` unchanged without object serialization. Map declared content type and encoding to transport metadata. Do not assume all bytes are JSON. Apply configured conversion to strings and other objects without inferring JSON from text.

## Outbox snapshots and recovery

- **MESSAGE-SNAPSHOT-001** **[REQUIRED][TOPIC]** — Freeze the complete event JSON in reliable Outbox storage, including all five standard fields, non-null `payload` and application extensions. Never persist just the business data or a Java class name.
- **MESSAGE-SNAPSHOT-INTEGRITY-001** **[REQUIRED][TOPIC]** — Validate all snapshots before writing and before recovery sends. Check batch membership, contiguous sequence, unique event IDs and one destination. Match each JSON identity and occurrence time to its own row. Allow different partition keys. Reject missing or null payloads, duplicate fields and trailing data.
- **MESSAGE-SNAPSHOT-002** **[REQUIRED][TOPIC]** — Use stored rows as recovery sources. Extract headers and partition arguments from the row. Send unchanged full JSON as UTF-8 bytes with `application/json` and encoding metadata. Never deserialize business types, reconstruct events or serialize again.
- **MESSAGE-DELIVERY-001** **[REQUIRED][TOPIC]** — `PartitionedOperations` returns only after broker confirmation of the single send or every batch item. Adapters reject unsuitable configuration. Failures, returns, timeouts and unknown outcomes never count as success. Complete a reliable Outbox batch only after all confirmations. Confirmation does not imply consumption.
- **MESSAGE-ENVELOPE-ERROR-001** **[REQUIRED][TOPIC]** — Check envelopes and batches before saving and recovery dispatch. Classify corrupt identity, membership, sequence, aggregate type or snapshot structure as `ENVELOPE_INVALID`. Preserve input `@SingleAggregateType` violations as constraint failures. A lost claim on completion after confirmation is `ILLEGAL_STATE`. Preserve claim-loss monitoring and propagate database exceptions under their contracts.
- **MESSAGE-RECOVERY-001** **[REQUIRED][TOPIC]** — Claim by batch and guard status updates with the claim token. Check applicable lease and task budgets before claiming and each dispatch. Stop starting operations if the reserve is insufficient. Retrying a partially successful batch must tolerate replay of confirmed messages.

## Partitioning and ordering

- **MESSAGE-PARTITION-001** **[REQUIRED][TOPIC]** — For aggregate ordering, keep partition keys stable and verify producer and consumer ordering. Placement in one partition alone does not guarantee order across batches. Never rely on global order.
- **MESSAGE-DESTINATION-001** **[REQUIRED][TOPIC]** — Use `aggregateType` as the logical destination. Transport implementations map it to broker routes.
- **MESSAGE-PARTITION-KEY-001** **[REQUIRED][TOPIC]** — Use each event's `aggregateId` as its partition key. One batch may span multiple partitions.
- **MESSAGE-DESTINATION-CONFIG-001** **[REQUIRED][TOPIC]** — Configure and validate destinations, partition counts, weights, and routing algorithms centrally at startup; business code must not create unmanaged destinations dynamically.
- **MESSAGE-PARTITION-MIGRATION-001** **[REQUIRED][TOPIC]** — Before changing a partition count or routing algorithm, assess in-flight messages and ordering impact and define a migration plan.

## Consumption and reliability

- **MESSAGE-IDEMPOTENCY-001** **[REQUIRED][TOPIC]** — Design consumers for at-least-once delivery and deduplicate by event ID or a stable business idempotency key; never assume a broker, outbox, or listener delivers once.
- **MESSAGE-LOCAL-IDEMPOTENCY-ATOMIC-001** **[REQUIRED][TOPIC]** — Commit completed-consumption deduplication and local business writes atomically in the same transaction; never mark consumed before separate fallible writes.
- **MESSAGE-EXTERNAL-IDEMPOTENCY-001** **[REQUIRED][TOPIC]** — For nontransactional external effects, use a recoverable idempotency protocol preventing missed processing or duplicated side effects on retries.
- **MESSAGE-ACK-COMMIT-001** **[REQUIRED][TOPIC]** — Acknowledge only after business processing and local transaction success.
- **MESSAGE-CONSUMER-RETRY-001** **[REQUIRED][TOPIC]** — On consumer failure, use classified bounded retries and backoff.
- **MESSAGE-CONSUMER-DEADLETTER-001** **[REQUIRED][TOPIC]** — Route unrecoverable messages or those exceeding retry thresholds to dead-letter or manual handling.
- **MESSAGE-LISTENER-001** **[REQUIRED][TOPIC]** — Listeners deserialize, validate, enter idempotency control, and must not swallow failures before acknowledgement; their layer responsibility follows the interfaces rules.
- **MESSAGE-METRICS-001** **[REQUIRED][TOPIC]** — Monitor publication confirms/returns, outbox backlog, retries, consumer lag, and dead-letter counts.
- **MESSAGE-BROKER-METRICS-001** **[DEFAULT][TOPIC]** — Prefer native broker monitoring for queue depth, unacknowledged messages, dead-letter backlog and node health. Avoid polling shared queues from each application instance or counting the same backlog more than once. Document gaps, collection ownership and deduplication when native monitoring is insufficient.
- **MESSAGE-APPLICATION-METRICS-001** **[REQUIRED][TOPIC]** — Applications must cover publication confirms and returns, consumer failures, retries and exhaustion, plus outbox backlog, oldest pending age and recovery outcomes where applicable. Distinguish dead-letter arrivals from current backlog. Assess consumer lag using unacknowledged counts, processing rates or message age.
- **MESSAGE-TRACE-CONTEXT-001** **[REQUIRED][TOPIC]** — Trace message processing with event ID, aggregate ID, and destination.

## Delayed messages

- **MESSAGE-DELAY-PURPOSE-001** **[REQUIRED][TOPIC]** — Use delayed messages only for error-tolerant retries, reminders, and auxiliary flows, never as precise timers or the sole guarantee of a core-business deadline.
- **MESSAGE-DELAY-STATE-001** **[REQUIRED][TOPIC]** — On delayed-message arrival recheck state and idempotency; expired or completed work must not repeat side effects.
- **MESSAGE-DELAY-PORT-001** **[REQUIRED][TOPIC]** — Use `DelayedOperations` with an explicit delay and keep RabbitMQ delayed-topology details out of business code.
- **MESSAGE-DELAY-QUORUM-001** **[REQUIRED][TOPIC]** — When at-least-once delayed delivery is required, use a quorum configuration supporting that semantics.
- **MESSAGE-DELAY-PARAMETER-001** **[REQUIRED][TOPIC]** — Validate delay levels, tick, and maximum TTL against supported ranges at startup.
