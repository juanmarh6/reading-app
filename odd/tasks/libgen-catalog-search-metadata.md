# LibGen catalog, external candidates, and resolution contract gate

## Objective and disposition

Task: `t_ea8226ff`. Assessment date: 2026-11-04 UTC. Project: `reading-app`.

Status: **PENDING / LIMITED — no live-verified or production-enabled adapter**. Define an implementation-ready, source-specific catalog contract and separately gated resolution design. This is a **documentation-only task**: no product runtime changes, LibGen/mirror requests, acquisition, or work-byte transfers. A local documentation commit requires this candidate's own native RDD gate; no approval is inherited from another task.

### Controlling scope and superseded decisions

The PM's 2026-11-04 19:03 board clarification supersedes this card's original blanket exclusions and earlier checkpoint's HEAD-only design. HTML scraping, mirror discovery, provider-reported link extraction, and link resolution are **not universally prohibited product mechanisms**. They require source-specific evidence, terms/legal assessment and technical controls. Discovery produces untrusted candidates, not automatically approved destinations. Configurable provider policies may support bounded non-file landing-page parsing; HEAD-only and an empty mirror-host configuration are not universal architecture limits.

This revision reconciles `external-book-catalogs.md` and `gutendex-resilience-and-provider-resolution.md` without changing Gutendex runtime, shared network/rights models, GPR-5's external blocker, readers, UI, storage, dependencies, or README. The task's older one-search/one-metadata authorization is **withdrawn for this docs-only resumption**, even if review becomes available. A new live check needs separate authorization. No automatic alternate-mirror failover, proxy/VPN/Tor, or evasion of authentication/paywalls, explicit controls, 403/429, or rate limits.

The worktree started at `27c12f270a531a6e4f9c01a448676774effe8d4d`. Historical context was read with `git show` at `f13264b66b7eecae1f8e68bb1fca095396c8e164`, without cherry-pick. Its `odd/tasks/libgen-provider.md`, fixtures and mapper remain historical evidence, not a wire adapter. Their task-specific exclusions are preserved, not imposed on future designs. The evidence-only assessment is `libgen-catalog-evidence.md`, attached to `t_a64f6de4`.

Project-scoped Engram discovery resolved the actual workspace to `reading-app`; explicitly scoped searches and full observations were read before revision. The separate mapper native review is now **correction_required** on R3-1 (possible direct integral-Double identity corruption); its earlier Kanban technical approval is not native approval. This task neither corrects that mapper nor promotes its numeric guarantees. Builder must check the actual corrected ancestor chain before reuse.

## Evidence authority and pin

- **C — community source, independently retrieved in the prior attempt and re-inspected from retained source text:** `jmrplens/libgen-mcp@168a238d26087b5200ed09d85eabd50281aad477`. GitHub commit metadata identifies 2026-08-17; that dependency-update commit is not evidence of recent endpoint testing.[5]
- **C:** the pinned LICENSE is MIT software licensing, not catalog-data licensing, service permission, or rights to works.[3]
- **H — historical project evidence:** synthetic mapper/ODD at the commit above, parent handoffs and the separate review finding; none establishes live compatibility.
- **L — independently live-verified endpoint facts:** **none**. Search=0, metadata=0, mirror visits=0, work-byte transfers=0. No HTTP status, TLS success, response shape, current availability, or final URL is claimed.
- Repository commit counts are not used as interface-stability evidence.

Use the reference as read-only source evidence, **not an app integration dependency**: its client combines mirror failover/retries, enrichment and acquisition, which this slice must not execute.[7] `lema-libgen` 2.0.1 is also rejected as a dependency: retrieved PyPI metadata identifies MIT, uploads on 2026-03-14, proxy rotation/Tor, mirror discovery/checking, concurrent searches, covers and downloads.[4] Rejection concerns bundled behavior and review scope, not a global prohibition on independently controlled discovery or HTML parsing. Neither package is installed or run.

## Stage separation and provider-local contracts

