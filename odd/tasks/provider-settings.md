# Provider Settings — Finite Registry, User Preference, Operational Capability

## Objective

Expose a finite catalog-provider registry in the Spanish Ajustes screen, persist one
user-desired toggle per provider in the existing DataStore, and report operational
capability separately from user preference so a remembered preference never implies a
working search source.

## Problem and rationale

The catalog stack already routes a structured search to an adapter by capability
(`CatalogCapabilities`), but the app has no place to declare *which* sources exist and
which of them the user wants. A settings surface that conflates "the user enabled it"
with "the app can query it" would overstate what works: LibGen has no adapter and no
repository routing, so a saved toggle must stay inert.

## Scope and constraints

- Authorized files: `app/src/main/java/com/example/readingapp/BookStore.kt` (preference
  key, flow, setter only), `app/src/main/java/com/example/readingapp/data/catalog/`
  (registry and preference algebra), `app/src/main/java/com/example/readingapp/ui/settings/SettingsScreen.kt`,
  `app/src/main/res/values/strings.xml`, `app/src/test/java/com/example/readingapp/data/catalog/`,
  and this document. Preserve root `README.md` byte-for-byte; never stage it.
- No new dependency, no new module, no reader/UI redesign, no emulator or device.
- No live LibGen, mirror, or file-byte request in this task. Gutendex behavior and its
  transport policy are unchanged; the registry is not wired into `DiscoverScreen`
  routing in this slice.
- Technical artifacts are in English; UI strings stay Spanish, matching the app.
- This document is narrow by design: discovery/resolution/acquisition semantics stay
  owned by `odd/tasks/external-book-catalogs.md`, `odd/tasks/catalog-structured-search.md`
  and `odd/tasks/gutendex-resilience-and-provider-resolution.md`. It must not be read as
  a second catalog architecture.

## Relationship to the catalog ODDs

The authoritative catalog contract for this slice is the completed parent deliverable
`odd/tasks/libgen-catalog-search-metadata.md`, together with the reconciled
`external-book-catalogs.md` and `gutendex-resilience-and-provider-resolution.md`, at
commit `acc3926358a57af8e7ae324a7e832c5aa5513e47` (branch
`reading-app/t_ea8226ff-libgen-catalog-contract-gate-and-odd`). That commit is **not** an
ancestor of this worktree's base `27c12f270a531a6e4f9c01a448676774effe8d4d`; it was read
with `git show` and not cherry-picked, so nothing here restates or amends it.

Division of ownership, to prevent duplication or contradiction:

- Catalog stages (search, metadata/declared availability, external-candidate extraction,
  selected-candidate resolution, acquisition), per-provider host/port/TLS/redirect/SSRF
  policy, request/response bounds, untrusted-metadata handling, logging redaction and
  rights evidence are owned by those documents. This contract references them and adds
  no second policy.
- This document owns only three things: the finite provider descriptor set shown in
  Settings, the persisted per-provider user preference, and the separation between
  registry-derived operational capability and stored user intent.
- Consistent with the catalog clarification: no general prohibition on scraping, mirror
  discovery, provider-link extraction or resolution is expressed or implied here. Those
  remain source-specific mechanisms of a reviewed adapter, gated by that adapter's own
  bounds and by acquisition rights evidence plus the existing confirmation/security
  policy. The Settings surface never becomes the place where those bounds are configured.

## Architecture boundaries (explicit)

- Source capabilities are configured per provider with explicit host/TLS/redirect/
  SSRF/input/response bounds inside that provider's adapter policy. The registry carries
  identity, presentation and operational state only, so Settings never exposes an
  unverified endpoint, host or mirror as a working control.
- This contract imposes no general prohibition on scraping, mirror discovery,
  provider-link extraction or link resolution. Those capabilities remain available to a
  reviewed provider adapter; when present they must arrive with explicit per-provider
  host allow-lists, TLS-only transport, redirect re-validation, SSRF guards, bounded
  inputs and bounded responses, exactly like the existing Gutendex policy.
- Acquisition stays disabled without verifiable per-item rights evidence and the
  existing user-confirmation/security policy. A user toggle is never rights evidence,
  and it is never an authorization to download.
- Operational capability is registry-derived (`ProviderAvailability`), not stored. A
  persisted preference can express intent for a pending provider; resolution of the
  effective set keeps `desired` and `operational` distinct so the pending entry cannot
  cause a request.
- Persisted identities are the finite registry ids. Unknown or malformed stored values
  are dropped, an absent value resolves to registry defaults, and an explicitly empty
  value means "no provider desired".

