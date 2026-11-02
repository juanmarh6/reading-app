# Provider-Neutral Structured Catalog Search

## Objective
Replace the catalog's untyped free-text-only search contract with explicit, normalized search criteria and provider-declared field capabilities, while preserving current provider boundaries and pagination behavior.

## Problem and rationale
`CatalogRepository.search` and `CatalogAdapter.search` currently accept a `String`; the UI cannot express whether it means all fields, title, author, ISBN, language, or publication year. Gutendex has combined title/author full-text search and a native language filter, but not the other requested semantics. Treating unsupported fields as generic search would silently change the user's intent. A normalized query plus explicit capabilities lets each provider translate only supported semantics and lets Discover adapt without constructing URLs.

## Scope and constraints
- Extend the existing catalog domain/repository/provider/Discover flow only; do not add a provider, change acquisition/resolution architecture, or redesign Discover.
- Authorized source surfaces: `app/src/main/java/com/example/readingapp/data/catalog/*.kt`, `app/src/main/java/com/example/readingapp/ui/catalog/DiscoverScreen.kt`, `app/src/main/java/com/example/readingapp/ui/catalog/CatalogSearchStateHolder.kt`, `app/src/main/res/values/strings.xml`.
- Authorized test surfaces: `app/src/test/java/com/example/readingapp/data/catalog/*.kt`, `app/src/test/java/com/example/readingapp/ui/catalog/*.kt`.
- New-file directories: the same catalog source/test directories above, plus `odd/tasks/` for this feature document.
- Do not modify reader code/tests, `README.md`, app-wide storage/import, or the prior closed GPR feature. Preserve `README.md` exactly and exclude it from every commit.
- No new dependency unless a demonstrated need is approved within existing scope; use platform/JDK facilities available at minSdk 26.
- Technical artifacts in English; existing Discover UI strings remain Spanish.
- No real URL construction in UI. Provider adapters alone translate normalized query criteria and own page URLs.
- Unsupported selected fields return a typed unsupported-field outcome or are disabled in UI; never silently fall back to `ALL` or combined semantics.
- Keep GPR-5 `blocked_external`; do not change Gutendex timeouts/retry count or attempt to prove live pagination for this feature.
- No push or PR creation. User selected `stacked-to-main`; create local work-unit commits as review slices and record which future stacked PR slice each commit represents.

## Verified provider facts
Official Gutendex documentation: <https://gutendex.com/> (consulted 2026-10-05); Context7 reference: `/garethbjohnson/gutendex`.
- `/books?search=` searches words across book titles **and author names together**; terms are case-insensitive and space-separated. It cannot express title-only or author-only semantics.
- `/books?languages=` filters by two-character language codes; this is a native language filter.
- `author_year_start`/`author_year_end` concern author lifetime, not book publication year.
- `ids` means Project Gutenberg numeric IDs, not ISBN or arbitrary external identifiers.
- No native ISBN, publisher, title-only, author-only, or publication-year query parameter is documented.
- Therefore Gutendex advertises only `ALL` and `LANGUAGE` for this iteration. Unsupported fields remain visible as disabled choices (with a concise explanation) or follow the exact provider-capability UI contract chosen during implementation; they must not be enabled by combined `search` fallback.

