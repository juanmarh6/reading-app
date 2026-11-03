# LibGen Provider Slice — Fixture-Backed Metadata Mapping

## Objective
Add Library Genesis (LibGen) as an **additional** external catalog source behind the existing provider-neutral catalog boundary, starting with a pure, fixture-backed structured-metadata and declared-availability mapper. Gutendex and all existing catalog behavior remain unchanged.

## Problem and rationale
The catalog domain already separates discovery, resolution, acquisition, and import, and routes structured search by declared provider capability. Adding a second source therefore must not touch shared models, transport policy, or the Discover contract. LibGen differs from Gutendex in ways that cannot be assumed: its community record shape is flat and string-heavy, format availability is declared per record (`extension`), file sizes are human-readable strings, rights are not reported at all, and community mirrors are numerous. A narrow, pure mapping slice lets the project validate normalization and availability semantics without claiming an unverified endpoint, host, mirror, resolver, or rights position.

## User-approved decisions (recorded before code edits)
- LibGen is an **additional** provider. Gutendex and existing provider behavior are retained; nothing is replaced.
- A new **source-specific** ODD document (this file) is created. The existing `odd/tasks/external-book-catalogs.md` and global constraints are **not** modified.
- The narrow exception granted by the user covers **reviewed catalog search/metadata interfaces only**. It does not extend to any other catalog, reader, storage, or app-wide behavior.
- The first LibGen slice is **fixture-backed structured metadata and declared availability**. No live transport, no runtime adapter, no resolver, no download.
- **Acquisition stays disabled** until per-item rights evidence is verifiable. This slice therefore never offers an importable file or location.
- No global policy changes. No block/anti-bot circumvention. No file-byte access or download.
- If acceptance required an unverified endpoint contract, the work would stop at that blocker without guessing; the fixture-backed ODD/parser work is completed first.

## Stage separation (must not be collapsed)

1. **Structured search (LibGen)** — *UNVERIFIED / NOT IMPLEMENTED in this slice.*
   No query parameter name, query encoding, result-envelope wrapper, pagination scheme, or "fields" projection is verified for LibGen. The mapper therefore declares **no supported search field** (`CatalogSearchCapabilities.NONE`). Every structured query representation (`ALL`, `TITLE`, `AUTHOR`, `ISBN`, `LANGUAGE`, `YEAR`) must be refused as unsupported/unverified — never silently rewritten to combined `ALL` semantics. A positive wire mapping is deliberately absent rather than invented.

2. **Metadata and declared availability (LibGen)** — *IMPLEMENTED in this slice.*
   A pure mapper translates one record of an **assumed** flat community shape into normalized `CatalogWork`/`CatalogEdition` values and a `LibgenAvailability` snapshot. It preserves missing values as empty/null, never fabricates metadata, normalizes date/language/hash/extension only where the value is unambiguous, and reports the provider-declared format and raw declared size. It exposes **no** filename, mirror URL, cover URL, or downloadable location. Descriptive strings (`title`, `author`, `publisher`, `size`) are **untrusted provider text**: they are passed through as reported, are not sanitized, and are never interpreted as a location or acquisition reference.

3. **Link resolution (LibGen)** — *EXCLUDED.*
   Resolver pages, `mirror`/`mirrors`/`coverurl`/`filename` fields, and any redirect chain are out of scope. Those provider link fields are never read by the mapper, so no normalized model carries a location or acquisition reference derived from them. No mirror auto-discovery, no host allow-list is authored here.

4. **Acquisition (LibGen)** — *EXCLUDED / DISABLED.*
   No network call, no file bytes, no temporary file, no import. Because rights are not reported by the representative record shape, the mapper always produces `CopyrightStatus.UNKNOWN` with no jurisdiction claim; consequently `importableFiles()` and `importableLocations()` are empty by construction, and `files` carry no `CatalogLocation`.

## Verified vs. unverified
- **Verified in this slice:** fixture-driven mapping behavior, asserted by unit tests; normalized models are the existing shared types; the representative fixtures load from test resources; numeric identity parsing is exact (integral, in `Long` range, no `Double` intermediate), proven by RED→GREEN regression tests.
- **NOT verified (explicitly unverified):** live endpoint URL, mirror host set, HTTP method/status behavior, wire schema version, envelope/pagination wrapper, query parameter names/encoding, field projection, rate limits, anti-bot responses, resolver URL templates, redirect behavior, real per-item rights evidence, and representative-vs-live equivalence of the fixtures.