## Tasks

- [x] PS-1 Add `CatalogSourceId.LIBGEN` plus a finite `CatalogProviderRegistry` with
      descriptor lookup, defaults and operational-capability queries.
- [x] PS-2 Add preference decode/encode normalization: `null` -> defaults, empty ->
      explicit none, trimmed/case-insensitive matching, unknown ids dropped,
      deterministic registry-order encoding.
- [x] PS-3 Add pure per-provider toggle algebra (`CatalogProviderPreferences`) so a
      toggle decision is testable without an Android context.
- [x] PS-4 Persist the desired set in the existing `reader` DataStore through
      `ReaderPreferences` (`catalog_providers` key, flow, setter) while keeping
      defaults when nothing was stored.
- [x] PS-5 Add the Spanish "Proveedores" section in Ajustes: one switch per registry
      provider, operational/pending status text, and a note that pending sources do not
      perform network calls.
- [x] PS-6 Add a narrow injectable DataStore seam to `ReaderPreferences` (an `internal`
  constructor taking `DataStore<Preferences>`; the existing `Context` constructor keeps
  the single `reader` store) and prove the persistence path itself with file-backed JVM
  tests through the production flow and setter.

## Acceptance criteria

- Settings lists exactly the registry providers; adding a provider is a code change in
  the registry, never user-entered input.
- Toggling a provider persists only the user's desired set; Gutendex remains operational
  and selected by default on a fresh install.
- A saved LibGen preference is retained and readable but resolves to an empty
  operational set; no adapter, repository routing or network call exists for it.
- Unknown stored ids never resurrect as configured providers.
- Existing Gutendex search behavior is untouched.
- The preference contract is proven through the production storage path, not only through
  in-memory helpers: with an isolated file-backed `DataStore`, a missing key resolves to
  registry defaults, disabling a provider persists an explicitly empty selection that is
  still empty after the store is reopened, one provider's toggle preserves the other
  provider and unrelated reader keys, a LibGen-only selection survives reopen while
  `operational` stays empty, and unknown/stale stored ids normalize away. Reopening the
  same file requires cancelling and joining the previous store scope first.

## Applicable checks

- `./gradlew testDebugUnitTest`
- `./gradlew assembleDebug`
- `git diff --check`
- `./gradlew connectedDebugAndroidTest` — N/A (no device/runtime boundary in this slice).

## Results (observed)

- `data/catalog/ProviderRegistry.kt` — finite `CatalogProviderRegistry` (Gutendex
  OPERATIONAL/selected by default, LibGen PENDING_INTEGRATION/not default), descriptor
  lookup, `defaults()`, `isOperational()`, `decode()`/`encode()` normalization and a
  `CatalogProviderSelection` separating `desired` from `operational`.
- `data/catalog/ProviderPreferences.kt` — `CatalogProviderPreferences.toggle`, the pure
  per-provider toggle algebra; unknown ids are a no-op.
- `data/catalog/CatalogModels.kt` — `CatalogSourceId.LIBGEN` as a declared, unintegrated id.
- `BookStore.kt` — `ReaderPreferences.catalogProviders` flow and
  `setCatalogProviderEnabled`, persisting the registry-encoded desired set in the existing
  `reader` DataStore (`catalog_providers` key). Defaults are preserved by decoding a
  missing key as registry defaults.
- `ui/settings/SettingsScreen.kt` + `strings.xml` — Spanish "Proveedores" section: one
  switch per registry provider, per-provider operational/pending status line, and a note
  that pending sources perform no network calls and acquisition still needs rights
  evidence plus confirmation.
- `ProviderRegistryTest` (12 tests, prior slice) and `CatalogProviderPreferencesTest`
  (5 tests, this run) cover descriptor/status, defaults, normalization round trip,
  unknown ids, and pending-not-operational behavior.
- `BookStore.kt` (PS-6 correction) — `ReaderPreferences` is constructed from the
  `DataStore<Preferences>` it uses (`internal constructor(dataStore: DataStore<Preferences>)`),
  while the existing `constructor(context: Context) : this(context.preferences)` keeps the
  single `reader` store for production. No key, default or behavior changed; the seam only
  makes the real persistence path reachable from a file-backed JVM test.
