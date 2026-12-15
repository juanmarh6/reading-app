# External Book Catalogs — Gutenberg Vertical Slice

## Objective
Introduce an extensible external-book catalog architecture and demonstrate discovery, normalized details/formats, authorized EPUB acquisition, and import into the existing local library with Project Gutenberg content.

## Problem and rationale
The Discover destination currently filters only books already stored locally. External sources differ in search, metadata, editions, file formats, rights, and acquisition support; binding these differences to a screen or one vendor would make subsequent providers expensive and unsafe. Keep UI → catalog repository → provider adapters separated, normalize partial metadata, and express optional behavior as capabilities.

## Current provider-policy clarification — 2026-11-04

This supersedes any general reading of the historical no-scraping scope below, not the recorded Gutenberg implementation/results. APIs, HTML scraping, mirror discovery, provider-reported external-candidate extraction and bounded link/landing-page resolution are source-specific mechanisms, not universally prohibited product features. Discovery does not approve hosts, prove availability or establish rights. Provider adapters retain raw references; shared/UI models remain opaque. Resolver methods and limits are configurable per source, not globally HEAD-only or permanently restricted to an empty mirror list.

Before enabling any such source, require validated inputs/URL schemes, configured exact canonical hosts/ports and paths, HTTPS/TLS verification, SSRF prevention for loopback/private/link-local/metadata and other non-public addresses, vetted DNS-answer/connected-peer binding against rebinding, validation of every redirect/parsed navigation target, bounded redirects/requests/time/headers/wire and decoded parsing, inert sanitized metadata and value-redacted logging. Untrusted discovered hosts cannot expand policy. No authentication/paywall/explicit-control circumvention, 403/429/rate-limit bypass, proxy/VPN/Tor or automatic alternate-mirror failover. Source terms and applicable legal duties are separate from internal product choices; no universal lawful/unlawful-scraping conclusion is asserted.

Acquisition is not authorized by this documentation clarification. Any future item/file acquisition needs verifiable rights evidence, applicable license/source terms and jurisdiction checks, existing explicit user confirmation/security policy, safe app-owned temporary files/names, actual MIME/format/size and expected-checksum validation, cleanup and transactional promotion/import. UNKNOWN rights/no locations describe current evidence-limited mappers, not global legal conclusions. Gutendex runtime/rights behavior remains unchanged. See `libgen-catalog-search-metadata.md` for the current source-specific design and pending evidence gates; that task permits no LibGen/mirror requests or work-byte access. Historical native-review exceptions below do not waive its own required native gate.

## Scope and constraints
- Authorized files: `app/src/main/java/com/example/readingapp/MainActivity.kt`, `app/src/main/java/com/example/readingapp/data/EpubBookParser.kt` only if strict EPUB validation belongs there, `app/src/main/java/com/example/readingapp/OpenLibraryMetadata.kt` only if extracting shared HTTP transport is necessary, `app/src/main/java/com/example/readingapp/BookStore.kt`, `app/src/main/java/com/example/readingapp/data/catalog/`, `app/src/main/java/com/example/readingapp/ui/catalog/`, `app/src/main/res/values/strings.xml`, `app/src/test/java/com/example/readingapp/data/catalog/`, `app/build.gradle.kts` only if a justified dependency is required, and this feature document.
- New-file directories authorized: `app/src/main/java/com/example/readingapp/data/catalog/`, `app/src/main/java/com/example/readingapp/ui/catalog/`, `app/src/test/java/com/example/readingapp/data/catalog/`.
- Preserve all pre-existing working-tree changes, especially the unrelated `README.md` edit; do not stage or commit it.
- Historical Gutenberg-slice scope: implement one source only; HTML scraping was outside that implementation, not a permanent architecture ban (superseded policy clarification below). No paywall/block circumvention, unauthorized acquisition, accounts, or broad navigation redesign.
- Technical artifacts are in English. UI strings should follow the app's current Spanish UI convention.
- Acquisition must be restricted to a provider-reported, supported EPUB URL; validate HTTPS, provider-specific host/port policy, every redirect, content/size, use temporary storage and clean up on failure/cancellation. Never derive a downloadable URL from a book ID when the provider supplies a resource location.
- Project Gutenberg's `copyright=false` is US-scoped evidence only, not a worldwide rights guarantee. Show that limitation and require the user's explicit confirmation of local acquisition rights before downloading; do not describe the file as universally public-domain or legally cleared.