## Fixture provenance (explicitly unverified)

The fixtures are **synthetic and representative**. Their external provenance is **NOT established**:

- **No external community project, source document, version, or commit was pinned.** This slice ran offline under a no-live-network constraint, and the repository contains no prior record of a LibGen wire/schema document. The field vocabulary below was therefore chosen as an **assumption** based on field names commonly used by community LibGen tooling; it must not be cited as a documented or observed shape.
- **Envelope assumption:** a page is a top-level JSON array of flat record objects; a single record is one flat JSON object. No wrapper key, pagination envelope, or status field is assumed.
- **Assumed key/type table** (types as the mapper tolerates them, not as any document states):

  | Key | Assumed JSON type | Mapper behavior |
  | --- | --- | --- |
  | `id` | string of digits, or integral number | required; exact positive integral within `Long` range, else `MalformedIdException` |
  | `title` | string | required for display; blank → `""` |
  | `author` | string | single author preserved as reported (no separator split) |
  | `publisher` | string | optional; blank/absent → null |
  | `year` | string or number | optional; retained as text |
  | `language` | string | optional; only ISO/BCP-47 codes normalized, names left unknown |
  | `pages` | string | not mapped (no model field; count semantics unverified) |
  | `size` | string | optional; retained verbatim (unit convention unverified) |
  | `extension` | string | optional; lowercased; media type only for unambiguous extensions |
  | `md5` | string | optional; retained only when it is 32 lowercase hex chars |
  | `mirror`, `mirrors`, `coverurl`, `filename` | string / array | never read |

- **Status:** UNVERIFIED provenance. A future live slice must pin an identifiable source (project + version/commit) and reconcile this table against it before any transport work; any field that cannot be substantiated must be dropped or marked unsupported rather than guessed.

## Required controls before any future live work (gate)
Any later slice that adds live LibGen search, metadata, resolution, or acquisition must, in a separate reviewed change:
- Pin and document an identifiable community source (project, version/commit) for the wire schema and query contract, and reconcile every fixture key/type against it.
- Verify and document the actual endpoint, wire schema, and query contract against a maintained source before coding.
- Allow-list HTTPS hosts (port 443 only) explicitly — no mirror auto-discovery, no downloads from unlisted hosts — and re-validate **every redirect hop**.
- Apply centralized connect/read timeouts, bounded response sizes, bounded error-body reads, and log redaction of queries/URLs/identifiers.
- Validate response content type/shape and fail closed on malformed envelopes (no fabricated empty success, no placeholder ids).
- Require **verifiable per-item rights evidence** before enabling acquisition; keep `CopyrightStatus.UNKNOWN` non-importable until then, and disclose any jurisdiction scope.
- Re-use the existing catalog transport policy and rights confirmation; do not relax shared models or global constraints.
- Record a fresh live-endpoint verification gate in its own ODD task with observed evidence.

## Scope and constraints
- Authorized new/changed files: `odd/tasks/libgen-provider.md` (this document), `app/src/main/java/com/example/readingapp/data/catalog/LibgenMetadataMapper.kt`, `app/src/test/java/com/example/readingapp/data/catalog/LibgenMetadataMapperTest.kt`, and `app/src/test/resources/catalog/libgen/*.json`.
- No changes to `CatalogModels.kt`, `CatalogRepository.kt`, `CatalogHttpClient.kt`, `GutendexCatalog.kt`, `DiscoverScreen.kt`, `MainActivity.kt`, `strings.xml`, `app/build.gradle.kts`, `odd/tasks/external-book-catalogs.md`, `README.md`, or any global constraint.
- No new dependency. `org.json` is already available to unit tests.
- No `CatalogAdapter` implementation and no no-op runtime adapter placeholder are introduced; the mapper is a pure library object only.
- No merge, push, PR, deploy, emulator, or device use. Local Conventional Commit(s) only; `README.md` is excluded even if modified.
- Technical artifacts in English.

