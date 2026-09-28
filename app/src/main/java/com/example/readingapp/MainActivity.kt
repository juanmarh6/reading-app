package com.example.readingapp

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.readingapp.data.EpubBookParser
import com.example.readingapp.R
import com.example.readingapp.CatalogScreen
import com.example.readingapp.ui.detail.BookDetailScreen
import com.example.readingapp.ui.detail.MetadataUiState
import com.example.readingapp.ui.home.HomeScreen
import com.example.readingapp.ReaderScreen
import com.example.readingapp.ui.settings.SettingsScreen
import com.example.readingapp.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReadingApp() }
    }
}

@Composable
private fun ReadingApp() {
    val context = LocalContext.current
    val preferences = remember { ReaderPreferences(context) }
    val theme by preferences.appTheme.collectAsState(initial = "system")
    val highContrast by preferences.highContrast.collectAsState(initial = false)
    AppTheme(theme, highContrast) { AppRoot() }
}

private enum class Destination { HOME, LIBRARY, DISCOVER, SETTINGS }

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val dao = remember { ReadingDatabase.get(context).books() }
    val books by dao.observeAll().collectAsState(initial = emptyList())
    val preferences = remember { ReaderPreferences(context) }
    val hideFinished by preferences.hideFinished.collectAsState(initial = false)
    val reduceMotion by preferences.reduceMotion.collectAsState(initial = false)
    val service = remember(context) { OpenLibraryMetadata(context) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val metadataStates = remember { mutableStateMapOf<String, MetadataUiState>() }
    val metadataJobs = remember { mutableMapOf<String, kotlinx.coroutines.Job>() }
    var selected by remember { mutableStateOf<Book?>(null) }
    var reading by remember { mutableStateOf(false) }
    var destination by rememberSaveable { mutableStateOf(Destination.HOME) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val imported = runCatching { withContext(Dispatchers.IO) { importBook(context, uri) } }
                .getOrElse { snackbar.showSnackbar(context.getString(R.string.add_book_error)); return@launch }
            dao.put(imported)
            snackbar.showSnackbar(context.getString(R.string.import_started))
            enrichMetadata(imported, service, dao, metadataStates, metadataJobs, scope)
        }
    }
    val current = selected?.let { saved -> books.firstOrNull { it.id == saved.id } ?: saved }
    BackHandler(reading || selected != null || destination != Destination.HOME) {
        when { reading -> reading = false; selected != null -> selected = null; else -> destination = Destination.HOME }
    }
    if (current != null && reading) {
        ReaderScreen(current, onBack = { reading = false }, onPage = { page, count -> scope.launch {
            dao.updatePage(current.id, page)
            dao.updateProgress(current.id, if (count <= 1) 0f else page.toFloat() / (count - 1))
        } }, onEpubPosition = { chapter, offset, count ->
            epubPosition(chapter, offset, count)?.let { position ->
                scope.launch { dao.updateEpubPosition(current.id, position.chapterIndex, position.itemFraction, position.progress, count) }
            }
        })
        return
    }
    if (current != null) {
        BookDetailScreen(current, metadataStates[current.id] ?: MetadataUiState.UNAVAILABLE,
            onBack = { selected = null }, onOpen = { reading = true; scope.launch { dao.markOpened(current.id, System.currentTimeMillis()) } },
            onSaved = { scope.launch { dao.setSaved(current.id, it) } },
            onFinished = { scope.launch { dao.updateProgress(current.id, if (it) 1f else 0f) } },
            onRetryMetadata = { enrichMetadata(current, service, dao, metadataStates, metadataJobs, scope) })
        return
    }
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
        NavigationBar {
            listOf(Destination.HOME to Icons.Filled.Home, Destination.LIBRARY to null,
                Destination.DISCOVER to Icons.Filled.Search, Destination.SETTINGS to Icons.Filled.Settings).forEach { (route, icon) ->
                val label = stringResource(when (route) {
                    Destination.HOME -> R.string.nav_home; Destination.LIBRARY -> R.string.nav_library
                    Destination.DISCOVER -> R.string.nav_discover; Destination.SETTINGS -> R.string.nav_settings
                })
                NavigationBarItem(destination == route, { destination = route }, icon = { if (route == Destination.LIBRARY) Icon(painterResource(R.drawable.ic_library), label) else Icon(icon!!, label) },
                    label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
    }, floatingActionButton = {
        FloatingActionButton(onClick = { picker.launch(arrayOf("application/epub+zip", "application/pdf")) }) {
            Icon(Icons.Filled.Add, stringResource(R.string.add_books))
        }
    }) { padding ->
        AnimatedContent(destination, transitionSpec = {
            if (reduceMotion) EnterTransition.None togetherWith ExitTransition.None else fadeIn() togetherWith fadeOut()
        }, label = stringResource(R.string.navigation_transition)) { route ->
            when (route) {
                Destination.HOME -> HomeScreen(books.filterNot { hideFinished && readingStatus(it) == ReadingStatus.FINISHED },
                    onSelect = { selected = it }, onImport = { picker.launch(arrayOf("application/epub+zip", "application/pdf")) },
                    onSettings = { destination = Destination.SETTINGS }, reduceMotion = reduceMotion, modifier = Modifier.padding(padding))
                Destination.LIBRARY -> CatalogScreen(books, { selected = it }, false, Modifier.padding(padding))
                Destination.DISCOVER -> CatalogScreen(books, { selected = it }, true, Modifier.padding(padding))
                Destination.SETTINGS -> SettingsScreen(onBack = { destination = Destination.HOME }, modifier = Modifier.padding(padding))
            }
        }
    }
}

