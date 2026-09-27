# Reading App

A local-first Android reading MVP. Import books from the system document picker; the library and reading progress are stored on-device.

## Build

Open this directory in Android Studio with Android SDK 35 installed, or run `gradle :app:assembleDebug` with Gradle 8.9 and JDK 17. A Gradle wrapper is not included because no wrapper tooling or cached distribution was present in the initial environment.

## MVP scope

| Area | Current behavior |
|---|---|
| Library | Imported EPUB/PDF files are copied into app-private storage and indexed in Room. |
| PDF | Android `PdfRenderer` displays one page at a time with previous/next controls and a persisted zero-based page locator. |
| EPUB | The app extracts basic DC title/creator metadata, follows the OPF spine when available, and displays extracted cover art when available. Text is shown as scrollable plain text. |
| Preferences | DataStore-backed EPUB font-size control is exposed in the reader. |
| Metadata search | `MetadataProvider` is an integration seam only; no provider, credentials, or network behavior is assumed. |

Readium Kotlin Toolkit was evaluated but is not included: its navigator uses fragment-based integration and the current modules require additional setup. This MVP deliberately avoids claiming standards-complete EPUB rendering. EPUB navigation, CSS/layout fidelity, embedded inline images, annotations, DRM, and robust metadata/cover extraction are out of scope. PDF page position is persisted as an actual page number; the library percentage is derived from it.
