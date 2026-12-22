# Lombok Rules

## General use

- **LOMBOK-EXPERIMENTAL-001** **[REQUIRED][TOPIC]** — Do not use annotations from `lombok.experimental`.
- **LOMBOK-BUILDER-001** **[DEFAULT][TOPIC]** — Prefer constructors or factories in Lombok projects. A builder may be appropriate when its benefit is explicit.
- **LOMBOK-CONSTRUCTOR-001** **[DEFAULT][TOPIC]** — In Lombok modules, prefer generated constructors for field assignment alone. Write constructors with validation, transformation or initialization logic explicitly.
- **LOMBOK-ACCESSOR-001** **[DEFAULT][TOPIC]** — In Lombok modules, prefer @Getter or @Setter for plain field access. Write methods with validation, transformation or other behavior explicitly.
- **LOMBOK-LOG-001** **[DEFAULT][TOPIC]** — Prefer @Slf4j for logger declarations in modules using Lombok.

## Type-specific use

- **LOMBOK-ENTITY-ACCESS-001** **[REQUIRED][TOPIC]** — Aggregate roots and entities use only `@Getter` for field access; prohibit `@Data` and externally exposed setters without domain behavior.
- **LOMBOK-ENTITY-EQUALITY-001** **[REQUIRED][TOPIC]** — Implement aggregate-root and entity equality explicitly from unique identity; do not use Lombok `@EqualsAndHashCode`.
- **LOMBOK-VALUE-001** **[REQUIRED][TOPIC]** — When a value object is an ordinary class, use final fields, getters, an appropriate all-arguments constructor, and full-field equality.
- **LOMBOK-SPRING-001** **[REQUIRED][TOPIC]** — Spring Beans use final dependencies and constructor injection, normally through `@RequiredArgsConstructor`.
