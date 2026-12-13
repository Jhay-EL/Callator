package com.callator.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.callator.data.AiSuggestionEngine
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.AppSettings
import com.callator.data.CallAudioSourceOption
import com.callator.data.LiveTranslationEngine
import com.callator.data.RingtoneMode
import com.callator.network.Gemma4ModelStatus
import com.callator.network.OnDeviceAiStatus
import com.callator.network.OnDeviceLocalStatus
import com.callator.network.ParakeetModelStatus

enum class SettingsPage(
    val title: String,
    val subtitle: String? = null,
) {
    Root(title = "Settings"),
    Translation(
        title = "Live Translation",
        subtitle = "On-device engine & call context",
    ),
    Ringtone(
        title = "Call Ringtone",
        subtitle = "Incoming call sound & vibration",
    ),
    AiSuggestions(
        title = "AI Reply Suggestions",
        subtitle = "Tone, language, engine & on-device model",
    ),
    AudioSource(
        title = "Audio Capture",
        subtitle = "Shizuku call audio source",
    ),
}

@Composable
fun SettingsScreen(
    currentPage: SettingsPage,
    settings: AppSettings,
    onDeviceStatus: OnDeviceAiStatus,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    gemma4Status: Gemma4ModelStatus,
    parakeetStatus: ParakeetModelStatus,
    isRingtonePreviewPlaying: Boolean,
    onNavigate: (SettingsPage) -> Unit,
    onSelectTranslationEngine: (LiveTranslationEngine) -> Unit,
    onToggleUseAiNotesForTranslation: (Boolean) -> Unit,
    onToggleLocalTtsPlayback: (Boolean) -> Unit,
    onPrepareOnDeviceLocalTranslation: () -> Unit,
    onImportGemma4FromEdgeGallery: () -> Unit,
    onPickGemma4File: () -> Unit,
    onDownloadGemma4: () -> Unit,
    onWarmupGemma4: () -> Unit,
    onUnloadGemma4: () -> Unit,
    onCancelGemma4Transfer: () -> Unit,
    onDeleteGemma4: () -> Unit,
    onDownloadParakeet: () -> Unit,
    onCancelParakeetDownload: () -> Unit,
    onWarmupParakeet: () -> Unit,
    onUnloadParakeet: () -> Unit,
    onDeleteParakeet: () -> Unit,
    onSelectRingtoneMode: (RingtoneMode) -> Unit,
    onPickCustomRingtone: () -> Unit,
    onToggleRingtonePreview: () -> Unit,
    onStopRingtonePreview: () -> Unit,
    onToggleVibrateOnRing: (Boolean) -> Unit,
    onSelectAudioSource: (CallAudioSourceOption) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onToggleAutoRecord: (Boolean) -> Unit,
    onToggleShowOriginal: (Boolean) -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
    onSelectAiSuggestionLanguage: (AiSuggestionLanguage) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectAiSuggestionEngine: (AiSuggestionEngine) -> Unit,
    onPrepareOnDeviceAi: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = currentPage,
        transitionSpec = {
            val forward = targetState != SettingsPage.Root
            val duration = 220
            if (forward) {
                (slideInHorizontally(tween(duration)) { it / 5 } + fadeIn(tween(duration))) togetherWith
                    (slideOutHorizontally(tween(duration)) { -it / 8 } + fadeOut(tween(duration / 2)))
            } else {
                (slideInHorizontally(tween(duration)) { -it / 5 } + fadeIn(tween(duration))) togetherWith
                    (slideOutHorizontally(tween(duration)) { it / 8 } + fadeOut(tween(duration / 2)))
            }
        },
        label = "settings_subpage_transition",
        modifier = modifier.fillMaxSize(),
    ) { page ->
        when (page) {
            SettingsPage.Root -> SettingsRootPage(
                settings = settings,
                onDeviceStatus = onDeviceStatus,
                onDeviceLocalStatus = onDeviceLocalStatus,
                onNavigate = onNavigate,
                onToggleAutoStart = onToggleAutoStart,
                onToggleShowOriginal = onToggleShowOriginal,
                onToggleAutoRecord = onToggleAutoRecord,
            )

            SettingsPage.Translation -> TranslationSubPage(
                settings = settings,
                onDeviceLocalStatus = onDeviceLocalStatus,
                gemma4Status = gemma4Status,
                parakeetStatus = parakeetStatus,
                onSelectTranslationEngine = onSelectTranslationEngine,
                onToggleUseAiNotesForTranslation = onToggleUseAiNotesForTranslation,
                onToggleLocalTtsPlayback = onToggleLocalTtsPlayback,
                onPrepareOnDeviceLocalTranslation = onPrepareOnDeviceLocalTranslation,
                onImportGemma4FromEdgeGallery = onImportGemma4FromEdgeGallery,
                onPickGemma4File = onPickGemma4File,
                onDownloadGemma4 = onDownloadGemma4,
                onWarmupGemma4 = onWarmupGemma4,
                onUnloadGemma4 = onUnloadGemma4,
                onCancelGemma4Transfer = onCancelGemma4Transfer,
                onDeleteGemma4 = onDeleteGemma4,
                onDownloadParakeet = onDownloadParakeet,
                onCancelParakeetDownload = onCancelParakeetDownload,
                onWarmupParakeet = onWarmupParakeet,
                onUnloadParakeet = onUnloadParakeet,
                onDeleteParakeet = onDeleteParakeet,
            )

            SettingsPage.Ringtone -> RingtoneSubPage(
                settings = settings,
                isPreviewPlaying = isRingtonePreviewPlaying,
                onSelectRingtoneMode = onSelectRingtoneMode,
                onPickCustomRingtone = onPickCustomRingtone,
                onTogglePreview = onToggleRingtonePreview,
                onStopPreview = onStopRingtonePreview,
                onToggleVibrateOnRing = onToggleVibrateOnRing,
            )

            SettingsPage.AiSuggestions -> AiSuggestionsSubPage(
                settings = settings,
                onDeviceStatus = onDeviceStatus,
                gemma4Status = gemma4Status,
                onToggleAiSuggestions = onToggleAiSuggestions,
                onSelectAiSuggestionLanguage = onSelectAiSuggestionLanguage,
                onSelectAiSuggestionTone = onSelectAiSuggestionTone,
                onSelectAiSuggestionEngine = onSelectAiSuggestionEngine,
                onPrepareOnDeviceAi = onPrepareOnDeviceAi,
            )

            SettingsPage.AudioSource -> AudioSourceSubPage(
                selectedSource = settings.audioSourceOption,
                onSelectAudioSource = onSelectAudioSource,
            )
        }
    }
}

