# Project Documentation Rules

## Contents

- [Required documents](#required-documents)
- [Document boundaries](#document-boundaries)
- [Domain writing](#domain-writing)
- [Protocol definitions](#protocol-definitions)
- [Technical design ownership](#technical-design-ownership)
- [Authority and delivery status](#authority-and-delivery-status)
- [Cross-service contracts](#cross-service-contracts)

## Required documents

- **SERVICE-DOC-ENTRY-001** **[REQUIRED][TOPIC]** — Every service declares a project documentation entry that routes each task to the required authoritative documents.
- **SERVICE-DOMAIN-DOC-003** **[REQUIRED][TOPIC]** — Every business service provides `docs/DOMAIN.md`.
- **DOCS-BASE-FILES-001** **[REQUIRED][TOPIC]** — Every project provides a root `README.md` and `docs/SCOPE.md`.
- **DOCS-INFRA-DOMAIN-001** **[DEFAULT][TOPIC]** — An infrastructure project that owns a real domain should provide `docs/DOMAIN.md`; a pure library does not need one.
- **DOCS-AUTH-DOC-001** **[DEFAULT][TOPIC]** — Key infrastructure capabilities or external dependencies may have separate, briefly named authoritative documents linked from the project entry point.

## Document boundaries

- **DOCS-README-001** **[REQUIRED][TOPIC]** — Use `README.md` for the project overview, available capabilities, module navigation, build/run/verification commands, and links to authoritative documentation.
- **DOCS-RESPONSIBILITY-SCOPE-001** **[REQUIRED][TOPIC]** — Record service boundaries, collaborators and contracts, and guarantees and limits for services, clients, operations callers and message consumers in `docs/SCOPE.md`.
- **DOCS-UNOWNED-OWNER-001** **[REQUIRED][TOPIC]** — Identify the owner of each external responsibility listed in `docs/SCOPE.md`.
- **DOCS-DOMAIN-001** **[REQUIRED][TOPIC]** — Use `docs/DOMAIN.md` for the bounded context, ubiquitous language, model identity and relationships, aggregate boundaries, states and invariants, decision order and transitions, use-case intent, preconditions and outcomes, domain events, business errors and API business semantics.
- **DOCS-IMPLEMENTATION-EXCLUSION-001** **[REQUIRED][TOPIC]** — Route internal implementation details out of `docs/DOMAIN.md` and `docs/SCOPE.md` to the Technical design ownership section and its designated project document.

## Domain writing

- **DOCS-DOMAIN-LANGUAGE-001** **[REQUIRED][TOPIC]** — Use ubiquitous language and preserve intrinsic concepts such as authentication, signatures, headers and quotas. Class definitions, implementation signatures and call chains cannot stand in for domain rules.
- **DOCS-DOMAIN-LOGICAL-BOUNDARY-001** **[REQUIRED][TOPIC]** — Describe who owns each business decision and the semantic roles of use cases and domain models.
- **DOCS-DOMAIN-PROTOCOL-SEMANTICS-001** **[REQUIRED][TOPIC]** — Document protocol-related business meaning, security constraints and failure semantics in the domain document. Link the applicable interoperability contract.
- **DOCS-DOMAIN-CURRENT-001** **[REQUIRED][TOPIC]** — Document the accepted domain design. Route implementation status, migration history and historical verification to delivery or supporting records.
- **DOCS-DOMAIN-PORTABILITY-001** **[DEFAULT][TOPIC]** — Hold business semantics and external contracts constant during review. Usually move descriptions that change solely with language, framework or storage choices into technical design.
- **DOCS-DOMAIN-OUTLINE-001** **[ADVISORY][TOPIC]** — Consider organizing DOMAIN as ubiquitous language, models and relationships, invariants, decisions and transitions, use cases, then business errors and domain events; adapt to the real domain and do not create empty sections mechanically.
- **DOCS-DOMAIN-FLOW-001** **[ADVISORY][TOPIC]** — For complex use cases, consider a business flowchart showing triggers, decisions, branches and outcomes.
- **DOCS-DOMAIN-LIFECYCLE-001** **[ADVISORY][TOPIC]** — For complex aggregates or domain objects, consider a state diagram showing the initial state, events, transition conditions, outcomes and applicable terminal states. Supplement omitted conditions and handling of duplicate, late or invalid events with a transition table or prose.

## Protocol definitions

- **DOCS-PROTOCOL-001** **[REQUIRED][TOPIC]** — Link `docs/PROTOCOL.md` from `README.md` when the project owns an external or internal interoperability protocol that needs documentation. Link externally owned protocols to their authoritative sources.
- **DOCS-PROTOCOL-AUTHORITY-001** **[REQUIRED][TOPIC]** — In `PROTOCOL.md`, link authoritative machine-readable definitions such as OpenAPI, Proto or JSON Schema and supplement details they do not cover. Maintain the remaining protocol details there, including applicable message formats, encoding, status codes, interaction sequences and version compatibility.

## Technical design ownership

- **DOCS-TECHNICAL-DESIGN-001** **[REQUIRED][TOPIC]** — Document or index lasting project-specific technical designs in `docs/TECH.md` and link it from `README.md`. Cover relevant layer and module responsibilities and dependencies, key data flows, cross-layer calls and technology trade-offs, such as transaction, concurrency and recovery decisions.
- **DOCS-SHARED-RULE-REFERENCE-001** **[REQUIRED][TOPIC]** — Link the owning BP for shared conventions and maintain project-specific additions in the project documents.

## Authority and delivery status

- **DOCS-AUTHORITY-001** **[REQUIRED][TOPIC]** — Maintain each rule, contract or flow in one authoritative source. Other documents may summarize and link it.
- **DOCS-DESIGN-DELIVERY-001** **[REQUIRED][TOPIC]** — Record limits of service commitments in `docs/SCOPE.md` and version-specific support in `README.md`.
- **DOCS-DELIVERY-CURRENT-001** **[REQUIRED][TOPIC]** — Summarize available, preview and partially supported capabilities in `README.md`, identifying the version or environment, verification coverage and evidence links. Track pending work in issues or milestones, history in release records and detailed checks in verification records. Acceptance requires evidence for the state being accepted.
- **DOCS-RESPONSIBILITY-OUTLINE-001** **[ADVISORY][TOPIC]** — Consider organizing `docs/SCOPE.md` around responsibility boundaries, collaboration, and external guarantees and limits. Emphasize data ownership, trust boundaries and failure responsibility.

## Cross-service contracts

- **DOCS-CONTRACT-SPLIT-001** **[REQUIRED][TOPIC]** — The caller’s `docs/SCOPE.md` owns participants, collaboration order, purpose of exchanged data and failure responsibility. The callee’s `docs/SCOPE.md` owns external guarantees and consumption semantics. Both link the authoritative protocol definitions they use.
- **DOCS-CONTRACT-UPDATE-001** **[REQUIRED][TOPIC]** — When a cross-service contract changes, both sides update their owned content together.