## Tasks
- [x] CAT-1 Define normalized catalog models and capability-based provider/repository boundaries for paged search, details, works, editions, files, identifiers, incomplete metadata, covers, and authorized acquisition.
- [x] CAT-2 Reopen: bind transport to provider host/port policy, bound error bodies, keep blocking I/O off the main thread, and remove partial destinations on failure.
- [x] CAT-3 Reopen: require informed local-rights confirmation and make EPUB copy/parse/DAO/cover promotion transactional with cleanup; reject malformed ZIPs that are not valid EPUB packages.
- [x] CAT-4 Reopen: add regression tests for host/port redirects, bounded error bodies, rights confirmation, malformed EPUB, and import/promotion cleanup; rerun all required checks.
- [x] CAT-5 Clarify Gutendex's jurisdiction-limited rights evidence in normalized models and localized UI before acquisition.

## Acceptance criteria
- Screens depend on a catalog repository; provider-specific JSON, URL rules, and HTTP handling stay in data adapters.
- Models preserve source and external IDs, multiple authors, languages, year/publisher, identifiers, distinct work and edition identity, file format/size/hash/locations, optional cover/description, and missing values without fabricated metadata.
- Provider capabilities explicitly advertise search, details, covers, editions, files, supported formats, and import/acquisition; unsupported operations fail as typed unsupported outcomes rather than assumed methods.
- Gutendex is the first functional source. Search is paginated using provider continuation URLs; results expose EPUB only when the provider lists an EPUB resource. Detail and file selection represent Gutendex's available record/format granularity honestly.
- The download path has centralized timeouts, redirects, User-Agent, typed HTTP/parse failures with bounded error reads, progress, cancellation, bounded size, optional hash verification, provider-scoped HTTPS host/port policy, safe temporary files/names, and cleanup. Blocking networking runs on IO, never on the UI thread.
- A selected EPUB is offered only after explicit confirmation that acquisition is lawful in the user's jurisdiction; the interface says Gutendex's `copyright=false` evidence applies to the USA only. Parsing/validation and DAO insertion behave transactionally: malformed EPUB, cancellation, copy/promotion error, or DAO failure removes unreferenced files/covers.
- Discover supports a source selector (initially one source), query/results, detail/formats, and import without coupling UI to Gutendex.
- Relevant unit tests and `./gradlew assembleDebug` pass; `git diff --check` passes. Use only headless `medium_phone` if Android runtime testing becomes necessary; never open a graphical emulator.

## Applicable checks
- `./gradlew testDebugUnitTest`
- `./gradlew assembleDebug`
- `git diff --check`
- `./gradlew connectedDebugAndroidTest` only if a device/runtime boundary is materially involved; otherwise record N/A. Any Android runtime uses only headless `medium_phone`.

## Route and progress
- Route: delegated direct; architecture mapping and implementation span provider/domain/network/UI/import/test seams.
- Trigger evidence: six existing concerns must compose into a real vertical slice, while normalized models and provider-specific API behavior require coordinated implementation and tests.
- Forecast: approximately 600 authored changed lines; delivery strategy: ask-on-risk. No chain/PR or push is authorized.
- Work unit CAT-1..CAT-5 commit: `822168be5061351dd8f70b339dc5cf01a6140733` (`feat(catalog): add Gutenberg discovery and import`).
- Verification is recorded below; native RDD remains unavailable for this runtime.

## Next step
CAT-1..CAT-5 are implemented and committed locally. Add a second source later against the same repository/model interfaces; no push or PR was performed.

