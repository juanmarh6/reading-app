package com.example.readingapp.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.R
import com.example.readingapp.ReaderBookmark
import com.example.readingapp.ReaderHighlight

/** Editing state for either an existing highlight/note or a newly drafted position/page note. */
internal data class HighlightEditorState(
    val id: String?,
    val locatorJson: String,
    val selectedText: String,
    val chapterTitle: String,
    val initialNote: String,
    val initialColor: AnnotationColor,
    val initialStyle: AnnotationStyle,
    val isNew: Boolean,
    val focusNoteOnOpen: Boolean = false,
)

@Composable
internal fun AnnotationsPane(
    chrome: ReaderChrome,
    isPdf: Boolean,
    highlights: List<ReaderHighlight>,
    canAddPageNote: Boolean,
    canExportAll: Boolean,
    onAddPageNote: () -> Unit,
    onExportAll: () -> Unit,
    onOpenHighlight: (String) -> Unit,
    onEditHighlight: (ReaderHighlight) -> Unit,
    onShareHighlight: (ReaderHighlight) -> Unit,
    onRemoveHighlight: (String) -> Unit,
) {
    var categoryFilter by remember(isPdf) { mutableStateOf(AnnotationFilter.ALL) }
    var colorFilter by remember { mutableStateOf<AnnotationColor?>(null) }

    val filtered = remember(highlights, categoryFilter, colorFilter) {
        ReaderAnnotations.filterHighlights(highlights, categoryFilter, colorFilter)
    }
    val fallbackChapter = stringResource(R.string.reader_untitled_chapter)

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canAddPageNote) {
                Surface(
                    onClick = onAddPageNote,
                    color = chrome.accent,
                    contentColor = chrome.accentOn,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = stringResource(R.string.annotation_add_page_note),
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (canExportAll) {
                Surface(
                    onClick = onExportAll,
                    color = chrome.surfaceVariant,
                    contentColor = chrome.onSurface,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text(
                            text = stringResource(R.string.annotation_export_all),
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (highlights.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val categories = if (isPdf) {
                    listOf(AnnotationFilter.ALL, AnnotationFilter.WITH_NOTE)
                } else {
                    listOf(
                        AnnotationFilter.ALL,
                        AnnotationFilter.HIGHLIGHTS,
                        AnnotationFilter.UNDERLINES,
                        AnnotationFilter.WITH_NOTE,
                    )
                }
                categories.forEach { filter ->
                    val label = when (filter) {
                        AnnotationFilter.ALL -> stringResource(R.string.annotation_filter_all)
                        AnnotationFilter.HIGHLIGHTS -> stringResource(R.string.annotation_filter_highlights)
                        AnnotationFilter.UNDERLINES -> stringResource(R.string.annotation_filter_underlines)
                        AnnotationFilter.WITH_NOTE -> stringResource(R.string.annotation_filter_with_note)
                    }
                    FilterPill(
                        chrome = chrome,
                        label = label,
                        selected = categoryFilter == filter,
                        onClick = { categoryFilter = filter },
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val allColorsLabel = stringResource(R.string.annotation_filter_all_colors)
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (colorFilter == null) chrome.accent else chrome.surfaceVariant)
                        .clickable(role = Role.Button) { colorFilter = null }
                        .semantics { contentDescription = allColorsLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "•",
                        color = if (colorFilter == null) chrome.accentOn else chrome.onSurfaceVariant,
                        style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    )
                }
                AnnotationColor.entries.forEach { color ->
                    val selected = colorFilter == color
                    val label = stringResource(color.labelRes)
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(color.swatchColor)
                            .border(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) chrome.onSurface else chrome.onSurface.copy(alpha = 0.2f),
                                shape = CircleShape,
                            )
                            .clickable(role = Role.Button) {
                                colorFilter = if (selected) null else color
                            }
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                tint = Color(0xFF1A1408),
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }
        }

        when {
            highlights.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(if (isPdf) R.string.annotation_empty_pdf else R.string.annotation_empty_epub),
                        color = chrome.onSurfaceVariant,
                        style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    if (isPdf) {
                        Spacer(Modifier.height(14.dp))
                        PdfEpubCapabilitiesHint(chrome)
                    }
                }
            }
            filtered.isEmpty() -> {
                Box(
                    Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.annotation_empty_filtered),
                        color = chrome.onSurfaceVariant,
                        style = TextStyle(fontSize = 14.sp),
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 6.dp,
                        bottom = 16.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filtered.size, key = { filtered[it].id }) { index ->
                        val item = filtered[index]
                        AnnotationCard(
                            chrome = chrome,
                            item = item,
                            fallbackChapter = fallbackChapter,
                            onOpen = { onOpenHighlight(item.locatorJson) },
                            onEdit = { onEditHighlight(item) },
                            onShare = { onShareHighlight(item) },
                            onRemove = { onRemoveHighlight(item.id) },
                        )
                    }
                    if (isPdf) {
                        item(key = "pdf-epub-tip") {
                            Spacer(Modifier.height(4.dp))
                            PdfEpubCapabilitiesHint(chrome)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfEpubCapabilitiesHint(chrome: ReaderChrome) {
    Surface(
        color = chrome.surfaceVariant.copy(alpha = 0.65f),
        contentColor = chrome.onSurfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.annotation_pdf_epub_tip),
            style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun FilterPill(
    chrome: ReaderChrome,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = if (selected) chrome.accent else chrome.surfaceVariant,
        contentColor = if (selected) chrome.accentOn else chrome.onSurface,
        shape = RoundedCornerShape(14.dp),
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun AnnotationCard(
    chrome: ReaderChrome,
    item: ReaderHighlight,
    fallbackChapter: String,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onRemove: () -> Unit,
) {
    val color = AnnotationColor.fromId(item.color)
    val style = AnnotationStyle.fromId(item.style)
    val percent = remember(item.locatorJson) { bookmarkProgressPercent(item.locatorJson) }
    val styleLabel = when (style) {
        AnnotationStyle.HIGHLIGHT -> stringResource(R.string.annotation_style_highlight)
        AnnotationStyle.UNDERLINE -> stringResource(R.string.annotation_style_underline)
        AnnotationStyle.NOTE -> stringResource(R.string.annotation_style_page_note)
    }
    val chapter = item.chapterTitle.trim().ifBlank { fallbackChapter }

    Surface(
        color = chrome.surfaceVariant.copy(alpha = 0.55f),
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onOpen),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp)) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .heightIn(min = 44.dp)
                    .clip(CircleShape)
                    .background(color.swatchColor),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = styleLabel,
                        color = chrome.accent,
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                    Text(
                        text = "·",
                        color = chrome.onSurfaceVariant,
                        style = TextStyle(fontSize = 11.sp),
                    )
                    Text(
                        text = chapter,
                        color = chrome.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontSize = 11.sp),
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (percent != null) {
                        Text(
                            text = "· $percent%",
                            color = chrome.onSurfaceVariant,
                            style = TextStyle(fontSize = 11.sp),
                            maxLines = 1,
                        )
                    }
                }
                if (item.selectedText.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "«${item.selectedText.trim()}»",
                        color = chrome.onSurface,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontStyle = FontStyle.Italic,
                        ),
                    )
                }
                val cleanNote = item.note?.trim().orEmpty()
                if (cleanNote.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        color = chrome.surface.copy(alpha = 0.85f),
                        contentColor = chrome.onSurface,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = cleanNote,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.annotation_editor_edit),
                            tint = chrome.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onShare, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Filled.Share,
                            contentDescription = stringResource(R.string.annotation_action_share),
                            tint = chrome.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onRemove, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.annotation_editor_delete),
                            tint = chrome.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HighlightEditorSheet(
    chrome: ReaderChrome,
    state: HighlightEditorState,
    onLivePreview: (AnnotationColor, AnnotationStyle) -> Unit,
    onSave: (note: String?, color: AnnotationColor, style: AnnotationStyle) -> Unit,
    onCopyQuote: (String) -> Unit,
    onShare: (quote: String, note: String?) -> Unit,
    onDelete: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var noteText by remember(state.id, state.locatorJson) { mutableStateOf(state.initialNote) }
    var selectedColor by remember(state.id, state.locatorJson) { mutableStateOf(state.initialColor) }
    var selectedStyle by remember(state.id, state.locatorJson) { mutableStateOf(state.initialStyle) }
    val noteFocusRequester = remember { FocusRequester() }
    LaunchedEffect(state.id, state.locatorJson, state.focusNoteOnOpen) {
        if (state.focusNoteOnOpen) {
            runCatching { noteFocusRequester.requestFocus() }
        }
    }
    val hasQuote = state.selectedText.isNotBlank()

    Surface(
        color = chrome.surface,
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        tonalElevation = 8.dp,
        shadowElevation = 12.dp,
        modifier = modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 40.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(chrome.onSurfaceVariant.copy(alpha = 0.45f)),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        when {
                            hasQuote -> R.string.annotation_editor_title_highlight
                            state.isNew -> R.string.annotation_editor_title_new_note
                            else -> R.string.annotation_editor_title_note
                        },
                    ),
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.reader_close_sheet), tint = chrome.onSurfaceVariant)
                }
            }

            if (state.chapterTitle.isNotBlank()) {
                Text(
                    text = state.chapterTitle,
                    color = chrome.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 12.sp),
                )
                Spacer(Modifier.height(10.dp))
            }

            if (hasQuote) {
                Surface(
                    color = selectedColor.swatchColor.copy(alpha = if (chrome.isLight) 0.16f else 0.22f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.fillMaxWidth().padding(12.dp)) {
                        Box(
                            Modifier
                                .width(4.dp)
                                .heightIn(min = 32.dp)
                                .clip(CircleShape)
                                .background(selectedColor.swatchColor),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "«${state.selectedText.trim()}»",
                            color = chrome.onSurface,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontStyle = FontStyle.Italic),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))

                Text(
                    text = stringResource(R.string.annotation_editor_style_label),
                    color = chrome.onSurfaceVariant,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StyleChoiceButton(
                        modifier = Modifier.weight(1f),
                        chrome = chrome,
                        label = stringResource(R.string.annotation_style_highlight),
                        selected = selectedStyle == AnnotationStyle.HIGHLIGHT,
                        accentTint = selectedColor.swatchColor,
                        onClick = {
                            selectedStyle = AnnotationStyle.HIGHLIGHT
                            onLivePreview(selectedColor, AnnotationStyle.HIGHLIGHT)
                        },
                    )
                    StyleChoiceButton(
                        modifier = Modifier.weight(1f),
                        chrome = chrome,
                        label = stringResource(R.string.annotation_style_underline),
                        selected = selectedStyle == AnnotationStyle.UNDERLINE,
                        accentTint = selectedColor.swatchColor,
                        onClick = {
                            selectedStyle = AnnotationStyle.UNDERLINE
                            onLivePreview(selectedColor, AnnotationStyle.UNDERLINE)
                        },
                    )
                }
                Spacer(Modifier.height(14.dp))
            }

            Text(
                text = stringResource(R.string.annotation_editor_color_label),
                color = chrome.onSurfaceVariant,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(8.dp))
            AnnotationColorRow(
                chrome = chrome,
                selected = selectedColor,
                allowNone = false,
                onSelect = { chosen ->
                    val next = chosen ?: AnnotationColor.YELLOW
                    selectedColor = next
                    if (hasQuote) onLivePreview(next, selectedStyle)
                },
            )
            Spacer(Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.annotation_editor_note_label),
                color = chrome.onSurfaceVariant,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                placeholder = { Text(stringResource(R.string.annotation_editor_note_hint), color = chrome.onSurfaceVariant) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().focusRequester(noteFocusRequester),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = chrome.accent,
                    unfocusedBorderColor = chrome.surfaceVariant,
                    focusedTextColor = chrome.onSurface,
                    unfocusedTextColor = chrome.onSurface,
                    cursorColor = chrome.accent,
                ),
            )
            Spacer(Modifier.height(14.dp))

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hasQuote || noteText.isNotBlank()) {
                    OutlinedButton(
                        onClick = { onCopyQuote(if (hasQuote) state.selectedText else noteText) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Text(stringResource(R.string.annotation_action_copy), color = chrome.onSurface, maxLines = 1)
                    }
                    IconButton(
                        onClick = { onShare(state.selectedText, noteText.trim().ifBlank { null }) },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            Icons.Filled.Share,
                            contentDescription = stringResource(R.string.annotation_action_share),
                            tint = chrome.onSurfaceVariant,
                        )
                    }
                }
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(44.dp)) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.annotation_editor_delete),
                            tint = chrome.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                val canSave = hasQuote || noteText.isNotBlank()
                Button(
                    onClick = {
                        onSave(
                            noteText.trim().ifBlank { null },
                            selectedColor,
                            if (hasQuote) selectedStyle else AnnotationStyle.NOTE,
                        )
                    },
                    enabled = canSave,
                    modifier = Modifier.heightIn(min = 44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = chrome.accent,
                        contentColor = chrome.accentOn,
                    ),
                ) {
                    Text(stringResource(R.string.annotation_editor_save))
                }
            }
        }
    }
}

