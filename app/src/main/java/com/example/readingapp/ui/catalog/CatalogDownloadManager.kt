package com.example.readingapp.ui.catalog

import com.example.readingapp.Book
import com.example.readingapp.data.catalog.AcquiredFile
import com.example.readingapp.data.catalog.CatalogDebug
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogErrorKind
import com.example.readingapp.data.catalog.CatalogFormats
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWork
import com.example.readingapp.data.catalog.NetworkFailure
import com.example.readingapp.data.catalog.kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class CatalogDownloadStatus { DOWNLOADING, COMPLETED, FAILED }

enum class CatalogDownloadPhase { CONNECTING, DOWNLOADING, IMPORTING, COMPLETED, FAILED }

data class CatalogDownloadTask(
    val key: String,
    val sourceId: CatalogSourceId,
    val workId: String,
    val editionId: String,
    val title: String,
    val formatLabel: String = "EPUB",
    val status: CatalogDownloadStatus,
    val phase: CatalogDownloadPhase = CatalogDownloadPhase.CONNECTING,
    val progress: Float? = null,
    val bytesReceived: Long = 0L,
    val totalBytes: Long? = null,
    val importedBook: Book? = null,
    val errorKind: CatalogErrorKind? = null,
    val errorDetail: String? = null,
    val bannerDismissed: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Owns catalog file downloads in a lifecycle-surviving [CoroutineScope] (e.g. ViewModel scope)
 * so navigating away from a book's detail screen, switching tabs, opening the reader, or
 * rotating the device never cancels an in-progress download.
 */
class CatalogDownloadManager(
    private val repository: CatalogRepository,
    private val scope: CoroutineScope,
    private val onImport: suspend (AcquiredFile, CatalogEdition) -> Book?,
) {
    private data class RequestSpec(val edition: CatalogEdition, val location: CatalogLocation)

    private val _tasks = MutableStateFlow<Map<String, CatalogDownloadTask>>(emptyMap())
    val tasks: StateFlow<Map<String, CatalogDownloadTask>> = _tasks.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val specs = ConcurrentHashMap<String, RequestSpec>()

    fun start(edition: CatalogEdition, location: CatalogLocation) {
        val key = editionKey(edition.sourceId, edition.workId, edition.id)
        val existing = _tasks.value[key]
        if (existing?.status == CatalogDownloadStatus.DOWNLOADING && activeJobs[key]?.isActive == true) {
            return
        }

        specs[key] = RequestSpec(edition, location)
        val formatLabel = resolveFormatLabel(edition, location)
        val initialTask = CatalogDownloadTask(
            key = key,
            sourceId = edition.sourceId,
            workId = edition.workId,
            editionId = edition.id,
            title = edition.title,
            formatLabel = formatLabel,
            status = CatalogDownloadStatus.DOWNLOADING,
            phase = CatalogDownloadPhase.CONNECTING,
            progress = null,
            bytesReceived = 0L,
            totalBytes = location.sizeBytes,
            bannerDismissed = false,
            updatedAtMs = System.currentTimeMillis(),
        )
        _tasks.update { it + (key to initialTask) }

        val job = scope.launch {
            try {
                val result = repository.acquire(edition.sourceId, location) { received, total ->
                    val knownTotal = total?.takeIf { it > 0L } ?: location.sizeBytes?.takeIf { it > 0L }
                    val fraction = if (knownTotal != null && received > 0L) {
                        (received.toFloat() / knownTotal.toFloat()).coerceIn(0f, 1f)
                    } else null
                    val phase = if (received > 0L) CatalogDownloadPhase.DOWNLOADING else CatalogDownloadPhase.CONNECTING
                    _tasks.update { current ->
                        val prev = current[key] ?: return@update current
                        if (prev.status != CatalogDownloadStatus.DOWNLOADING) return@update current
                        current + (key to prev.copy(
                            phase = phase,
                            progress = fraction,
                            bytesReceived = received,
                            totalBytes = knownTotal,
                            updatedAtMs = System.currentTimeMillis(),
                        ))
                    }
                }
                when (result) {
                    is CatalogResult.Success -> {
                        _tasks.update { current ->
                            val prev = current[key] ?: initialTask
                            current + (key to prev.copy(
                                phase = CatalogDownloadPhase.IMPORTING,
                                progress = null,
                                bytesReceived = result.value.bytes,
                                totalBytes = result.value.bytes,
                                updatedAtMs = System.currentTimeMillis(),
                            ))
                        }
                        val saved = onImport(result.value, edition)
                        _tasks.update { current ->
                            val prev = current[key] ?: initialTask
                            if (saved != null) {
                                current + (key to prev.copy(
                                    status = CatalogDownloadStatus.COMPLETED,
                                    phase = CatalogDownloadPhase.COMPLETED,
                                    progress = 1f,
                                    importedBook = saved,
                                    bannerDismissed = false,
                                    updatedAtMs = System.currentTimeMillis(),
                                ))
                            } else {
                                current + (key to prev.copy(
                                    status = CatalogDownloadStatus.FAILED,
                                    phase = CatalogDownloadPhase.FAILED,
                                    progress = null,
                                    errorKind = CatalogErrorKind.PARSE,
                                    errorDetail = "No se pudo importar el archivo descargado a la biblioteca",
                                    bannerDismissed = false,
                                    updatedAtMs = System.currentTimeMillis(),
                                ))
                            }
                        }
                    }
                    is CatalogResult.Failure -> {
                        val failureKind = result.error.kind()
                        val failureDetail = describeDownloadError(result.error)
                        _tasks.update { current ->
                            val prev = current[key] ?: initialTask
                            current + (key to prev.copy(
                                status = CatalogDownloadStatus.FAILED,
                                phase = CatalogDownloadPhase.FAILED,
                                progress = null,
                                errorKind = failureKind,
                                errorDetail = failureDetail,
                                bannerDismissed = false,
                                updatedAtMs = System.currentTimeMillis(),
                            ))
                        }
                    }
                }
            } catch (c: CancellationException) {
                _tasks.update { it - key }
                throw c
            } catch (e: Exception) {
                val safeMsg = e.message?.let { CatalogDebug.sanitizeMessage(it) }?.takeIf(String::isNotBlank)?.take(90)
                _tasks.update { current ->
                    val prev = current[key] ?: initialTask
                    current + (key to prev.copy(
                        status = CatalogDownloadStatus.FAILED,
                        phase = CatalogDownloadPhase.FAILED,
                        progress = null,
                        errorKind = CatalogErrorKind.UNKNOWN,
                        errorDetail = safeMsg ?: e::class.java.simpleName,
                        bannerDismissed = false,
                        updatedAtMs = System.currentTimeMillis(),
                    ))
                }
            } finally {
                activeJobs.remove(key)
            }
        }
        activeJobs[key] = job
    }

    fun retry(key: String) {
        val spec = specs[key] ?: return
        start(spec.edition, spec.location)
    }

    fun cancel(key: String) {
        activeJobs.remove(key)?.cancel()
        _tasks.update { it - key }
    }

    fun cancel(edition: CatalogEdition) {
        cancel(editionKey(edition.sourceId, edition.workId, edition.id))
    }

    /** Hides a completed or failed task from the floating status pill without forgetting it. */
    fun dismissBanner(key: String) {
        _tasks.update { current ->
            val prev = current[key] ?: return@update current
            if (prev.status == CatalogDownloadStatus.DOWNLOADING) current
            else current + (key to prev.copy(bannerDismissed = true))
        }
    }

    /** Removes all completed and failed tasks from the download tray. */
    fun clearFinished() {
        _tasks.update { current ->
            current.filterValues { it.status == CatalogDownloadStatus.DOWNLOADING }
        }
    }

    fun taskFor(edition: CatalogEdition): CatalogDownloadTask? =
        _tasks.value[editionKey(edition.sourceId, edition.workId, edition.id)]

    fun taskFor(work: CatalogWork): CatalogDownloadTask? =
        _tasks.value.values.firstOrNull { it.sourceId == work.sourceId && it.workId == work.id }

    private fun resolveFormatLabel(edition: CatalogEdition, location: CatalogLocation): String {
        val file = edition.files.firstOrNull { f -> f.locations.any { it.id == location.id } }
        return when (file?.mediaType) {
            CatalogFormats.PDF -> "PDF"
            CatalogFormats.EPUB -> "EPUB"
            else -> location.displayLabel?.substringBefore('·')?.trim()?.uppercase(Locale.ROOT)?.ifBlank { "EPUB" } ?: "EPUB"
        }
    }

    companion object {
        fun editionKey(sourceId: CatalogSourceId, workId: String, editionId: String): String =
            "${sourceId.value}\u0000$workId\u0000$editionId"

        /** Human-readable compact byte formatting (e.g. "420 KB", "2,4 MB"). */
        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.getDefault(), "%.0f KB", kb)
            val mb = kb / 1024.0
            return String.format(Locale.getDefault(), "%.1f MB", mb)
        }

        /** Produces a concise, sanitized cause string so the user sees why a download failed. */
        internal fun describeDownloadError(error: CatalogError): String? = when (error) {
            is CatalogError.Http -> when (error.status) {
                503 -> "HTTP 503 (servidor saturado o sin conexiones libres)"
                429 -> "HTTP 429 (límite de peticiones alcanzado)"
                404 -> "HTTP 404 (archivo no encontrado en el servidor)"
                else -> "HTTP ${error.status}"
            }
            is CatalogError.Network -> {
                val msg = CatalogDebug.sanitizeMessage(error.message).take(90)
                when {
                    error.failure == NetworkFailure.TIMEOUT ->
                        if (msg.isNotBlank()) "Timeout: $msg" else "El servidor tardó demasiado en responder"
                    error.failure == NetworkFailure.REDIRECT ->
                        if (msg.isNotBlank()) "Redirección inválida: $msg" else "Demasiadas redirecciones"
                    msg.contains("unable to resolve host", ignoreCase = true) ||
                        msg.contains("nodename", ignoreCase = true) ||
                        msg.contains("name or service not known", ignoreCase = true) ->
                        "DNS no resuelto ($msg)"
                    msg.contains("connection reset", ignoreCase = true) ||
                        msg.contains("handshake", ignoreCase = true) ||
                        msg.contains("ssl", ignoreCase = true) ->
                        "Conexión cortada por el servidor o la red ($msg)"
                    msg.isNotBlank() -> msg
                    else -> null
                }
            }
            is CatalogError.PolicyViolation ->
                "Host no permitido: ${CatalogDebug.sanitizeUrl(error.url).take(80)}"
            is CatalogError.Parse ->
                CatalogDebug.sanitizeMessage(error.message).takeIf(String::isNotBlank)?.take(90)
            is CatalogError.SizeExceeded ->
                "Supera el límite máximo (${formatBytes(error.limitBytes)})"
            is CatalogError.Io ->
                "Error de almacenamiento: ${CatalogDebug.sanitizeMessage(error.message).take(70)}"
            is CatalogError.NotEligible ->
                CatalogDebug.sanitizeMessage(error.reason).takeIf(String::isNotBlank)?.take(90)
            is CatalogError.UnresolvedLocation ->
                "Enlace de descarga caducado; vuelve a abrir la ficha"
            is CatalogError.Unsupported ->
                "El proveedor no admite esta operación"
            else -> null
        }
    }
}