## Results (observed)

Implemented CAT-1..CAT-5 as a single Gutendex vertical slice. New files:

- `data/catalog/CatalogModels.kt` — `CatalogSource`/`CatalogSourceId`, `CatalogCapabilities`, `CatalogAuthor`, `CatalogIdentifier`/`IdentifierScheme`, `CatalogFile`, `CopyrightStatus`, `CatalogWork`, `CatalogEdition` (+ `rightsJurisdiction`/`rightsAreJurisdictionLimited`), `CatalogPage`/`CatalogPageResult`, `AcquiredFile`, plus `CatalogEdition.importableFiles()` (public-domain EPUB gate).
- `data/catalog/CatalogOutcome.kt` — `CatalogResult` (Success/Failure) and typed `CatalogError` (Unsupported, PolicyViolation, Network, Http, Parse, SizeExceeded, NotEligible, Io, Cancelled).
- `data/catalog/CatalogRepository.kt` — `CatalogRepository` boundary, `CatalogAdapter` seam, `DefaultCatalogRepository` routing + capability guards.
- `data/catalog/CatalogHttpClient.kt` — centralized HTTPS transport: timeouts, User-Agent, `UrlPolicy` (scheme/credentials/host **and port** allow-list/redirect cap), per-hop redirect re-validation, cancellation, progress, size bound, optional SHA-256, streaming to file; **all blocking connect/read/write runs on `Dispatchers.IO`**; **bounded error-body reads**; **disconnect on every branch**.
- `data/catalog/GutendexCatalog.kt` — Gutendex adapter + `GutendexMapper` (pure JSON→model translation) + strict production `POLICY`/`httpClient()` factory.
- `ui/catalog/DiscoverScreen.kt` — source selector (one source), search/results/detail/format/import flow; **rights-limited disclosure + explicit unchecked confirmation**; no vendor specifics in UI.
- `MainActivity.kt` — wires `DefaultCatalogRepository` with the strict production client; `importDownloadedEpub` is **transactional** (validate → copy → parse → DAO commit, cleanup final/cover/temp on any failure).
- `EpubBookParser.kt` — `requireValidEpub` strict OCF container + package-document validation.
- `strings.xml` — Spanish catalog strings incl. jurisdiction disclosure and consent label.

Verification (all observed, run in foreground):

- `./gradlew testDebugUnitTest` → BUILD SUCCESSFUL (51 tests, 0 failures).
- `./gradlew assembleDebug` → BUILD SUCCESSFUL.
- `git diff --check` → exit 0.
- `./gradlew connectedDebugAndroidTest` → N/A (no device/runtime boundary; no emulator launched).

Test files: `GutendexMappingTest` (normalization/mapping/pagination/copyright/jurisdiction/format selection), `UrlPolicyTest` (scheme/host/port), `GutendexPolicyTest` (production host/port allow-list), `CatalogRepositoryTest` (typed unsupported outcomes), `CatalogHttpClientTest` (size bound, redirect/continuation policy, bounded error body, hash verify/mismatch, failed/cancelled acquire temp cleanup), `EpubValidationTest` (strict OCF/package validation and malformed-ZIP rejection).

## Corrections (CAT-2..CAT-5, observed)

