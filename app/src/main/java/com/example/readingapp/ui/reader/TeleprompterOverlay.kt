package com.example.readingapp.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.R
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun TeleprompterOverlayLayer(
    status: TeleprompterStatus,
    config: TeleprompterConfig,
    chrome: ReaderChrome,
    reduceMotion: Boolean,
    controlsVisible: Boolean,
    panelOpen: Boolean,
    settingsOpen: Boolean,
    guideYFractionProvider: () -> Float,
    statusHint: String?,
    onTogglePlayPause: () -> Unit,
    onSpeedLiveChange: (Float) -> Unit,
    onSpeedCommit: (Float) -> Unit,
    onSpeedStep: (Int) -> Unit,
    onTapToPauseChange: (Boolean) -> Unit,
    onDoubleTapToResumeChange: (Boolean) -> Unit,
    onSwipeToResumeChange: (Boolean) -> Unit,
    onGuideEnabledChange: (Boolean) -> Unit,
    onToggleSettings: (Boolean) -> Unit,
    onOpenReaderMenu: () -> Unit,
    onExit: () -> Unit,
) {
    if (status == TeleprompterStatus.Off) return

    var hudExpanded by remember { mutableStateOf(true) }
    var interactionNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(status, settingsOpen, interactionNonce) {
        if (status == TeleprompterStatus.Playing && !settingsOpen) {
            hudExpanded = true
            delay(2_600L)
            hudExpanded = false
        } else {
            hudExpanded = true
        }
    }

    val enterFade: EnterTransition = if (reduceMotion) EnterTransition.None else fadeIn()
    val exitFade: ExitTransition = if (reduceMotion) ExitTransition.None else fadeOut()
    val enterSlide: EnterTransition = if (reduceMotion) EnterTransition.None else slideInVertically { it / 2 } + fadeIn()
    val exitSlide: ExitTransition = if (reduceMotion) ExitTransition.None else slideOutVertically { it / 2 } + fadeOut()

    Box(Modifier.fillMaxSize()) {
        // Subtle eye-tracking focus guide band; passes all touch events straight through.
        AnimatedVisibility(
            visible = config.guideEnabled && !controlsVisible && !panelOpen,
            enter = enterFade,
            exit = exitFade,
        ) {
            TeleprompterReadingGuide(chrome = chrome, yFractionProvider = guideYFractionProvider)
        }

        // Compact live-preview settings card — leaves upper screen open so user feels speed live.
        AnimatedVisibility(
            visible = settingsOpen && !panelOpen,
            enter = enterSlide,
            exit = exitSlide,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            TeleprompterSettingsCard(
                status = status,
                config = config,
                chrome = chrome,
                onTogglePlayPause = onTogglePlayPause,
                onSpeedLiveChange = onSpeedLiveChange,
                onSpeedCommit = onSpeedCommit,
                onSpeedStep = onSpeedStep,
                onTapToPauseChange = onTapToPauseChange,
                onDoubleTapToResumeChange = onDoubleTapToResumeChange,
                onSwipeToResumeChange = onSwipeToResumeChange,
                onGuideEnabledChange = onGuideEnabledChange,
                onClose = { onToggleSettings(false) },
            )
        }

        // Floating HUD pill (auto-collapses to a quiet corner badge during uninterrupted reading).
        val showFloatingHud = !settingsOpen && !controlsVisible && !panelOpen
        AnimatedVisibility(
            visible = showFloatingHud && hudExpanded,
            enter = enterSlide,
            exit = exitSlide,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val hintText = statusHint ?: when (status) {
                    TeleprompterStatus.Paused -> stringResource(
                        when {
                            config.doubleTapToResume && config.swipeToResume -> R.string.teleprompter_status_paused_both
                            config.doubleTapToResume -> R.string.teleprompter_status_paused_double_tap
                            config.swipeToResume -> R.string.teleprompter_status_paused_swipe
                            else -> R.string.teleprompter_status_paused
                        },
                    )
                    else -> null
                }
                if (hintText != null) {
                    Surface(
                        color = chrome.surface.copy(alpha = 0.94f),
                        contentColor = chrome.onSurface,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, chrome.surfaceVariant),
                        shadowElevation = 3.dp,
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        Text(
                            text = hintText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }

                TeleprompterFloatingBar(
                    status = status,
                    speedDpPerSec = config.speedDpPerSec,
                    chrome = chrome,
                    onTogglePlayPause = {
                        interactionNonce++
                        onTogglePlayPause()
                    },
                    onSpeedStep = { delta ->
                        interactionNonce++
                        onSpeedStep(delta)
                    },
                    onOpenSettings = { onToggleSettings(true) },
                    onOpenReaderMenu = onOpenReaderMenu,
                    onExit = onExit,
                )
            }
        }

        // Ultra-minimal corner badge while Playing undisturbed; tap to expand without pausing.
        AnimatedVisibility(
            visible = showFloatingHud && !hudExpanded && status == TeleprompterStatus.Playing,
            enter = enterFade,
            exit = exitFade,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 16.dp),
        ) {
            val expandLabel = stringResource(R.string.teleprompter_expand_controls)
            Surface(
                onClick = {
                    hudExpanded = true
                    interactionNonce++
                },
                color = chrome.surface.copy(alpha = 0.80f),
                contentColor = chrome.onSurface,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, chrome.surfaceVariant.copy(alpha = 0.85f)),
                shadowElevation = 3.dp,
                modifier = Modifier.semantics { contentDescription = expandLabel },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(chrome.accent),
                    )
                    Text(
                        text = TeleprompterMath.formatSpeedMultiplier(config.speedDpPerSec),
                        style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = chrome.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun TeleprompterReadingGuide(chrome: ReaderChrome, yFractionProvider: () -> Float) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxHeightPx = constraints.maxHeight.toFloat()
        Box(
            Modifier
                .fillMaxWidth()
                .offset {
                    val clampedFraction = yFractionProvider().coerceIn(
                        TeleprompterMath.GUIDE_START_FRACTION,
                        TeleprompterMath.GUIDE_END_FRACTION,
                    )
                    val maxOffsetPx = (maxHeightPx - 56.dp.toPx()).coerceAtLeast(0f)
                    val topOffsetPx = (maxHeightPx * clampedFraction).coerceAtMost(maxOffsetPx)
                    IntOffset(0, topOffsetPx.roundToInt())
                }
                .height(50.dp)
                .background(chrome.accent.copy(alpha = 0.07f)),
        ) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(chrome.accent.copy(alpha = 0.22f)),
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(chrome.accent.copy(alpha = 0.22f)),
            )
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp)
                    .size(width = 4.dp, height = 18.dp)
                    .clip(CircleShape)
                    .background(chrome.accent.copy(alpha = 0.55f)),
            )
        }
    }
}