private fun enrichMetadata(book: Book, service: OpenLibraryMetadata, dao: BookDao,
                           states: MutableMap<String, MetadataUiState>, jobs: MutableMap<String, kotlinx.coroutines.Job>,
                           scope: kotlinx.coroutines.CoroutineScope) {
    jobs.remove(book.id)?.cancel()
    states[book.id] = MetadataUiState.PENDING
    jobs[book.id] = scope.launch {
        try {
            val metadata = service.enrich(book)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (metadata == null) { states[book.id] = MetadataUiState.UNAVAILABLE; return@launch }
            val cover = service.cacheCover(metadata.coverUrl, book.id)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val merged = mergeMetadata(BookMetadata(book.title, book.author, book.isbn, book.coverPath), metadata)
            dao.enrich(book.id, merged.title ?: book.title, merged.author ?: book.author, merged.isbn,
                metadata.publisher, metadata.description, metadata.year, if (book.coverPath == null) cover else null)
            states[book.id] = MetadataUiState.AVAILABLE
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { states[book.id] = MetadataUiState.UNAVAILABLE }
    }
}

private fun importBook(context: Context, uri: Uri): Book {
    val name = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
    }.orEmpty()
    val extension = name.substringAfterLast('.', "").lowercase()
    val mime = context.contentResolver.getType(uri)?.lowercase()
    val format = when {
        extension == "pdf" || mime == "application/pdf" -> "pdf"
        extension == "epub" || mime == "application/epub+zip" || mime == "application/zip" -> "epub"
        else -> throw IllegalArgumentException(context.getString(R.string.add_book_error))
    }
    val file = File(context.filesDir, "${UUID.randomUUID()}.$format")
    context.contentResolver.openInputStream(uri).use { input -> requireNotNull(input).use { source -> file.outputStream().use(source::copyTo) } }
    val fallbackTitle = name.substringBeforeLast('.', name)
    val metadata = if (format == "epub") runCatching { EpubBookParser.metadata(file) }.getOrNull() else null
    return Book(file.nameWithoutExtension, metadata?.title?.takeIf(String::isNotBlank) ?: fallbackTitle,
        metadata?.author?.takeIf(String::isNotBlank).orEmpty(), file.absolutePath, format, metadata?.coverPath, isbn = metadata?.isbn)
}