1. **Catalog search:** parse source-specific HTML into descriptive items and distinct edition/file identities. The community parser is evidence, not a deployed service guarantee.[1]
2. **Metadata / declared availability:** JSON descriptive lookup and reported format/size are not verified content availability, integrity, rights, or permission to acquire.[1][2]
3. **Discovery / external-candidate extraction:** discover mirror references from the approved catalog/source document under a provider-specific contract. Parsing does not navigate them, resolve DNS, expand policy, check availability, or acquire. No independent mirror crawler or discovery network operation is authorized here.
4. **Selected-candidate resolution:** one explicitly user/provider-selected candidate may later be visited under a separately reviewed configured resolver policy. Resolution may obtain a final reported URL through validated redirects and bounded non-file landing pages, but does not transfer work bodies or prove availability/rights.
5. **Acquisition / local import:** separate capability, unauthorized in this task. Eventual eligibility needs verifiable item/file-specific rights evidence, applicable license/source terms and jurisdiction checks, plus existing explicit user-confirmation/security policy. A mirror, hash, successful response, or public access is not rights evidence.

`Result.Downloads` contains `DownloadOption{Label, URL}`. `parseDownloads` scans anchors in the ninth result cell, reads `href`/`title`, recognizes two download-associated endpoint patterns to extract/lowercase a hash and label the option `libgen`, prefixes the selected base for leading-slash references in that branch, and appends every nonempty reference. Its schema calls these direct URLs; its behavior does **not** verify directness, accessibility, destination safety, integrity or rights. This wrapper output is not the search wire envelope. No actual returned reference or identifier is retained here.[1]

**Recommendation:** write an independent source-local adapter/parser; do not adopt either client's orchestration or download chain. Proposed `LibgenExternalCandidate`: exact bounded reported reference, inert label, parsed hostname if present, provenance `PROVIDER_REPORTED`, state `UNVISITED`; associate it with its item in a separate provider-local result envelope. Relative references retain their provenance and validated catalog origin, not an invented final destination. Reject credentials, controls, ambiguous references and executable schemes. HTTP(S) or safe relative references may be retained as inert source data; navigation still requires HTTPS policy approval. No auto-linking, opening, filesystem-name derivation or DNS during extraction.

Proposed extraction ceilings: 16 candidates/item, 4,096 characters/reference, 256 characters/label; exact duplicates collapse without probing, invalid references are discarded/count-only, oversize structures fail closed. Candidate and resolution results are **not** `CatalogLocation`, cover references, verified files, availability evidence or acquisition inputs. Raw URLs stay provider-local/in-memory; shared/UI models remain opaque. Any API/UI extension requires separate PM scope. `acquire=false`, rights `UNKNOWN`, no locations and no cover fetching describe the **current evidence-limited LibGen slice**, not permanent legal or architectural conclusions. Eventual authorized acquisition would need a separately reviewed mapping and eligibility gate, not automatic promotion of candidate URLs.

## Source-specific request and security policy

The following are proposed controls, **not assertions that current transport implements them**. A builder must prove enforcement through existing extension points or return missing shared boundaries to PM; this docs task changes no transport.

