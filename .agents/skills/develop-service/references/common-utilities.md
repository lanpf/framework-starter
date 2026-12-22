# Common Utility Rules

## Selection and reuse

- **JAVA-UTILITY-001** **[DEFAULT][BASELINE]** — Prefer the JDK and framework tools already used by the module for general technical capabilities. Only when they are insufficient, assess a mature maintained community library under the dependency-admission policy.
- **JAVA-UTILITY-GUAVA-SCOPE-001** **[REQUIRED][BASELINE]** — Use Guava for specifically selected capabilities such as hashing, not as an implicit framework-wide utility baseline. Its incidental presence does not justify choosing Preconditions over a preferred semantics-matching check tool.
- **JAVA-PREDICATE-SEMANTICS-001** **[REQUIRED][BASELINE]** — Preserve the contract when choosing between null, non-empty and non-blank checks. Treat null and empty collections alike only when the contract allows it.
- **JAVA-UTILITY-SPRING-001** **[REQUIRED][BASELINE]** — For modules already using Spring Framework for their own responsibilities, select its boolean utilities by the required semantics.
- **JAVA-UTILITY-004** **[REQUIRED][BASELINE]** — A module decoupled from Spring must not add Spring Framework only for utility methods.
- **JAVA-UTILITY-006** **[REQUIRED][BASELINE]** — Reuse a semantics-matching utility already provided by existing dependencies instead of reimplementing it.
- **JAVA-SIMPLE-PREDICATE-DEPENDENCY-001** **[REQUIRED][BASELINE]** — Do not introduce a dependency or general-purpose wrapper merely to avoid direct JDK API use for simple string or collection predicates.
