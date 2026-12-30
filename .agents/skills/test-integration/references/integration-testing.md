# Integration Testing Rules

## Contents

- [Phase and boundaries](#phase-and-boundaries)
- [Structure, documentation, and observation](#structure-documentation-and-observation)
- [Real adapters and cross-module contracts](#real-adapters-and-cross-module-contracts)

## Phase and boundaries

- **TEST-PHASE-002** **[REQUIRED][TOPIC]** — Use focused integration regressions during development or in PRs. Smoke testing verifies critical paths and the deployment environment.
- **TEST-INTEGRATION-CLASSIFICATION-001** **[REQUIRED][TOPIC]** — Tests of real implementation collaboration across modules, full auto-configuration, real databases, or real middleware are integration tests; merely referencing another module's interface or DTO is insufficient.
- **TEST-INTEGRATION-PLACEMENT-001** **[REQUIRED][TOPIC]** — Put service integration tests in the architecture-defined standalone test module, outside production modules.
- **TEST-CONTAINERS-001** **[DEFAULT][TOPIC]** — Prefer Testcontainers for isolated and repeatable real-infrastructure scenarios.
- **TEST-CONTAINER-IMAGE-001** **[DEFAULT][TOPIC]** — For container-based integration tests, prefer officially maintained standard image variants, not lightweight variants by default; also satisfy the production-parity and target-architecture requirements.
- **TEST-CONTAINER-PRODUCTION-PARITY-001** **[REQUIRED][TOPIC]** — Pin the image version and match the production-agreed source, version and variant. Do not substitute latest, arbitrary local tags or mismatched variants.
- **TEST-CONTAINER-LOCAL-CACHE-001** **[DEFAULT][TOPIC]** — Reuse a local image matching the selected source, version, variant and target architecture. Pull when it is missing, incompatible or explicitly due for refresh.
- **TEST-CONTAINER-ARCH-001** **[REQUIRED][TOPIC]** — Confirm that each image manifest supports the target architectures of local development and CI runners.
- **TEST-CONTAINER-MULTIARCH-001** **[DEFAULT][TOPIC]** — Prefer one multi-architecture image that supports both local development and CI runners.

## Structure, documentation, and observation

- **TEST-SELF-CONTAINED-001** **[DEFAULT][TOPIC]** — Prefer self-contained integration scenarios, with containers, test application, configuration, probes, and lifecycle management in the corresponding `*IT`.
- **TEST-IT-CLASS-NAME-001** **[REQUIRED][TOPIC]** — Name integration tests `*IT`; method naming follows unit-test naming rules.
- **TEST-IT-RUNNER-001** **[REQUIRED][TOPIC]** — Run integration tests with Maven Failsafe in integration-test and verify phases.
- **TEST-CLEANUP-001** **[DEFAULT][TOPIC]** — Prefer `@Testcontainers` and `@Container` to manage external infrastructure.
- **TEST-RESOURCE-CLEANUP-001** **[REQUIRED][TOPIC]** — Release application contexts, executors, containers, and other created resources in `@AfterEach` or an equivalent lifecycle boundary.
- **TEST-DOC-001** **[REQUIRED][TOPIC]** — Provide same-named scenario documentation for fault drills and tests requiring human interpretation, including purpose, setup, commands, observation points and expected results. Automated regressions may rely on their test reports.
- **TEST-MODULE-README-001** **[REQUIRED][TOPIC]** — A standalone test module README contains only coverage, environment requirements, unified execution, report location, and documentation index.
- **TEST-SCENARIO-DOC-LOCATION-001** **[REQUIRED][TOPIC]** — Put detailed integration scenarios in the standalone test module's `docs/<TestClass>.md`.
- **TEST-OBSERVABLE-001** **[REQUIRED][TOPIC]** — Provide observation steps for fault drills and scenarios requiring manual interpretation. For automated regressions, use reproducible assertions and failure diagnostics.

## Real adapters and cross-module contracts

- **TEST-AUDIT-ATOMICITY-001** **[REQUIRED][TOPIC]** — Applications using mandatory auditing must exercise the real entry point for success, audit preparation failure, audit write failure and business failure. Independently check final persisted business and audit state after completion for atomicity and the failed-attempt retention contract. Mock counts or propagated exceptions alone are insufficient.
- **TEST-INTEGRATION-BOUNDARY-001** **[REQUIRED][TOPIC]** — When correctness depends on wiring, proxy interception, transactions or middleware, exercise the actual affected entry point and implementation. Assert visible results and side effects. Direct target calls or mocks of the adapter under test cannot prove boundary behavior.
- **TEST-INTEGRATION-PARITY-001** **[DEFAULT][TOPIC]** — For multiple adapters of one contract, reuse inputs and expectations across affected adapters. Verify protocol-specific behavior separately.
- **TEST-METHOD-VALIDATION-001** **[REQUIRED][TOPIC]** — Invoke invalid inputs through the real injected entry point. Assert violation paths and no method-body side effects. Cover valid calls, replacements, missing providers or processors and validation bypass failures.
- **TEST-METHOD-VALIDATION-002** **[REQUIRED][TOPIC]** — Verify proxy types, groups and lazy boundaries. Exercise consumer-only wiring without sender creation, direct misconfiguration without Noop fallback and reliable startup rejection under global lazy initialization. Distinguish external request failures from internal method failures and verify codes and safe public messages.
