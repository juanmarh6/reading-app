# 02 — Arquitectura y Flujos de Datos

> Navegación de la bóveda: [[Arquitectura.canvas]] · [[01_Resumen]] · [[03_Tareas]]

El mapa visual interactivo de todas las capas y conexiones está en [[Arquitectura.canvas]].

## Capas principales

### 1. Entrada y Orquestación
- `app/src/main/java/com/example/readingapp/MainActivity.kt`:
  - `MainActivity` y `AppRoot`: configuran `AppTheme`, el `Scaffold` con 4 destinos (`HOME`, `LIBRARY`, `DISCOVER`, `SETTINGS`), overlays animados (`BookDetailScreen`, `RecommendedBookDownloadScreen`), barra global de descargas (`GlobalDownloadStatusBar`), selector SAF (`OpenDocument`) y lanzamiento de `BookReaderActivity`.
  - `AppCatalogViewModel`: sobrevive a rotaciones y cambios de pestaña; centraliza `LazyCatalogRepository` (carga diferida para arranque instantáneo en `Home`), `CatalogSearchStateHolder`, `CatalogDownloadManager`, `RecommendationStateHolder` y `SharedFlow<CatalogImportEvent>`.

### 2. Presentación (Compose) y Lector Nativo
- **Inicio y estanterías**: `app/src/main/java/com/example/readingapp/ui/home/HomeScreen.kt`, `ShelfGrouper.kt`, `ui/components/BookshelfComponents.kt`, `SpineAppearance.kt`.
- **Biblioteca**: `app/src/main/java/com/example/readingapp/ui/components/LibraryComponents.kt` (`CatalogScreen`) y `CoverCache.kt` (`CoverBitmapCache`).
- **Detalle 3D**: `app/src/main/java/com/example/readingapp/ui/detail/BookDetailScreen.kt` e `InteractiveBook3D.kt`.
- **Descubrir y descargas**: `app/src/main/java/com/example/readingapp/ui/catalog/DiscoverScreen.kt`, `RecommendedBookDownloadScreen.kt`, `DownloadStatusUi.kt`, `LibgenDisclaimerDialog.kt`.
- **Ajustes y tema**: `app/src/main/java/com/example/readingapp/ui/settings/SettingsScreen.kt` y `ui/theme/AppTheme.kt`.
- **Lector (`FragmentActivity` dedicada)**: `app/src/main/java/com/example/readingapp/ui/reader/BookReaderActivity.kt`, apoyada por `ReaderOverlay.kt`, `AnnotationSheets.kt`, `ReaderAnnotations.kt`, `TeleprompterController.kt`, `TeleprompterOverlay.kt` y `PageTurnOverlayView.kt`.

### 3. Dominio, Estado y Motores
- **Importación local y parsers**: `app/src/main/java/com/example/readingapp/data/LocalBookImporter.kt`, `EpubBookParser.kt`, `PdfCoverExtractor.kt`. Validan formato EPUB/PDF, copian a `filesDir`, extraen portada/metadatos y calculan o estiman `pageCount`.
- **Recomendaciones**: `app/src/main/java/com/example/readingapp/data/recommendations/` (`RecommendationStateHolder`, `ReaderTasteProfileBuilder`, `LocalBookRecommender`, `ExternalRecommendationEngine`, `RecommendationCatalogResolver`, `SubjectNormalizer`).
- **Estado de catálogo**: `app/src/main/java/com/example/readingapp/ui/catalog/CatalogSearchStateHolder.kt`, `CatalogResolveStateHolder.kt`, `CatalogDownloadManager.kt`.
- **Metadatos y reglas de libro**: `app/src/main/java/com/example/readingapp/OpenLibraryMetadata.kt` y helpers en `BookStore.kt` (`mergeMetadata`, `chooseCatalogCandidate`, `isbnForms`, `readingStatus`, `readiumProgress`).