## Acceptance criteria
- Domain exposes a normalized `CatalogSearchQuery` and field identity equivalent to `SearchField`, retaining original display input separately from validated/canonical values.
- Queries represent `ALL`, `TITLE`, `AUTHOR`, `ISBN`, `LANGUAGE`, and `YEAR`; the model can later add publisher, external IDs, year ranges, and provider-specific filters without putting HTTP data in the UI.
- ISBN accepts valid ISBN-10 (including `X`) and ISBN-13, strips permitted spaces/hyphens for canonical comparison/search, validates structure and checksum, and reports invalid input rather than falling back to `ALL`.
- Well-formed BCP-47 input is normalized to a canonical assigned ISO 639-1 primary language code while the original input is retained; Gutendex maps the ISO code natively. UI labels are understandable localized names from a bounded extensible set.
- Publication year is a validated single year in this iteration and remains distinguishable from author birth/death year; its representation can evolve to a range.
- Provider capabilities list exactly which query fields are truly supported. A provider can support `ALL`, an individual field, or neither; a provider mismatch yields a typed/visible outcome preserving selected intent.
- Search path remains UI → `CatalogRepository` → `CatalogAdapter` → provider; only provider adapters encode parameters.
- Gutendex mapping is exact: `ALL` → `search`, `LANGUAGE` → `languages`; `TITLE`, `AUTHOR`, `ISBN`, and publication `YEAR` are not supported and are never rewritten as combined `search`.
- Full immutable query and source identity are bound to continuation tokens; subsequent pages preserve field and canonical value and cannot be reused by another query. Raw continuation URLs stay adapter-private.
- Criteria changes cancel obsolete requests, clear stale results/errors/tokens, and prevent obsolete completion from overwriting the new selection. Existing retry, deduplication, resolve/acquire, rights, typed errors, and request correlation remain intact.
- Discover has a compact field selector with default `ALL`; options reflect selected provider capabilities, and field-specific input/validation is compact and useful.
- Deterministic tests cover every query type/normalization, ISBN 10/13/checksum and formatting, valid/invalid language/year, provider capability differences, exact Gutendex parameter mapping, query-preserving pagination, cross-query token rejection, criteria-change cancellation, and UI/state behavior.

## Tasks and stacked slices
- [x] CSS-1a **Query model + field + capability types** (149 authored lines): `CatalogSearchQuery`, `CatalogSearchField`, sealed `CatalogSearchValue`, `CatalogSearchValidation`, typed `CatalogSearchFieldError`, `CatalogSearchCapabilities` in `CatalogSearchQuery.kt`; model/capability tests in `CatalogModelsTest.kt`. Commit: `fa99e4da07bb67a4df682ee014c9ac512371ab0a`.
- [x] CSS-1b **Normalizers** (366 authored lines): text/ISBN/language/year normalization and validation in `CatalogSearchNormalization.kt`; deterministic `CatalogSearchNormalizationTest.kt`. Depends on CSS-1a. Commit: `9f044362a79be0423fa0b5bfb6a89700ac321fb1`.
- [x] CSS-1c **Hardening** (~193 authored lines): reject non-ASCII (full-width) ISBN digits, enforce the `CatalogSearchQuery` field/value constructor invariant so invalid queries cannot bypass validation, and make year normalization testable via an injectable reference year. Depends on CSS-1a/b. Commit: `baeef81`.
- [x] CSS-2 **Repository and provider translation** (~369 authored lines): pass the immutable query through repository/adapters; adapt the existing state-holder boundary to create `ALL` until CSS-3 adds criteria selection; remove the String search signature/bridge; advertise Gutendex fields accurately; map only `ALL` and `LANGUAGE`; bind full query/source to continuation; typed unsupported semantics; repository/mapper/pagination and boundary-fake tests. Commit: `efa58cb`.
- [ ] CSS-3 **Discover criteria UX and request state**: compact selector and inputs driven by capabilities, preserve display input, validate before submit, cancel/clear stale query state on field change, keep query stable through page loads; UI/state tests and localized strings.
- [ ] CSS-4 **Integrated gates and evidence**: complete applicable unit/build/instrumentation/diff gates, reconcile task evidence, and close with the final slice commit.

