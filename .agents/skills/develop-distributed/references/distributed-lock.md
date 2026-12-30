# Distributed Lock Rules

## Correctness and execution

- **LOCK-DEFENSE-001** **[REQUIRED][TOPIC]** — Design for expiry, process pauses, network partitions and repeated execution. Protected writes require a correctness mechanism independent of the distributed lock.
- **LOCK-PORT-001** **[REQUIRED][TOPIC]** — Use the injected `LockExecutor` and `LockContext(waitTime, lockNames)`; business code must not depend directly on Redisson, Spring Integration Redis Lock, or raw Redis lock commands.
- **LOCK-VALIDATION-001** **[REQUIRED][TOPIC]** — Use injected `LockExecutor` and `LockProvider` as ordinary technical abstractions. Enforce necessary inputs with `Require` without a validation proxy. `LockContext` validates wait time and keys and copies them at construction. Providers reject missing, empty or blank key segments before normalization.
- **LOCK-KEY-STABILITY-001** **[REQUIRED][TOPIC]** — Business lock key segments together identify the same contended resource stably; never use random keys or multiple formats for one resource.
- **LOCK-KEY-RESOLUTION-001** **[REQUIRED][TOPIC]** — Pass only nonblank business segments without namespace prefixes. `LockExecutor` obtains a lock via `LockProvider.obtain` and manages acquisition, callback and release. Provider adapters resolve segments. Redis adapters apply the namespace once via `ResourceNameResolver`.
- **LOCK-KEY-SENSITIVE-001** **[REQUIRED][TOPIC]** — Lock key segments contain no sensitive data.
- **LOCK-WAIT-BOUND-001** **[REQUIRED][TOPIC]** — Bound wait time by business SLA; never wait indefinitely or spin without backoff.
- **LOCK-WAIT-IMMEDIATE-001** **[DEFAULT][TOPIC]** — Prefer immediate lock acquisition by default.
- **LOCK-WAIT-FAILURE-001** **[REQUIRED][TOPIC]** — When acquisition times out or fails to acquire immediately, skip the callback. The `Callable` overload returns `Optional.empty()` and `ThrowingRunnable` returns false. Map this to an explicit retryable, conflict or degradation outcome.
- **LOCK-CALLBACK-RESULT-001** **[REQUIRED][TOPIC]** — A successful `Callable` returns a non-null value wrapped by the executor in `Optional.of(result)`. Null triggers an illegal-state failure. Propagate callback exceptions. Release in finally in both failure cases and never retry executed work as lock contention.
- **LOCK-CALLBACK-ABSENCE-001** **[REQUIRED][TOPIC]** — Use `ThrowingRunnable` for void operations. Normal completion returns true. Express absent business data explicitly, for example with an inner `Optional` for the result and the outer `Optional` for lock acquisition.
- **LOCK-LEASE-BOUND-001** **[REQUIRED][TOPIC]** — Cover the normal critical-section upper bound with a lease and safety margin; bound critical-section duration even with automatic renewal.
- **LOCK-CRITICAL-SECTION-001** **[REQUIRED][TOPIC]** — Restrict critical sections to necessary read/modify/write work, excluding avoidable remote calls, large batch processing, and long transactions.
- **LOCK-RELEASE-001** **[REQUIRED][TOPIC]** — Use `LockExecutor`-managed execution so only the owning flow unlocks in `finally`; do not transfer lock ownership across threads.
- **LOCK-TRANSACTION-BOUNDARY-001** **[REQUIRED][TOPIC]** — When a lock protects database work, acquire it before opening the protected transaction and release it only after commit or rollback completes. A method returning is not proof of transaction completion; verify actual boundaries with outer transactions and proxies.
- **LOCK-ORDER-001** **[REQUIRED][TOPIC]** — Define one global acquisition order for multiple locks; when one aggregate or stable business key can represent the resource, use that single lock instead of expanding the lock set.