@Composable
internal fun BookmarkEditorSheet(
    chrome: ReaderChrome,
    bookmark: ReaderBookmark,
    onSave: (title: String, note: String?, color: AnnotationColor?) -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var titleText by remember(bookmark.locatorJson) { mutableStateOf(bookmark.title) }
    var noteText by remember(bookmark.locatorJson) { mutableStateOf(bookmark.note.orEmpty()) }
    var selectedColor by remember(bookmark.locatorJson) { mutableStateOf(AnnotationColor.fromIdOrNull(bookmark.color)) }

    Surface(
        color = chrome.surface,
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        tonalElevation = 8.dp,
        shadowElevation = 12.dp,
        modifier = modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 40.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(chrome.onSurfaceVariant.copy(alpha = 0.45f)),
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.bookmark_editor_title),
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.reader_close_sheet), tint = chrome.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(10.dp))

            Text(
                text = stringResource(R.string.bookmark_editor_name_label),
                color = chrome.onSurfaceVariant,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = titleText,
                onValueChange = { titleText = it },
                placeholder = { Text(stringResource(R.string.bookmark_editor_name_hint), color = chrome.onSurfaceVariant) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = chrome.accent,
                    unfocusedBorderColor = chrome.surfaceVariant,
                    focusedTextColor = chrome.onSurface,
                    unfocusedTextColor = chrome.onSurface,
                    cursorColor = chrome.accent,
                ),
            )
            Spacer(Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.annotation_editor_color_label),
                color = chrome.onSurfaceVariant,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(8.dp))
            AnnotationColorRow(
                chrome = chrome,
                selected = selectedColor,
                allowNone = true,
                onSelect = { selectedColor = it },
            )
            Spacer(Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.annotation_editor_note_label),
                color = chrome.onSurfaceVariant,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                placeholder = { Text(stringResource(R.string.annotation_editor_note_hint), color = chrome.onSurfaceVariant) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = chrome.accent,
                    unfocusedBorderColor = chrome.surfaceVariant,
                    focusedTextColor = chrome.onSurface,
                    unfocusedTextColor = chrome.onSurface,
                    cursorColor = chrome.accent,
                ),
            )
            Spacer(Modifier.height(14.dp))

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = onDelete) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = chrome.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.annotation_editor_delete), color = chrome.onSurfaceVariant)
                }
                Button(
                    onClick = {
                        val finalTitle = titleText.trim().ifBlank { bookmark.title }
                        onSave(finalTitle, noteText.trim().ifBlank { null }, selectedColor)
                    },
                    modifier = Modifier.heightIn(min = 44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = chrome.accent,
                        contentColor = chrome.accentOn,
                    ),
                ) {
                    Text(stringResource(R.string.annotation_editor_save))
                }
            }
        }
    }
}