## ODD route, TDD, and delivery
- Route: delegated direct. Exploration found multiple coordinated source/test/UI changes and unfamiliar query/pagination contracts.
- Exploration evidence: `CatalogRepository.kt:18-35`, `CatalogModels.kt:48-53,169-172`, `GutendexCatalog.kt:86-106,141-145`, `CatalogSearchStateHolder.kt:51-89,104-146,156-212`, and `DiscoverScreen.kt:43-121`.
- Strict-TDD mode: no project setting/config was found. Apply ODD default test-first on each work unit: add deterministic tests, observe RED, implement GREEN, refactor while green. Runner: `./gradlew testDebugUnitTest --rerun-tasks --console=plain --stacktrace` (use a focused `--tests` filter for RED, exact class names recorded per slice).
- Baseline from prior committed feature: 150 unit tests; `assembleDebug` and full connected instrumentation 15/15 pass. Current worktree has only pre-existing `README.md` modified; keep it unchanged and unstaged.
- Forecast: approximately 550–850 authored changed lines. Delivery is `auto-chain`; chain strategy is the user's explicit `stacked-to-main`. Slice boundaries are CSS-1a query model/capabilities, CSS-1b normalizers, CSS-1c hardening, CSS-2 repository/Gutendex/pagination, CSS-3 Discover/state/localization, and CSS-4 final evidence. CSS-1a (149), CSS-1b (366), and CSS-1c (193) are each ≤400; tests stay with behavior. Do one slicing pass only; if a later slice cannot fit without splitting behavior or deleting tests/docs, retain the coherent slice and record the overage rather than code-golfing. No PRs or pushes.
- Expected functional checks per slice: focused unit tests and `git diff --check`; final: full unit suite, `assembleDebug`, full connected instrumentation on existing headless `medium_phone`, and `git diff --check`. No public endpoint availability is a prerequisite for deterministic query mapping.
- Preserve existing native RDD mode; do not toggle it. The prior runtime reported `immutable_review_transport_unsupported`; if still unavailable, record that result and do not fabricate native approval.

## Progress and evidence
- [x] Authorization: user explicitly requested implementation, validation, and local commits under `stacked-to-main`; no push/PR.
- [x] Explored existing code and official Gutendex query documentation before source edits.
- [x] Scope decision: user authorized the minimal CSS-2 UI boundary adaptation in `CatalogSearchStateHolder.kt`, `CatalogSearchStateHolderTest.kt`, and `CatalogResolveStateHolderTest.kt`, keeping one structured search signature without a String overload; selector/validation/strings remain CSS-3.
- [x] CSS-1a query model + field + capability types: implemented and verified; committed `fa99e4da07bb67a4df682ee014c9ac512371ab0a`.
- [x] CSS-1b normalizers: implemented and verified; committed `9f044362a79be0423fa0b5bfb6a89700ac321fb1`.
- [x] CSS-1c hardening: implemented, independently verified, and committed as `baeef81` (depends on CSS-1a/b).
- [x] CSS-2 implementation and RED/GREEN/verification: complete, single slice (~369 authored lines, no split); committed as `efa58cb`.
- [ ] CSS-3 implementation, RED/GREEN evidence, verification, and commit.
- [ ] CSS-4 final gates and state.
- Feature status: CSS-1a (`fa99e4da07bb67a4df682ee014c9ac512371ab0a`), CSS-1b (`9f044362a79be0423fa0b5bfb6a89700ac321fb1`), CSS-1c (`baeef81`), and CSS-2 (`efa58cb`) are committed. `README.md` remains pre-existing modified (`M README.md`), untouched and unstaged; its SHA-256 remains `7b42ab3541293412e1619b1dcda63fcb855eb61f75fa4d7734c5001f34a68a60`.
- RDD status: `immutable_review_transport_unsupported` (high/unassessable) — this OpenCode runtime is not eligible for immutable receipt review; no native receipt/approval was created and RDD was not toggled. This applies to CSS-1a, CSS-1b, and CSS-1c alike; ordinary local policy unchanged and no native approval is claimed.

