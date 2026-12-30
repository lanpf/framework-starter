# Baseline Validation and Exception Rules

## Contents

- [Bean Validation](#bean-validation)
- [Explicit checks](#explicit-checks)
- [Exceptions and logging](#exceptions-and-logging)

## Bean Validation

- **JAVA-BEAN-VALIDATION-PREFERENCE-001** **[DEFAULT][BASELINE]** — With effective runtime validation, prefer Jakarta Bean Validation for nullability, format and ranges on bindable properties and declarative operation ports. Ordinary Java abstractions use explicit checks.
- **JAVA-BEAN-VALIDATION-EXECUTION-001** **[REQUIRED][BASELINE]** — When using Bean Validation, declare constraints at the corresponding field, property, record component, parameter, or return location and ensure the actual call path triggers validation.
- **JAVA-VALIDATION-CASCADE-001** **[REQUIRED][BASELINE]** — `@Valid` marks cascaded validation of nested objects and is not itself a constraint.
- **JAVA-BEAN-VALIDATION-NULLABILITY-001** **[REQUIRED][BASELINE]** — Declare requiredness using each constraint's null semantics. @Valid, @Size, and @Pattern do not reject null and cannot replace a non-null constraint. Combine @NotNull only when the chosen constraint permits null but the contract requires a non-null value.
- **JAVA-BEAN-VALIDATION-CONTAINER-001** **[REQUIRED][BASELINE]** — Declare container constraints, element constraints, and element cascading separately under the contract; none substitutes for another. For example, @NotEmpty List<@NotNull @Valid ItemRequest> constrains container non-emptiness, non-null elements, and element validity respectively.
- **JAVA-VALIDATION-DUPLICATION-001** **[REQUIRED][TOPIC]** — Do not repeat effective declarative constraints manually at the same boundary. Independent public ports each enforce their contracts. Check new conditions such as extracted results, transaction state and persisted snapshots.
- **JAVA-VALIDATION-PORT-001** **[REQUIRED][TOPIC]** — Classify operation ports by inherited executable constraints and cascades on parameters and returns. Default to Spring management for constrained ports and use dependency injection. Implementations must enable `@Validated` and calls must cross an effective proxy. Replacements must honor the same contract.
- **JAVA-VALIDATION-PORT-002** **[REQUIRED][TOPIC]** — Implementations of ordinary abstractions without executable constraints enforce necessary technical preconditions via `Require` independently of a proxy or Provider. Injection remains valid. Respect nullable inputs, defaults and business rejections.
- **JAVA-VALIDATION-PORT-003** **[REQUIRED][TOPIC]** — Validate DTO, record and data-interface getter properties at the data boundary without requiring managed instances. `@Validated` on configuration properties enables binding validation and does not establish a proxy for query methods.
- **JAVA-VALIDATION-PORT-004** **[DEFAULT][TOPIC]** — Prefer a consistent strategy across an operation hierarchy and its overloads. Avoid artificial constraints on no-argument or nullable operations. Choose a strategy for concrete classes by actual usage.
- **JAVA-VALIDATION-SPI-001** **[REQUIRED][TOPIC]** — Honor nullability, exception and callback contracts of JDK, Spring, Bean Validation and generated SPIs. Avoid blanket null checks or changes to required exception types.
- **JAVA-VALIDATION-ACCESSOR-001** **[REQUIRED][TOPIC]** — Declare property constraints and cascades on the JavaBean getter of dual-accessor interfaces. Avoid duplicating them on record-style methods or implementations.
- **JAVA-VALIDATION-CUSTOM-001** **[DEFAULT][TOPIC]** — Prefer custom constraints for reusable collection consistency or cross-field checks. Separate container, element and cascade responsibilities.
- **JAVA-VALIDATION-CUSTOM-002** **[REQUIRED][TOPIC]** — Custom validators must be thread-safe. Never retain per-call state on the instance or depend on constraint execution order. Handle nulls, empty collections and invalid elements independently according to the constraint.

## Explicit checks

- **JAVA-VALIDATION-002** **[REQUIRED][BASELINE]** — Use explicit checks for constraints Bean Validation cannot express, unmanaged paths without validation, or required business error semantics, including fail-fast constructors and factories. Repair missing required validation on managed entry points.
- **JAVA-VALIDATION-INTERNAL-001** **[REQUIRED][TOPIC]** — Default methods, self-invocation and non-public paths must not assume proxy interception. Share a core for validated inputs. Check transformed inputs, callback results, execution state and persisted snapshots under their own contracts.
- **JAVA-EXCEPTION-SEMANTICS-001** **[REQUIRED][BASELINE]** — Classify checks and exceptions by failure semantics: business-contract violations are business failures; programming errors and broken technical invariants are technical failures. Do not classify by code location, variable count, utility choice, or BaseException inheritance.
- **JAVA-VALIDATION-TECHNICAL-001** **[REQUIRED][BASELINE]** — For generic technical checks with Require, default or string overloads of parameter checks such as notNull, notBlank and satisfies throw FrameworkException.illegalArgument. The string overload of Require.state throws FrameworkException.illegalState for invalid state. Preserve explicitly contracted JDK exception types and use capability-specific technical exceptions where applicable.
- **JAVA-VALIDATION-TECHNICAL-002** **[REQUIRED][TOPIC]** — Prefer `Require` with exception suppliers or `FrameworkException` factories for explicit checks. Use `dependencyMissing` and `configurationInvalid` as appropriate. Preserve violation paths, container indices and Spring binding exceptions without blanket translation to `ILLEGAL_ARGUMENT`.
- **JAVA-CHECK-ERROR-MESSAGE-001** **[DEFAULT][BASELINE]** — Prefer explicit diagnostic messages for technical checks. Use default messages only for a concrete reason, such as equivalent context supplied by a common wrapper; message preference never changes exception semantics.
- **JAVA-CHECK-DIAGNOSTIC-CONTENT-001** **[REQUIRED][BASELINE]** — Explicit technical diagnostic messages must be nonblank and identify the checked object and violated constraint, rather than generic text such as invalid or required. Do not expose sensitive values in diagnostics.
- **JAVA-BUSINESS-CHECK-TOOL-001** **[REQUIRED][BASELINE]** — Use a kernel Require business-exception supplier overload or an explicit business guard. `Require.state` is for technical state only and its supplier overload accepts `Supplier<? extends FrameworkException>`.
- **JAVA-DEFENSIVE-CHECK-TOOL-001** **[REQUIRED][BASELINE]** — For general technical defense, prefer com.cloud.framework.kernel.validation.Require. Fall back to a semantics-matching org.springframework.util.Assert only when Require is unavailable or cannot satisfy the constraint or exception contract and the module already depends on Spring. Use an explicit technical guard only when neither is suitable; never hand-write an equivalent check an available tool already satisfies.
- **JAVA-VALIDATION-NO-COMMONS-VALIDATE-001** **[REQUIRED][BASELINE]** — Do not use org.apache.commons.lang3.Validate in production or test code. Other Commons Lang capabilities are unaffected.
- **JAVA-VALIDATION-NPE-001** **[REQUIRED][BASELINE]** — Never explicitly throw NPE or rely on implicit NPE for validation; do not use Objects.requireNonNull for parameter or state checks. Reject or normalize foreseeable null input under its contract before dereference or a null-rejecting API.
- **JAVA-VALIDATION-003** **[REQUIRED][BASELINE]** — Follow the dependency policy for check-tool admission. A module may declare framework-kernel directly as needed; do not add Spring, framework-core, a starter, or another utility library solely for validation.

## Exceptions and logging

- **JAVA-NPE-DEFECT-001** **[REQUIRED][BASELINE]** — Treat an unexpected NPE as a programming defect to diagnose and fix; never catch it uniformly and disguise it as an expected business rejection. A unified exception boundary may record diagnostics and return a generic system failure without changing its defect classification.
- **JAVA-EXCEPTION-LANGUAGE-001** **[REQUIRED][BASELINE]** — Default messages for common framework technical errors such as FrameworkError, project-authored technical diagnostics, and Bean Validation messages use English. Original third-party messages are exempt from this language requirement. Business-template language and stability follow the error-code policy.
- **JAVA-EXCEPTION-PROTOCOL-001** **[REQUIRED][BASELINE]** — Determine business outcomes by stable business error codes; never parse an exception message as a stable protocol.
- **JAVA-EXCEPTION-003** **[REQUIRED][BASELINE]** — Handle, translate, or propagate exceptions under their contracts; never silently swallow them. Follow the logging rules when recording exceptions.
