# Messaging Verification Rules

## Broker integration and recovery

- **TEST-MESSAGE-INTEGRATION-001** **[REQUIRED][TOPIC]** — Use a real broker in the smoke-test phase to cover post-commit publication, publication retry, duplicate delivery, aggregate ordering, dead letters, and delayed-delivery tolerance.
- **TEST-MESSAGE-RECOVERY-001** **[REQUIRED][TOPIC]** — Exercise database-commit/broker-unavailable, interrupted-consumer, and backlog-recovery failures in the smoke-test phase.
- **TEST-MESSAGE-METRICS-001** **[REQUIRED][TOPIC]** — During deployment acceptance, verify application and broker metrics and alerts together. Exercise backlog growth, dead-letter routing, draining after recovery and collection failures. Check that multiple instances do not double-count backlog and missing or stale data is never interpreted as zero backlog.
- **TEST-MESSAGE-CONTRACT-001** **[REQUIRED][TOPIC]** — Test default and extended events, nested payloads and multiple partitions at one destination. Invalid last items or mixed destinations must yield zero sends, writes and ignored counts. Verify supplier call counts and no sends on preparation failure.
- **TEST-MESSAGE-SNAPSHOT-001** **[REQUIRED][TOPIC]** — Use real storage and transport to compare frozen and delivered bytes, extensions, headers, content type and encoding. Cover corrupt snapshots, partial confirmation, timeouts, competing owners, lease expiry, exhausted budgets and idempotent replay.
