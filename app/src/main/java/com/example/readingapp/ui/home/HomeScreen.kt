package com.example.readingapp.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.readingapp.*
import com.example.readingapp.R
import com.example.readingapp.BookRow

@Composable
fun HomeScreen(books: List<Book>, onSelect: (Book) -> Unit, onImport: () -> Unit,
               onSettings: () -> Unit, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(modifier)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(stringResource(R.string.app_name), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.app_tagline), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f), style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = onSettings, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Settings, stringResource(R.string.nav_settings), tint = MaterialTheme.colorScheme.onBackground) }
        }
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Home, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp))
                    Spacer(Modifier.height(20.dp)); Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.height(12.dp)); Text(stringResource(R.string.empty_description), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .78f), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(22.dp)); Button(onClick = onImport, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.add_books)) }
                }
            }
        } else {
            val continuing = books.filter { it.progress > 0 && it.progress < 1f }.maxByOrNull { it.lastOpenedAt ?: 0L }
            LazyColumn(Modifier.weight(1f)) {
                if (continuing != null) item { BookRow(stringResource(R.string.continue_reading), stringResource(R.string.read_progress), listOf(continuing), onSelect) }
                val reading = books.filter { it.progress > 0 && it.progress < 1f }.sortedByDescending { it.lastOpenedAt ?: 0L }
                val saved = books.filter { it.saved && it.progress <= 0f }
                val recent = books.sortedByDescending { it.importedAt }.take(6)
                val finished = books.filter { readingStatus(it) == ReadingStatus.FINISHED }
                val localDiscovery = books.filter { readingStatus(it) == ReadingStatus.NEW }.sortedBy { it.title }.take(6)
                if (reading.isNotEmpty()) item { BookRow(stringResource(R.string.currently_reading), "", reading, onSelect) }
                if (saved.isNotEmpty()) item { BookRow(stringResource(R.string.saved_books), "", saved, onSelect) }
                if (recent.isNotEmpty()) item { BookRow(stringResource(R.string.recently_added), "", recent, onSelect) }
                if (finished.isNotEmpty()) item { BookRow(stringResource(R.string.finished_books), "", finished, onSelect) }
                if (localDiscovery.isNotEmpty()) item { BookRow(stringResource(R.string.discover_local), "", localDiscovery, onSelect) }
            }
        }
    }
}