- **Catalog:** exact host `libgen.li`, HTTPS/443 with certificate/hostname verification. Only read-only `GET /index.php` and `GET /json.php`, approved query keys, no catalog redirects/retries, no speculative prefetch/polling or remote enrichment in the next slice. This one-host boundary does not prohibit a separately configured provider resolver from using reviewed additional hosts later.
- **Resolver configuration:** source-local versioned policy fixes exact canonical host/port entries, allowed path patterns/query keys, methods, permitted landing media/parsers, redirect and extraction-hop budgets, deadlines and body/header bounds. No wildcards or allow-all defaults. No mirror host is approved or selected by this assessment; configuration must be populated and reviewed before an operation, not learned from untrusted links. Discovery and selection cannot mutate it. Do not globally hardcode HEAD-only or an always-empty mirror policy.
- **URL validation:** parse with one canonical URL implementation, constrain schemes/ports, reject userinfo, fragments, control/backslash/encoding ambiguities and IP literals; normalize host case/IDNA consistently before exact comparison. Reject ambiguous/encoded path aliases and undeclared query keys. Resolve relative references only against the already validated source URL; ignore HTML base tags, scripts and meta-refresh. A selected link is never authority to contact its host.
- **SSRF / DNS rebinding:** reject all loopback, private, link-local, unspecified, multicast, reserved/non-public and metadata-service destinations, including IPv6/mapped IPv4 forms. Check every DNS answer and the actual connected peer; bind the connection to a vetted address without a second uncontrolled lookup while preserving original-host TLS/SNI checks. Revalidate on every connection/reconnection and redirect. No user-supplied DNS, proxy/VPN/Tor or environment-proxy escape. If the stack cannot enforce address binding and peer checks, live capability remains blocked.
- **Every hop:** automatic redirect following is off; validate each Location and each parsed navigation target before dispatch, including same-host hops. Cross-host navigation needs an already configured exact entry. No downgrade, alternate mirror on failure, automatic retries, cookie/authentication/paywall flow, or attempts to evade source controls. 401/403/429/challenge/rate-limit responses terminate; respect applicable Retry-After for a separately authorized later action, never a retry now.
- **Untrusted metadata:** inert bounded plain text with control/markup handling at publication/display; no WebView, scripts, image/subresource loading, active markup or terminal escapes. Never interpret metadata as instructions, paths, SQL or network input except validated identities/targets through the appropriate stage. Preserve meaning and missing values; do not invent author splitting, language mappings or rights.
- **Logging:** opaque random correlation, phase, safe method/status/reason, duration and bounded byte/count metrics only. No queries, full URLs, paths, identifiers/hashes, Location/header values, raw bodies, returned links, provider exception text or local filenames. Validated hostnames may be recorded only by an explicitly scoped future evidence probe; discovery does not approve those hosts. Captured fixtures must be synthetic/reserved-domain or separately provenance-reviewed and redacted; no actual links/identifiers committed.

### Configurable bounded resolver (future design, no network authorization)

Proposed LibGen ceiling: one selected candidate; **two HTTP redirects and two non-file landing pages**, at most **five total requests** including optional HEAD, sequentially in one 15-second operation, connect ceiling 5 seconds, 16 KiB headers/response, 4,096 characters/reference and 256 KiB decoded aggregate landing HTML (also bound compressed/wire bytes). Every request and extracted transition consumes the shared request/time budget; loops stop unresolved. These are app ceilings, not source quotas. Provider policy may be stricter; widening needs review.

HEAD may identify a terminal reported file candidate, but is **optional and not a universal resolver restriction**. A source-pinned, policy-approved non-file landing route may use GET with inert bounded HTML parsing and explicit selectors. No arbitrary GET of an unknown/download target, Range GET, work-body sniffing, downloader fallback, JS execution or secondary asset requests. Validate status and media/disposition headers before opening a body reader; attachment/file/binary/unknown/challenge responses stop without reading the body. Close connections/streams on every exit. Do not read error/redirect bodies in resolution.

A redirect or parsed anchor to a file is a **terminal reference**, not a reason to fetch it. Report `FINAL_CANDIDATE_REPORTED` only under the reviewed selector/header contract; otherwise `UNRESOLVED` with a bounded reason enum. Misleading MIME, mixed landing/file behavior or an unproved pre-file-body boundary is unsupported: do not assume a small byte cap makes work-byte access safe. Header classification alone cannot prove honest server behavior; if the stack/source cannot establish the non-file route and stop boundary, leave GET resolution disabled and return the prerequisite to PM. There is no live validation of that boundary here. No successful transfer, integrity or rights claim follows from a final reference.

Final references remain provider-local and unimportable; UI integration and persistence are deferred. Future tests must use deterministic fakes to prove no file-body reader access, including error/redirect/mislabelled/unsupported cases; a real probe needs separate authorization and safety evidence. No network activity in this task tests or exercises this design.

## Candidate search contract (C, not L)

