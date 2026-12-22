# Service Error Code Rules

## Contents

- [Code structure](#code-structure)
- [Domain allocation](#domain-allocation)
- [Stability](#stability)

## Code structure

- **ERROR-FORMAT-001** **[REQUIRED][TOPIC]** — A complete error code has six digits: a three-digit numeric prefix plus a three-digit local code (000–999). Use framework-kernel ErrorCodePrefix(namespace, offset) to express the prefix as the namespace's starting prefix plus the offset. BaseError composes and zero-pads the full code; do not concatenate it at call sites.
- **ERROR-TYPE-001** **[REQUIRED][TOPIC]** — Only `BizError` and `TechError` directly extend sealed `BaseError`. Custom error enums implement one branch by failure semantics. Use `BizError` for business rejection and `TechError` for technical failure, including `InfrastructureError` in SERVICE ranges 700–799 and 800–899.
- **ERROR-NAMESPACE-OWNERSHIP-001** **[REQUIRED][TOPIC]** — Select ErrorCodeNamespace by ownership of the error contract, not the layer throwing or returning it: FRAMEWORK prefixes 100–199 for framework-defined generic and capability failures; EDGE prefixes 200–299 for ingress errors defined by gateways or service ingress adapters; SERVICE prefixes 300–899 for service-defined domain, application, and infrastructure failures.
- **ERROR-NATURE-001** **[REQUIRED][TOPIC]** — Namespaces identify contract ownership. Never infer business or technical failure from a numeric prefix.
- **ERROR-EDGE-PASSTHROUGH-001** **[REQUIRED][TOPIC]** — Preserve the complete original code when an ingress adapter passes through an existing framework or service error. Allocate EDGE codes only to ingress errors the adapter itself defines, not to passed-through errors.
- **ERROR-FRAMEWORK-COMMON-001** **[REQUIRED][TOPIC]** — Kernel FrameworkError is limited to generic cross-capability errors: INTERNAL_ERROR (100000), ILLEGAL_ARGUMENT (100001), and ILLEGAL_STATE (100002). Define identifiable capability errors in the framework or starter module owning that capability rather than accumulating them in FrameworkError.
- **ERROR-CONTEXT-001** **[REQUIRED][TOPIC]** — One service project represents one bounded context. Start with one exclusive SERVICE prefix and register an extension when a category exhausts its capacity. Existing prefixes and full codes remain valid.
- **ERROR-PREFIX-REGISTRY-001** **[REQUIRED][TOPIC]** — Within each deployment system, centrally register and allocate numeric prefixes in their namespaces before use. Different services in the same deployment system must not share a SERVICE prefix, and no owner may use a prefix allocated to another owner. Multiple error enums under the same owner may share its allocated prefix if they coordinate local-code allocation.
- **ERROR-CATEGORY-MAPPING-001** **[REQUIRED][TOPIC]** — Within SERVICE, choose category, local range, name prefix, and semantics together: shared DomainError 000–099 / DOMAIN_; aggregate DomainError 100–599 / aggregate name; ApplicationError 600–699 / APP_; own-technology InfrastructureError 700–799 / INFRA_TECH_ (persistence, cache, locks, serialization, files, event storage, outbox); external-adapter InfrastructureError 800–899 / INFRA_ACL_; local 900–999 remains unallocated. ACL denotes responsibility, not a required separate module. Aggregate block allocation follows the separate capacity rule.
- **ERROR-DOMAIN-CAPACITY-001** **[REQUIRED][TOPIC]** — Register individual codes or small ranges in 100–599 according to aggregate needs. Apply the uniqueness and expansion rules in this section.
- **ERROR-INFRA-TRANSLATION-001** **[REQUIRED][TOPIC]** — Translate an external rejection into `DomainError` or `ApplicationError` when it has a stable local business meaning; do not classify it as infrastructure solely because it originated from another system.

## Domain allocation

- **ERROR-DOMAIN-ID-FIXED-001** **[REQUIRED][TOPIC]** — Fix common-domain local code 000 as `DOMAIN_ENTITY_ID_INVALID`; use the category mapping for the shared-domain prefix.
- **ERROR-ENUM-PLACEMENT-001** **[REQUIRED][TOPIC]** — Error enums live in the module owning their semantics: self-defined ingress errors in the corresponding ingress adapter module, domain errors in domain, application errors in application, and infrastructure errors in the corresponding infrastructure module. An adapter translating and throwing a domain/application exception does not change that ownership.
- **ERROR-ENUM-NAMING-001** **[REQUIRED][TOPIC]** — Organize and name error enums by owning aggregate, technical mechanism, or the shared-domain segment; do not create one enum mixing code segments from different layers.
- **ERROR-UNIQUENESS-001** **[REQUIRED][TOPIC]** — A complete error code is globally unique within one deployment system. Each local code must be unique within its numeric prefix, including across enums that share that prefix.
- **ERROR-RANGE-001** **[REQUIRED][TOPIC]** — Expand into unallocated positions in the same category, allowing noncontiguous positions. Preserve existing block reservations. At prefix exhaustion, follow the prefix registration rule.
- **ERROR-DOCUMENTATION-002** **[REQUIRED][TOPIC]** — Document all SERVICE prefixes, shared-domain ranges and individual codes or ranges allocated to each aggregate in the authoritative domain document.

## Stability

- **ERROR-APPEND-001** **[REQUIRED][TOPIC]** — Append new errors in local-code order within the owning range.
- **ERROR-STABILITY-002** **[REQUIRED][TOPIC]** — Published error codes are immutable and must not be modified, reused, or assigned to a different meaning.
- **ERROR-MESSAGE-TEMPLATE-001** **[REQUIRED][TOPIC]** — Bind each service-defined code to a stable public message. Supply only declared parameters through a framework-supported parameterized API. Current `BizException` uses the `BizError` message without call-site overrides. Keep technical diagnostics separate.
- **ERROR-MESSAGE-LANGUAGE-001** **[REQUIRED][TOPIC]** — Use Chinese for business messages bound to stable codes. Follow validation and exception language rules for Bean Validation and technical precondition diagnostics.
