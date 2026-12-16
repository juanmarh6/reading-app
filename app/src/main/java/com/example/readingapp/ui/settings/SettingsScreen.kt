package com.example.readingapp.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.*
import com.example.readingapp.BuildConfig
import com.example.readingapp.R
import com.example.readingapp.data.catalog.CatalogProviderRegistry
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.LibgenDisclaimer
import com.example.readingapp.data.catalog.ProviderAvailability
import com.example.readingapp.ui.catalog.LibgenDisclaimerDialog
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    preferences: ReaderPreferences? = null,
) {
    val context = LocalContext.current
    val prefs = remember(preferences, context) { preferences ?: ReaderPreferences(context) }
    val readerSettings by prefs.readerSettings.collectAsState(initial = ReaderSettingsSnapshot())
    val appTheme by prefs.appTheme.collectAsState(initial = "system")
    val layout by prefs.libraryLayout.collectAsState(initial = "grid")
    val hideFinished by prefs.hideFinished.collectAsState(initial = false)
    val sortRecent by prefs.sortRecent.collectAsState(initial = true)
    val providers by prefs.catalogProviders.collectAsState(initial = CatalogProviderRegistry.decode(null))
    val libgenDisclaimer by prefs.libgenDisclaimer.collectAsState(initial = LibgenDisclaimer.NOT_ACCEPTED)
    var showLibgenDisclaimer by remember { mutableStateOf(false) }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    BackHandler(section != null) { section = null }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(modifier),
    ) {
        if (section != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { section = null }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = stringResource(
                        when (section) {
                            "appearance" -> R.string.appearance
                            "reading" -> R.string.reading_settings
                            "accessibility" -> R.string.accessibility
                            "library" -> R.string.library
                            "providers" -> R.string.providers
                            else -> R.string.about
                        },
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            if (section == null) {
                Text(
                    stringResource(R.string.nav_settings),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    stringResource(R.string.settings_description),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
                )
                val items = listOf(
                    Triple("reading", R.string.reading, R.string.reading_description),
                    Triple("appearance", R.string.appearance, R.string.appearance_description),
                    Triple("library", R.string.library, R.string.library_description),
                    Triple("accessibility", R.string.accessibility, R.string.accessibility_description),
                    Triple("providers", R.string.providers, R.string.providers_description),
                    Triple("about", R.string.about, R.string.about_description),
                )
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column {
                        items.forEachIndexed { index, (key, titleRes, descRes) ->
                            ListItem(
                                headlineContent = {
                                    Text(stringResource(titleRes), fontWeight = FontWeight.Medium)
                                },
                                supportingContent = {
                                    Text(stringResource(descRes))
                                },
                                trailingContent = {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                modifier = Modifier.clickable { section = key },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            )
                            if (index < items.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                    }
                }
            } else when (section) {
                "appearance" -> {
                    SettingSectionTitle(stringResource(R.string.app_theme))
                    listOf(
                        "system" to R.string.theme_system,
                        "light" to R.string.theme_light,
                        "dark" to R.string.theme_dark_app,
                        "amoled" to R.string.theme_amoled_app,
                    ).forEach { (value, label) ->
                        SettingRadioRow(
                            label = stringResource(label),
                            selected = appTheme == value,
                            onSelect = { scope.launch { prefs.setAppTheme(value) } },
                        )
                    }
                }
                "accessibility" -> {
                    SettingSwitch(
                        title = stringResource(R.string.high_contrast),
                        summary = stringResource(R.string.high_contrast_description),
                        checked = readerSettings.highContrast,
                    ) { scope.launch { prefs.setHighContrast(it) } }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SettingSwitch(
                        title = stringResource(R.string.reduce_motion),
                        summary = stringResource(R.string.reduce_motion_description),
                        checked = readerSettings.reduceMotion,
                    ) { scope.launch { prefs.setReduceMotion(it) } }
                }
                "library" -> {
                    SettingSectionTitle(stringResource(R.string.settings_layout_label))
                    listOf(
                        "grid" to R.string.layout_grid,
                        "list" to R.string.layout_list,
                    ).forEach { (value, label) ->
                        SettingRadioRow(
                            label = stringResource(label),
                            selected = layout == value,
                            onSelect = { scope.launch { prefs.setLibraryLayout(value) } },
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    SettingSectionTitle(stringResource(R.string.settings_sort_label))
                    SettingRadioRow(
                        label = stringResource(R.string.settings_sort_recent_option),
                        selected = sortRecent,
                        onSelect = { scope.launch { prefs.setSortRecent(true) } },
                    )
                    SettingRadioRow(
                        label = stringResource(R.string.settings_sort_title_option),
                        selected = !sortRecent,
                        onSelect = { scope.launch { prefs.setSortRecent(false) } },
                    )
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SettingSwitch(
                        title = stringResource(R.string.hide_finished),
                        summary = stringResource(R.string.settings_hide_finished_desc),
                        checked = hideFinished,
                    ) { scope.launch { prefs.setHideFinished(it) } }
                }
                "providers" -> {
                    if (showLibgenDisclaimer) {
                        LibgenDisclaimerDialog(
                            onConfirm = {
                                showLibgenDisclaimer = false
                                scope.launch {
                                    prefs.acceptLibgenDisclaimer()
                                    prefs.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
                                }
                            },
                            onDismiss = { showLibgenDisclaimer = false },
                        )
                    }
                    Text(
                        stringResource(R.string.providers_description),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    CatalogProviderRegistry.providers.forEach { provider ->
                        val disclaimerSatisfied = !provider.requiresDisclaimer || libgenDisclaimer.isAccepted
                        val isChecked = provider.id in providers.desired && disclaimerSatisfied
                        val statusRes = when {
                            provider.requiresDisclaimer && libgenDisclaimer.isAccepted -> R.string.provider_status_disclaimer_accepted
                            provider.requiresDisclaimer -> R.string.provider_status_disclaimer_required
                            provider.availability == ProviderAvailability.OPERATIONAL -> R.string.provider_status_operational
                            else -> R.string.provider_status_pending
                        }
                        SettingSwitch(
                            title = provider.displayName,
                            summary = stringResource(statusRes),
                            checked = isChecked,
                        ) { enabled ->
                            when {
                                provider.requiresDisclaimer && enabled && !libgenDisclaimer.isAccepted -> {
                                    showLibgenDisclaimer = true
                                }
                                provider.requiresDisclaimer && !enabled -> {
                                    scope.launch {
                                        prefs.setCatalogProviderEnabled(provider.id, false)
                                        prefs.revokeLibgenDisclaimer()
                                    }
                                }
                                else -> {
                                    scope.launch { prefs.setCatalogProviderEnabled(provider.id, enabled) }
                                }
                            }
                        }
                    }
                    Text(
                        stringResource(R.string.providers_pending_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                "about" -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(18.dp)) {
                            Text(
                                stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                stringResource(R.string.settings_version_label, BuildConfig.VERSION_NAME),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                stringResource(R.string.settings_about_local_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                else -> {
                    var pendingSize by remember(readerSettings.fontSize) { mutableFloatStateOf(readerSettings.fontSize) }
                    var pendingLine by remember(readerSettings.lineHeightMultiplier) { mutableFloatStateOf(readerSettings.lineHeightMultiplier) }
                    var pendingMargin by remember(readerSettings.pageMarginDp) { mutableFloatStateOf(readerSettings.pageMarginDp) }

                    Text(
                        stringResource(R.string.preferences_follow),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 14.dp),
                    )

                    // Live reading preview card so users see changes immediately.
                    ReadingPreviewCard(
                        palette = readerSettings.palette,
                        fontSize = pendingSize,
                        fontFamily = readerSettings.fontFamily,
                        lineHeight = pendingLine,
                        justified = readerSettings.justifiedText,
                    )

                    Spacer(Modifier.height(18.dp))
                    SettingSectionTitle(stringResource(R.string.reader_theme))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        ReaderPalette.entries.forEach { palette ->
                            val label = stringResource(
                                when (palette) {
                                    ReaderPalette.LIGHT -> R.string.reader_theme_light_label
                                    ReaderPalette.SEPIA -> R.string.reader_theme_sepia_label
                                    ReaderPalette.DARK -> R.string.reader_theme_dark_label
                                    ReaderPalette.AMOLED -> R.string.reader_theme_amoled_label
                                },
                            )
                            val shortLabel = stringResource(
                                when (palette) {
                                    ReaderPalette.LIGHT -> R.string.reader_theme_short_light
                                    ReaderPalette.SEPIA -> R.string.reader_theme_short_sepia
                                    ReaderPalette.DARK -> R.string.reader_theme_short_dark
                                    ReaderPalette.AMOLED -> R.string.reader_theme_short_amoled
                                },
                            )
                            val selected = readerSettings.palette == palette
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(role = Role.RadioButton) { scope.launch { prefs.setReaderTheme(palette) } }
                                    .semantics { contentDescription = label },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(54.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(palette.colors.background))
                                        .border(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                            shape = RoundedCornerShape(12.dp),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("Aa", color = Color(palette.colors.foreground), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                    if (selected) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(15.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    shortLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.reader_font_size_value, pendingSize.roundToInt()),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Slider(
                        value = pendingSize,
                        onValueChange = { pendingSize = it },
                        onValueChangeFinished = { scope.launch { prefs.setFontSize(pendingSize) } },
                        valueRange = 12f..32f,
                    )

                    SettingSectionTitle(stringResource(R.string.font_family))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("system", "serif", "sans").forEach { option ->
                            val label = when (option) {
                                "system" -> R.string.font_family_system
                                "serif" -> R.string.font_family_serif
                                else -> R.string.font_family_sans
                            }
                            FilterChip(
                                selected = readerSettings.fontFamily == option,
                                onClick = { scope.launch { prefs.setFontFamily(option) } },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    val lineLabel = when {
                        pendingLine < 1.38f -> stringResource(R.string.reader_spacing_compact)
                        pendingLine > 1.78f -> stringResource(R.string.reader_spacing_wide)
                        else -> stringResource(R.string.reader_spacing_normal)
                    }
                    Text("${stringResource(R.string.line_spacing)} · $lineLabel", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        value = pendingLine,
                        onValueChange = { pendingLine = it },
                        onValueChangeFinished = { scope.launch { prefs.setLineHeight(pendingLine) } },
                        valueRange = 1.2f..2f,
                    )

                    val marginLabel = when {
                        pendingMargin < 12f -> stringResource(R.string.reader_margin_narrow)
                        pendingMargin > 28f -> stringResource(R.string.reader_margin_wide)
                        else -> stringResource(R.string.reader_margin_normal)
                    }
                    Text("${stringResource(R.string.margins)} · $marginLabel", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        value = pendingMargin,
                        onValueChange = { pendingMargin = it },
                        onValueChangeFinished = { scope.launch { prefs.setPageMargin(pendingMargin) } },
                        valueRange = 8f..36f,
                    )

                    SettingSwitch(
                        title = stringResource(R.string.align_justified),
                        summary = stringResource(R.string.settings_justified_desc),
                        checked = readerSettings.justifiedText,
                    ) { scope.launch { prefs.setJustified(it) } }
                    SettingSwitch(
                        title = stringResource(R.string.continuous_scroll),
                        summary = stringResource(R.string.settings_continuous_scroll_desc),
                        checked = readerSettings.continuousScroll,
                    ) { scope.launch { prefs.setContinuousScroll(it) } }
                    SettingSwitch(
                        title = stringResource(R.string.keep_screen_on),
                        summary = stringResource(R.string.reader_keep_screen_on_desc),
                        checked = readerSettings.keepScreenAwake,
                    ) { scope.launch { prefs.setKeepScreenOn(it) } }

                    Spacer(Modifier.height(10.dp))
                    SettingSectionTitle(stringResource(R.string.orientation))
                    listOf(
                        "auto" to R.string.orientation_auto,
                        "portrait" to R.string.orientation_portrait,
                        "landscape" to R.string.orientation_landscape,
                    ).forEach { (value, label) ->
                        SettingRadioRow(
                            label = stringResource(label),
                            selected = readerSettings.readerOrientation == value,
                            onSelect = { scope.launch { prefs.setReaderOrientation(value) } },
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    TextButton(
                        onClick = { scope.launch { prefs.resetReadingTypography() } },
                        modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.reader_reset_appearance))
                    }
                    Text(
                        stringResource(R.string.reader_settings_epub_only),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadingPreviewCard(
    palette: ReaderPalette,
    fontSize: Float,
    fontFamily: String,
    lineHeight: Float,
    justified: Boolean,
) {
    val bg = Color(palette.colors.background)
    val fg = Color(palette.colors.foreground)
    val family = when (fontFamily) {
        "serif" -> FontFamily.Serif
        "sans" -> FontFamily.SansSerif
        else -> FontFamily.Default
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.settings_preview_title),
                color = fg.copy(alpha = 0.65f),
                style = MaterialTheme.typography.labelSmall,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.settings_preview_sample),
                color = fg,
                fontSize = fontSize.coerceIn(13f, 24f).sp,
                lineHeight = (fontSize.coerceIn(13f, 24f) * lineHeight).sp,
                fontFamily = family,
                textAlign = if (justified) TextAlign.Justify else TextAlign.Start,
            )
        }
    }
}

@Composable
private fun SettingSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun SettingRadioRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(10.dp))
        Text(label, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SettingSwitch(title: String, summary: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Switch) { onChecked(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            if (summary.isNotBlank()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}
