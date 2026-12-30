# Logging and Audit Rules

## Contents

- [Logging usage](#logging-usage)
- [Exception diagnostics](#exception-diagnostics)
- [Method auditing](#method-auditing)

## Logging usage

- **LOG-PARAMETERIZED-001** **[REQUIRED][BASELINE]** — Use SLF4J placeholders instead of concatenating log messages. Apply the logger declaration convention when Lombok is in use.
- **LOG-EXCEPTION-ARGUMENT-001** **[REQUIRED][BASELINE]** — When logging an exception, pass the exception object as the last argument instead of embedding it in message text.
- **LOG-SEVERITY-001** **[REQUIRED][BASELINE]** — Choose severity by impact and handling. Use ERROR for failures requiring human intervention, WARN for noteworthy contention, recovery or degradation, INFO for normal idempotent outcomes and key operations, state changes or external interactions, and DEBUG for diagnostics. Exception translation alone does not raise severity.
- **LOG-PRODUCTION-DEBUG-001** **[REQUIRED][BASELINE]** — Disable DEBUG in production by default.
- **LOG-BUSINESS-CONTEXT-001** **[REQUIRED][BASELINE]** — Include locatable business context such as use-case/job name, business key, and scene or shard identifier.
- **LOG-TRACE-CONTEXT-001** **[REQUIRED][BASELINE]** — Let the framework inject tracing context; business code must not manually assemble trace fields.
- **LOG-OBSERVABILITY-BOUNDARY-001** **[REQUIRED][BASELINE]** — Logs must not replace metrics, alerts, or distributed tracing.
- **LOG-RECURRING-CONTROL-001** **[REQUIRED][BASELINE]** — Aggregate, rate-limit, or sample high-frequency recurring operational records instead of INFO per occurrence or escalation to WARN to bypass controls. Aggregates retain scene, time window, count, and outcome.
- **LOG-AUDIT-COMPLETENESS-001** **[REQUIRED][BASELINE]** — Retain each mandatory audit event on a controlled channel without sampling, aggregation in place of records, or silent loss. Explicit best-effort auditing allows observable degradation. Diagnostic logs never count as audit records.

## Exception diagnostics

- **LOG-EXCEPTION-DIAGNOSTIC-001** **[REQUIRED][TOPIC]** — Choose severity by impact. `BizException` alone does not warrant ERROR. `TechException.getMessage()` may contain internal diagnostics. Log only necessary diagnostics and traces in controlled logs. Follow the public exception response rules.
- **LOG-EXCEPTION-STACK-001** **[DEFAULT][TOPIC]** — Record necessary full traces at the handling boundary. Translation and propagation layers preserve causes and avoid repeated stack traces.

## Method auditing

- **LOG-AUDIT-POLICY-001** **[REQUIRED][TOPIC]** — Choose the audit policy by operation risk. BEST_EFFORT permits observable degradation on ordinary audit failures while preserving the outcome. For REQUIRED the application must verify before execution that the business change and audit record can take effect atomically or reject the operation. Choose safeguards matching side effects. Annotations and exception propagation alone cannot guarantee atomicity. Neither policy bypasses authentication or authorization.
- **LOG-AUDIT-FIELDS-001** **[REQUIRED][TOPIC]** — For methods requiring per-call audit, create one record at completion with trusted actor, time, resource type, action and outcome. Extract only declared necessary fields. Exclude complete requests, responses, internal diagnostics and stack traces.
- **LOG-AUDIT-SNAPSHOT-001** **[REQUIRED][TOPIC]** — Capture input before invocation and output by outcome on normal return. Freeze nested mutable values at extraction using immutable data, protected deep copies or serialization. Retain no mutable business references. Use the same pre-call snapshot for success and failure. Apply the audit policy on snapshot failure and never record distorted data.
- **LOG-AUDIT-CODEC-001** **[REQUIRED][TOPIC]** — Distinguish shared errors for audit snapshot serialization and deserialization. Preserve best-effort and required audit policies. Keep payloads out of diagnostics. Retain safe causes and use safe context when parser exceptions can expose input.
- **LOG-AUDIT-OUTCOME-001** **[REQUIRED][TOPIC]** — Classify normal returns by contract. With `@Audit`, use `returnFailureWhen` or the adapter default, otherwise treat normal return as success. Apply `onReturnSuccess` or `onReturnFailure` accordingly. On exception record FAILURE, skip return expressions and extract only permitted error details.
- **LOG-AUDIT-DIAGNOSTIC-001** **[REQUIRED][TOPIC]** — Rate-limit or aggregate recurring audit failure diagnostics as operational logs. Retain stage, category, window and count. Avoid unnecessary asynchronous log submissions per failure. Never throttle mandatory audit records.
- **LOG-AUDIT-WRITE-001** **[REQUIRED][TOPIC]** — `AuditRecorder.record` returns normally only on contractual confirmation and throws on failure. The framework reports failures. For best effort preserve the original result and isolate writer faults in the application. For mandatory auditing block on preparation failure and propagate later failures to the application consistency boundary. Preserve any original business exception and attach the audit failure. Never report an effective operation as unexecuted.
