# Reading engine replacement decision

## Decision

Use **Readium Kotlin Toolkit 2.4.3** for EPUB and publication parsing. Render EPUB with `EpubNavigatorFragment`. Render PDF with Readium's `PdfiumDocumentFactory` and its bundled **AndroidPdfViewer 2.8.2 `PDFView`**, while persisting a Readium `Locator` from the PDF view's accurate page callback. Keep the existing Android toolchain and host the native EPUB navigator in a dedicated `FragmentActivity` with a Compose controls overlay.

## Compatibility evidence

| Option | Current project fit | Decision |
|---|---|---|
| Readium 2.4.3 | Its versioned project README lists minSdk 21, compileSdk 33, Kotlin 1.9.24, and Gradle 8.6. ReadingApp uses minSdk 26, compileSdk 35, Kotlin 2.0.21, AGP 8.7.3, and Gradle 8.9. | Compatible without raising the project's toolchain; dependency resolution and Kotlin compilation passed. |
| Readium 3.x | Current releases use newer Kotlin (2.1.20 or 2.3, depending on release) and newer Gradle/AGP requirements than this project. | Do not upgrade the build toolchain for this reader replacement. |
| AndroidX PDF 1.0.0-beta01 | The published artifact is beta; its current AndroidX build configuration requires minSdk 28 and compile SDK 36 (SDK extension 19), and the artifact declares Kotlin stdlib 2.1.20. The project's minSdk is 26, compileSdk 35, and Kotlin 2.0.21. | Not compatible with the current supported device range/build without changing product SDK requirements. |

## Integration shape

- Open each existing app-private book file through Readium `Streamer`; Room identity, import, covers, and metadata remain unchanged.
- Use `EpubNavigatorFragment` for EPUB 2/3, reflowable and fixed-layout publications; use its `Publication.tableOfContents`, `VisualNavigator` controls, and Readium `Locator` for navigation and persistence.
- Use Readium's PDFium document adapter plus the AndroidPdfViewer `PDFView` bundled in `readium-adapter-pdfium` 2.4.3. It delegates multipage layout, pinch zoom, panning, and double-tap zoom to the library rather than rendering and caching page bitmaps in Compose. The app uses AndroidPdfViewer's page callback for exact page state and encodes it as a Readium Locator.
- Host the native navigator in a dedicated `FragmentActivity`; retain the existing app's Compose theme, toolbars, menus, progress, settings, and orientation/keep-awake behavior as a Compose overlay.
- Add a nullable serialized Readium locator to Room, migrate v5→v6, and keep existing scalar progress/page fields. Convert the previous EPUB chapter/offset or PDF page to an approximate initial locator only when no Readium locator exists; save exact navigator locators thereafter.
- Persist Readium EPUB preferences in DataStore, mapped from the existing app settings; keep EPUB typography out of the PDF preference path. Add a simple Room bookmark record keyed by book and serialized locator.

## Trade-offs and limitations

Readium's PDFium adapter is open source, but Readium documents its underlying PdfiumAndroid/AndroidPdfViewer engine as **unmaintained** and notes memory limits for large protected PDFs. Readium 2.4.3's `PdfNavigatorFragment` also has a known PDFium locator off-by-one bug (the upstream fix is in 3.4.0 and requires Kotlin 2.4.20 / Gradle 9.7 / compileSdk 37). To preserve this project's toolchain and correct page restoration, the app uses the adapter's bundled AndroidPdfViewer `PDFView` directly for rendering and stores page callbacks as Readium locators; all gestures/rendering remain library-owned. Replacing it later with AndroidX PDF requires explicitly raising minSdk to at least 28 and meeting the newer compile-SDK requirement.

## Primary sources

- [Readium Kotlin Toolkit 2.4.3 README and minimum requirements](https://github.com/readium/kotlin-toolkit/blob/2.4.3/README.md)
- [Readium 2.4.3 PDFium adapter guide and limitations](https://github.com/readium/kotlin-toolkit/blob/2.4.3/readium/adapters/pdfium/README.md)
- [Readium EPUB navigator preferences, JSON serialization, and Locator restoration](https://github.com/readium/kotlin-toolkit/blob/2.4.3/docs/guides/navigator-preferences.md)
- [Readium 2.4.3 EPUB Navigator API](https://github.com/readium/kotlin-toolkit/blob/2.4.3/readium/navigator/src/main/java/org/readium/r2/navigator/epub/EpubNavigatorFragment.kt)
- [Readium 3.4.0 PDFium locator off-by-one fix and migration notice](https://github.com/readium/kotlin-toolkit/releases/tag/3.4.0)
- [AndroidX PDF release metadata (latest 1.0.0-beta01)](https://dl.google.com/dl/android/maven2/androidx/pdf/pdf-viewer/maven-metadata.xml)
- [AndroidX PDF current build requirements](https://github.com/androidx/androidx/blob/androidx-main/pdf/pdf-viewer/build.gradle)