### CSS-1a evidence (query model + field + capability types, ~149 lines)
- Files: `CatalogSearchQuery.kt` (field enum, immutable query, sealed `CatalogSearchValue`, `CatalogSearchValidation`, typed `CatalogSearchFieldError`, `CatalogSearchCapabilities`); `CatalogModelsTest.kt` (+54: six-field enum, original/value separation, typed value payloads, typed validation error, capability-differs-per-provider, empty capabilities).
- RED (observed, initial CSS-1): `./gradlew testDebugUnitTest --tests 'com.example.readingapp.data.catalog.CatalogSearchNormalizationTest' --tests 'com.example.readingapp.data.catalog.CatalogModelsTest' --console=plain --stacktrace` → `BUILD FAILED` with `CompilationErrorException`; unresolved references to the new symbols.
- GREEN (observed): same focused command → `BUILD SUCCESSFUL`; 44 tests (14 models + 30 normalization), 0 failures/errors.
- Standalone slice check: at commit `fa99e4d`, `./gradlew testDebugUnitTest --tests 'com.example.readingapp.data.catalog.CatalogModelsTest' --rerun-tasks --console=plain --stacktrace` → **14/14 PASS** in a temporary detached worktree; `git status --short` there was empty.

### CSS-1b evidence (normalizers, ~366 lines)
- Files: `CatalogSearchNormalization.kt` (`normalize` + pure text/ISBN/language/year normalizers); `CatalogSearchNormalizationTest.kt` (33 tests).
- Provider-neutral year bound correction (2026-10-05): `MIN_PUBLICATION_YEAR` changed from 1455 (Gutenberg/Gutendex-coupled) to 1; upper bound changed from the current year to the next calendar year (`Year.now().value + 1`). Years `1..next-year` are accepted; zero, negative, and far-future are rejected — a generic plausibility bound with no vendor coupling.
- ISO 639-1 assignment correction (2026-10-05): `normalizeLanguage` now requires the two-letter primary code to be present in `Locale.getISOLanguages()` (case-insensitive), so syntactically valid but unassigned codes such as `zz` are rejected; `es-ES -> es` and `en-US -> en` are preserved. Original typed input stays on `CatalogSearchQuery.original`.
- RED (observed, year bound): `./gradlew testDebugUnitTest --tests 'com.example.readingapp.data.catalog.CatalogSearchNormalizationTest' --console=plain` → `BUILD FAILED`; 31 tests, 2 failed (`yearOneIsAccepted`, `yearNextCalendarYearIsAccepted`).
- GREEN (observed, year bound): same focused command → `BUILD SUCCESSFUL`; 31 tests, 0 failures/errors.
- RED (observed, ISO assignment): same focused command → `BUILD FAILED`; 32 tests, 1 failed (`languageRejectsUnassignedIsoCode`).
- GREEN (observed, ISO assignment): same focused command → `BUILD SUCCESSFUL`; 32 tests, 0 failures/errors.
- After ISO assignment addition, focused normalization command → `BUILD SUCCESSFUL`; **33 tests**, 0 failures/errors.
- Full suite after all CSS-1 changes: `./gradlew testDebugUnitTest --rerun-tasks --console=plain --stacktrace` → `BUILD SUCCESSFUL`; **188 tests** across 13 classes, 0 failures/errors (baseline 150 + 38 added).
- `git diff --check` → clean (exit 0).

