package com.example.readingapp

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.ui.components.CoverBitmapCache
import com.example.readingapp.ui.components.CoverBucket
import kotlinx.coroutines.launch

@Composable fun CatalogScreen(books: List<Book>, onSelect: (Book) -> Unit, discover: Boolean, modifier: Modifier = Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val preferences = remember { ReaderPreferences(context) }
    val layout by preferences.libraryLayout.collectAsState(initial = "grid")
    val hideFinished by preferences.hideFinished.collectAsState(initial = false)
    val sortRecent by preferences.sortRecent.collectAsState(initial = true)
    val scope = rememberCoroutineScope()
    val filtered = books.filter { it.title.contains(query, true) || it.author.contains(query, true) }
        .filterNot { hideFinished && readingStatus(it) == ReadingStatus.FINISHED }
        .let { if (discover) it.filter { book -> readingStatus(book) == ReadingStatus.NEW } else it }
        .let { if (sortRecent) it.sortedByDescending(Book::importedAt) else it.sortedBy { book -> book.title.lowercase() } }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(modifier).padding(horizontal = 18.dp)) {
        Text(if (discover) stringResource(R.string.nav_discover) else stringResource(R.string.nav_library), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(vertical = 16.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.search_books)) }, singleLine = true)
        TextButton(onClick = { scope.launch { preferences.setSortRecent(!sortRecent) } }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (sortRecent) stringResource(R.string.sort_recent) else stringResource(R.string.sort_title)) }
        if (filtered.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.no_books_found), color = MaterialTheme.colorScheme.onBackground) }
        else if (layout == "list") LazyColumn(Modifier.weight(1f)) {
            listItems(filtered, key = { it.id }) { book -> ListItem(headlineContent = { Text(displayTitle(book)) }, supportingContent = { Text(stringResource(R.string.book_row_description, displayAuthor(book), localizedStatus(book))) }, leadingContent = { Cover(book, Modifier.size(width = 48.dp, height = 66.dp)) }, modifier = Modifier.heightIn(min = 48.dp).clickable { onSelect(book) }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background)) }
        } else LazyVerticalGrid(columns = GridCells.Adaptive(minSize = 112.dp), modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(filtered, key = { it.id }) { book ->
                val authorLabel = displayAuthor(book)
                val titleLabel = displayTitle(book)
                val accessibilityLabel = stringResource(R.string.book_accessibility_label, titleLabel, authorLabel)
                Column(Modifier.heightIn(min = 48.dp).clickable { onSelect(book) }.semantics { contentDescription = accessibilityLabel }) { Cover(book, Modifier.fillMaxWidth().height(158.dp)); Text(titleLabel, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis); Text(authorLabel, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f), maxLines = 1) }
            }
        }
    }
}

@Composable private fun localizedStatus(book: Book): String = stringResource(when (readingStatus(book)) { ReadingStatus.FINISHED -> R.string.book_status_finished; ReadingStatus.READING -> R.string.book_status_reading; ReadingStatus.SAVED -> R.string.book_status_saved; ReadingStatus.NEW -> R.string.book_status_new })
@Composable fun displayAuthor(book: Book): String = if (book.author.isBlank() || book.author == "Unknown author") stringResource(R.string.unknown_author) else book.author
@Composable fun displayTitle(book: Book): String = if (book.title.isBlank() || book.title == "Untitled book") stringResource(R.string.untitled_book) else book.title

@Composable fun BookRow(title: String, caption: String, books: List<Book>, onSelect: (Book) -> Unit) {
    if (books.isEmpty()) return
    Column(Modifier.padding(top = 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) { Text(title, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleLarge); if (caption.isNotBlank()) Text(caption, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelSmall) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            books.take(4).forEach { book ->
                Column(Modifier.weight(1f).clickable { onSelect(book) }.heightIn(min = 48.dp)) {
                    Cover(book, Modifier.fillMaxWidth().height(146.dp)); Spacer(Modifier.height(7.dp))
                    Text(displayTitle(book), color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(displayAuthor(book), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable fun Cover(
    book: Book,
    modifier: Modifier = Modifier,
    bucket: CoverBucket = CoverBucket.CARD,
) {
    val path = book.coverPath?.takeIf(String::isNotBlank)
    val initialBitmap = remember(path, bucket) {
        path?.let { CoverBitmapCache.getCached(CoverBitmapCache.localKey(it, bucket)) }
    }
    val bitmap by produceState<Bitmap?>(initialBitmap, path, bucket) {
        if (path == null) {
            value = null
            return@produceState
        }
        val cached = CoverBitmapCache.getCached(CoverBitmapCache.localKey(path, bucket))
        if (cached != null) {
            value = cached
            return@produceState
        }
        value = CoverBitmapCache.loadLocal(path, bucket)
    }
    val shape = RoundedCornerShape(8.dp)
    val title = displayTitle(book)
    val author = displayAuthor(book)
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = stringResource(R.string.book_cover_description, title),
            modifier = modifier.clip(shape),
            contentScale = ContentScale.Crop,
        )
    } else {
        val backgrounds = listOf(Color(0xFF334550), Color(0xFF59434A), Color(0xFF425344), Color(0xFF544A36))
        val background = backgrounds[kotlin.math.abs((book.title + book.author).hashCode()) % backgrounds.size]
        val coverDescription = stringResource(R.string.book_accessibility_label, title, author)
        Box(modifier.background(background, shape).padding(10.dp).semantics { contentDescription = coverDescription }, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(title.take(2).uppercase(), color = Color(0xFFFFD994), fontSize = 20.sp, fontWeight = FontWeight.Medium); Spacer(Modifier.height(8.dp)); Text(title, color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center); Spacer(Modifier.height(4.dp)); Text(author, color = Color.White.copy(alpha = .8f), maxLines = 2, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center) }
        }
    }
}
