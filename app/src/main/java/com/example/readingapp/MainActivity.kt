package com.example.readingapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Html
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import android.os.ParcelFileDescriptor
import java.util.UUID
import java.util.zip.ZipFile
import java.util.zip.ZipEntry

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { MaterialTheme { LibraryScreen() } } }
}

@Composable private fun LibraryScreen() {
    val context = LocalContext.current
    val dao = remember { ReadingDatabase.get(context).books() }
    val books by dao.observeAll().collectAsState(initial = emptyList())
    var selected by remember { mutableStateOf<Book?>(null) }
    var reading by remember { mutableStateOf(false) }
    LaunchedEffect(books) {
        selected = selected?.let { current -> books.firstOrNull { it.id == current.id } ?: current }
    }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { importBook(context, uri) } }.onSuccess { dao.put(it) }
        }
    }
    if (selected != null && reading) {
        ReaderScreen(selected!!, onBack = { reading = false }, onPage = { page, count -> scope.launch { dao.updatePage(selected!!.id, page); dao.updateProgress(selected!!.id, if (count <= 1) 0f else page.toFloat() / (count - 1)) } }, onProgress = { progress -> scope.launch { dao.updateProgress(selected!!.id, progress) } })
    } else if (selected != null) {
        BookDetailScreen(selected!!, onBack = { selected = null }, onOpen = { reading = true })
    } else Scaffold(floatingActionButton = { FloatingActionButton(onClick = { picker.launch(arrayOf("application/epub+zip", "application/pdf")) }) { Text("+") } }) { padding ->
        Column(Modifier.padding(padding).padding(20.dp)) {
            Text("My library", style = MaterialTheme.typography.headlineMedium)
            Text("Your books stay on this device.", Modifier.padding(bottom = 12.dp))
            if (books.isEmpty()) Text("Import an EPUB or PDF to get started.")
            LazyColumn { items(books) { book ->
                ListItem(headlineContent = { Text(book.title) }, supportingContent = { Text("${book.author} · ${book.format.uppercase()} · ${(book.progress * 100).toInt()}%") }, modifier = Modifier.clickable { selected = book })
                LinearProgressIndicator(progress = { book.progress }, modifier = Modifier.fillMaxWidth())
            } }
        }
    }
}

private fun importBook(context: Context, uri: Uri): Book {
    val name = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
    } ?: "Untitled book"
    val ext = name.substringAfterLast('.', "").lowercase()
    require(ext == "pdf" || ext == "epub") { "Only PDF and EPUB files are supported." }
    val destination = File(context.filesDir, "${UUID.randomUUID()}.$ext")
    context.contentResolver.openInputStream(uri).use { input -> requireNotNull(input).use { it.copyTo(destination.outputStream()) } }
    val epub = if (ext == "epub") EpubContent.read(destination) else null
    return Book(destination.nameWithoutExtension, epub?.title ?: name.substringBeforeLast('.'), epub?.author ?: "Unknown author", destination.absolutePath, ext, epub?.coverPath)
}

