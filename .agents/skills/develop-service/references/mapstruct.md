# MapStruct Rules

## Conversion contracts

- **MAPSTRUCT-CONVERSION-001** **[DEFAULT][TOPIC]** — Where MapStruct is used, prefer it for structured groups of corresponding fields. Simple local mappings may use a constructor or factory.
- **MAPSTRUCT-SEMANTIC-001** **[REQUIRED][TOPIC]** — Use explicit semantic methods for domain construction, business validation, state transitions, and protocol encoding; a MapStruct mapper may call those methods but must not hide them in automatic field mapping.
- **MAPSTRUCT-CONTRACT-BINDING-001** **[DEFAULT][TOPIC]** — Define a separate conversion contract for interchangeable implementations or a shared cross-module boundary. A single local mapper may declare its mapping methods directly.
- **MAPSTRUCT-GENERATED-001** **[REQUIRED][TOPIC]** — MapStruct generates concrete implementations at compile time; never handwrite or modify generated classes.

## Reuse and configuration

- **MAPSTRUCT-REUSE-001** **[REQUIRED][TOPIC]** — Reuse existing mappers through `@Mapper(uses = {...})` instead of duplicating field-level conversions.
- **MAPSTRUCT-SHARED-CONFIG-001** **[REQUIRED][TOPIC]** — Declare `componentModel = spring` and `unmappedTargetPolicy = ERROR` in shared `@MapperConfig`, reference it via each mapper's `config`, and retain these shared defaults.
- **MAPSTRUCT-EXPLICIT-IGNORE-001** **[REQUIRED][TOPIC]** — For ordinary mappings, explicitly declare `ignore = true` for each intentionally unmapped target field.
- **MAPSTRUCT-WHITELIST-001** **[REQUIRED][TOPIC]** — For partial-update or projection whitelists, use method-level `@BeanMapping(ignoreByDefault = true)` and explicit allowed mappings; never substitute local `unmappedTargetPolicy = IGNORE` or disable missing-mapping checks.
- **MAPSTRUCT-HELPER-001** **[REQUIRED][TOPIC]** — Keep generic converters and helpers private to mapper use and do not expose them as business components.