Pinned `internal/libgen/search.go` constructs `GET /index.php`; `SearchParams.values` maps query to `req`, repeated `topics[]`/`columns[]`, result size to `res`, pages greater than one to `page`, and sorting to `order`/`ordermode`.[1]

| App intent | Community mapping | Next-slice decision |
| --- | --- | --- |
| `ALL` | `req`, no columns uses remote defaults | Do not advertise: default fields/tokenization not live verified. |
| `TITLE` | `req` + `columns[]=t` | Offline candidate mapping; positive capability pending semantic/live gate. |
| `AUTHOR` | `req` + `columns[]=a` | Deferred; never silently rewrite to `ALL`. |
| `ISBN` | `req` + `columns[]=i` | Deferred; exact matching unverified, checksum stays local. |
| publication `YEAR` | `req` + `columns[]=y` | Deferred; publication/exactness unverified. |
| `LANGUAGE` | No language column in source map | Unsupported; a result language is not a native filter. |

The source also maps series/publisher, multiple topics and sizes 25/50/100, and requires nonblank queries. It does not substantiate a deployed minimum query length.[1] **Next offline slice:** nonfiction (`topics[]=l`), TITLE, `res=25`, first page only; no runtime registration or positive production capabilities yet. Historical `SEARCH_FIELDS=NONE` remains unchanged.

Search is **HTML**, not a JSON array: the source locates `tablelibgen`, rows with at least nine cells, and descriptive columns/identities. Its JSON `Result` is wrapper-produced output. Pagination uses a Files-tab counter and top `Paginator` script; totals/reachable capacity are community interpretations, not completeness guarantees. Parse scripts as inert text only, never execute them.[1] First-page limitation must be explicit; no continuation is emitted. Later opaque page tokens must bind immutable full query, source, corpus, page size/number; reject replay across query/source, preserve order and deduplicate scoped identities.

Missing recognized table is not empty success. The source recognizes an explicit zero count without a table; our design additionally requires recognizable catalog context without login/challenge/block markup. Malformed candidate structure/identity fails closed instead of silently disappearing.[1]

## Candidate metadata contract (C, not L)

`internal/libgen/details.go` uses `/json.php` with `object=e|f`, `ids` lookup or file `md5`. `decodeObjects` expects an **identity-keyed object map**, and explicitly accepts `[]` as empty; wrapper tests support this expected envelope, not a deployed guarantee.[2][6] The generic decoder's other tolerances are not our schema policy.

Edition-ID lookup sends `object=e` and `ids`; file lookup adds `addkeys=*`, and hash lookup can request a related edition automatically. Do not copy wildcard expansion, arbitrary map selection, extra requests or identifier-bearing errors.[2] Proposed metadata request: one edition identity validated from search, `object=e`, one `ids`, no MD5 route/batch/wildcard/follow-up. No supported descriptive `fields` projection is established; do not transplant historical server behavior. Retained descriptive scalar/nested types still need provenance-backed fixtures before positive mapping.

Reject `null`, scalar roots/values, nonempty arrays, duplicate/conflicting map identities, missing/mismatched requested identity and ambiguous number conversion. Preserve decimal IDs exactly without floating-point intermediates. `[]` or an empty object map means no metadata match, not a fabricated edition or empty search. Never pick an arbitrary first entry. Discard unrelated fields in memory; no following links or persisting raw responses.

## Historical mapper reconciliation (H versus C)

| Historical behavior/assumption | Required separation |
| --- | --- |
| Flat JSON array page / record | Wire search is HTML; details an identity-keyed map. Neither enters `worksFromJson` raw. |
| Single positive `id`; work equals edition | Keep edition/file identities distinct; no invented grouped work. Wrapper injects map key as `id`.[2] |
| Scalar `author` | Wrapper search has authors text; it does not prove the mapper's exact JSON key/type. No guessed splitting.[1] |
| Descriptive keys/year/language/pages/size/extension | HTML columns do not establish deployed JSON types; detail mapping remains pending.[1][2] |
| Raw size / declared extension | No guessed bytes, content availability or import eligibility. |
| Optional MD5 declaration | Search extracts hashes from anchors; no integrity/rights proof or logging requirement.[1] |
| Ignored links, unsanitized descriptive passthrough | Preserve old mapper; new extraction/sanitization owns a separate source-local envelope, never locations. |
| `UNKNOWN` rights, no jurisdiction/locations | Current mapper and next evidence-limited slice only, not a legal conclusion or universal product prohibition. |
| Historical exact-number review claims | R3-1 is now correction_required for direct integral Double inputs; resolve separately before claiming full numeric correctness. |

