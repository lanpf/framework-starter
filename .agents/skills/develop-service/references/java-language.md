# Java Language Rules

## Contents

- [Language and data design](#language-and-data-design)
- [Read-only data interfaces](#read-only-data-interfaces)
- [Concurrency and shared state](#concurrency-and-shared-state)
- [Collection ownership and defensive copying](#collection-ownership-and-defensive-copying)
- [Readable modern Java](#readable-modern-java)

## Language and data design

- **JAVA-VERSION-002** **[REQUIRED][BASELINE]** — Compile and run with Java 17.
- **JAVA-IMPORT-UNUSED-001** **[DEFAULT][BASELINE]** — Remove unused imports and static imports when creating, editing or refactoring production or test Java files.
- **JAVA-VAR-001** **[REQUIRED][BASELINE]** — Production code must not use `var`, including local variables, loop variables, try-with-resources variables, and lambda parameters; use an explicit type wherever a type declaration is needed.
- **JAVA-VAR-002** **[REQUIRED][BASELINE]** — Only test source sets may use `var`, and only when the initializer itself clearly shows the concrete type; declare the type explicitly when determining it requires reading a called method declaration or relying on generic type inference. Test source sets include unit tests, integration tests, and dedicated test support; a type in production sources is not exempt merely because its name contains `Test`.
- **JAVA-RECORD-001** **[DEFAULT][BASELINE]** — Prefer `record` for data carriers whose state is complete at construction, remains immutable, and does not require inheritance, proxies, or JavaBean setter binding.
- **JAVA-CLASS-001** **[REQUIRED][BASELINE]** — Use ordinary classes for class inheritance, mutable state, framework proxies, JavaBean setter binding or complex domain behavior. Read-only getters and interface implementation alone do not preclude records.
- **JAVA-TYPE-001** **[DEFAULT][BASELINE]** — Prefer wrapper types such as `Integer`, `Long`, and `Boolean`; use primitives only for intentional default values, performance characteristics, or explicitly non-null semantics.
- **JAVA-GENERIC-001** **[DEFAULT][TOPIC]** — Use type parameters for useful type relationships. Prefer a wildcard for an arbitrary callback result unrelated to other arguments or the method result.

## Read-only data interfaces

- **JAVA-DATA-CONTRACT-001** **[DEFAULT][TOPIC]** — Prefer dual accessors for public read-only data interfaces needing both record implementations and JavaBean access. Do not impose them on plain records, behavior, strategy or repository interfaces. Follow binding and persistence requirements for those models.
- **JAVA-DATA-ACCESSOR-001** **[REQUIRED][TOPIC]** — Make the abstract record-style accessor authoritative. The JavaBean default getter delegates to it in one direction, e.g. `default T getPayload() { return payload(); }`.
- **JAVA-DATA-ACCESSOR-002** **[REQUIRED][TOPIC]** — Both accessors must agree on type, value and meaning. Avoid mutual recursion, separate state and side effects.
- **JAVA-DATA-ACCESSOR-003** **[DEFAULT][TOPIC]** — Inherit default getters where possible. Avoid redundant handwritten or generated overrides.
- **JAVA-DATA-ACCESSOR-004** **[REQUIRED][TOPIC]** — Verify property discovery, constraint paths and serialization with the components actually used. Emit each logical property only once.
- **JAVA-DATA-ACCESSOR-005** **[REQUIRED][TOPIC]** — Do not redeclare getter constraints or cascades on implementation fields, record components or overrides. Enforce construction invariants immediately without relying on a later proxy call.

## Concurrency and shared state

- **JAVA-CONCURRENCY-STATE-001** **[REQUIRED][BASELINE]** — Define how access to shared mutable state is coordinated. Ensure the required visibility, atomicity and consistency. Prefer immutable objects, immutable snapshots or thread confinement. Never race on ordinary collections or fields or assume an uncoordinated read-modify-write sequence is atomic.
- **JAVA-CONCURRENCY-INITIALIZATION-001** **[DEFAULT][BASELINE]** — Allow synchronization such as `synchronized` for startup registration, one-time or lazy initialization and lifecycle coordination. Publish lazily initialized state safely and avoid repeated locking on frequent reads after initialization.
- **JAVA-CONCURRENCY-RUNTIME-001** **[DEFAULT][BASELINE]** — On high-concurrency paths such as requests, message consumption, event publication, asynchronous callbacks and diagnostics, prefer immutable snapshots, atomics, concurrent collections or isolation by key. Avoid one lock shared by all calls. Document the protected state, granularity, critical section and reason for any shared mutex.
- **JAVA-CONCURRENCY-CRITICAL-SECTION-001** **[REQUIRED][BASELINE]** — Inside a shared in-process mutex at runtime, perform only operations essential to shared state consistency. Never access databases, make network calls, perform file I/O, log, wait for asynchronous results or invoke extensions of unbounded duration while holding the lock. Capture immutable snapshots under the lock and perform notifications, logging and other external actions after releasing it.
- **JAVA-CONCURRENCY-ATOMICITY-001** **[REQUIRED][BASELINE]** — Check atomicity across the entire state transition when using `ConcurrentHashMap`, `AtomicLong`, `LongAdder`, `volatile` or similar mechanisms. Individual operation guarantees do not imply compound atomicity. Preserve consistency contracts for capacity limits, window rotation, related updates, counter resets and task ownership transfers.
- **JAVA-CONCURRENCY-NONBLOCKING-001** **[REQUIRED][TOPIC]** — On threads with a nonblocking contract, including WebFlux and Reactor event loops, do not make blocking remote calls, block while waiting or perform operations subject to sustained lock contention. Isolate unavoidable blocking work on separate resources with explicit capacity limits, timeouts and rejection policies.
- **JAVA-CONCURRENCY-CAS-001** **[DEFAULT][TOPIC]** — For CAS, spinning or optimistic retries, assess contention, retry cost, allocations and starvation. Keep external side effects outside repeatable update logic to avoid duplicate effects. Avoid sustained unproductive spinning under contention.

## Collection ownership and defensive copying

- **JAVA-COLLECTION-OWNERSHIP-001** **[REQUIRED][BASELINE]** — When an object retains an externally mutable collection or Map as its state or for long-term use, defensively copy it at the actual retention boundary, such as its constructor, factory, or state-update method. This applies to records and ordinary classes; do not rely on upstream copying. Temporary reads, traversal, or forwarding do not require copies merely because a collection is passed. Reuse inputs only when an explicit immutable contract guarantees that other aliases cannot change the container contents. An unmodifiable view alone does not isolate changes to the original mutable container. The explicit non-owning generic-envelope exception follows JAVA-GENERIC-ENVELOPE-OWNERSHIP-001.
- **JAVA-GENERIC-ENVELOPE-OWNERSHIP-001** **[REQUIRED][BASELINE]** — An explicitly non-owning generic envelope such as Result<T> retains and returns the original payload reference; do not infer copying from runtime payload types, replace the payload through unchecked copy casts, or promise snapshot or deep immutability. Document this boundary; callers own any snapshot, element-isolation, and publication-stability guarantees required by their payload contracts. API use alone grants no exemption. This exception does not cover collection-owning carriers such as PageResult<T> or PagedList<T>, which copy their containers at retention boundaries.
- **JAVA-COLLECTION-COPY-MUTABILITY-001** **[REQUIRED][BASELINE]** — Choose retained-copy mutability according to the object's state contract. Records and other immutable data carriers retain immutable copies through List.copyOf, Set.copyOf, Map.copyOf, or an equivalent operation; objects owning mutable collection state retain independent mutable copies. Defensive copying does not universally mean freezing. Validation rules own null-container, empty-container, null-element semantics and concrete tool selection.
- **JAVA-COLLECTION-ELEMENT-ISOLATION-001** **[REQUIRED][BASELINE]** — Copying a container does not isolate its elements. When the contract requires isolation of mutable elements, nested containers, or Map keys or values, copy the corresponding contents or convert them to explicitly immutable values. An unmodifiable outer container does not establish whole-object immutability; do not mechanically deep-copy already immutable elements.

## Readable modern Java

- **JAVA-BRACES-001** **[DEFAULT][BASELINE]** — Use braces for production and test bodies of if, else, for (including enhanced for), while and do-while, including single or empty bodies. In an else-if chain each branch body still uses braces.
- **JAVA-STYLE-001** **[ADVISORY][BASELINE]** — For simple collection traversal, `forEach` is an available concise style; choose it only when it remains immediately readable.
- **JAVA-STYLE-002** **[ADVISORY][BASELINE]** — For simple transformations and callbacks, Stream, lambdas, and method references are available concise styles; choose them only when they remain immediately readable.
- **JAVA-OPTIONAL-001** **[DEFAULT][BASELINE]** — Prefer `Optional` for possibly absent return values and chained handling.
- **JAVA-OPTIONAL-002** **[REQUIRED][BASELINE]** — Do not use `Optional` as a Bean property or method parameter.
- **JAVA-READABILITY-001** **[REQUIRED][BASELINE]** — For complex business rules, nested conditions, and exception flows, prioritize readability over functional style.