@Composable
private fun StyleChoiceButton(
    modifier: Modifier,
    chrome: ReaderChrome,
    label: String,
    selected: Boolean,
    accentTint: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = if (selected) accentTint.copy(alpha = if (chrome.isLight) 0.28f else 0.34f) else chrome.surfaceVariant.copy(alpha = 0.65f),
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .heightIn(min = 44.dp)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) accentTint else Color.Transparent,
                shape = RoundedCornerShape(12.dp),
            ),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = TextStyle(fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AnnotationColorRow(
    chrome: ReaderChrome,
    selected: AnnotationColor?,
    allowNone: Boolean,
    onSelect: (AnnotationColor?) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (allowNone) {
            val noneLabel = stringResource(R.string.annotation_color_none)
            val isNone = selected == null
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(chrome.surfaceVariant)
                    .border(
                        width = if (isNone) 2.5.dp else 1.dp,
                        color = if (isNone) chrome.accent else chrome.onSurfaceVariant.copy(alpha = 0.35f),
                        shape = CircleShape,
                    )
                    .clickable(role = Role.Button) { onSelect(null) }
                    .semantics { contentDescription = noneLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = null,
                    tint = chrome.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        AnnotationColor.entries.forEach { color ->
            val isSelected = selected == color
            val label = stringResource(color.labelRes)
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(color.swatchColor)
                    .border(
                        width = if (isSelected) 2.5.dp else 1.dp,
                        color = if (isSelected) chrome.onSurface else chrome.onSurface.copy(alpha = 0.2f),
                        shape = CircleShape,
                    )
                    .clickable(role = Role.Button) { onSelect(color) }
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = Color(0xFF1A1408),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