No mapper, tests, fixtures or historical ODD changed here. The community pin does not retroactively establish fixture provenance or clear R3-1.

## Catalog resource and failure contract

Proposed app ceilings (not provider quotas): one request in flight, no retry, at least one second between separately authorized catalog requests, 5-second connect / 15-second operation deadline, 16 KiB headers, one MiB aggregate wire **and** decoded HTML/JSON body, two KiB error-body inspection **only for recognized non-file catalog errors**, 25 rows, JSON/HTML structural depth 16, 10,000 HTML nodes, 1,024-character query, 256-character identity, 4,096-character scalar, 16,384-character description. Enforce before model publication; no oversize-to-empty normalization, decompression bomb or unlimited Content-Length trust. Cancellation closes connections/readers immediately.

Only expected HTML search and JSON metadata may be parsed. Reject binary/attachment/unknown media, unexpected encodings, invalid UTF-8, schema/layout drift, HTML masquerading as JSON and login/challenge/error pages. Reject file-like responses before body access. Preserve existing typed unsupported/policy/network/TLS/timeout/HTTP/parse/size/cancel outcomes rather than adding shared types here. Redirects, transport failure or 401/403/429 stop catalog execution. Resolver has its own bounded policy, not implicit `resolveWork` behavior.

Existing `CatalogHttpClient` has JSON Accept/logging/retry defaults; do not assume they meet this contract. One-attempt configuration, HTML Accept, redaction, exact paths, DNS/peer enforcement, body classification and total deadlines require proof. Shared changes, if needed, are separate PM-owned work.

## Live observations and terms

**No live observations:** search=0, metadata=0, mirror=0, work-byte transfers=0 across this task's attempts. Earlier attempts declined unsafe generic probing after unattended-policy failures; no fabricated HTTP status or unavailable-service verdict followed. Current PM scope prohibits all LibGen/mirror network checks regardless of RDD status. Live operation therefore remains **pending**, not positively supported or proved unavailable. Future separately authorized evidence may record only safe timestamp/status/shape/type/count metrics and validated hostnames, never raw queries/URLs/IDs/links; do not infer permission from an HTTP 200.

Current operator machine-access terms, catalog reuse license, numeric rate quotas, domain ownership, supported deployment/schema and service guarantees are unverified. MIT licenses software only.[3][4] Separate applicable legal/source obligations from internal design decisions: this ODD makes no universal lawful/unlawful-scraping claim. Before production, PM/security/legal acceptance must address the particular source's access/data-use terms, applicable duties, rate/retention conditions and unsupported community contract. Public access, a mirror or a final URL is not item rights evidence. `UNKNOWN` means not established here, not a legal judgment about every work.

Any eventual **authorized** acquisition design additionally needs verified item/file rights and jurisdiction, explicit user confirmation, exact-origin/every-hop/SSRF/TLS policy, declared and actual MIME/format validation, wire/decoded/file-size bounds, expected checksums when available (never treat MD5 as rights evidence), unpredictable app-owned temporary files, safe names/no path traversal or overwrite, cancellation/error cleanup, atomic promotion and transactional import. No acquisition code or file-byte validation is run here; Gutendex's existing rights gate remains unchanged.

## Builder handoff and acceptance

PM owns scheduling; no builder card is created here.