- `CatalogProviderPersistenceTest` (6 tests) drives that production flow and setter on an
  isolated `PreferenceDataStoreFactory` file, cancelling and joining the store scope before
  reopening: missing key resolves to registry defaults (Gutendex OPERATIONAL and preferred),
  an explicitly empty selection is still empty after reopen, toggling LibGen preserves
  Gutendex and the unrelated `font_size` key, a LibGen-only selection survives reopen with
  an empty `operational` set and an adapter counter that stays at 0, unknown stored ids are
  dropped, and toggling a non-registry id leaves the persisted selection untouched.

## Results (PS-6 correction, verified)

Observed on branch `feat/provider-settings`, where the persistence test arrives from commit
`45ab9f5` and the seam from `a65bc87`:

- RED before the seam: `./gradlew --offline testDebugUnitTest --tests '*CatalogProviderPersistenceTest*'`
  -> `:app:compileDebugUnitTestKotlin FAILED`, exit 1,
  `CatalogProviderPersistenceTest.kt:62:44 Argument type mismatch: actual type is
  'DataStore<Preferences>', but 'Context' was expected`.
- GREEN with the seam: same focused command -> `BUILD SUCCESSFUL`, exit 0,
  `CatalogProviderPersistenceTest` 6/6.
- `./gradlew --offline testDebugUnitTest` -> `BUILD SUCCESSFUL`, exit 0; 242 tests across
  16 result suites, 0 failures, 0 errors, 0 skipped (236 previous + 6 persistence tests).
- `./gradlew --offline assembleDebug` -> `BUILD SUCCESSFUL`, exit 0.
- `git diff --check` -> exit 0; root `README.md` sha256 unchanged
  (`803d144a4faf1dfc0552919072d8d1efff7614ec907375d45374d5fd95c187a0`), never staged.
- No live LibGen/mirror request, no file-byte access, no new dependency, no emulator,
  no routing change: `DiscoverScreen` and `DefaultCatalogRepository` are untouched.

Verification of the earlier candidate (`522fbe46b261d7802273c5d517f26ba36853e405`):

- Strict TDD: `CatalogProviderPreferencesTest` first observed RED — Gradle
  `:app:compileDebugUnitTestKotlin FAILED` with `Unresolved reference 'CatalogProviderPreferences'`
  (exit 1) — then GREEN after the minimal production object existed.
- `./gradlew testDebugUnitTest` -> BUILD SUCCESSFUL (exit 0); 236 tests across 15 suites,
  0 failures, 0 errors, 0 skipped, including `ProviderRegistryTest` 12/12 and
  `CatalogProviderPreferencesTest` 5/5.
- `./gradlew assembleDebug` -> BUILD SUCCESSFUL (exit 0).
- `git diff --check` -> exit 0.
- `./gradlew connectedDebugAndroidTest` -> N/A (no device/runtime boundary; no emulator).
- Root `README.md` sha256 `803d144a4faf1dfc0552919072d8d1efff7614ec907375d45374d5fd95c187a0`
  before and after; never staged.
- No live LibGen/mirror request, no file-byte access, no new dependency.

Evidence attribution: the Gradle/README results in the `522fbe4` block above were observed
in that candidate (and independently re-run by the architect reviewer, 236 tests, 0
failures, `assembleDebug` exit 0); the PS-6 block was observed on `feat/provider-settings` and is
attributed to commits `45ab9f5` (tests) and `a65bc87` (seam).

## Design caveats

- The DataStore read/write path in `ReaderPreferences` is **not** exempt from testing.
  The earlier claim that `preferencesDataStore` needs an Android `Context` that plain
  `testDebugUnitTest` cannot provide was wrong and is superseded: the cached
  `androidx.datastore:datastore-preferences-core-jvm:1.1.1` artifact is on the unit-test
  runtime classpath and exposes
  `PreferenceDataStoreFactory.create(scope, produceFile: () -> File)` and
  `createWithPath` (verified locally with `javap`), so an isolated file-backed JVM store
  needs no new dependency, no Robolectric and no device. PS-6 closed that gap: the seam is
  in `ReaderPreferences` and `CatalogProviderPersistenceTest` proves defaults, explicit
  empty, per-provider isolation, pending-not-operational and stale-id handling through the
  real flow and setter on a file-backed store, so persistence is no longer covered only by
  `assembleDebug` and inspection.
- `DiscoverScreen` still queries Gutendex directly through the repository it is given;
  the saved preference is not yet consulted for routing. That is deliberate: routing a
  pending source would create the network call this slice forbids, and wiring Gutendex
  selection through the registry is the follow-on integration task.
- Operational capability is a two-value enum today. A future adapter that supports
  discovery but not acquisition should extend `ProviderAvailability` rather than adding
  a second flag that could disagree with the registry.
