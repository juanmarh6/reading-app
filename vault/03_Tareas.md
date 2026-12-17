# 03 — Estado y Tareas

> Navegación de la bóveda: [[Arquitectura.canvas]] · [[01_Resumen]] · [[02_Arquitectura]]

## Estado de la rama activa

- **Rama actual**: `feat/bookshelf-home-and-3d-detail` (sobre `main` en `v0.7.0`).
- **Hitos recientes completados en esta rama**:
  - Estanterías editoriales con lomos y modos de organización `MAIN`, `GENRE` y `TYPE` (`app/src/main/java/com/example/readingapp/ui/home/ShelfGrouper.kt`, `HomeScreen.kt`).
  - Inspector 3D interactivo en detalle de libro (`app/src/main/java/com/example/readingapp/ui/detail/InteractiveBook3D.kt`, `BookDetailScreen.kt`).
  - Migración Room `v8 → v9` para almacenar `pageCount`, backfill automático en `MainActivity.kt` y grosor proporcional de lomos (`app/src/main/java/com/example/readingapp/ui/components/SpineAppearance.kt`).
  - Caché persistente de paletas de lomos (`SpinePaletteCache`) y esqueletos de carga.

## Checklist de tareas y próximos pasos

### Integración y verificación
- [ ] Ejecutar suite unitaria completa (`./gradlew test`) y pruebas instrumentadas (`./gradlew connectedDebugAndroidTest`) antes de integrar `feat/bookshelf-home-and-3d-detail` en `main`.
- [ ] Verificar la migración Room `v8 → v9` en pruebas instrumentadas junto a `app/src/androidTest/java/com/example/readingapp/RoomMigrationV6InstrumentedTest.kt`.
- [ ] Al preparar release en `main`, actualizar versión en `app/build.gradle.kts` y publicar APK vía GitHub Releases según `AGENTS.md`.

### Evolución de catálogos y proveedores
- [ ] Evaluar integración de nuevos proveedores sobre el contrato neutral `CatalogAdapter` + `CatalogProviderRegistry` (`app/src/main/java/com/example/readingapp/data/catalog/ProviderRegistry.kt`) sin acoplar URLs a la UI.
- [ ] Revisar los documentos históricos de alcance en `odd/tasks/` (`external-book-catalogs.md`, `catalog-structured-search.md`, `provider-settings.md`, `libgen-provider.md`) para consolidar o archivar tareas ya superadas por la implementación actual.

### Deuda técnica y limitaciones documentadas del motor de lectura
*(Fuente: `README.md` y `docs/reading-engine-decision.md`)*
- [ ] **Motor PDF a medio plazo**: `readium-adapter-pdfium` / `AndroidPdfViewer 2.8.2` no tiene mantenimiento upstream. Evaluar migración a AndroidX PDF cuando sea viable subir `minSdk` (≥ 28), `compileSdk` y versión de Kotlin.
- [ ] **Readium 3.x**: valorar actualización cuando se actualice la toolchain de Kotlin/Gradle/AGP del proyecto (corrige el off-by-one nativo de `PdfNavigatorFragment` y amplía APIs de navegador).
- [ ] **Capacidades pendientes en lector**: búsqueda y anotaciones sobre PDF, zoom a pantalla completa de imágenes embebidas en EPUB y zoom/pan en EPUB de maquetación fija (actualmente limitados por Readium `2.4.3`).

## Cobertura de pruebas actual

- **Unit tests (`app/src/test/java/com/example/readingapp/`)**: 28 archivos cubriendo `BookLogicTest`, `OpenLibraryMetadataTest`, `LocalBookImporterTest`, `ShelfGrouperTest`, `SpineAppearanceTest`, `BookRecommendationEngineTest`, `TeleprompterControllerTest`, `ReaderAnnotationsTest`, `PageTurnGeometryTest` y toda la pila de catálogo (`data/catalog/*Test.kt`, `ui/catalog/*Test.kt`).
- **Instrumented tests (`app/src/androidTest/java/com/example/readingapp/`)**: `EpubBookParserInstrumentedTest`, `RoomMigrationV6InstrumentedTest` y `BookReaderActivityInstrumentedTest`.