@Composable private fun BookDetailScreen(book: Book, onBack: () -> Unit, onOpen: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("‹ Library", Modifier.clickable(onClick = onBack).padding(vertical = 8.dp))
        val cover = remember(book.coverPath) { book.coverPath?.let { BitmapFactory.decodeFile(it) } }
        if (cover != null) Image(cover.asImageBitmap(), contentDescription = "Cover of ${book.title}", modifier = Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Fit)
        else Box(Modifier.fillMaxWidth().weight(1f).background(Color.LightGray), contentAlignment = androidx.compose.ui.Alignment.Center) { Text("${book.format.uppercase()}\nNo cover", textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        Text(book.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
        Text(book.author)
        Text("${(book.progress * 100).toInt()}% complete", Modifier.padding(vertical = 12.dp))
        LinearProgressIndicator(progress = { book.progress }, modifier = Modifier.fillMaxWidth())
        Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) { Text("Open reader") }
    }
}

private data class EpubContent(val title: String, val author: String, val text: String, val coverPath: String?) {
    companion object {
        fun read(file: File): EpubContent = ZipFile(file).use { zip ->
            val opfEntry = zip.entries().asSequence().firstOrNull { it.name.endsWith(".opf") }
            val opf = opfEntry?.let { zip.getInputStream(it).bufferedReader().readText() }.orEmpty()
            val title = Regex("<dc:title[^>]*>(.*?)</dc:title>", RegexOption.IGNORE_CASE).find(opf)?.groupValues?.get(1)?.let(::plainText) ?: file.nameWithoutExtension
            val author = Regex("<dc:creator[^>]*>(.*?)</dc:creator>", RegexOption.IGNORE_CASE).find(opf)?.groupValues?.get(1)?.let(::plainText) ?: "Unknown author"
            val base = opfEntry?.name?.substringBeforeLast('/', "")?.plus("/").orEmpty()
            val manifest = Regex("<item\\b([^>]*)/?>", RegexOption.IGNORE_CASE).findAll(opf).associate { match ->
                val attrs = match.groupValues[1]
                val id = Regex("id=[\"']([^\"']+)").find(attrs)?.groupValues?.get(1).orEmpty()
                id to (Regex("href=[\"']([^\"']+)").find(attrs)?.groupValues?.get(1).orEmpty() to Regex("media-type=[\"']([^\"']+)").find(attrs)?.groupValues?.get(1).orEmpty())
            }
            val spine = Regex("<itemref\\b[^>]*idref=[\"']([^\"']+)", RegexOption.IGNORE_CASE).findAll(opf).mapNotNull { manifest[it.groupValues[1]]?.first }.toList()
            val chapterEntries = spine.mapNotNull { path -> zip.getEntry(base + path.removePrefix("./")) }
            val fallback = zip.entries().asSequence().filter { it.name.endsWith(".html") || it.name.endsWith(".xhtml") }.toList()
            val chapters = (chapterEntries.ifEmpty { fallback }).map { zip.getInputStream(it).bufferedReader().readText() }
            val coverHref = manifest.values.firstOrNull { (_, media) -> media.startsWith("image/") }?.first
            val coverEntry = coverHref?.let { zip.getEntry(base + it.removePrefix("./")) }
            val coverPath = coverEntry?.let { entry -> extractCover(zip, entry, file) }
            EpubContent(title, author, chapters.joinToString("\n\n") { plainText(it) }, coverPath)
        }
        private fun extractCover(zip: ZipFile, entry: ZipEntry, book: File): String? = runCatching {
            val coverFile = File(book.parentFile, "${book.nameWithoutExtension}-cover.${entry.name.substringAfterLast('.', "jpg")}")
            zip.getInputStream(entry).use { input -> coverFile.outputStream().use(input::copyTo) }
            coverFile.absolutePath
        }.getOrNull()
        private fun plainText(value: String) = Html.fromHtml(value, Html.FROM_HTML_MODE_COMPACT).toString().trim()
    }
}

@Composable private fun ReaderScreen(book: Book, onBack: () -> Unit, onPage: (Int, Int) -> Unit, onProgress: (Float) -> Unit) {
    val context = LocalContext.current
    val preferences = remember { ReaderPreferences(context) }
    val fontSize by preferences.fontSize.collectAsState(initial = 18f)
    val scope = rememberCoroutineScope()
    var page by remember(book.id) { mutableIntStateOf(book.currentPage) }
    var pageCount by remember(book.id) { mutableIntStateOf(1) }
    var pdfBitmap by remember(book.id) { mutableStateOf<Bitmap?>(null) }
    var epubText by remember(book.id) { mutableStateOf("") }
    LaunchedEffect(book.id) {
        if (book.format == "epub") epubText = withContext(Dispatchers.IO) { EpubContent.read(File(book.filePath)).text }
    }
    LaunchedEffect(book.id, page) {
        if (book.format == "pdf") runCatching {
            withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(File(book.filePath), ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor -> PdfRenderer(descriptor).use { renderer ->
                    val count = renderer.pageCount.coerceAtLeast(1)
                    val validPage = page.coerceIn(0, count - 1)
                    val bitmap = renderer.openPage(validPage).use { pdfPage ->
                        Bitmap.createBitmap(pdfPage.width, pdfPage.height, Bitmap.Config.ARGB_8888).also {
                            pdfPage.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                    Triple(count, validPage, bitmap)
                } }
            }
        }.onSuccess { (count, validPage, bitmap) ->
            pageCount = count
            pdfBitmap = bitmap
            if (page != validPage) {
                page = validPage
                onPage(validPage, count)
            }
        }
    }
    val epubScroll = rememberScrollState()
    LaunchedEffect(book.id, epubScroll) {
        snapshotFlow { epubScroll.value to epubScroll.maxValue }
            .map { (value, max) -> if (max <= 0) 0f else (value.toFloat() / max).coerceIn(0f, 1f) }
            .distinctUntilChanged()
            .collect(onProgress)
    }
    Column(Modifier.fillMaxSize().padding(18.dp)) {
        Text("‹ Library", Modifier.clickable(onClick = onBack).padding(vertical = 8.dp))
        Text(book.title, style = MaterialTheme.typography.titleLarge)
        Text(book.author)
        if (book.format == "pdf") {
            pdfBitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().weight(1f)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Button(onClick = { if (page > 0) { page--; onPage(page, pageCount) } }, enabled = page > 0) { Text("Previous") }
                Text("Page ${page + 1} of $pageCount", Modifier.padding(top = 14.dp))
                Button(onClick = { if (page < pageCount - 1) { page++; onPage(page, pageCount) } }, enabled = page < pageCount - 1) { Text("Next") }
            }
        }
        else Text(epubText.ifBlank { "Loading book…" }, Modifier.weight(1f).verticalScroll(epubScroll).padding(vertical = 16.dp), fontSize = fontSize.sp)
        if (book.format == "epub") {
            Text("Text size · ${fontSize.toInt()} sp")
            Slider(value = fontSize, onValueChange = { scope.launch { preferences.setFontSize(it) } }, valueRange = 14f..30f)
        }
        if (book.format == "epub") Text("Reading progress · ${(book.progress * 100).toInt()}%")
    }
}