@Composable
private fun SettingsRootPage(
    settings: AppSettings,
    onDeviceStatus: OnDeviceAiStatus,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    onNavigate: (SettingsPage) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onToggleShowOriginal: (Boolean) -> Unit,
    onToggleAutoRecord: (Boolean) -> Unit,
) {
    val translationSummary = if (onDeviceLocalStatus is OnDeviceLocalStatus.Downloading) {
        "${settings.translationEngine.shortLabel} · Downloading models..."
    } else {
        settings.translationEngine.shortLabel
    }
    val aiSummary = when {
        !settings.aiSuggestionsEnabled -> "Off"
        onDeviceStatus is OnDeviceAiStatus.Downloading ->
            "${settings.aiSuggestionEngine.shortLabel} · Downloading model..."
        else -> "${settings.aiSuggestionEngine.shortLabel} · ${settings.aiSuggestionTone.chipLabel} · ${settings.aiSuggestionLanguage.shortLabel}"
    }

    val audioSummary = when (settings.audioSourceOption) {
        CallAudioSourceOption.VOICE_DOWNLINK -> "VOICE_DOWNLINK · Caller only"
        CallAudioSourceOption.VOICE_CALL -> "VOICE_CALL · Fallback"
    }

    val ringtoneSummary = "Managed by system · Modes & DND"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            OneUiSettingsGroup("Calls & Translation") {
                SettingsNavRow(
                    icon = Icons.Default.Translate,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Live Translation Engine",
                    subtitle = translationSummary,
                ) { onNavigate(SettingsPage.Translation) }
                OneUiSettingsDivider()
                SettingsNavRow(
                    icon = Icons.Default.NotificationsActive,
                    iconTint = Color(0xFF60BBE8),
                    title = "Call Ringtone",
                    subtitle = ringtoneSummary,
                ) { onNavigate(SettingsPage.Ringtone) }
                OneUiSettingsDivider()
                SettingsSwitchRow(
                    icon = Icons.Default.AutoAwesome,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Auto-translate active calls",
                    subtitle = "Start live translation automatically on answer",
                    checked = settings.autoStartTranslation,
                    onCheckedChange = onToggleAutoStart,
                )
                OneUiSettingsDivider()
                SettingsSwitchRow(
                    icon = Icons.Default.Subtitles,
                    iconTint = Color(0xFF60BBE8),
                    title = "Show original caller speech",
                    subtitle = "Display live caller transcript alongside English",
                    checked = settings.showOriginalSpeech,
                    onCheckedChange = onToggleShowOriginal,
                )
                OneUiSettingsDivider()
                SettingsSwitchRow(
                    icon = Icons.Default.FiberManualRecord,
                    iconTint = MaterialTheme.colorScheme.error,
                    title = "Auto-record full calls",
                    subtitle = "Save call audio as WAV automatically",
                    checked = settings.autoRecordCalls,
                    onCheckedChange = onToggleAutoRecord,
                )
            }
        }

        item {
            OneUiSettingsGroup("Intelligence & System") {
                SettingsNavRow(
                    icon = Icons.Default.Assistant,
                    iconTint = Color(0xFFA794F2),
                    title = "AI Reply Suggestions",
                    subtitle = aiSummary,
                ) { onNavigate(SettingsPage.AiSuggestions) }
                OneUiSettingsDivider()
                SettingsNavRow(
                    icon = Icons.Default.GraphicEq,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Audio Capture",
                    subtitle = audioSummary,
                ) { onNavigate(SettingsPage.AudioSource) }
            }
        }
    }
}

