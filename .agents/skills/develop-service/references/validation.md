# Baseline Validation and Exception Rules

## Contents

- [Bean Validation](#bean-validation)
- [Explicit checks](#explicit-checks)
- [Exceptions and logging](#exceptions-and-logging)

## Bean Validation

- **JAVA-BEAN-VALIDATION-PREFERENCE-001** **[DEFAULT][BASELINE]** — When dependencies and runtime validation are available, prefer Jakarta Bean Validation for nullability, format, and range constraints on bindable properties and method parameters or returns.
- **JAVA-BEAN-VALIDATION-EXECUTION-001** **[REQUIRED][BASELINE]** — When using Bean Validation, declare constraints at the corresponding field, property, record component, parameter, or return location and ensure the actual call path triggers validation.
- **JAVA-VALIDATION-CASCADE-001** **[REQUIRED][BASELINE]** — `@Valid` marks cascaded validation of nested objects and is not itself a constraint.
- **JAVA-BEAN-VALIDATION-NULLABILITY-001** **[REQUIRED][BASELINE]** — Declare requiredness using each constraint's null semantics. @Valid, @Size, and @Pattern do not reject null and cannot replace a non-null constraint. Combine @NotNull only when the chosen constraint permits null but the contract requires a non-null value.
- **JAVA-BEAN-VALIDATION-CONTAINER-001** **[REQUIRED][BASELINE]** — Declare container constraints, element constraints, and element cascading separately under the contract; none substitutes for another. For example, @NotEmpty List<@NotNull @Valid ItemRequest> constrains container non-emptiness, non-null elements, and element validity respectively.

## Explicit checks

- **JAVA-VALIDATION-002** **[REQUIRED][BASELINE]** — Use explicit checks when Bean Validation cannot express the constraint, the call path cannot guarantee validation, or an explicit business-error meaning is required; this includes constructors and factories outside framework binding that need fast failure.
- **JAVA-EXCEPTION-SEMANTICS-001** **[REQUIRED][BASELINE]** — Classify checks and exceptions by failure semantics: business-contract violations are business failures; programming errors and broken technical invariants are technical failures. Do not classify by code location, variable count, utility choice, or BaseException inheritance.
- **JAVA-VALIDATION-TECHNICAL-001** **[REQUIRED][BASELINE]** — Do not disguise technical failures as domain or application rejections. For general technical checks, Require argument methods such as notNull, notBlank, and satisfies use FrameworkException.illegalArgument in default or string overloads; use Require.state for invalid execution state, whose string overload uses FrameworkException.illegalState. Preserve IllegalArgumentException or IllegalStateException where an existing contract explicitly requires the corresponding JDK type. Use the corresponding technical exception for a specific capability failure.
- **JAVA-CHECK-ERROR-MESSAGE-001** **[DEFAULT][BASELINE]** — Prefer explicit diagnostic messages for technical checks. Use default messages only for a concrete reason, such as equivalent context supplied by a common wrapper; message preference never changes exception semantics.
- **JAVA-CHECK-DIAGNOSTIC-CONTENT-001** **[REQUIRED][BASELINE]** — Explicit technical diagnostic messages must be nonblank and identify the checked object and violated constraint, rather than generic text such as invalid or required. Protect sensitive values under the logging rules.
- **JAVA-BUSINESS-CHECK-TOOL-001** **[REQUIRED][BASELINE]** — Choose kernel Require business-exception-supplier overloads or explicit business guards according to the business constraint and readability. Never substitute a generic technical exception for the promised business exception. Require.state is for technical state checks, not business rejections.
- **JAVA-DEFENSIVE-CHECK-TOOL-001** **[REQUIRED][BASELINE]** — For general technical defense, prefer com.cloud.framework.kernel.validation.Require. Fall back to a semantics-matching org.springframework.util.Assert only when Require is unavailable or cannot satisfy the constraint or exception contract and the module already depends on Spring. Use an explicit technical guard only when neither is suitable; never hand-write an equivalent check an available tool already satisfies.
- **JAVA-VALIDATION-NO-COMMONS-VALIDATE-001** **[REQUIRED][BASELINE]** — Do not use org.apache.commons.lang3.Validate in production or test code. Other Commons Lang capabilities are unaffected.
- **JAVA-VALIDATION-NPE-001** **[REQUIRED][BASELINE]** — Never explicitly throw NPE or rely on implicit NPE for validation; do not use Objects.requireNonNull for parameter or state checks. Reject or normalize foreseeable null input under its contract before dereference or a null-rejecting API.
- **JAVA-VALIDATION-003** **[REQUIRED][BASELINE]** — Follow the dependency policy for check-tool admission. A module may declare framework-kernel directly as needed; do not add Spring, framework-core, a starter, or another utility library solely for validation.

## Exceptions and logging

- **JAVA-NPE-DEFECT-001** **[REQUIRED][BASELINE]** — Treat an unexpected NPE as a programming defect to diagnose and fix; never catch it uniformly and disguise it as an expected business rejection. A unified exception boundary may record diagnostics and return a generic system failure without changing its defect classification.
- **JAVA-EXCEPTION-LANGUAGE-001** **[REQUIRED][BASELINE]** — Default messages for common framework technical errors such as FrameworkError, project-authored technical diagnostics, and Bean Validation messages use English. Original third-party messages are exempt from this language requirement. Business-template language and stability follow the error-code policy.
- **JAVA-EXCEPTION-PROTOCOL-001** **[REQUIRED][BASELINE]** — Determine business outcomes by stable business error codes; never parse an exception message as a stable protocol.
- **JAVA-EXCEPTION-003** **[REQUIRED][BASELINE]** — Handle, translate, or propagate exceptions under their contracts; never silently swallow them. Follow the logging rules when recording exceptions.