@Composable
private fun TeleprompterFloatingBar(
    status: TeleprompterStatus,
    speedDpPerSec: Float,
    chrome: ReaderChrome,
    onTogglePlayPause: () -> Unit,
    onSpeedStep: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReaderMenu: () -> Unit,
    onExit: () -> Unit,
) {
    val isPlaying = status == TeleprompterStatus.Playing
    Surface(
        color = chrome.surface.copy(alpha = 0.96f),
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(30.dp),
        border = BorderStroke(1.dp, chrome.surfaceVariant),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Primary Play / Pause circular action
            Surface(
                onClick = onTogglePlayPause,
                color = chrome.accent,
                contentColor = chrome.accentOn,
                shape = CircleShape,
                modifier = Modifier
                    .size(44.dp)
                    .semantics {
                        contentDescription = if (isPlaying) "Pausar" else "Reproducir"
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isPlaying) {
                        PauseIcon(tint = chrome.accentOn)
                    } else {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.teleprompter_play),
                            tint = chrome.accentOn,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.width(4.dp))

            // Decrease speed
            IconButton(
                onClick = { onSpeedStep(-1) },
                enabled = speedDpPerSec > TeleprompterMath.MIN_SPEED_DP_PER_SEC + 0.5f,
                modifier = Modifier.size(40.dp),
            ) {
                MinusIcon(
                    tint = if (speedDpPerSec > TeleprompterMath.MIN_SPEED_DP_PER_SEC + 0.5f) {
                        chrome.onSurface
                    } else {
                        chrome.onSurfaceVariant.copy(alpha = 0.4f)
                    },
                    description = stringResource(R.string.teleprompter_slower),
                )
            }

            // Speed readout (tappable to open live settings card)
            Surface(
                onClick = onOpenSettings,
                color = chrome.surfaceVariant.copy(alpha = 0.7f),
                contentColor = chrome.onSurface,
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(
                    text = TeleprompterMath.formatSpeedMultiplier(speedDpPerSec),
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }

            // Increase speed
            IconButton(
                onClick = { onSpeedStep(1) },
                enabled = speedDpPerSec < TeleprompterMath.MAX_SPEED_DP_PER_SEC - 0.5f,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = stringResource(R.string.teleprompter_faster),
                    tint = if (speedDpPerSec < TeleprompterMath.MAX_SPEED_DP_PER_SEC - 0.5f) {
                        chrome.onSurface
                    } else {
                        chrome.onSurfaceVariant.copy(alpha = 0.4f)
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            // Open full live-preview teleprompter config
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.teleprompter_settings),
                    tint = chrome.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            // Explicitly open the full reader menu without tap ambiguity
            IconButton(
                onClick = onOpenReaderMenu,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    Icons.Filled.Menu,
                    contentDescription = stringResource(R.string.teleprompter_open_reader_menu),
                    tint = chrome.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            // Exit teleprompter mode
            IconButton(
                onClick = onExit,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.teleprompter_exit),
                    tint = chrome.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun TeleprompterSettingsCard(
    status: TeleprompterStatus,
    config: TeleprompterConfig,
    chrome: ReaderChrome,
    onTogglePlayPause: () -> Unit,
    onSpeedLiveChange: (Float) -> Unit,
    onSpeedCommit: (Float) -> Unit,
    onSpeedStep: (Int) -> Unit,
    onTapToPauseChange: (Boolean) -> Unit,
    onDoubleTapToResumeChange: (Boolean) -> Unit,
    onSwipeToResumeChange: (Boolean) -> Unit,
    onGuideEnabledChange: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val isPlaying = status == TeleprompterStatus.Playing
    var sliderSpeed by remember(config.speedDpPerSec) { mutableFloatStateOf(config.speedDpPerSec) }

    Surface(
        color = chrome.surface.copy(alpha = 0.97f),
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, chrome.surfaceVariant),
        shadowElevation = 8.dp,
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onTogglePlayPause,
                    color = chrome.accent,
                    contentColor = chrome.accentOn,
                    shape = CircleShape,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isPlaying) {
                            PauseIcon(tint = chrome.accentOn)
                        } else {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = stringResource(R.string.teleprompter_play),
                                tint = chrome.accentOn,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.teleprompter_title),
                            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                        )
                        Surface(
                            color = chrome.surfaceVariant,
                            contentColor = chrome.accent,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(
                                text = TeleprompterMath.formatSpeedMultiplier(sliderSpeed),
                                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (isPlaying) {
                        Text(
                            text = stringResource(R.string.teleprompter_live_preview_hint),
                            color = chrome.onSurfaceVariant,
                            style = TextStyle(fontSize = 12.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.reader_close_sheet),
                        tint = chrome.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // 1-tap human speed presets
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val presets = listOf(
                    TeleprompterPreset.VERY_SLOW to stringResource(R.string.teleprompter_preset_very_slow),
                    TeleprompterPreset.SLOW to stringResource(R.string.teleprompter_preset_slow),
                    TeleprompterPreset.NORMAL to stringResource(R.string.teleprompter_preset_normal),
                    TeleprompterPreset.FAST to stringResource(R.string.teleprompter_preset_fast),
                )
                presets.forEach { (preset, label) ->
                    val selected = abs(sliderSpeed - preset.speedDpPerSec) <= 2.5f
                    Surface(
                        onClick = {
                            sliderSpeed = preset.speedDpPerSec
                            onSpeedLiveChange(preset.speedDpPerSec)
                            onSpeedCommit(preset.speedDpPerSec)
                        },
                        color = if (selected) chrome.accent else chrome.surfaceVariant,
                        contentColor = if (selected) chrome.accentOn else chrome.onSurfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Fine speed slider with - / + steppers
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onSpeedStep(-1) },
                    modifier = Modifier.size(40.dp),
                ) {
                    MinusIcon(
                        tint = chrome.onSurface,
                        description = stringResource(R.string.teleprompter_slower),
                    )
                }
                Slider(
                    value = sliderSpeed,
                    onValueChange = {
                        sliderSpeed = it
                        onSpeedLiveChange(it)
                    },
                    onValueChangeFinished = {
                        onSpeedCommit(sliderSpeed)
                    },
                    valueRange = TeleprompterMath.MIN_SPEED_DP_PER_SEC..TeleprompterMath.MAX_SPEED_DP_PER_SEC,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = chrome.accent,
                        activeTrackColor = chrome.accent,
                        inactiveTrackColor = chrome.surfaceVariant,
                    ),
                )
                IconButton(
                    onClick = { onSpeedStep(1) },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.teleprompter_faster),
                        tint = chrome.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            TeleprompterSwitchRow(
                chrome = chrome,
                title = stringResource(R.string.teleprompter_tap_pause),
                subtitle = stringResource(R.string.teleprompter_tap_pause_desc),
                checked = config.tapToPause,
                onCheckedChange = onTapToPauseChange,
            )
            TeleprompterSwitchRow(
                chrome = chrome,
                title = stringResource(R.string.teleprompter_double_tap_resume),
                subtitle = stringResource(R.string.teleprompter_double_tap_resume_desc),
                checked = config.doubleTapToResume,
                onCheckedChange = onDoubleTapToResumeChange,
            )
            TeleprompterSwitchRow(
                chrome = chrome,
                title = stringResource(R.string.teleprompter_swipe_resume),
                subtitle = stringResource(R.string.teleprompter_swipe_resume_desc),
                checked = config.swipeToResume,
                onCheckedChange = onSwipeToResumeChange,
            )
            TeleprompterSwitchRow(
                chrome = chrome,
                title = stringResource(R.string.teleprompter_guide),
                subtitle = stringResource(R.string.teleprompter_guide_desc),
                checked = config.guideEnabled,
                onCheckedChange = onGuideEnabledChange,
            )
        }
    }
}

@Composable
private fun TeleprompterSwitchRow(
    chrome: ReaderChrome,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                color = chrome.onSurface,
                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
            )
            Text(
                text = subtitle,
                color = chrome.onSurfaceVariant,
                style = TextStyle(fontSize = 12.sp),
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = chrome.accentOn,
                checkedTrackColor = chrome.accent,
                uncheckedThumbColor = chrome.onSurfaceVariant,
                uncheckedTrackColor = chrome.surfaceVariant,
            ),
        )
    }
}

@Composable
private fun PauseIcon(tint: Color) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 3.5.dp, height = 14.dp)
                .clip(RoundedCornerShape(1.5.dp))
                .background(tint),
        )
        Box(
            Modifier
                .size(width = 3.5.dp, height = 14.dp)
                .clip(RoundedCornerShape(1.5.dp))
                .background(tint),
        )
    }
}

@Composable
private fun MinusIcon(tint: Color, description: String) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 13.dp, height = 2.dp)
                .clip(CircleShape)
                .background(tint),
        )
    }
}
