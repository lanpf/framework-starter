# Common Utility Rules

## Selection and reuse

- **JAVA-UTILITY-001** **[DEFAULT][BASELINE]** — Prefer the JDK and framework tools already used by the module for general technical capabilities. Only when they are insufficient, assess a mature maintained community library under the dependency-admission policy.
- **JAVA-UTILITY-GUAVA-SCOPE-001** **[REQUIRED][BASELINE]** — Use Guava for specifically selected capabilities such as hashing, not as an implicit framework-wide utility baseline. Its incidental presence does not justify choosing Preconditions over a preferred semantics-matching check tool.
- **JAVA-PREDICATE-SEMANTICS-001** **[REQUIRED][BASELINE]** — Preserve the contract when choosing between null, non-empty and non-blank checks. Treat null and empty collections alike only when the contract allows it.
- **JAVA-UTILITY-SPRING-001** **[REQUIRED][BASELINE]** — For modules already using Spring Framework for their own responsibilities, select its boolean utilities by the required semantics.
- **JAVA-UTILITY-004** **[REQUIRED][BASELINE]** — A module decoupled from Spring must not add Spring Framework only for utility methods.
- **JAVA-UTILITY-006** **[REQUIRED][BASELINE]** — Reuse a semantics-matching utility already provided by existing dependencies instead of reimplementing it.
- **JAVA-SIMPLE-PREDICATE-DEPENDENCY-001** **[REQUIRED][BASELINE]** — Do not introduce a dependency or general-purpose wrapper merely to avoid direct JDK API use for simple string or collection predicates.

## Spring bean lifecycle

- **SPRING-BEAN-OWNERSHIP-001** **[REQUIRED][TOPIC]** — Obtain managed components through the container. Inject required collaborators through constructors into final fields. Business code must not construct managed components. Entities, values, DTOs, events, payloads, standalone algorithms and unmanaged helpers can be created directly.
- **SPRING-BEAN-CREATION-001** **[REQUIRED][TOPIC]** — Restrict explicit construction of managed components to `@Bean` configuration, bean factories or designated composition roots. Register the result with the container.
- **SPRING-BEAN-PROXY-001** **[REQUIRED][TOPIC]** — Calls relying on transaction, method validation or audit advice must cross an effective proxy. Do not rely on self-invocation, direct target calls or non-interceptable methods.
- **SPRING-BEAN-VISIBILITY-001** **[DEFAULT][TOPIC]** — Limit visibility of internal implementations and constructors where compatible with assembly, proxying and extension contracts.
- **SPRING-BEAN-ARCHITECTURE-001** **[DEFAULT][TOPIC]** — Prefer architecture tests or static checks for unauthorized construction and proxy bypasses. Distinguish valid assembly, unmanaged objects and isolated logic tests.
