# 01 — Resumen del Proyecto (`ReadingApp`)

> Navegación de la bóveda: [[Arquitectura.canvas]] · [[02_Arquitectura]] · [[03_Tareas]]

## Qué es

**ReadingApp** es una aplicación Android **local-first** de biblioteca y lectura de libros en **EPUB (2/3)** y **PDF**, escrita en **Kotlin** con **Jetpack Compose (Material 3)**. Los archivos importados o descargados se copian al almacenamiento privado de la app (`filesDir`); los metadatos, el progreso de lectura, los marcadores y los resaltados permanecen en el dispositivo.

## Ficha técnica real

| Aspecto | Valor verificado en el repositorio |
|---|---|
| Módulo Gradle | Monomódulo `:app` (`settings.gradle.kts`, `app/build.gradle.kts`) |
| Versión actual | `0.7.0` (`versionCode = 700`) |
| SDK / Toolchain | `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, JDK 17 |
| UI | Jetpack Compose BOM `2024.12.01`, Material 3, `ActivityResultContracts.OpenDocument` |
| Motor de lectura | Readium Kotlin Toolkit `2.4.3` (`EpubNavigatorFragment` + `readium-adapter-pdfium` / AndroidPdfViewer `2.8.2`) |
| Persistencia | Room `2.6.1` (`reading.db`, esquema v9) + DataStore Preferences `1.1.1` (`reader`) |
| Tamaño del código | 57 archivos Kotlin en `main`, 28 suites en `test`, 3 en `androidTest` |

## Funcionalidades implementadas

- **Inicio con estanterías editoriales (`HomeScreen`)**: modos `MAIN`, `GENRE` y `TYPE` (`ShelfGrouper`), vista de lomos con grosor proporcional a páginas y paletas extraídas (`SpineAppearance`), o vista de portadas.
- **Biblioteca local (`CatalogScreen`)**: exploración en cuadrícula/lista, búsqueda local, filtros y caché LRU de portadas (`CoverBitmapCache`).
- **Detalle e inspección 3D (`BookDetailScreen` + `InteractiveBook3D`)**: libro 3D interactivo, estado de lectura, guardado, valoración de usuario (`userRating`) y reintento de metadatos.
- **Lector dedicado (`BookReaderActivity`)**:
  - EPUB con `EpubNavigatorFragment`, TOC, búsqueda en publicación, tema/tipografía, paso de página (`PageTurnOverlayView`), teleprompter (`TeleprompterController`) y anotaciones (marcadores + resaltados en `AnnotationSheets`).
  - PDF con `PDFView` (scroll multipágina, zoom/pan, modo noche/horizontal) guardando posición en formato Readium `Locator`.
- **Recomendaciones híbridas (`data/recommendations/`)**: motor offline sobre libros no leídos/guardados (`LocalBookRecommender`) y motor online contra OpenLibrary (`ExternalRecommendationEngine`) con resolución directa a descargas (`RecommendationCatalogResolver`).
- **Descubrimiento y descargas (`DiscoverScreen` + `data/catalog/`)**: búsqueda estructurada, descarga persistente en `ViewModel` (`CatalogDownloadManager`) e importación transaccional con adaptador `LibgenCatalog` (activación bajo aceptación explícita de aviso legal).
- **Ajustes (`SettingsScreen`)**: tema global, alto contraste, reducción de movimiento, tipografía base y registro de proveedores (`CatalogProviderRegistry`).

## Rutas clave de referencia

- `README.md` — Comandos de compilación/test y limitaciones conocidas del motor.
- `docs/reading-engine-decision.md` — ADR sobre Readium `2.4.3`, Pdfium y descarte de AndroidX PDF / Readium 3.x.
- `app/build.gradle.kts` — Dependencias y configuración de SDK/versión.
- `app/src/main/java/com/example/readingapp/MainActivity.kt` — Punto de entrada, navegación principal y `AppCatalogViewModel`.
- `app/src/main/java/com/example/readingapp/BookStore.kt` — Base de datos Room v9, `BookDao`, `ReaderPreferences` y lógica de dominio base.
- `AGENTS.md` — Reglas operativas del proyecto (entrega de APKs vía GitHub Releases).
