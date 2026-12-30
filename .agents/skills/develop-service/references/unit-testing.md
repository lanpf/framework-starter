# Unit Testing Rules

## Contents

- [Phase and boundaries](#phase-and-boundaries)
- [Structure and naming](#structure-and-naming)
- [Concurrency testing](#concurrency-testing)
- [Public contract regression](#public-contract-regression)

## Phase and boundaries

- **TEST-PHASE-001** **[DEFAULT][BASELINE]** — Prefer fast unit and module-contract tests during development. Write and run a focused integration regression with the change when SQL, transaction commit, wiring, or middleware semantics matter.
- **TEST-LOCATION-001** **[REQUIRED][BASELINE]** — Keep unit and module contract tests in the tested module's `src/test`.
- **TEST-BEHAVIOR-001** **[REQUIRED][BASELINE]** — Verify observable behavior and public contracts rather than unnecessary implementation details.
- **TEST-MOCK-001** **[REQUIRED][BASELINE]** — In unit tests, mock only injected external collaborators; do not partially mock or spy on the subject under test.
- **TEST-MANAGED-UNIT-001** **[REQUIRED][TOPIC]** — Isolated logic tests may construct the subject directly. Verify proxy-dependent validation, transactions and auditing through real container entry points. Direct calls or manual validation cannot prove interception.

## Structure and naming

- **TEST-REUSE-001** **[DEFAULT][BASELINE]** — Extract test support only for stable and meaningful reuse; do not create a common test base merely to remove small duplication.
- **TEST-UNIT-CLASS-NAME-001** **[REQUIRED][BASELINE]** — Name unit and module contract tests `*Test`.
- **TEST-UNIT-RUNNER-001** **[REQUIRED][BASELINE]** — Run unit and module contract tests with Maven Surefire in the test phase.
- **TEST-METHOD-NAME-001** **[DEFAULT][BASELINE]** — Name test methods `should<ExpectedBehavior>` to state the observable behavior directly.

## Concurrency testing

- **TEST-CONCURRENCY-001** **[REQUIRED][TOPIC]** — When adding or changing shared state or concurrency controls, test contention, repeated execution, visibility, failure recovery and resource release as applicable to the contract. For rate limiting, aggregation, window rotation, capacity limits and shutdown draining, verify admissions against the configured policy, count conservation, window boundaries, capacity bounds and no lost or duplicated work during concurrent shutdown as applicable.
- **TEST-CONCURRENCY-COORDINATION-001** **[DEFAULT][TOPIC]** — Prefer `CountDownLatch`, `CyclicBarrier`, `Phaser` or similar coordination to control test order and an injectable time source for windows and expiration boundaries. Avoid inferring thread state from fixed `Thread.sleep()` delays. Bound waits and release executors and other resources even when assertions fail.

## Public contract regression

- **TEST-CONTRACT-BEHAVIOR-001** **[REQUIRED][TOPIC]** — For new or changed public contracts, cover affected normal results, boundary inputs and failures close to the implementation. Assert both expected and prohibited side effects. Use integration tests for real wiring or collaboration across module implementations.
- **TEST-CONTRACT-STABILITY-001** **[REQUIRED][TOPIC]** — Assert stable protocol values such as published error codes against independent literals or published fixtures. Do not derive expectations from the same enum, constant or generator as the actual result.
- **TEST-PORT-VALIDATION-001** **[REQUIRED][TOPIC]** — Test ordinary technical implementations without Spring method proxies or a Provider for valid calls, invalid arguments, dynamic results and state errors. Check inherited, overloaded and element constraints and absence of redeclarations for declarative ports.
- **TEST-ERROR-REGISTRY-001** **[REQUIRED][TOPIC]** — Check codes and public messages against independent literals. Verify cross-module uniqueness, ranges, first codes ending in `0`, general `*_INVALID` placement and published exceptions. Cover reserved-slot collisions, preserved mappings and diagnostic isolation.
