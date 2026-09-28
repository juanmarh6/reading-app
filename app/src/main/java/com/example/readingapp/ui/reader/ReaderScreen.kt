package com.example.readingapp

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.util.Log
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.data.EpubBookParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable fun ReaderScreen(book: Book, onBack: () -> Unit, onPage: (Int, Int) -> Unit,
                             onEpubPosition: (Int, Float, Int) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { ReaderPreferences(context) }
    val fontSize by prefs.fontSize.collectAsState(initial = 18f)
    val readerTheme by prefs.readerTheme.collectAsState(initial = ReaderPalette.LIGHT.colors)
    val family by prefs.fontFamily.collectAsState(initial = "system")
    val lineHeight by prefs.lineHeightMultiplier.collectAsState(initial = 1.55f)
    val margin by prefs.pageMarginDp.collectAsState(initial = 18f)
    val justified by prefs.justifiedText.collectAsState(initial = false)
    val keepOn by prefs.keepScreenAwake.collectAsState(initial = false)
    val orientation by prefs.readerOrientation.collectAsState(initial = "auto")
    val continuous by prefs.continuousScroll.collectAsState(initial = true)
    var page by remember(book.id) { mutableIntStateOf(book.currentPage) }
    var pageCount by remember(book.id) { mutableIntStateOf(1) }
    var pdfBitmap by remember(book.id) { mutableStateOf<Bitmap?>(null) }
    var chapters by remember(book.id) { mutableStateOf<List<String>?>(null) }
    var error by remember(book.id) { mutableStateOf<String?>(null) }
    val epubListState = rememberLazyListState()
    var epubRestored by remember(book.id) { mutableStateOf(false) }
    var retryKey by remember(book.id) { mutableIntStateOf(0) }
    var chapterPage by remember(book.id) { mutableIntStateOf(book.currentPage.coerceAtLeast(0)) }
    BackHandler { onBack() }

    LaunchedEffect(book.id, book.format, retryKey) {
        error = null
        if (book.format == "epub") {
            val file = File(book.filePath)
            try {
                require(file.isFile && file.canRead()) { "EPUB file is missing or unreadable" }
                chapters = withContext(Dispatchers.IO) { EpubBookParser.chapters(file) }
            } catch (exception: Exception) {
                Log.e(READER_LOG_TAG, "stage=epub_load bookId=${book.id} format=${book.format} filePath=${book.filePath} exists=${file.exists()} size=${file.length()}", exception)
                error = context.getString(R.string.reader_load_error)
            }
        }
    }
    LaunchedEffect(book.id, page, retryKey) {
        if (book.format == "pdf") try {
            val result = withContext(Dispatchers.IO) {
                val file = File(book.filePath)
                require(file.isFile && file.canRead()) { "PDF file is missing or unreadable" }
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor -> PdfRenderer(descriptor).use { renderer ->
                    val count = renderer.pageCount; require(count > 0) { "PDF contains no pages" }; val index = page.coerceIn(0, count - 1)
                    val bitmap = renderer.openPage(index).use { pdf ->
                        val scale = minOf(1600f / pdf.width, 2200f / pdf.height, 2f)
                        Bitmap.createBitmap((pdf.width * scale).toInt().coerceAtLeast(1), (pdf.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { pdf.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                    }; Triple(count, index, bitmap)
                } }
            }
            pageCount = result.first; page = result.second; pdfBitmap = result.third
        } catch (exception: Exception) {
            val file = File(book.filePath)
            Log.e(READER_LOG_TAG, "stage=pdf_render bookId=${book.id} format=${book.format} filePath=${book.filePath} exists=${file.exists()} size=${file.length()}", exception)
            error = context.getString(R.string.pdf_render_error)
        }
    }
    LaunchedEffect(book.id, chapters, continuous) {
        val count = chapters?.size ?: return@LaunchedEffect
        if (book.format != "epub" || count == 0) return@LaunchedEffect
        if (continuous) {
            val index = book.currentPage.coerceIn(0, count - 1)
            val fraction = book.readerOffset?.coerceIn(0f, 1f) ?: 0f
            epubListState.scrollToItem(index)
            if (fraction > 0f) {
                val measuredSize = snapshotFlow { epubListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: 0 }
                    .first { it > 0 }
                epubListState.scrollToItem(index, (measuredSize * fraction).toInt().coerceAtMost(measuredSize - 1))
            }
        } else {
            chapterPage = book.currentPage.coerceIn(0, count - 1)
        }
        epubRestored = true
    }
    LaunchedEffect(book.id, epubListState, epubRestored, chapters, continuous) {
        val count = chapters?.size ?: return@LaunchedEffect
        if (!epubRestored || count == 0 || !continuous) return@LaunchedEffect
        snapshotFlow {
            val visible = epubListState.layoutInfo.visibleItemsInfo.firstOrNull()
            visible?.let { it.index to (-it.offset.toFloat() / it.size.coerceAtLeast(1)).coerceIn(0f, 1f) }
        }.filter { it != null }.distinctUntilChanged().collectLatest { position ->
            delay(500)
            position?.let { (index, fraction) -> onEpubPosition(index, fraction, count) }
        }
    }
    SideEffect {
        @Suppress("DEPRECATION")
        if (keepOn) (context as? android.app.Activity)?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else (context as? android.app.Activity)?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    val activity = context as? android.app.Activity
    DisposableEffect(activity, orientation) {
        val previous = activity?.requestedOrientation
        @Suppress("DEPRECATION")
        activity?.requestedOrientation = when (orientation) { "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        onDispose { if (activity != null && previous != null) activity.requestedOrientation = previous }
    }
    Column(Modifier.fillMaxSize().background(Color(readerTheme.background)).padding(horizontal = margin.dp, vertical = 18.dp)) {
        Text(stringResource(R.string.reader_back, book.title.ifBlank { context.getString(R.string.untitled_book) }), Modifier.clickable(onClick = onBack).heightIn(min = 48.dp).padding(vertical = 10.dp), color = Color(readerTheme.foreground))
        when {
            error != null -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { Text(error!!, color = Color(readerTheme.foreground)); Button(onClick = { retryKey++; error = null; pdfBitmap = null; chapters = null }, modifier = Modifier.padding(top = 12.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) } }
            book.format == "pdf" && pdfBitmap == null -> LoadingReader(readerTheme)
            book.format == "pdf" -> {
                Image(pdfBitmap!!.asImageBitmap(), stringResource(R.string.pdf_page_description, page + 1), Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Fit)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Button(onClick = { if (page > 0) { page--; onPage(page, pageCount) } }, enabled = page > 0, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.previous_page)) }
                    Text(stringResource(R.string.page_count, page + 1, pageCount), color = Color(readerTheme.foreground))
                    Button(onClick = { if (page < pageCount - 1) { page++; onPage(page, pageCount) } }, enabled = page < pageCount - 1, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.next_page)) }
                }
            }
            chapters == null -> LoadingReader(readerTheme)
            chapters!!.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.epub_no_text), color = Color(readerTheme.foreground)) }
            else -> if (continuous) LazyColumn(Modifier.weight(1f), state = epubListState, contentPadding = PaddingValues(vertical = 16.dp)) {
                itemsIndexed(chapters!!, key = { index, chapter -> "${book.id}:$index:${chapter.hashCode()}" }) { _, chapter ->
                    Text(chapter, Modifier.fillMaxWidth().padding(bottom = 22.dp), fontSize = fontSize.sp, lineHeight = (fontSize * lineHeight).sp, color = Color(readerTheme.foreground), fontFamily = when (family) { "serif" -> FontFamily.Serif; "sans" -> FontFamily.SansSerif; else -> FontFamily.Default }, textAlign = if (justified) TextAlign.Justify else TextAlign.Left)
                }
            } else {
                val text = chapters!!.getOrNull(chapterPage).orEmpty()
                Text(text, Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp), fontSize = fontSize.sp, lineHeight = (fontSize * lineHeight).sp, color = Color(readerTheme.foreground), fontFamily = when (family) { "serif" -> FontFamily.Serif; "sans" -> FontFamily.SansSerif; else -> FontFamily.Default }, textAlign = if (justified) TextAlign.Justify else TextAlign.Left)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { chapterPage--; onEpubPosition(chapterPage, 0f, chapters!!.size) }, enabled = chapterPage > 0) { Text(stringResource(R.string.previous_page)) }
                    Text(stringResource(R.string.page_count, chapterPage + 1, chapters!!.size), color = Color(readerTheme.foreground))
                    Button(onClick = { chapterPage++; onEpubPosition(chapterPage, 0f, chapters!!.size) }, enabled = chapterPage < chapters!!.lastIndex) { Text(stringResource(R.string.next_page)) }
                }
            }
        }
    }
}

private const val READER_LOG_TAG = "ReadingReader"

@Composable private fun LoadingReader(theme: ReaderTheme) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Text(stringResource(R.string.reader_loading), color = Color(theme.foreground), modifier = Modifier.padding(top = 12.dp)) } }
}