### 4. Datos Externos y Red
- **Catálogos externos**: `app/src/main/java/com/example/readingapp/data/catalog/`.
  - `CatalogRepository` y `CatalogAdapter` (`CatalogRepository.kt`) separan la UI de cada proveedor en 4 etapas: *Discovery* (`search`), *Resolution* (`resolveWork`), *Acquisition* (`acquire`) e *Import* (delegado al llamador).
  - `CatalogProviderRegistry` (`ProviderRegistry.kt`) declara la lista finita de fuentes y separa la preferencia del usuario (`desired`) de la disponibilidad operativa (`operational`).
  - `LibgenCatalog` (`LibgenCatalog.kt`, `LibgenHtmlParser.kt`, `LibgenMetadataMapper.kt`, `CatalogHttpClient.kt`, `OpenLibraryCatalogEnricher.kt`, `CatalogCoverDiskCache.kt`) implementa búsqueda HTML, enriquecimiento y descarga en 2 pasos hacia `cacheDir`.
- **OpenLibrary**: `OpenLibraryMetadata.kt` (enriquecimiento por ISBN/título/obra/autor y portadas) y `data/recommendations/OpenLibraryRecommendationClient.kt` (candidatos por autor y materia).

### 5. Persistencia Local y Cachés
- **Room v9 (`reading.db`)**: definido en `app/src/main/java/com/example/readingapp/BookStore.kt` (`ReadingDatabase` + `BookDao`) con 4 entidades: `books`, `reader_bookmarks`, `reader_highlights` y `dismissed_recommendations`, más migraciones explícitas `v1 → v9`.
- **DataStore (`reader`)**: `ReaderPreferences` en `BookStore.kt` expone preferencias de app, estantería, proveedores, aceptación de LibGen y un `Flow<ReaderSettingsSnapshot>` consolidado para el lector.
- **Disco y RAM**: libros y portadas persistentes en `context.filesDir`, temporales y caché de portadas de catálogo en `context.cacheDir/catalog_covers`, bitmaps en `CoverBitmapCache` (LRU RAM) y paletas de lomos en `SpinePaletteCache` (SharedPreferences + LRU).

## Flujos de datos clave

1. **Importación local**: Picker SAF (`MainActivity`) → `LocalBookImporter.import()` valida/copia a `filesDir` y extrae metadatos/portada/páginas → `BookDao.put()` → `enrichMetadata()` en segundo plano vía `OpenLibraryMetadata` → `BookDao.enrich()`.
2. **Descubrir y descargar**: `DiscoverScreen` / `RecommendedBookDownloadScreen` → `CatalogDownloadManager` → `DefaultCatalogRepository` → `LibgenCatalog.acquire()` (archivo temporal en `cacheDir`) → `importDownloadedBook()` valida y copia a `filesDir` + `BookDao.put()` (limpieza transaccional si falla) → emite `CatalogImportEvent.Imported`.
3. **Lectura**: `AppRoot.openReader()` abre `BookReaderActivity` con `EXTRA_BOOK_ID` → lee `Book` de `BookDao` y `ReaderSettingsSnapshot` de `ReaderPreferences` → abre el archivo en Readium `Streamer` (`EpubNavigatorFragment` o `PDFView`) → persiste `readiumLocatorJson`, `progress`, `currentPage`, marcadores y resaltados en Room.
4. **Recomendaciones**: `RecommendationStateHolder` combina `Flow`s de `BookDao` (`books`, conteos de marcadores/resaltados y descartados) → recalcula `LocalBookRecommender` al instante (offline) y dispara `ExternalRecommendationEngine` (OpenLibrary) cuando cambia la huella del perfil de gusto; al pulsar una recomendación externa, `RecommendationCatalogResolver` busca ediciones descargables en `CatalogRepository`.
5. **Backfill de páginas y lomos**: al abrir `AppRoot`, se precalienta `SpinePaletteCache` y se completa en segundo plano `pageCount` para libros antiguos mediante `PdfCoverExtractor` o `EpubBookParser.estimatePageCount`, actualizando Room (`dao.updatePageCount`).
