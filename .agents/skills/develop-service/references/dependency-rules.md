# Dependency Rules

## Contents

- [Module dependencies](#module-dependencies)
- [Scopes and versions](#scopes-and-versions)
- [Public libraries and BOMs](#public-libraries-and-boms)

## Module dependencies

- **DEP-MINIMAL-001** **[REQUIRED][BASELINE]** — Each module declares only the minimum dependencies required by its current compile-time and runtime semantics.
- **DEP-CYCLE-002** **[REQUIRED][BASELINE]** — Module cycles are forbidden; remove them by extracting a shared module or correcting responsibility boundaries, never by hiding the cycle with reflection or events.
- **DEP-SERVICE-MODULE-MANAGEMENT-001** **[REQUIRED][BASELINE]** — The service parent POM must declare every service module except test-only modules and the boot assembly module under `<dependencyManagement><dependencies>`, using `${project.version}`. Do not declare those modules as direct parent-POM dependencies, because direct dependencies are inherited by child modules and would violate module dependency boundaries.
- **DEP-STARTER-001** **[REQUIRED][BASELINE]** — Only concrete technical implementations, runtime adapters, and final assembly modules may depend on aggregate starters; other modules use the smallest capability artifact.
- **DEP-KERNEL-FOUNDATION-001** **[REQUIRED][BASELINE]** — Production code in `framework-kernel` depends only on the JDK.
- **DEP-KERNEL-MINIMAL-001** **[REQUIRED][BASELINE]** — framework-core and other modules may depend on framework-kernel as needed. If only error codes, exceptions, or Require are needed, declare the kernel dependency directly rather than bringing in core or a starter for them.

## Scopes and versions

- **DEP-BUILD-TOOLCHAIN-001** **[DEFAULT][BASELINE]** — Prefer the project's existing languages, build tools and runtimes for builds and verification. When adding a language or runtime solely for testing or verification, document which need the existing tools cannot meet.
- **DEP-ADMISSION-REVIEW-001** **[REQUIRED][BASELINE]** — Before adding dependencies, assess maintenance, security, license, and dependency cost.
- **DEP-MANAGED-DEPENDENCY-DECLARATION-001** **[REQUIRED][BASELINE]** — Modules directly declare dependencies whose APIs they use, with the appropriate scope. A dependency-management entry only manages the declaration.
- **DEP-OVERLAP-001** **[REQUIRED][BASELINE]** — Do not add functionally overlapping dependencies when existing dependencies meet the need.
- **DEP-SCOPE-USAGE-001** **[REQUIRED][BASELINE]** — Choose Maven scope by use. Use compile for compile-time and runtime dependencies passed to consumers, runtime for runtime-only needs and test for tests. Use provided only when the environment or consumer supplies the dependency by explicit contract.
- **DEP-OPTIONAL-001** **[REQUIRED][BASELINE]** — Use optional only for a genuinely optional capability; it is not a replacement for choosing the correct scope.
- **DEP-SNAPSHOT-001** **[REQUIRED][BASELINE]** — SNAPSHOT dependencies are forbidden in release branches and production builds and may only be temporary in local or unpublished iteration branches.
- **DEP-VERSION-001** **[REQUIRED][BASELINE]** — Manage third-party versions centrally; business and feature modules must not override versions independently.

## Public libraries and BOMs

- **DEP-LIBRARY-BOUNDARY-001** **[REQUIRED][TOPIC]** — Keep public contract modules minimal. Core abstractions must not depend on concrete adapters, auto-configuration or the assembled application. Service parent and runtime assembly requirements apply to service projects.
- **DEP-LIBRARY-API-001** **[REQUIRED][TOPIC]** — Identify how consumers obtain types used by public supertypes, signatures, generics and required annotations at compile time and runtime. Document the conditions, provider and explicit dependencies for provided or optional capabilities. Do not rely on test classpaths or unrelated starters.
- **DEP-BOM-COVERAGE-001** **[REQUIRED][TOPIC]** — When published modules change, reconcile the build module list, published artifacts and BOM coverage. Each managed artifact must resolve to the expected version. Consumers still declare dependencies explicitly.
- **DEP-CONSUMER-VERIFICATION-001** **[REQUIRED][TOPIC]** — After changes to API dependencies, transitivity or BOM coverage, verify published POMs and artifacts in an isolated consumer using only documented dependencies. Compile a minimal API call and exercise runtime dependencies where relevant. Check missing types and accidental implementations. Test each BOM entry independently with versionless managed dependencies.