@Composable
private fun TranslationSubPage(
    settings: AppSettings,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    gemma4Status: Gemma4ModelStatus,
    parakeetStatus: ParakeetModelStatus,
    onSelectTranslationEngine: (LiveTranslationEngine) -> Unit,
    onToggleUseAiNotesForTranslation: (Boolean) -> Unit,
    onToggleLocalTtsPlayback: (Boolean) -> Unit,
    onPrepareOnDeviceLocalTranslation: () -> Unit,
    onImportGemma4FromEdgeGallery: () -> Unit,
    onPickGemma4File: () -> Unit,
    onDownloadGemma4: () -> Unit,
    onWarmupGemma4: () -> Unit,
    onUnloadGemma4: () -> Unit,
    onCancelGemma4Transfer: () -> Unit,
    onDeleteGemma4: () -> Unit,
    onDownloadParakeet: () -> Unit,
    onCancelParakeetDownload: () -> Unit,
    onWarmupParakeet: () -> Unit,
    onUnloadParakeet: () -> Unit,
    onDeleteParakeet: () -> Unit,
) {
    val engines = LiveTranslationEngine.entries

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            OneUiSettingsGroup("On-Device Translation Engine") {
                engines.forEachIndexed { index, engine ->
                    if (index > 0) OneUiSettingsDivider()
                    SettingsRadioRow(
                        title = engine.shortLabel,
                        subtitle = engine.description,
                        selected = settings.translationEngine == engine,
                        enabled = true,
                    ) { onSelectTranslationEngine(engine) }
                }
            }
        }

        item {
            OneUiSettingsGroup("Voice Output") {
                SettingsSwitchRow(
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    iconTint = Color(0xFFA794F2),
                    title = "Spoken English Output (Offline TTS)",
                    subtitle = "Optional audio playback of translated caller speech (also toggleable mid-call).",
                    checked = settings.localTtsPlaybackEnabled,
                    onCheckedChange = onToggleLocalTtsPlayback,
                )
            }
        }

        item {
            OneUiSettingsGroup("Context & Grounding") {
                SettingsSwitchRow(
                    icon = Icons.Default.AutoAwesome,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Use AI Notes as context",
                    subtitle = when (settings.translationEngine) {
                        LiveTranslationEngine.ON_DEVICE_FAST ->
                            "Provides optional AI Notes grounding if translation falls back to Gemini Nano. AI Notes always feed AI Reply Suggestions."
                        LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO ->
                            "Always enabled automatically when Nano Context Translation is selected."
                        LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO ->
                            "Feeds AI Notes names & terminology into Gemma 4 E2B translation prompts."
                        LiveTranslationEngine.ON_DEVICE_PARAKEET_V3 ->
                            "Feeds AI Notes names & terminology into Gemma 4 / ML Kit translation after Parakeet v3 transcription."
                    },
                    checked = settings.useAiNotesForTranslation ||
                        (settings.translationEngine == LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO),
                    onCheckedChange = onToggleUseAiNotesForTranslation,
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Parakeet TDT v3 + Silero VAD (~640 MB)")
                ParakeetModelCard(
                    status = parakeetStatus,
                    onDownload = onDownloadParakeet,
                    onCancelDownload = onCancelParakeetDownload,
                    onWarmup = onWarmupParakeet,
                    onUnload = onUnloadParakeet,
                    onDelete = onDeleteParakeet,
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Gemma 4 E2B Audio (~2.59 GB)")
                Gemma4AudioModelCard(
                    status = gemma4Status,
                    onImportEdgeGallery = onImportGemma4FromEdgeGallery,
                    onPickFile = onPickGemma4File,
                    onDownload = onDownloadGemma4,
                    onWarmup = onWarmupGemma4,
                    onUnload = onUnloadGemma4,
                    onCancelTransfer = onCancelGemma4Transfer,
                    onDelete = onDeleteGemma4,
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Offline Speech & Translation")
                OnDeviceLocalTranslationStatusCard(
                    status = onDeviceLocalStatus,
                    onAction = onPrepareOnDeviceLocalTranslation,
                )
            }
        }
    }
}

@Composable
private fun ParakeetModelCard(
    status: ParakeetModelStatus,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onWarmup: () -> Unit,
    onUnload: () -> Unit,
    onDelete: () -> Unit,
) {
    val (headline, detail, accentColor) = when (status) {
        ParakeetModelStatus.Checking -> Triple(
            "Checking Parakeet v3 + Silero VAD...",
            "Scanning local app storage for ONNX weights.",
            MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ParakeetModelStatus.NotInstalled -> Triple(
            "Parakeet TDT v3 not downloaded",
            "Download ~640 MB (Silero VAD + Parakeet v3 INT8, Italian & English) for fast in-process call speech recognition.",
            MaterialTheme.colorScheme.primary,
        )

        is ParakeetModelStatus.Downloading -> {
            val pct = status.totalBytes?.takeIf { it > 0L }?.let { total ->
                " (${((status.downloadedBytes * 100L) / total).coerceIn(0L, 100L)}%)"
            }.orEmpty()
            Triple(
                "Downloading ${status.fileIndex}/${status.totalFiles}: ${status.fileLabel}$pct",
                "Resumable download directly from official releases.",
                MaterialTheme.colorScheme.primary,
            )
        }

        is ParakeetModelStatus.ReadyOnDisk -> Triple(
            "Parakeet v3 ready (${status.totalSizeBytes / (1024 * 1024)} MB)",
            "Auto-loads on ring/dial and stays warm for 5 minutes after each call.",
            MaterialTheme.colorScheme.primary,
        )

        is ParakeetModelStatus.Initializing -> Triple(
            "Loading Parakeet v3 + Silero VAD...",
            "Preparing ONNX Runtime session in memory.",
            Color(0xFFF59E0B),
        )

        is ParakeetModelStatus.WarmReady -> Triple(
            "Parakeet v3 warm & ready",
            "Loaded in memory (${status.totalSizeBytes / (1024 * 1024)} MB on disk) for instant call start.",
            Color(0xFF22C55E),
        )

        is ParakeetModelStatus.Error -> Triple(
            "Parakeet v3 error",
            status.message,
            MaterialTheme.colorScheme.error,
        )
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (status is ParakeetModelStatus.Downloading) {
                val total = status.totalBytes
                if ((total != null) && (total > 0L)) {
                    LinearProgressIndicator(
                        progress = { (status.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            } else if (status is ParakeetModelStatus.Initializing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (status) {
                    is ParakeetModelStatus.NotInstalled, is ParakeetModelStatus.Error -> {
                        FilledTonalButton(
                            onClick = onDownload,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download (~640 MB)")
                        }
                    }

                    is ParakeetModelStatus.Downloading -> {
                        FilledTonalButton(
                            onClick = onCancelDownload,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cancel")
                        }
                    }

                    is ParakeetModelStatus.ReadyOnDisk -> {
                        FilledTonalButton(
                            onClick = onWarmup,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pre-Load")
                        }
                        FilledTonalButton(
                            onClick = onDelete,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete Parakeet model",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    is ParakeetModelStatus.WarmReady -> {
                        FilledTonalButton(
                            onClick = onUnload,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Unload RAM")
                        }
                        FilledTonalButton(
                            onClick = onDelete,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete Parakeet model",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun Gemma4AudioModelCard(
    status: Gemma4ModelStatus,
    onImportEdgeGallery: () -> Unit,
    onPickFile: () -> Unit,
    onDownload: () -> Unit,
    onWarmup: () -> Unit,
    onUnload: () -> Unit,
    onCancelTransfer: () -> Unit,
    onDelete: () -> Unit,
) {
    val isReady = (status is Gemma4ModelStatus.ReadyOnDisk) || (status is Gemma4ModelStatus.WarmReady)
    val isError = status is Gemma4ModelStatus.Error
    val edgeCandidate = when (status) {
        is Gemma4ModelStatus.NotDownloaded -> status.edgeGalleryCandidate
        is Gemma4ModelStatus.Error -> status.edgeGalleryCandidate
        else -> null
    }

    val statusText = when (status) {
        Gemma4ModelStatus.Checking -> "Checking local Gemma 4 E2B storage..."
        is Gemma4ModelStatus.NotDownloaded -> if (status.edgeGalleryCandidate != null) {
            val sizeMb = status.edgeGalleryCandidate.sizeBytes / (1024f * 1024f)
            "Found in Edge Gallery (%.0f MB). Ready to import via Shizuku.".format(sizeMb)
        } else {
            "Not installed. Import from Edge Gallery, pick a .litertlm file, or download (~2.59 GB)."
        }
        is Gemma4ModelStatus.Transferring -> {
            val total = status.totalBytes
            val dlMb = status.transferredBytes / (1024f * 1024f)
            if ((total != null) && (total > 0L)) {
                val totalMb = total / (1024f * 1024f)
                "%s (%.0f / %.0f MB)".format(status.summary, dlMb, totalMb)
            } else {
                "%s (%.0f MB)".format(status.summary, dlMb)
            }
        }
        is Gemma4ModelStatus.ReadyOnDisk -> {
            val sizeMb = status.modelSizeBytes / (1024f * 1024f)
            "Installed (%.0f MB). Auto-initializes when a call rings.".format(sizeMb)
        }
        is Gemma4ModelStatus.Initializing -> "Initializing Gemma 4 E2B on hardware..."
        is Gemma4ModelStatus.WarmReady -> {
            val sizeMb = status.modelSizeBytes / (1024f * 1024f)
            "Warm & Ready (${status.backendLabel} · %.0f MB)".format(sizeMb)
        }
        is Gemma4ModelStatus.Error -> status.message
    }

    val progressFraction = if (status is Gemma4ModelStatus.Transferring) {
        val total = status.totalBytes
        if ((total != null) && (total > 0L)) {
            (status.transferredBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
    } else {
        null
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = if (isReady) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Gemma 4 E2B Multimodal (.litertlm)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            if ((status is Gemma4ModelStatus.Transferring) || (status is Gemma4ModelStatus.Initializing)) {
                if (progressFraction != null) {
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                when (status) {
                    is Gemma4ModelStatus.NotDownloaded,
                    is Gemma4ModelStatus.Error,
                    -> {
                        if (edgeCandidate != null) {
                            FilledTonalButton(
                                onClick = onImportEdgeGallery,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Edge Gallery", style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            FilledTonalButton(
                                onClick = onDownload,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Download", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        FilledTonalButton(
                            onClick = onPickFile,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Pick File", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    is Gemma4ModelStatus.Transferring -> {
                        FilledTonalButton(
                            onClick = onCancelTransfer,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Cancel", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    is Gemma4ModelStatus.ReadyOnDisk -> {
                        FilledTonalButton(
                            onClick = onWarmup,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Pre-Load", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(
                            onClick = onDelete,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Delete", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    is Gemma4ModelStatus.WarmReady -> {
                        FilledTonalButton(
                            onClick = onUnload,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Unload", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(
                            onClick = onDelete,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Delete", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Gemma4ModelStatus.Checking,
                    is Gemma4ModelStatus.Initializing,
                    -> Unit
                }
            }
        }
    }
}

@Composable
private fun OnDeviceLocalTranslationStatusCard(
    status: OnDeviceLocalStatus,
    onAction: () -> Unit,
) {
    val actionLabel = when (status) {
        is OnDeviceLocalStatus.Downloadable -> "Download"
        is OnDeviceLocalStatus.Ready,
        is OnDeviceLocalStatus.Unavailable,
        is OnDeviceLocalStatus.Downloading,
        is OnDeviceLocalStatus.Error,
        -> "Refresh"
        OnDeviceLocalStatus.Checking -> null
    }
    val progressFraction = if (status is OnDeviceLocalStatus.Downloading) {
        val total = status.totalBytes
        if ((total != null) && (total > 0L)) {
            (status.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
    } else {
        null
    }
    OnDeviceModelStatusCard(
        title = "Offline Speech & Translation",
        statusText = formatOnDeviceLocalStatus(status),
        isReady = status is OnDeviceLocalStatus.Ready,
        isError = (status is OnDeviceLocalStatus.Error) || (status is OnDeviceLocalStatus.Unavailable),
        actionLabel = actionLabel,
        isDownloadAction = status is OnDeviceLocalStatus.Downloadable,
        isDownloading = status is OnDeviceLocalStatus.Downloading,
        progressFraction = progressFraction,
        onAction = onAction,
    )
}

private fun formatOnDeviceLocalStatus(status: OnDeviceLocalStatus): String = when (status) {
    OnDeviceLocalStatus.Checking -> "Checking on-device speech & translation models..."
    is OnDeviceLocalStatus.Ready -> "${status.asrModeLabel} · ${status.translatorLabel}"
    is OnDeviceLocalStatus.Downloadable -> status.summary
    is OnDeviceLocalStatus.Downloading -> {
        val total = status.totalBytes
        if ((total != null) && (total > 0L)) {
            val dlMb = status.downloadedBytes / (1024f * 1024f)
            val totalMb = total / (1024f * 1024f)
            "%s (%.1f / %.1f MB)".format(status.summary, dlMb, totalMb)
        } else {
            status.summary
        }
    }
    is OnDeviceLocalStatus.Unavailable -> status.reason
    is OnDeviceLocalStatus.Error -> status.message
}

@Composable
private fun RingtoneSubPage(
    settings: AppSettings,
    isPreviewPlaying: Boolean,
    onSelectRingtoneMode: (RingtoneMode) -> Unit,
    onPickCustomRingtone: () -> Unit,
    onTogglePreview: () -> Unit,
    onStopPreview: () -> Unit,
    onToggleVibrateOnRing: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        onDispose { onStopPreview() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.NotificationsActive,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = "Managed by System",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = "Incoming call ringtones and vibration are handled by Android Telecom so your phone profiles, Samsung Modes & Routines, and Do Not Disturb contact rules work natively.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_SOUND_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    },
                                )
                            }
                        },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Open Sound & Vibration Settings")
                    }
                }
            }
        }
    }
}

@Composable
private fun AiSuggestionsSubPage(
    settings: AppSettings,
    onDeviceStatus: OnDeviceAiStatus,
    gemma4Status: Gemma4ModelStatus,
    onToggleAiSuggestions: (Boolean) -> Unit,
    onSelectAiSuggestionLanguage: (AiSuggestionLanguage) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectAiSuggestionEngine: (AiSuggestionEngine) -> Unit,
    onPrepareOnDeviceAi: () -> Unit,
) {
    val bannerColor by animateColorAsState(
        targetValue = if (settings.aiSuggestionsEnabled) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        label = "ai_suggestions_banner_color",
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Surface(
                color = bannerColor,
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleAiSuggestions(!settings.aiSuggestionsEnabled) },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Use AI reply suggestions",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Draft live reply ideas from your AI Notes during calls",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.aiSuggestionsEnabled,
                        onCheckedChange = onToggleAiSuggestions,
                        colors = oneUiSwitchColors(),
                    )
                }
            }
        }

        item {
            val tones = AiSuggestionTone.entries
            OneUiSettingsGroup("Reply Tone") {
                tones.forEachIndexed { index, tone ->
                    if (index > 0) OneUiSettingsDivider()
                    SettingsRadioRow(
                        title = tone.shortLabel,
                        subtitle = tone.description,
                        selected = settings.aiSuggestionTone == tone,
                        enabled = settings.aiSuggestionsEnabled,
                    ) { onSelectAiSuggestionTone(tone) }
                }
            }
        }

        item {
            val languages = AiSuggestionLanguage.entries
            OneUiSettingsGroup("Suggestion Language") {
                languages.forEachIndexed { index, language ->
                    if (index > 0) OneUiSettingsDivider()
                    SettingsRadioRow(
                        title = language.shortLabel,
                        subtitle = language.description,
                        selected = settings.aiSuggestionLanguage == language,
                        enabled = settings.aiSuggestionsEnabled,
                    ) { onSelectAiSuggestionLanguage(language) }
                }
            }
        }

        item {
            val engines = AiSuggestionEngine.entries
            OneUiSettingsGroup("Reply Engine") {
                engines.forEachIndexed { index, engine ->
                    if (index > 0) OneUiSettingsDivider()
                    val subtitle = if (engine == AiSuggestionEngine.GEMMA4) {
                        when (gemma4Status) {
                            is Gemma4ModelStatus.WarmReady ->
                                "${engine.description} Ready (${gemma4Status.backendLabel})."
                            is Gemma4ModelStatus.ReadyOnDisk ->
                                "${engine.description} Downloaded on device."
                            is Gemma4ModelStatus.Initializing ->
                                "${engine.description} Initializing..."
                            is Gemma4ModelStatus.Transferring ->
                                "${engine.description} Preparing model..."
                            else ->
                                "${engine.description} Prepare model under Live Translation -> Gemma 4 Audio Model."
                        }
                    } else {
                        engine.description
                    }
                    SettingsRadioRow(
                        title = engine.shortLabel,
                        subtitle = subtitle,
                        selected = settings.aiSuggestionEngine == engine,
                        enabled = settings.aiSuggestionsEnabled,
                    ) { onSelectAiSuggestionEngine(engine) }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("On-Device Model")
                OnDeviceAiStatusCard(
                    onDeviceStatus = onDeviceStatus,
                    onPrepareOnDeviceAi = onPrepareOnDeviceAi,
                )
            }
        }
    }
}

@Composable
private fun OnDeviceAiStatusCard(
    onDeviceStatus: OnDeviceAiStatus,
    onPrepareOnDeviceAi: () -> Unit,
) {
    val actionLabel = when (onDeviceStatus) {
        OnDeviceAiStatus.Downloadable -> "Download"
        OnDeviceAiStatus.Available,
        OnDeviceAiStatus.Unavailable,
        is OnDeviceAiStatus.Downloading,
        is OnDeviceAiStatus.Error,
        -> "Refresh"
        OnDeviceAiStatus.Checking -> null
    }
    val progressFraction = if (onDeviceStatus is OnDeviceAiStatus.Downloading) {
        val total = onDeviceStatus.totalBytes
        if ((total != null) && (total > 0L)) {
            (onDeviceStatus.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
    } else {
        null
    }
    OnDeviceModelStatusCard(
        title = "Gemini Nano (AICore)",
        statusText = formatOnDeviceStatus(onDeviceStatus),
        isReady = onDeviceStatus is OnDeviceAiStatus.Available,
        isError = onDeviceStatus is OnDeviceAiStatus.Error,
        actionLabel = actionLabel,
        isDownloadAction = onDeviceStatus is OnDeviceAiStatus.Downloadable,
        isDownloading = onDeviceStatus is OnDeviceAiStatus.Downloading,
        progressFraction = progressFraction,
        onAction = onPrepareOnDeviceAi,
    )
}

@Composable
private fun OnDeviceModelStatusCard(
    title: String,
    statusText: String,
    isReady: Boolean,
    isError: Boolean,
    actionLabel: String?,
    isDownloadAction: Boolean,
    isDownloading: Boolean,
    progressFraction: Float?,
    onAction: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = null,
                        tint = if (isReady) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(22.dp),
                    )
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }

                if (actionLabel != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onAction,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = if (isDownloadAction) {
                                Icons.Default.Download
                            } else {
                                Icons.Default.Refresh
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(actionLabel, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (isDownloading) {
                if (progressFraction != null) {
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun formatOnDeviceStatus(status: OnDeviceAiStatus): String = when (status) {
    OnDeviceAiStatus.Checking -> "Checking device availability..."
    OnDeviceAiStatus.Available -> "Ready on device"
    OnDeviceAiStatus.Downloadable -> "Available to download"
    is OnDeviceAiStatus.Downloading -> {
        val downloadedMb = status.downloadedBytes / (1024f * 1024f)
        val total = status.totalBytes
        when {
            (status.downloadedBytes == 0L) && status.waitingForDeviceConstraints ->
                "Queued in AICore (needs unmetered Wi-Fi, no VPN, or charger)."
            (total != null) && (total > 0L) -> {
                val totalMb = total / (1024f * 1024f)
                "Downloading (%.1f / %.1f MB)...".format(downloadedMb, totalMb)
            }
            else -> "Downloading (%.1f MB)...".format(downloadedMb)
        }
    }
    OnDeviceAiStatus.Unavailable -> "Unavailable on this device"
    is OnDeviceAiStatus.Error -> status.message
}

@Composable
private fun AudioSourceSubPage(
    selectedSource: CallAudioSourceOption,
    onSelectAudioSource: (CallAudioSourceOption) -> Unit,
) {
    val options = CallAudioSourceOption.entries

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            OneUiSettingsGroup("Shizuku Capture Source") {
                options.forEachIndexed { index, option ->
                    if (index > 0) OneUiSettingsDivider()
                    SettingsRadioRow(
                        title = option.label,
                        subtitle = option.description,
                        selected = selectedSource == option,
                        enabled = true,
                    ) { onSelectAudioSource(option) }
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Callator uses Shizuku to read the remote caller's audio stream without capturing your own microphone. Switch to VOICE_CALL only if live translations stay silent on your device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun OneUiSettingsGroup(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsSectionHeader(title)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content,
            )
        }
    }
}

@Composable
private fun OneUiSettingsDivider() {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        modifier = Modifier.padding(horizontal = 18.dp),
    )
}

@Composable
private fun oneUiSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = MaterialTheme.colorScheme.primary,
    checkedBorderColor = Color.Transparent,
    uncheckedThumbColor = Color(0xFFD1D5DB),
    uncheckedTrackColor = Color(0xFF3A3A42),
    uncheckedBorderColor = Color.Transparent,
)

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = oneUiSwitchColors(),
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SettingsRadioRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val contentAlpha = if (enabled) 1f else 0.48f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(
                selectedColor = MaterialTheme.colorScheme.primary,
                unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                disabledSelectedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                disabledUnselectedColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            ),
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            )
        }
    }
}
