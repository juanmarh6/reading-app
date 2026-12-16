package com.example.readingapp.ui.catalog

import com.example.readingapp.Book
import com.example.readingapp.data.catalog.AcquiredFile
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class CatalogDownloadStatus { DOWNLOADING, COMPLETED, FAILED }

data class CatalogDownloadTask(
    val key: String,
    val sourceId: CatalogSourceId,
    val workId: String,
    val editionId: String,
    val title: String,
    val status: CatalogDownloadStatus,
    val progress: Float? = null,
    val importedBook: Book? = null,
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
    private val _tasks = MutableStateFlow<Map<String, CatalogDownloadTask>>(emptyMap())
    val tasks: StateFlow<Map<String, CatalogDownloadTask>> = _tasks.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun start(edition: CatalogEdition, location: CatalogLocation) {
        val key = editionKey(edition.sourceId, edition.workId, edition.id)
        val existing = _tasks.value[key]
        if (existing?.status == CatalogDownloadStatus.DOWNLOADING && activeJobs[key]?.isActive == true) {
            return
        }

        val initialTask = CatalogDownloadTask(
            key = key,
            sourceId = edition.sourceId,
            workId = edition.workId,
            editionId = edition.id,
            title = edition.title,
            status = CatalogDownloadStatus.DOWNLOADING,
            progress = 0f,
        )
        _tasks.update { it + (key to initialTask) }

        val job = scope.launch {
            try {
                val result = repository.acquire(edition.sourceId, location) { received, total ->
                    val fraction = if (total != null && total > 0L) {
                        (received.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    } else null
                    _tasks.update { current ->
                        val prev = current[key] ?: return@update current
                        if (prev.status != CatalogDownloadStatus.DOWNLOADING) return@update current
                        current + (key to prev.copy(progress = fraction))
                    }
                }
                when (result) {
                    is CatalogResult.Success -> {
                        val saved = onImport(result.value, edition)
                        _tasks.update { current ->
                            val prev = current[key] ?: initialTask
                            if (saved != null) {
                                current + (key to prev.copy(
                                    status = CatalogDownloadStatus.COMPLETED,
                                    progress = 1f,
                                    importedBook = saved,
                                ))
                            } else {
                                current + (key to prev.copy(
                                    status = CatalogDownloadStatus.FAILED,
                                    progress = null,
                                ))
                            }
                        }
                    }
                    is CatalogResult.Failure -> {
                        _tasks.update { current ->
                            val prev = current[key] ?: initialTask
                            current + (key to prev.copy(
                                status = CatalogDownloadStatus.FAILED,
                                progress = null,
                            ))
                        }
                    }
                }
            } catch (c: CancellationException) {
                _tasks.update { it - key }
                throw c
            } catch (_: Exception) {
                _tasks.update { current ->
                    val prev = current[key] ?: initialTask
                    current + (key to prev.copy(
                        status = CatalogDownloadStatus.FAILED,
                        progress = null,
                    ))
                }
            } finally {
                activeJobs.remove(key)
            }
        }
        activeJobs[key] = job
    }

    fun cancel(key: String) {
        activeJobs.remove(key)?.cancel()
        _tasks.update { it - key }
    }

    fun cancel(edition: CatalogEdition) {
        cancel(editionKey(edition.sourceId, edition.workId, edition.id))
    }

    fun taskFor(edition: CatalogEdition): CatalogDownloadTask? =
        _tasks.value[editionKey(edition.sourceId, edition.workId, edition.id)]

    fun taskFor(work: CatalogWork): CatalogDownloadTask? =
        _tasks.value.values.firstOrNull { it.sourceId == work.sourceId && it.workId == work.id }

    companion object {
        fun editionKey(sourceId: CatalogSourceId, workId: String, editionId: String): String =
            "${sourceId.value}\u0000$workId\u0000$editionId"
    }
}