### CSS-1c evidence (hardening, ~193 authored lines)
- Verifier finding + fix: (1) `normalizeIsbn` used Unicode `Char.isDigit()` with ASCII `- '0'` arithmetic, so a full-width ISBN-13 `９７８０３０６４０６１５７` passed the weighted checksum; ISBN grammar is ASCII digits only (ISBN-10 may carry a trailing `X`). (2) `CatalogSearchQuery` was a public data class with no constructor invariant, letting callers build a field/value mismatch or an invalid canonical value and bypass validation.
- Independent verifier re-review (2026-10-05): confirmed ASCII ISBN rejection and constructor checks. Added LANGUAGE/YEAR mismatch and invalid-original cases, canonical mismatch and `copy(original=...)` tests; valid `es-ES`/year queries are covered. Added `currentYear` injection and fixed-reference boundary tests, keeping policy `1..next calendar year`.
- Residual LOW finding (2026-10-05): high-level `normalize(YEAR, ...)` and `CatalogSearchQuery` construction can each read `Year.now()` independently. The independent verifier notes a theoretical calendar-boundary transition between those reads could turn a valid next-year result into constructor failure rather than typed validation. Fixed-reference unit tests are deterministic; this rare production boundary race remains documented for follow-up and is not claimed resolved.
- Files: `CatalogSearchNormalization.kt` (ASCII `in '0'..'9'` checks in both ISBN validators + injectable year bound); `CatalogSearchQuery.kt` (`init` re-derives the normalized form via the pure field-specific normalizers and `require`s `value == expected`, so `copy` revalidates); `CatalogSearchNormalizationTest.kt` (full-width ISBN rejection + fixed-reference-year boundary tests); `CatalogModelsTest.kt` (ISBN/TITLE invariant tests + LANGUAGE/YEAR mismatch, invalid original, canonical mismatch, `copy(original=...)`, and valid `es-ES`/`2026` constructors).
- RED (observed, year parameter): focused model/normalization command → `BUILD FAILED` with `No parameter with name 'currentYear' found` (the explicit-parameter call could not yet compile). The additional constructor-invariant tests exercised defensive branches already enforced by production code, so no RED was manufactured for those tests.
- GREEN (observed): same focused command → `BUILD SUCCESSFUL`; **64 tests** (27 models + 37 normalization), 0 failures/errors.
- Full suite: `./gradlew testDebugUnitTest --rerun-tasks --console=plain --stacktrace` → `BUILD SUCCESSFUL`; **206 tests** across 13 classes, 0 failures/errors (baseline 150 + 56 added; CatalogModelsTest 27, CatalogSearchNormalizationTest 37). Independent verifier repeated the suite with the same result.
- `git diff --check` → clean (exit 0).
- Budget: CSS-1c = 181 insertions + 12 deletions = ~193 authored lines (excluding the pre-existing README diff), ≤400.
- Commit: `baeef81` (`fix(catalog): enforce canonical search query invariants`). Independent verification log: `/tmp/opencode/catalog-search-slices/css1c-final-independent.log`.
- RDD status: `immutable_review_transport_unsupported` — no native receipt/approval was created and RDD was not toggled; ordinary local policy unchanged and no native approval is claimed.

