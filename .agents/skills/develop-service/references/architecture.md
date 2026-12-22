# Service Architecture Rules

## Contents

- [Service domain contract](#service-domain-contract)
- [Modules](#modules)
- [Package structure](#package-structure)
- [Dependency direction](#dependency-direction)
- [Responsibility cohesion and boundary checks](#responsibility-cohesion-and-boundary-checks)
- [Project configuration](#project-configuration)

## Service domain contract

- **SERVICE-DOMAIN-DOC-002** **[REQUIRED][TOPIC]** — Read authoritative project documents before changing layering, domain boundaries, or API business semantics; project rules may add or tighten shared rules but must not duplicate, relax, or override them.

## Modules

- **ARCH-MODULE-API-001** **[REQUIRED][TOPIC]** — `<service>-api` defines stable external API contracts.
- **ARCH-MODULE-DOMAIN-001** **[REQUIRED][TOPIC]** — `<service>-domain` owns the core domain model and rules.
- **ARCH-MODULE-APPLICATION-001** **[REQUIRED][TOPIC]** — `<service>-application` orchestrates write use cases and read-only queries.
- **ARCH-MODULE-INFRA-001** **[REQUIRED][TOPIC]** — `<service>-infrastructure` contains technical adapters, persistence abstractions, and technology-neutral shared conversions, but no DOs or conversion mappers tied to a concrete persistence technology.
- **ARCH-MODULE-TECH-001** **[REQUIRED][TOPIC]** — Use `<service>-infrastructure-persistence-<technology>`, `<service>-infrastructure-scheduler-<technology>` and `<service>-infrastructure-message-<technology>` for concrete persistence, scheduling and messaging implementations respectively. See the persistence reference for persistence implementation responsibilities.
- **ARCH-MODULE-INTERFACES-001** **[REQUIRED][TOPIC]** — `<service>-interfaces` implements protocol-neutral Facades and hosts REST, RPC, and message subscription adapters.
- **ARCH-MODULE-CLIENT-001** **[REQUIRED][TOPIC]** — `<service>-openfeign-client` provides the OpenFeign client for the service API.
- **ARCH-MODULE-BOOT-001** **[REQUIRED][TOPIC]** — The `<service>-boot` module owns startup, runtime configuration and packaging. Select runtime implementations under the service technology baseline.
- **ARCH-MODULE-INTEGRATION-TESTS-001** **[REQUIRED][TOPIC]** — The standalone `<service>-integration-tests` module owns integration tests. Production modules may not depend on it. The integration-testing reference defines test classification.

## Package structure

- **PACKAGE-LAYER-001** **[REQUIRED][TOPIC]** — Top-level packages must match the module responsibility, such as `api`, `domain`, `application`, `infrastructure`, or `interfaces`; do not place production types from different layers or technology adapters directly in the module root package.
- **PACKAGE-DIRECTION-001** **[REQUIRED][TOPIC]** — Package dependencies must follow the service layer dependency direction; package boundaries must not bypass module constraints or hide reverse dependencies through cross-package access, reflection, or events.
- **PACKAGE-FEATURE-001** **[DEFAULT][TOPIC]** — Within a layer, group packages by business capability or technical adapter before role subpackages; do not create global `entity`, `service`, or `repository` buckets by default.
- **PACKAGE-INFRA-001** **[REQUIRED][TOPIC]** — The `infrastructure` module must further group packages by capability or adapter boundary, such as `persistence`, `messaging`, `locking`, `external`, or `configuration`; do not place all adapters, DOs, mappers, configuration, and clients in one `infra` package.
- **PACKAGE-TECH-001** **[REQUIRED][TOPIC]** — Within technology modules, group by stack and then by aggregate, resource or external service. Keep related DOs, repositories, mappers and assembly together or in role subpackages. Follow persistence data model rules for technology isolation.
- **PACKAGE-CROSS-CAPABILITY-001** **[REQUIRED][TOPIC]** — Cross-capability reuse must use a stable port, contract, or explicit shared component; do not couple capabilities through another feature package's implementation classes, database DOs, or mappers.
- **PACKAGE-GRANULARITY-001** **[DEFAULT][TOPIC]** — Create a subpackage only when its types form a clear responsibility boundary; do not create a package for a single type merely for visual symmetry, and split oversized packages by capability or reason for change rather than mechanically by class name.
- **PACKAGE-VISIBILITY-001** **[REQUIRED][TOPIC]** — Keep implementation types package-private by default; declare a type `public` only when cross-package, cross-module, or framework assembly requires it, and give every public type an explicit contract or adapter responsibility.
- **PACKAGE-TEST-MIRROR-001** **[DEFAULT][TOPIC]** — Mirror production package paths in tests by default.
- **PACKAGE-TEST-ISOLATION-001** **[REQUIRED][TOPIC]** — Keep test helpers in test sources or test-support packages; never place them in production packages or make production code depend on them.

## Dependency direction

- **ARCH-DEP-API-CONTRACT-001** **[REQUIRED][TOPIC]** — API must not depend on business implementations.
- **ARCH-DEP-DOMAIN-001** **[REQUIRED][TOPIC]** — Domain must not depend on other business layers.
- **ARCH-DEP-APPLICATION-001** **[REQUIRED][TOPIC]** — Application depends on domain; any additional contract dependencies follow the application boundary rules.
- **ARCH-DEP-INFRA-001** **[REQUIRED][TOPIC]** — Infrastructure implements domain and application ports; concrete persistence, scheduler, and message modules depend on infrastructure.
- **ARCH-DEP-INTERFACES-001** **[REQUIRED][TOPIC]** — Interfaces depends on API and application.
- **ARCH-DEP-CLIENT-001** **[REQUIRED][TOPIC]** — OpenFeign client depends on API.
- **ARCH-DEP-BOOT-001** **[REQUIRED][TOPIC]** — Boot depends on modules required for runtime assembly and performs final assembly only.
- **ARCH-DEP-INTEGRATION-TESTS-001** **[REQUIRED][TOPIC]** — Integration-tests may depend on boot and observed service modules in test scope only; those verification dependencies never participate in production dependency direction.
- **ARCH-DEP-INWARD-001** **[REQUIRED][TOPIC]** — No inner module may depend on outer protocol types, persistence objects, concrete technologies, or boot.

## Responsibility cohesion and boundary checks

- **ARCH-SEMANTIC-OWNERSHIP-001** **[REQUIRED][TOPIC]** — Use project scope and domain documents and the actual behavior to decide ownership. Protocol parsing, serialization, connection management and technical retries are adapter concerns. Separate Gateway authentication and routing mechanics from business decisions by semantics.
- **ARCH-DOMAIN-COHESION-001** **[REQUIRED][TOPIC]** — Locate the actual implementation of eligibility decisions, invariants, state transitions and other business decisions. Reuse a single implementation in the owning domain model or service across entry points. See validation rules for protocol and domain checks.
- **ARCH-EXCEPTION-BOUNDARY-001** **[REQUIRED][TOPIC]** — Domain and use-case rejections use `BizException`. Custom technical failures in any layer use `TechException`. Adapters translate external rejections with stable local business meaning to domain or application exceptions. Interfaces convert exceptions to protocol responses. Boot only assembles components.
- **ARCH-ORCHESTRATION-COHESION-001** **[REQUIRED][TOPIC]** — Trace use-case call chains to locate business step ordering, coordination of domain capabilities or ports, business-result branching, and business compensation decisions; application owns this orchestration. Multiple SDK calls, page fetching, or technical retries within one adapter operation do not alone imply application orchestration; independent infrastructure recovery follows the compensation rules.
- **ARCH-SUBSTANTIVE-LAYERING-001** **[REQUIRED][TOPIC]** — Do not treat the existence of domain/application modules or an intermediate forwarding service as proof of cohesion; trace the implementation that actually decides and orchestrates. Responsibility migration must move the decisions and their behavioral verification, not merely move classes, rename packages, or add forwarding layers while leaving business logic in outer layers.
- **ARCH-DEPENDENCY-AUDIT-001** **[REQUIRED][TOPIC]** — Check dependency direction in declared/inherited POM dependencies and source imports, fully qualified type references, method signatures, inheritance/implementation relationships, and injected types; trace related call chains for implicit reverse dependencies. Apply the allowed layer dependencies and type boundaries, not merely successful compilation, absence of cycles, or use of interfaces.

## Project configuration

- **ARCH-PROJECT-CONFIG-001** **[DEFAULT][TOPIC]** — When configuration is deployed independently, prefer a project-root config/ directory.
- **ARCH-PROJECT-CONFIG-003** **[DEFAULT][TOPIC]** — Choose resource placement by ownership, effective time and rollback unit. Prefer external configuration for environment endpoints and operational settings. Inject credentials through deployment secret management.
- **ARCH-PROJECT-CONFIG-PACKAGING-001** **[REQUIRED][TOPIC]** — Do not package an independently updateable configuration resource in a module artifact merely because that module assembles the capability.
- **ARCH-PROJECT-CONFIG-COMPAT-001** **[REQUIRED][TOPIC]** — Associate external SQL, mappings, schema, and other configuration resources with application versions and verify compatibility before deployment; independent deployment never removes code-version compatibility requirements.
- **ARCH-CONFIG-LOAD-001** **[REQUIRED][TOPIC]** — When using external config/, explicitly load required resources via Spring configuration locations, technology-specific settings or equivalent startup parameters.
- **ARCH-CONFIG-VERIFY-001** **[REQUIRED][TOPIC]** — Build, deployment, and local startup must provide required external resources and verify expected failure for missing or invalid configuration.
- **ARCH-CONFIG-CLASSPATH-EXCEPTION-001** **[REQUIRED][TOPIC]** — Code-coupled mapper XML, schemas and migrations may ship as module resources or in a versioned migration artifact. Classpath-only loading or self-contained deployments also justify packaging resources.
- **CONFIG-DEFAULT-001** **[REQUIRED][TOPIC]** — When a `*Properties` type already provides a default value and the configuration file does not change it, the configuration file must not restate the property; configuration files carry only explicit decisions that differ from code defaults and externally varying values.
- **CONFIG-PLACEHOLDER-001** **[REQUIRED][TOPIC]** — Configuration properties must not introduce environment-variable placeholders by default and must not require the deployment environment to provide a variable by default; when injection is genuinely needed, the deployment configuration or a dedicated profile carries it, and a missing value must fail fast.
