# ReadingApp

A local-first Android book library and reader. Imported EPUB/PDF files are copied to app-private storage; book data and reading position remain on device.

## Build and test

Requires JDK 17 and Android SDK 35. Use the checked-in Gradle wrapper:

```shell
./gradlew assembleDebug
./gradlew test
./gradlew connectedDebugAndroidTest -Pandroid.injected.device.serial=emulator-5554
```

## Reader engines

| Format | Engine and behavior |
|---|---|
| EPUB 2/3 | Readium Kotlin Toolkit 2.4.3 `EpubNavigatorFragment` renders publication structure, reflowable/fixed-layout content, images, links, TOC, paginated navigation, and continuous scroll. |
| PDF | Readium Streamer/Pdfium parses the publication; the PDF view uses its bundled AndroidPdfViewer 2.8.2 `PDFView` for multi-page scroll, fit-width, pinch/pan, double-tap zoom, and page callbacks. |
| Position | Room stores a serialized Readium Locator plus legacy scalar progress/page fields. Migration v5→v6 preserves existing books and allows approximate legacy-position restoration. |
| Preferences | DataStore reader settings map into Readium EPUB preferences; PDF-specific typography settings are not applied. |

See [docs/reading-engine-decision.md](docs/reading-engine-decision.md) for version compatibility, the AndroidX PDF comparison, and the PDFium locator workaround rationale.

## Limitations

- Readium's PDFium/AndroidPdfViewer engine is open source but upstream is unmaintained; very large protected PDFs may exceed device memory. AndroidX PDF is not used because its current requirements would raise the app's minSdk/compileSdk beyond this checkpoint.
- Readium LCP DRM is not enabled because the required licensed `liblcp` is not included.
- PDF typography controls do not apply; the PDF's embedded page appearance is preserved.
- PDF search/annotations are not enabled by the PDFium view; EPUB publication search and TOC navigation are supported by Readium.