## Tasks
- [x] LGP-1 Record user-approved decisions, stage separation, unverified facts, and the future live-verification gate in this source-specific ODD (before code edits).
- [x] LGP-2 RED: add representative fixture files and `LibgenMetadataMapperTest`; observe a genuine failing run.
- [x] LGP-3 GREEN: implement pure `LibgenMetadataMapper` (identity/metadata normalization + `LibgenAvailability`) until the focused suite passes.
- [x] LGP-4 Cover missing/malformed optional and required fields, malformed page elements, unsupported query representations, and absence of link/location leakage.
- [x] LGP-5 Run `./gradlew testDebugUnitTest`, `./gradlew assembleDebug`, `git diff --check`; record exact output/exit codes; commit scoped local change(s).
- [x] LGP-6 (review correction 1) RED→GREEN exact numeric identity: regression tests for `9007199254740993`, `9223372036854775808`, `-9223372036854775809`, `1.0000000000000000001`, `1e19` on both work and edition paths; parsing now converts exactly (no `Double` intermediate) and rejects non-integral/out-of-range values.
- [x] LGP-7 (review correction 2) Replace the unsupported provenance claim with an explicit unverified-provenance section (envelope, key/type table, gate item), without inventing a source.
- [x] LGP-8 (review correction 3) Narrow the URL-free claim to the actual guarantee (link/filename fields never read; no `CatalogLocation`; descriptive strings are untrusted passthrough) and pin it with tests.

## Acceptance criteria
- A pure, test-covered mapper maps a representative LibGen book record to `CatalogWork`/`CatalogEdition` using only existing shared models.
- Identity is required and typed: a missing/non-integral/non-positive/non-numeric/out-of-range `id` fails the parse; no placeholder `"0"` id is fabricated; numeric identities are preserved exactly beyond double precision (2^53+1) and above `Long.MAX_VALUE` are rejected rather than saturated.
- Metadata normalization is honest: blank/missing values stay null/empty; numeric-looking years become strings; ISO language codes normalize while unverified language *names* are not guessed; the author field is preserved as reported rather than heuristically split; malformed hashes are dropped.
- Provider-declared availability is exposed without acquiring anything: normalized media type for recognized extensions, raw declared size retained, unrecognized/absent extension reported as such, and `supportedByApp` true only for EPUB.
- Rights are `UNKNOWN` with no jurisdiction, files carry no `CatalogLocation`, and `importableFiles()`/`importableLocations()` are empty for every mapped edition.
- No normalized model carries a URL, mirror, cover link, or filename from the provider link fields (`mirror`, `mirrors`, `coverurl`, `filename`), which are never read; descriptive strings are untrusted provider text passed through unsanitized and are never treated as locations. `edition.coverId` is always null and every file's `locations` is empty.
- No supported structured search field is declared; all six query representations are unsupported/unverified and never mapped to `ALL`.
- No live network call, endpoint string, resolver, or adapter placeholder exists in this change.
- `./gradlew testDebugUnitTest`, `./gradlew assembleDebug`, and `git diff --check` pass; exact evidence recorded below.

## Applicable checks
- `./gradlew testDebugUnitTest` (with `ANDROID_HOME=/home/juanma/Android/Sdk`; this worktree has no `local.properties`).
- `./gradlew assembleDebug`
- `git diff --check`
- `./gradlew connectedDebugAndroidTest` → **N/A** (no device/runtime boundary; no emulator launched).