1. Check actual branch/ancestor chain and separate mapper R3-1 disposition; never cherry-pick a lone correction without its parents or silently reuse an unapproved numeric contract.
2. Scope one offline source-local TITLE/nonfiction/25/first-page parser, strict details-envelope decoder and candidate extraction. Keep separate work units for positive detail-field mapping, configurable resolution transport, shared seams/UI and production enablement. No no-op runtime adapter or invented detail types.
3. Label fixtures synthetic versus source-provenance; preserve exact decimal identity, order and query semantics. Tests cover empty versus malformed/challenge layouts, identity-map variants/duplicates, null/scalars/nonempty arrays, missing/mismatched IDs, Unicode/depth/size bounds, unsupported fields (especially language), inert metadata and candidate isolation/validation/deduplication. Prove offline tests make no outbound connections.
4. Future transport tests must pin exact-host/port/URL and every-hop validation; all-address/actual-peer DNS rebinding defenses; deadlines/cancellation/headers/decompression; no retries/failover on 403/429; controlled HTML landing selectors; loop/redirect/page/request budgets; and no file-body access on terminal/error/unexpected responses. Leave live operation pending until separately authorized, evidenced and reviewed.
5. Acquisition stays false/no importable locations for this slice; future eligibility requires the rights/terms/confirmation/security gate above, never candidate-link promotion. Positive search fields require semantic evidence; metadata language does not establish filtering.
6. Follow test-first runtime work units and native RDD without mode changes. This ODD-only task needs citation validation and both whitespace gates, not Gradle/device/emulator runs.

Current acceptance: reconcile the three catalog ODDs; distinguish C/H/L evidence; document one-host catalog policy and configurable source-specific discovery/resolution controls; preserve historical mapper; record pending live status and zero endpoint traffic; native review of **this documentation candidate**, then a local docs-only commit. No push, merge, deploy, runtime edits or acquisition.

## Review checkpoint and policy audit

Earlier Hermes preflight returned `immutable_review_transport_unsupported`, `mutation_outcome=not_started`; it created no lineage or approval. The PM subsequently verified a functioning OpenCode V2 relay. That recovery and the separate mapper correction_required review do **not** approve this revised candidate. Installed native contract requires actual provider-issued bindings and candidate consent where requested; no agent impersonation, manufactured captures, review-mode changes or bypass. RDD remains on/default. Record the candidate-specific outcome in Kanban before local commit; if this worker cannot execute the supported native host within its permitted role, hand the preserved checkpoint to PM for that gate rather than pretending approval.

Audit: current `odd/` references were searched for scraping, mirrors, LibGen, HTML, resolution and rights constraints. `external-book-catalogs.md`'s old no-scraping clause and GPR's conflicting no-scraping wording are explicitly superseded below their preserved history. `catalog-structured-search.md` contains task-specific no-new-provider/no-architecture-change scope, not a global parsing/resolution prohibition; unchanged. The reader ODD is unrelated. Historical `libgen-provider.md` exists in its separate commit and remains unedited; its slice exclusions/numeric claims must be read with this supersession and R3-1 qualification. Earlier native-unavailable/local-commit exceptions in other ODDs are historical only and do not waive this task's own gate.

## Sources

[1] https://raw.githubusercontent.com/jmrplens/libgen-mcp/168a238d26087b5200ed09d85eabd50281aad477/internal/libgen/search.go
[2] https://raw.githubusercontent.com/jmrplens/libgen-mcp/168a238d26087b5200ed09d85eabd50281aad477/internal/libgen/details.go
[3] https://raw.githubusercontent.com/jmrplens/libgen-mcp/168a238d26087b5200ed09d85eabd50281aad477/LICENSE
[4] https://pypi.org/pypi/lema-libgen/2.0.1/json
[5] https://api.github.com/repos/jmrplens/libgen-mcp/commits/168a238d26087b5200ed09d85eabd50281aad477
[6] https://raw.githubusercontent.com/jmrplens/libgen-mcp/168a238d26087b5200ed09d85eabd50281aad477/internal/libgen/details_test.go
[7] https://raw.githubusercontent.com/jmrplens/libgen-mcp/168a238d26087b5200ed09d85eabd50281aad477/internal/libgen/client.go