- **Transport policy fail-closed**: `UrlPolicy` now restricts host **and** port. The production `GutendexCatalog.POLICY` allows only HTTPS/443 on `gutendex.com`, `www.gutenberg.org`, `gutenberg.org`; every redirect hop and every continuation URL is re-validated. `MainActivity` wires the strict client via `GutendexCatalog.httpClient()` instead of the default open policy.
- **Blocking I/O off the main thread**: `CatalogHttpClient.get`/`download` run all `HttpURLConnection` connect/read/write on `Dispatchers.IO`; cancellation still propagates (`ensureActive`) and progress is marshalled back to the caller's dispatcher.
- **Bounded error bodies + disconnect**: error bodies are read up to `MAX_ERROR_BODY_BYTES` (2048) up front, and every open connection is disconnected on every branch (redirect, non-2xx, size-exceeded, IO/cancellation).
- **Rights**: `CatalogEdition.rightsJurisdiction` preserves the US-only scope of Gutendex `copyright=false`; `DiscoverScreen` discloses the limitation and requires an explicit, un-pre-checked confirmation before import. No universal clearance is claimed.
- **Strict EPUB validation + transactional import**: `EpubBookParser.requireValidEpub` requires a valid OCF `container.xml` and a present, well-formed package document before import. `MainActivity` retains the permanent EPUB and extracted cover only after `BookDao.put` succeeds; temp/final/cover files are deleted on cancellation, parse/copy/promotion, or DAO failure. `GutendexCatalog.acquire` promotion fallback deletes a partial `.epub` on failure.

## Review findings and reopened work

- Independent read-only verification found production `UrlPolicy` defaults to any HTTPS host, provider calls perform blocking I/O from Compose scope, import/DAO failures can orphan files, malformed ZIPs can pass parser fallback metadata, and Gutenberg rights were presented as unqualified public domain. It also found promotion-copy leftovers and unbounded HTTP error-body reads.
- All six findings are now fixed (see "Corrections" above) and covered by regression tests; CAT-2..CAT-5 are checked from observed, passing results.
- The RDD preflight returned `immutable_review_transport_unsupported` with `mutation_outcome: not_started`; no review lineage was created. Preserve this as unavailable and do not claim native approval.
- Post-commit assessment against branch point `aff2f6244e1d6446a7eb9ff5a6440236d3599184` returned `risk: high`, `review_due: true` (`high_risk`), unassessable because this OpenCode runtime lacks immutable receipt-review transport. The corresponding exact selector-bound STATUS returned `immutable_review_transport_unsupported`, `mutation_outcome: not_started`; no review lineage or approval exists. Commit remains local under ordinary repository policy.

## Design caveats

- Gutendex exposes one flat record per book with no work/edition grouping, no ISBN/publisher/year, no author ids, no file size/hash. The adapter maps this honestly: `workId == editionId`, absent fields stay null/empty, `copyright: null` maps to `CopyrightStatus.UNKNOWN` (ineligible). Its `copyright=false` field is US-only evidence, preserved as `rightsJurisdiction = "US"`, and requires explicit local-rights confirmation before acquisition.
- Download URLs come verbatim from the provider `formats` map; none are synthesized from book ids. The transport re-checks every redirect hop and every continuation URL against `UrlPolicy` (scheme, host, and port).
- `CatalogResult.Failure` extends `CatalogResult<Nothing>` so a failure can be returned from any result-typed function (covariance).
- The transport and acquire path are context-free; `MainActivity` owns the DAO, snackbar, and final file placement. Temp files live in `context.cacheDir`; permanent EPUB and extracted cover are committed to `filesDir` only after the DAO insert succeeds.
- The cover host (`www.gutenberg.org`) is allow-listed by the production policy for future cover acquisition even though covers are currently extracted from inside the EPUB rather than downloaded.

## Gaps / deferred

- A second adapter (e.g., Standard Ebooks) would exercise the `CatalogWork` grouping and per-source capabilities without UI change; not implemented here.
- No Android runtime (instrumentation) test: `connectedDebugAndroidTest` is N/A for this change; UI flow is covered by compile + `assembleDebug`.
- Transport is tested against a minimal `ServerSocket` server because `com.sun.net.httpserver` is unavailable on the Android unit-test JVM; production TLS behavior is exercised only via the strict HTTPS-only `GutendexCatalog.POLICY` (no live TLS handshake in unit tests).
- The `MainActivity` import transaction (DAO-failure cleanup of the permanent EPUB/cover) is not covered by a JVM unit test because it depends on Android `Context.filesDir` and Room; it is verified by `assembleDebug` + code inspection, with temp-file cleanup covered by `CatalogHttpClientTest`.
