# Dependency Rules

## Module dependencies

- **DEP-MINIMAL-001** **[REQUIRED][BASELINE]** — Each module declares only the minimum dependencies required by its current compile-time and runtime semantics.
- **DEP-CYCLE-002** **[REQUIRED][BASELINE]** — Module cycles are forbidden; remove them by extracting a shared module or correcting responsibility boundaries, never by hiding the cycle with reflection or events.
- **DEP-SERVICE-MODULE-MANAGEMENT-001** **[REQUIRED][BASELINE]** — The service parent POM must declare every service module except test-only modules and the boot assembly module under `<dependencyManagement><dependencies>`, using `${project.version}`. Do not declare those modules as direct parent-POM dependencies, because direct dependencies are inherited by child modules and would violate module dependency boundaries.
- **DEP-STARTER-001** **[REQUIRED][BASELINE]** — Only concrete technical implementations, runtime adapters, and final assembly modules may depend on aggregate starters; other modules use the smallest capability artifact.
- **DEP-KERNEL-FOUNDATION-001** **[REQUIRED][BASELINE]** — Production code in framework-kernel depends only on the JDK; it must not depend on framework-core, other framework modules, Spring, or starters.
- **DEP-KERNEL-MINIMAL-001** **[REQUIRED][BASELINE]** — framework-core and other modules may depend on framework-kernel as needed. If only error codes, exceptions, or Require are needed, declare the kernel dependency directly rather than bringing in core or a starter for them.

## Scopes and versions

- **DEP-ADMISSION-REVIEW-001** **[REQUIRED][BASELINE]** — Before adding dependencies, assess maintenance, security, license, and dependency cost.
- **DEP-COMMONS-LANG3-BASELINE-001** **[DEFAULT][BASELINE]** — In framework-based projects, prefer centrally managed commons-lang3 as the standard general-purpose utility dependency. A module using it declares the dependency directly with scope matching its delivery contract; dependencyManagement alone does not supply it. Modules satisfied by the JDK or existing preferred framework utilities need not declare it; do not make it a mandatory dependency of every module.
- **DEP-OVERLAP-001** **[REQUIRED][BASELINE]** — Do not add functionally overlapping dependencies when existing dependencies meet the need. Assess overlap by the capabilities actually used: an algorithm-specific Guava dependency does not replace the standardized Commons Lang utility baseline.
- **DEP-SCOPE-USAGE-001** **[REQUIRED][BASELINE]** — Choose scope by actual use: compile for compilation requirements, test for tests, and provided only for capabilities genuinely supplied by the runtime.
- **DEP-OPTIONAL-001** **[REQUIRED][BASELINE]** — Use optional only for a genuinely optional capability; it is not a replacement for choosing the correct scope.
- **DEP-SNAPSHOT-001** **[REQUIRED][BASELINE]** — SNAPSHOT dependencies are forbidden in release branches and production builds and may only be temporary in local or unpublished iteration branches.
- **DEP-VERSION-001** **[REQUIRED][BASELINE]** — Manage third-party versions centrally; business and feature modules must not override versions independently.
