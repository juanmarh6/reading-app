package com.example.readingapp.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.*
import com.example.readingapp.R
import com.example.readingapp.data.catalog.CatalogProviderRegistry
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.LibgenDisclaimer
import com.example.readingapp.data.catalog.ProviderAvailability
import com.example.readingapp.ui.catalog.LibgenDisclaimerDialog
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { ReaderPreferences(context) }
    val fontSize by prefs.fontSize.collectAsState(initial = 18f)
    var pending by remember(fontSize) { mutableFloatStateOf(fontSize) }
    val readerTheme by prefs.readerTheme.collectAsState(initial = ReaderPalette.LIGHT.colors)
    val family by prefs.fontFamily.collectAsState(initial = "system")
    val lineHeight by prefs.lineHeightMultiplier.collectAsState(initial = 1.55f)
    val margin by prefs.pageMarginDp.collectAsState(initial = 18f)
    val justified by prefs.justifiedText.collectAsState(initial = false)
    val keepOn by prefs.keepScreenAwake.collectAsState(initial = false)
    val appTheme by prefs.appTheme.collectAsState(initial = "system")
    val highContrast by prefs.highContrast.collectAsState(initial = false)
    val reduceMotion by prefs.reduceMotion.collectAsState(initial = false)
    val layout by prefs.libraryLayout.collectAsState(initial = "grid")
    val hideFinished by prefs.hideFinished.collectAsState(initial = false)
    val sortRecent by prefs.sortRecent.collectAsState(initial = true)
    val continuous by prefs.continuousScroll.collectAsState(initial = true)
    val orientation by prefs.readerOrientation.collectAsState(initial = "auto")
    val providers by prefs.catalogProviders.collectAsState(initial = CatalogProviderRegistry.decode(null))
    val libgenDisclaimer by prefs.libgenDisclaimer.collectAsState(initial = LibgenDisclaimer.NOT_ACCEPTED)
    var showLibgenDisclaimer by remember { mutableStateOf(false) }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler(section != null) { section = null }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).then(modifier)) {
        Text(stringResource(R.string.back), Modifier.clickable { if (section != null) section = null else onBack() }.padding(vertical = 12.dp).heightIn(min = 48.dp), color = MaterialTheme.colorScheme.primary)
        if (section == null) {
            Text(stringResource(R.string.nav_settings), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.settings_description), modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
            listOf(R.string.appearance to R.string.appearance_description, R.string.reading to R.string.reading_description, R.string.accessibility to R.string.accessibility_description, R.string.library to R.string.library_description, R.string.providers to R.string.providers_description, R.string.about to R.string.about_description).forEach { (title, description) ->
                ListItem(headlineContent = { Text(stringResource(title)) }, supportingContent = { Text(stringResource(description)) }, modifier = Modifier.clickable { section = when (title) { R.string.appearance -> "appearance"; R.string.reading -> "reading"; R.string.accessibility -> "accessibility"; R.string.library -> "library"; R.string.providers -> "providers"; else -> "about" } }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background))
            }
        } else when (section) {
            "appearance" -> {
                SettingHeading(R.string.appearance)
                Text(stringResource(R.string.app_theme), modifier = Modifier.padding(top = 16.dp))
                listOf("system" to R.string.theme_system, "light" to R.string.theme_light, "dark" to R.string.theme_dark_app, "amoled" to R.string.theme_amoled_app).forEach { (value, label) ->
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(appTheme == value, { scope.launch { prefs.setAppTheme(value) } }); Text(stringResource(label)) }
                }
            }
            "accessibility" -> {
                SettingHeading(R.string.accessibility)
                SettingSwitch(stringResource(R.string.high_contrast), stringResource(R.string.high_contrast_description), highContrast) { scope.launch { prefs.setHighContrast(it) } }
                SettingSwitch(stringResource(R.string.reduce_motion), stringResource(R.string.reduce_motion_description), reduceMotion) { scope.launch { prefs.setReduceMotion(it) } }
            }
            "library" -> {
                SettingHeading(R.string.library)
                listOf("grid" to R.string.layout_grid, "list" to R.string.layout_list).forEach { (value, label) -> Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(layout == value, { scope.launch { prefs.setLibraryLayout(value) } }); Text(stringResource(label)) } }
                SettingSwitch(stringResource(R.string.hide_finished), "", hideFinished) { scope.launch { prefs.setHideFinished(it) } }
                SettingSwitch(stringResource(R.string.default_sort), "", sortRecent) { scope.launch { prefs.setSortRecent(it) } }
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
                SettingHeading(R.string.providers)
                Text(stringResource(R.string.providers_description), modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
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
                Text(stringResource(R.string.providers_pending_note), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
            }
            "about" -> { SettingHeading(R.string.about); Text(stringResource(R.string.app_name), modifier = Modifier.padding(top = 16.dp)); Text(stringResource(R.string.empty_description)) }
            else -> {
                SettingHeading(R.string.reading_settings)
                Text(stringResource(R.string.preferences_follow), modifier = Modifier.padding(top = 8.dp, bottom = 18.dp))
                Text(stringResource(R.string.font_size, pending.toInt()))
                Slider(pending, { pending = it }, onValueChangeFinished = { scope.launch { prefs.setFontSize(pending) } }, valueRange = 14f..30f)
                Text(stringResource(R.string.reader_theme), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderPalette.entries.forEach { palette ->
                        val label = stringResource(when (palette) { ReaderPalette.LIGHT -> R.string.reader_theme_light_label; ReaderPalette.SEPIA -> R.string.reader_theme_sepia_label; ReaderPalette.DARK -> R.string.reader_theme_dark_label; ReaderPalette.AMOLED -> R.string.reader_theme_amoled_label })
                        val selected = readerTheme == palette.colors
                        Surface(Modifier.weight(1f).height(72.dp).border(if (selected) 2.dp else 0.dp, if (selected) Color(0xFFE6B96A) else Color.Transparent, RoundedCornerShape(12.dp)).clickable { scope.launch { prefs.setReaderTheme(palette) } }, color = Color(palette.colors.background), shape = RoundedCornerShape(12.dp)) {
                            Box(Modifier.semantics { contentDescription = label }.heightIn(min = 48.dp), contentAlignment = Alignment.Center) { Text(stringResource(if (selected) R.string.reader_palette_selected else R.string.reader_palette_unselected), color = Color(palette.colors.foreground), fontSize = 22.sp) }
                        }
                    }
                }
                Text(stringResource(R.string.reader_settings_epub_only), modifier = Modifier.padding(top = 8.dp))
                Text(stringResource(R.string.font_family))
                Row { listOf("system", "serif", "sans").forEach { option ->
                    val label = when (option) { "system" -> R.string.font_family_system; "serif" -> R.string.font_family_serif; else -> R.string.font_family_sans }
                    FilterChip(family == option, { scope.launch { prefs.setFontFamily(option) } }, label = { Text(stringResource(label)) })
                } }
                Text(stringResource(R.string.line_spacing)); var pendingLine by remember(lineHeight) { mutableFloatStateOf(lineHeight) }
                Slider(pendingLine, { pendingLine = it }, onValueChangeFinished = { scope.launch { prefs.setLineHeight(pendingLine) } }, valueRange = 1.2f..2f)
                Text(stringResource(R.string.margins)); var pendingMargin by remember(margin) { mutableFloatStateOf(margin) }
                Slider(pendingMargin, { pendingMargin = it }, onValueChangeFinished = { scope.launch { prefs.setPageMargin(pendingMargin) } }, valueRange = 8f..36f)
                SettingSwitch(stringResource(R.string.align_justified), "", justified) { scope.launch { prefs.setJustified(it) } }
                SettingSwitch(stringResource(R.string.keep_screen_on), "", keepOn) { scope.launch { prefs.setKeepScreenOn(it) } }
                SettingSwitch(stringResource(R.string.continuous_scroll), "", continuous) { scope.launch { prefs.setContinuousScroll(it) } }
                Text(stringResource(R.string.orientation))
                listOf("auto" to R.string.orientation_auto, "portrait" to R.string.orientation_portrait, "landscape" to R.string.orientation_landscape).forEach { (value, label) -> Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(orientation == value, { scope.launch { prefs.setReaderOrientation(value) } }); Text(stringResource(label)) } }
                Text(stringResource(R.string.dyslexia_note), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable private fun SettingHeading(resource: Int) { Text(stringResource(resource), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground) }
@Composable private fun SettingSwitch(title: String, summary: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.bodySmall) }
        Switch(checked, onChecked)
    }
}
