package com.example.readingapp.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.readingapp.*
import com.example.readingapp.R
import com.example.readingapp.Cover
import com.example.readingapp.displayTitle

@Composable
fun BookDetailScreen(book: Book, metadataState: MetadataUiState, onBack: () -> Unit, onOpen: () -> Unit,
                     onSaved: (Boolean) -> Unit, onFinished: (Boolean) -> Unit, onRetryMetadata: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp)) {
        Text(stringResource(R.string.back), Modifier.clickable(onClick = onBack).padding(vertical = 12.dp).heightIn(min = 48.dp), color = MaterialTheme.colorScheme.primary)
        Box(Modifier.fillMaxWidth().height(370.dp), contentAlignment = androidx.compose.ui.Alignment.Center) { Cover(book, Modifier.fillMaxHeight().width(245.dp)) }
        Spacer(Modifier.height(20.dp)); Text(stringResource(R.string.book_format_status, book.format.uppercase(), statusLabel(book)), color = MaterialTheme.colorScheme.primary)
        Text(displayTitle(book), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(top = 8.dp))
        Text(displayAuthor(book), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f), style = MaterialTheme.typography.titleMedium)
        MetadataStatus(metadataState, onRetryMetadata)
        book.publisher?.let { Text(stringResource(R.string.publisher_value, it), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .8f), modifier = Modifier.padding(top = 8.dp)) }
        book.year?.let { Text(stringResource(R.string.year_value, it), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .8f)) }
        book.isbn?.let { Text(stringResource(R.string.isbn_value, it), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .8f)) }
        book.description?.let { Text(it, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .9f), modifier = Modifier.padding(top = 14.dp)) }
        Spacer(Modifier.height(12.dp)); Text(stringResource(R.string.progress_percent, (book.progress.coerceIn(0f, 1f) * 100).toInt()), color = MaterialTheme.colorScheme.onBackground)
        LinearProgressIndicator({ book.progress.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onOpen, Modifier.weight(1f).padding(top = 18.dp).heightIn(min = 48.dp)) { Text(stringResource(if (book.progress > 0f) R.string.continue_reading else R.string.start_reading)) }
            OutlinedButton(onClick = { onSaved(!book.saved) }, Modifier.padding(top = 18.dp).heightIn(min = 48.dp)) { Text(stringResource(if (book.saved) R.string.remove_saved else R.string.save_book_action)) }
        }
        OutlinedButton(onClick = { onFinished(book.progress < 1f) }, Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp)) { Text(stringResource(if (book.progress >= 1f) R.string.mark_unfinished else R.string.mark_finished)) }
    }
}

enum class MetadataUiState { PENDING, AVAILABLE, UNAVAILABLE }

@Composable
private fun MetadataStatus(state: MetadataUiState, onRetry: () -> Unit) {
    when (state) {
        MetadataUiState.PENDING -> Text(stringResource(R.string.metadata_pending), modifier = Modifier.padding(top = 10.dp))
        MetadataUiState.AVAILABLE -> Text(stringResource(R.string.metadata_success), modifier = Modifier.padding(top = 10.dp))
        MetadataUiState.UNAVAILABLE -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.metadata_unavailable), modifier = Modifier.weight(1f).padding(top = 10.dp))
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
        }
    }
}

@Composable
private fun statusLabel(book: Book): String = stringResource(when (readingStatus(book)) {
    ReadingStatus.FINISHED -> R.string.book_status_finished; ReadingStatus.READING -> R.string.book_status_reading
    ReadingStatus.SAVED -> R.string.book_status_saved; ReadingStatus.NEW -> R.string.book_status_new
})