## Route and progress
- Route: delegated direct (Kanban task `t_2eacab43`, worktree `.worktrees/libgen-provider-slice`, branch `feat/libgen-provider-slice`, base `27c12f270a531a6e4f9c01a448676774effe8d4d`).
- Strict TDD (RED → GREEN → REFACTOR) on the mapper; focused `--tests` runs for RED/GREEN, then the full unit suite.
- Baseline observed before edits: 219 unit tests, 0 failures; `git status` clean; `README.md` SHA-256 `803d144a4faf1dfc0552919072d8d1efff7614ec907375d45374d5fd95c187a0`.
- Project-scoped Engram read used project `reading-app` (resolved from the worktree's git root); context was read-only and returned no LibGen-specific memories. Native RDD remains separate and unavailable in this runtime; no native approval is claimed.

## Evidence (observed)
Environment for every Gradle run: `ANDROID_HOME=/home/juanma/Android/Sdk` (worktree has no `local.properties`).

1. **Baseline before edits** (worktree at `27c12f270a531a6e4f9c01a448676774effe8d4d`): `./gradlew testDebugUnitTest` → `BUILD SUCCESSFUL`, 219 tests, 0 failures; `git status --porcelain` empty; `README.md` SHA-256 `803d144a4faf1dfc0552919072d8d1efff7614ec907375d45374d5fd95c187a0` (never modified by this change).
2. **RED (initial slice)**: `./gradlew testDebugUnitTest --tests 'com.example.readingapp.data.catalog.LibgenMetadataMapperTest'` → `BUILD FAILED`, exit code 1, `:app:compileDebugUnitTestKotlin` failed with unresolved reference `LibgenMetadataMapper` (the test compiled against a mapper that did not exist yet).
3. **GREEN focused (initial slice)**: same `--tests` command → `BUILD SUCCESSFUL`, exit code 0; JUnit report `tests="11" skipped="0" failures="0" errors="0"`.
4. **Full unit suite (initial slice)**: `./gradlew testDebugUnitTest` → `BUILD SUCCESSFUL`, exit code 0; 14 result suites with 230 tests, 0 skipped, 0 failures, 0 errors (219 baseline + 11 LibGen).
5. **RED (review correction 1, exact numeric identity)**: with the mapper unchanged, the three new regression tests were added and run → `BUILD FAILED`, exit code 1, `15 tests completed, 3 failed`:
   - `numericIdentitiesArePreservedExactlyBeyondDoublePrecision`: `org.junit.ComparisonFailure: expected:<900719925474099[3]> but was:<900719925474099[2]>`
   - `editionIdentityUsesTheSameExactNumericParsing`: same comparison failure on the edition/work identity path
   - `overflowingAndNonIntegralNumericIdentitiesFailClosed`: `AssertionError: record should fail closed: {"id":9223372036854775808,...}: expected MalformedIdException to be thrown, but nothing was thrown`
6. **GREEN focused (review correction 1)**: after replacing the `Double` intermediate with exact `BigDecimal`/`BigInteger` integral-and-range parsing → `BUILD SUCCESSFUL`, exit code 0, `15 tests` in the LibGen suite, 0 failures.
   - Re-observed during rework verification: temporarily restoring the pre-fix mapper (commit `87b317b`) and running the same focused suite reproduced the RED above exactly — `BUILD FAILED`, exit 1, `15 tests completed, 3 failed` (`numericIdentitiesArePreservedExactlyBeyondDoublePrecision`, `overflowingAndNonIntegralNumericIdentitiesFailClosed`, `editionIdentityUsesTheSameExactNumericParsing`); restoring the fixed mapper returned `BUILD SUCCESSFUL`, exit 0.
7. **Full unit suite (final)**: `./gradlew --offline testDebugUnitTest --rerun-tasks` → `BUILD SUCCESSFUL`, exit code 0; 234 tests, 0 skipped, 0 failures, 0 errors (219 baseline + 15 LibGen).
8. **Assembly**: `./gradlew assembleDebug` → `BUILD SUCCESSFUL`, exit code 0 (`:app:assembleDebug`).
9. **Whitespace gate**: `git diff --check` → no output, exit code 0.
10. **Not run**: `connectedDebugAndroidTest` — N/A, no device/emulator, no instrumentation.

TDD honesty note: the initial slice produced a genuine RED (compile failure above). Most edge-case tests of that slice were added after the mapper existed and passed on their first run; they are characterization coverage over the behavior specified here, not independently RED-watched cycles. Review corrections 1 added a genuine assertion-level RED→GREEN cycle (items 5–6). The URL-boundary tests added for correction 3 also passed on first run: they pin the **narrowed** contract, which the implementation already satisfied; they are characterization, not retroactive RED. No test result above is inferred — all are from executed Gradle runs.

## Limitations / deferred
- **Fixture provenance is unverified.** No external community project, document, version, or commit is pinned; the key/type table above is an assumption. Live work must pin and reconcile a source first.
- Live LibGen endpoint, wire schema, pagination, and query support remain unverified; structured search is therefore not implemented in this slice.
- No resolver, mirror policy, or rights evidence exists, so acquisition cannot be enabled for LibGen yet.
- Descriptive metadata is untrusted provider text and is not sanitized; only link/filename fields are ignored and no location is ever produced.
- Language *names* (for example `English`) are currently treated as unknown rather than reverse-mapped, because no authoritative name-to-code convention is verified.
- The author field is not split on separators; separators and their meaning are unverified.
- Declared sizes are retained verbatim instead of converted to bytes, because the unit convention (`Mb` = 10^6 vs 2^20) is unverified.
- `pages` is not mapped: no shared model field exists and its count semantics are unverified.