### CSS-2 evidence (repository + provider translation, ~369 authored lines)
- Scope decision (parent-recorded, see Progress): one structured `search(CatalogSearchQuery)` signature, no String overload/bridge; minimal `CatalogSearchStateHolder` adaptation constructs `ALL`; the two UI test fakes updated. Selector/validation/strings remain CSS-3.
- Files: `CatalogModels.kt` (`CatalogCapabilities.searchFields: CatalogSearchCapabilities`, default `NONE`); `CatalogOutcome.kt` (`CatalogError.UnsupportedField(field, sourceId)` + `kind() -> PROVIDER`); `CatalogRepository.kt` (`search` on both interfaces now takes `CatalogSearchQuery`; `DefaultCatalogRepository` rejects missing operation then unsupported field with typed errors + request-correlated logging); `GutendexCatalog.kt` (`searchFields = {ALL, LANGUAGE}`; direct provider field guard; `searchQueryString` maps `ALL`→`search`, `LANGUAGE`→`languages` with URL encoding, else throws; `PageContinuation` binds full `CatalogSearchQuery`; `pageToken(query, sourceId, url)` binds field+canonical value+original+source+url); `CatalogSearchStateHolder.kt` (`runSearch` builds `CatalogSearchQuery(ALL, text, Text(normalizeText(text)))` before delegating).
- Tests: `CatalogModelsTest` +3 (capability defaults/independence/no-fields); `CatalogRepositoryTest` +3 (unsupported field, supported field delegates, no-declared-fields) and fake signature updates; `CatalogHttpClientTest` +7 (ALL/LANGUAGE request-path mapping, four-field direct guard, cross-field and cross-original continuation rejection, mapper `searchQueryString`/`pageToken` exactness) plus existing search call sites migrated to `CatalogSearchQuery`; `CatalogSearchStateHolderTest`/`CatalogResolveStateHolderTest` fake signatures updated.
- RED (observed): `./gradlew testDebugUnitTest --tests 'com.example.readingapp.data.catalog.CatalogModelsTest' --tests 'com.example.readingapp.data.catalog.CatalogRepositoryTest' --tests 'com.example.readingapp.data.catalog.CatalogHttpClientTest' --console=plain --stacktrace` → `BUILD FAILED` with `CompilationErrorException`; unresolved `searchFields`, `searchQueryString`, `UnsupportedField`, and `CatalogSearchQuery` vs `String` argument-type mismatches.
- GREEN (observed): same focused command → `BUILD SUCCESSFUL`; **79 tests** (30 models + 11 repository + 38 http), 0 failures/errors.
- Full suite: `./gradlew testDebugUnitTest --rerun-tasks --console=plain --stacktrace` → `BUILD SUCCESSFUL`; **219 tests** across 13 classes, 0 failures/errors (baseline 206 + 13 added).
- Independent verifier repeated the full suite: 219/219 pass; log `/tmp/opencode/catalog-search-slices/css2-independent-unit.log`. No high-severity functional finding; low notes: token identity is source-scoped rather than adapter-instance-scoped, and tests do not yet cover LANGUAGE pagination, concurrent token-map operations, cross-source repository replay, or Unicode/reserved-character encoding. Current behavior still requires the continuation token to be registered in the owning adapter map and rejects changed query semantics.
- Independent verification did not re-observe historical RED or the earlier `git diff --check`; parent subsequently ran `git diff --check` successfully before commit.
- `git diff --check` → clean (exit 0).
- Budget: CSS-2 = 339 insertions + 30 deletions = ~369 authored lines of code/tests (excluding the pre-existing README diff and the tracker-doc evidence), ≤400; single slice, no split required. Commit `efa58cb` (`feat(catalog): route structured search by provider capability`).
- RDD status: after CSS-2 commit, assessment was high/unassessable and exact STATUS again returned `immutable_review_transport_unsupported`, `mutation_outcome: not_started`; no native receipt/approval was created and RDD was not toggled. CSS-2 has independent technical verification but no native receipt; do not claim native approval.
- Current blocker: selector/Discover work (CSS-3) is paused because selectorless native STATUS refuses before START in this runtime; no target binding, START consent envelope, decline invocation, or consumer continuation exists. Preserve user-owned RDD mode and do not synthesize a continuation. Resume only through a supported/native recovery path or an explicit user decision consistent with the RDD contract.

### CSS-3 authorization, scope confirmation, and RDD status (2026-11-02)
- User authorization via Kanban task `t_14eca9f5`: authorized **local CSS-3 implementation, deterministic tests, and local Conventional Commit(s)** in the pre-provisioned worktree `/home/juanma/Escritorio/proyectos_ia/reading-app/.worktrees/css3-structured-search-ux` on branch `css3/structured-search-ux` (base `27c12f2` from `feat/readium-reader-engines`). No push, PR creation, merge, deploy, emulator, or physical-device run.
- Scope boundaries: authorized source surfaces remain those declared in Scope — catalog `data/catalog/*.kt`, `DiscoverScreen.kt`, `CatalogSearchStateHolder.kt`, `values/strings.xml` — plus new files in those same catalog source/test directories. `README.md` (root and this worktree) stays byte-for-byte unchanged, unstaged, and uncommitted. No Engram memory/relationship writes. Relation `rel-d05c10feab166fcc` is out of scope and left untouched; no evidence of direct CSS-3 impact.
- **Kanban technical review is not RDD approval.** The architect's Kanban review/close is a technical gate only and does not constitute native receipt-driven approval.
- Contract verification from @architect: implementation and local commits are allowed before native approval; CSS-3 may be implemented and submitted for Kanban technical review.
- **Native RDD approval: pending.** `gentle-ai review mode status` (read-only, mode not changed) returned exactly: `receipt-driven development: on (decided by default)` / `global: unset` / `clone-local: unset`. RDD stays enabled as-is; no consent envelope, receipt, identity, continuation, or approval was created, synthesized, or claimed.
- Engram context read (read-only) with `mem_current_project` (resolved `reading-app`, source `git_root`), `mem_context`, and `mem_search` for `odd/catalog-structured-search/tasks`. No memory or relationship writes performed.

