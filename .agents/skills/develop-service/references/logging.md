# Logging and Sensitive Data Rules

## Contents

- [Logging usage](#logging-usage)
- [Sensitive data and masking](#sensitive-data-and-masking)
- [Exception diagnostics](#exception-diagnostics)
- [Method auditing](#method-auditing)

## Logging usage

- **LOG-PARAMETERIZED-001** **[REQUIRED][BASELINE]** — Use SLF4J placeholders instead of concatenating log messages. Apply the logger declaration convention when Lombok is in use.
- **LOG-EXCEPTION-ARGUMENT-001** **[REQUIRED][BASELINE]** — When logging an exception, pass the exception object as the last argument instead of embedding it in message text.
- **LOG-SEVERITY-001** **[REQUIRED][BASELINE]** — Choose severity by impact and handling. Use ERROR for failures requiring human intervention, WARN for noteworthy contention, recovery or degradation, INFO for normal idempotent outcomes and key operations, state changes or external interactions, and DEBUG for diagnostics. Exception translation alone does not raise severity.
- **LOG-PRODUCTION-DEBUG-001** **[REQUIRED][BASELINE]** — Disable DEBUG in production by default.
- **LOG-BUSINESS-CONTEXT-001** **[REQUIRED][BASELINE]** — Include locatable business context such as use-case/job name, sanitized business key, and scene or shard identifier.
- **LOG-TRACE-CONTEXT-001** **[REQUIRED][BASELINE]** — Let the framework inject tracing context; business code must not manually assemble trace fields.
- **LOG-OBSERVABILITY-BOUNDARY-001** **[REQUIRED][BASELINE]** — Logs must not replace metrics, alerts, or distributed tracing.
- **LOG-RECURRING-CONTROL-001** **[REQUIRED][BASELINE]** — Aggregate, rate-limit, or sample high-frequency recurring operational records instead of INFO per occurrence or escalation to WARN to bypass controls. Aggregates retain scene, time window, count, and outcome.
- **LOG-AUDIT-COMPLETENESS-001** **[REQUIRED][BASELINE]** — Explicit per-event audit records must use a controlled audit channel without sampling or loss.

## Sensitive data and masking

- **SENSITIVE-DATA-001** **[REQUIRED][BASELINE]** — Sensitive data means passwords, tokens, keys, certificates, government IDs, phone numbers, bank-card numbers, biometrics, precise addresses, and similar personal data, plus complete request or response payloads.
- **SENSITIVE-PLAINTEXT-001** **[REQUIRED][BASELINE]** — Keep sensitive plaintext out of all logs, including messages, arguments, MDC, exception messages, stack traces and cause chains.
- **SENSITIVE-CENTRAL-MASK-001** **[REQUIRED][BASELINE]** — Correlate sensitive business keys only through centralized masking or irreversible digests; do not scatter such implementations in business code.
- **SENSITIVE-MASK-001** **[REQUIRED][BASELINE]** — When a log must reference a sensitive business key, use the centrally implemented masking or irreversible digest; do not scatter masking logic across business code, keep the data type recognizable while masking the value itself (for example a phone number as `138****1234`), and keep one consistent mask format per sensitive type.

## Exception diagnostics

- **LOG-EXCEPTION-DIAGNOSTIC-001** **[REQUIRED][TOPIC]** — Choose severity by impact. `BizException` alone does not warrant ERROR. `TechException.getMessage()` may contain internal diagnostics. Log only necessary sanitized diagnostics and traces in controlled logs. Follow the public exception response rules.
- **LOG-EXCEPTION-STACK-001** **[DEFAULT][TOPIC]** — Record necessary full traces at the handling boundary. Translation and propagation layers preserve causes and avoid repeated stack traces.

## Method auditing

- **LOG-AUDIT-FIELDS-001** **[REQUIRED][TOPIC]** — For methods requiring per-call audit, create one record at completion with trusted actor, time, resource type, action and outcome. Extract only declared necessary fields and protect sensitive values. Exclude complete requests, responses, internal diagnostics and stack traces.
- **LOG-AUDIT-SNAPSHOT-001** **[REQUIRED][TOPIC]** — Capture inputs before invocation and outputs on normal return according to outcome. Freeze nested containers and mutable values at extraction time. Use the same pre-call input snapshot for success and failure.
- **LOG-AUDIT-OUTCOME-001** **[REQUIRED][TOPIC]** — Classify normal returns by contract. With `@Audit`, use `returnFailureWhen` or the adapter default, otherwise treat normal return as success. Apply `onReturnSuccess` or `onReturnFailure` accordingly. On exception record FAILURE, skip return expressions and extract only permitted error details.
- **LOG-AUDIT-WRITE-001** **[REQUIRED][TOPIC]** — `AuditRecorder.record` returns normally only on confirmation per the writer contract and throws on failure. Handle write failures separately without changing the audited outcome or substituting ordinary logs for audit records.
