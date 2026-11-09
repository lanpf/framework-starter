# Service Error Code Rules

## Contents

- [Code structure](#code-structure)
- [Domain allocation](#domain-allocation)
- [Stability](#stability)

## Code structure

- **ERROR-FORMAT-001** **[REQUIRED][TOPIC]** — A complete error code has six digits: a three-digit numeric prefix plus a three-digit local code (000–999). Use framework-kernel ErrorCodePrefix(namespace, offset) to express the prefix as the namespace's starting prefix plus the offset. BaseError composes and zero-pads the full code; do not concatenate it at call sites.
- **ERROR-NAMESPACE-OWNERSHIP-001** **[REQUIRED][TOPIC]** — Select ErrorCodeNamespace by ownership of the error contract, not the layer throwing or returning it: FRAMEWORK prefixes 100–199 for framework-defined generic and capability failures; EDGE prefixes 200–299 for ingress errors defined by gateways or service ingress adapters; BIZ prefixes 300–899 for service-defined domain, application, and infrastructure failures.
- **ERROR-EDGE-PASSTHROUGH-001** **[REQUIRED][TOPIC]** — Preserve the complete original code when an ingress adapter passes through an existing framework or service error. Allocate EDGE codes only to ingress errors the adapter itself defines, not to passed-through errors.
- **ERROR-FRAMEWORK-COMMON-001** **[REQUIRED][TOPIC]** — Kernel FrameworkError is limited to generic cross-capability errors: INTERNAL_ERROR (100000), ILLEGAL_ARGUMENT (100001), and ILLEGAL_STATE (100002). Define identifiable capability errors in the framework or starter module owning that capability rather than accumulating them in FrameworkError.
- **ERROR-CONTEXT-001** **[REQUIRED][TOPIC]** — One service project represents one bounded context and uses one unique BIZ service prefix; independently deployed bounded contexts require distinct BIZ prefixes.
- **ERROR-PREFIX-REGISTRY-001** **[REQUIRED][TOPIC]** — Within each deployment system, centrally register and allocate numeric prefixes in their namespaces before use. Different services in the same deployment system must not share a BIZ prefix, and no owner may use a prefix allocated to another owner. Multiple error enums under the same owner may share its allocated prefix if they coordinate local-code allocation.
- **ERROR-CATEGORY-MAPPING-001** **[REQUIRED][TOPIC]** — Within BIZ, choose category, local range, name prefix, and semantics together: shared DomainError 000–099 / DOMAIN_; aggregate DomainError 100–599 / aggregate name; ApplicationError 600–699 / APP_; own-technology InfrastructureError 700–799 / INFRA_TECH_ (persistence, cache, locks, serialization, files, event storage, outbox); external-adapter InfrastructureError 800–899 / INFRA_ACL_; local 900–999 remains unallocated. ACL denotes responsibility, not a required separate module. Aggregate block allocation follows the separate capacity rule.
- **ERROR-DOMAIN-CAPACITY-001** **[REQUIRED][TOPIC]** — Aggregate code blocks align to 50-code boundaries (100–149, 150–199, …, 550–599) and 50 codes is the minimum allocation unit. An aggregate exclusively owns every code in all of its assigned blocks and may use one or multiple adjacent blocks. Capacity expansion must reserve additional adjacent, currently unallocated complete blocks; blocks must not be split, shared, or reassigned between aggregates.
- **ERROR-INFRA-TRANSLATION-001** **[REQUIRED][TOPIC]** — Translate an external rejection into `DomainError` or `ApplicationError` when it has a stable local business meaning; do not classify it as infrastructure solely because it originated from another system.

## Domain allocation

- **ERROR-DOMAIN-ID-FIXED-001** **[REQUIRED][TOPIC]** — Fix common-domain local code 000 as `DOMAIN_ENTITY_ID_INVALID`; use the category mapping for the shared-domain prefix.
- **ERROR-AGGREGATE-FIRST-CODES-001** **[REQUIRED][TOPIC]** — Fix the first two codes of each aggregate's allocated range as `{AGGREGATE}_NOT_FOUND` and `{AGGREGATE}_ALREADY_EXISTS`; the category mapping owns the name prefix.
- **ERROR-ENUM-PLACEMENT-001** **[REQUIRED][TOPIC]** — Error enums live in the module owning their semantics: self-defined ingress errors in the corresponding ingress adapter module, domain errors in domain, application errors in application, and infrastructure errors in the corresponding infrastructure module. An adapter translating and throwing a domain/application exception does not change that ownership.
- **ERROR-ENUM-NAMING-001** **[REQUIRED][TOPIC]** — Organize and name error enums by owning aggregate, technical mechanism, or the shared-domain segment; do not create one enum mixing code segments from different layers.
- **ERROR-UNIQUENESS-001** **[REQUIRED][TOPIC]** — A complete error code is globally unique within one deployment system. Each local code must be unique within its numeric prefix, including across enums that share that prefix.
- **ERROR-RANGE-001** **[REQUIRED][TOPIC]** — Unallocated complete aggregate ranges remain available, but unused codes inside an assigned aggregate range remain owned by that aggregate and must not be reassigned.
- **ERROR-DOCUMENTATION-002** **[REQUIRED][TOPIC]** — Document the BIZ service prefix, shared-domain range, and every aggregate range in the authoritative domain document declared by the project documentation entry.

## Stability

- **ERROR-APPEND-001** **[REQUIRED][TOPIC]** — Append new errors in local-code order within the owning range.
- **ERROR-STABILITY-002** **[REQUIRED][TOPIC]** — Published error codes are immutable and must not be modified, reused, or assigned to a different meaning.
- **ERROR-MESSAGE-TEMPLATE-001** **[REQUIRED][TOPIC]** — Bind each service-defined error code to one stable message template; exception call sites must not replace it, concatenate ad hoc text, or supply arbitrary messages. Dynamic context may fill only declared template parameters without changing error meaning. Customizable diagnostics for common framework technical assertion codes are not business message templates; follow the validation rules for their usage boundaries.
- **ERROR-MESSAGE-LANGUAGE-001** **[REQUIRED][TOPIC]** — Write stable business-error message templates in Chinese; Jakarta Bean Validation and technical-precondition diagnostics follow the validation-message rule.