### Slicing and budget
- `stacked-to-main`; the measured ~491-line CSS-1 change was split once: CSS-1a = 149 authored lines (95 query model + 54 model tests), CSS-1b = 366 authored lines (162 normalizer + 204 normalization tests). A post-commit hardening review added CSS-1c = ~193 authored lines (ISBN ASCII-digit guard + query constructor invariant + injectable year bound with LANGUAGE/YEAR invariant coverage). CSS-1b depends on CSS-1a and CSS-1c depends on both; all slices ≤400 and no behavior/tests were removed. The feature tracker is maintained as its own ODD evidence commit.
- Next task: CSS-3 Discover criteria UX and request state (compact selector and inputs driven by capabilities, preserve display input, validate before submit, cancel/clear stale query state on field change, keep query stable through page loads; UI/state tests and localized strings).
- GPR-5 remains `blocked_external`; prior closed GPR state preserved.

## Limitations / future work
- Gutendex has no semantically correct title-only, author-only, ISBN, publisher, or publication-year filter. Those choices must remain disabled for Gutendex even though they are represented by the provider-neutral domain model.
- Gutendex full-text `search` combines title and author; it cannot be used as a fallback for a selected single-field search.
- Gutendex's author-life-year parameters are not publication-year support.
- GPR-5 real endpoint pagination remains externally blocked from the prior feature and is not reopened here.

Repository locator: `odd/tasks/catalog-structured-search.md`
Project: `reading-app`
Topic: `odd/catalog-structured-search/tasks`

## CSS-3 implementation evidence (2026-11-02)

Scope: compact criteria selector driven by provider capabilities, display input preserved vs canonical value, validation before submit, criteria change cancels in-flight work and clears results/errors/tokens, full structured query retained for pagination/retry, Spanish strings, unsupported fields disabled and reported typed (never fallback to ALL). No provider/dependency/reader changes. CSS-4 remains pending as a separate final-gates task.

TDD: `CatalogSearchCriteriaStateTest` (18 tests) and `CatalogSearchFieldOptions` contract were written first and observed RED against the pre-CSS-3 holder (`Unresolved reference: selectedField/supportedFields/activeQuery/validationError/unsupportedField/catalogSearchFieldOptions`, `compileDebugUnitTestKotlin FAILED`, exit 1).

Verification (actual runs in this worktree):
- `./gradlew testDebugUnitTest` -> BUILD SUCCESSFUL, exit 0 (18/18 CSS-3 tests, 0 failures; whole unit suite green).
- `./gradlew assembleDebug` -> BUILD SUCCESSFUL, exit 0.
- `git diff --check` -> clean (reported in commit handoff).
- No emulator or device run performed; APK is for the user to test physically.

Review status: Kanban technical review requested from @architect. Kanban approval is NOT RDD approval. Native RDD approval remains PENDING; `gentle-ai review mode status` retained unchanged (`receipt-driven development: on (decided by default)`, `global: unset`, `clone-local: unset`). No RDD mode toggle, no fabricated consent/receipt/identity/continuation.
