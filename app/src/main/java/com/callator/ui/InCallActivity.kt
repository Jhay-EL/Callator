package com.callator.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.callator.CallatorApplication
import com.callator.data.AiContextProfile
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallAudioSourceOption
import com.callator.data.CallIntentionPreset
import com.callator.network.ConnectionPhase
import com.callator.network.ReplySuggestion
import com.callator.service.CallTranslationService
import com.callator.service.CaptionEntry
import com.callator.service.SuggestionTurnGroup
import com.callator.telecom.ActiveCallState
import com.callator.telecom.CallNotificationHelper
import com.callator.telecom.CallUiStatus
import com.callator.ui.components.CallIntentionSheet
import com.callator.ui.theme.CallatorTheme
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

class InCallActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val app = application as CallatorApplication

        setContent {
            // Match the Samsung One UI dark palette used across the dialer screens.
            CallatorTheme(darkTheme = true, dynamicColor = false) {
                val activeCall by app.callRepository.activeCall.collectAsState()
                val translationUiState by app.translationController.uiState.collectAsState()
                val (
                    isTranslating,
                    isRecording,
                    phase,
                    statusNote,
                    errorMessage,
                    recordingError,
                    captions,
                    suggestions,
                    suggestionHistory,
                    isSuggesting,
                    suggestionError,
                    _,
                    activeIntention,
                    activeIntentionId,
                ) = translationUiState
                val (
                    _,
                    _,
                    _,
                    _,
                    _,
                    _,
                    audioSourceOption,
                    autoStartTranslation,
                    _,
                    showOriginalSpeech,
                    aiSuggestionsEnabled,
                    aiSuggestionLanguage,
                    aiSuggestionTone,
                    _,
                    localTtsPlaybackEnabled,
                ) = app.settingsRepository.settings.collectAsState().value
                val aiContextState by app.aiContextRepository.state.collectAsState()
                val (intentionPresets) = app.callIntentionRepository.state.collectAsState().value

                LaunchedEffect(activeCall) {
                    val call = activeCall
                    if ((call == null) || (call.status == CallUiStatus.DISCONNECTED)) {
                        delay(1200.milliseconds)
                        if ((app.callRepository.activeCall.value == null) ||
                            (app.callRepository.activeCall.value?.status == CallUiStatus.DISCONNECTED)
                        ) {
                            finish()
                        }
                    }
                }

                InCallScreen(
                    call = activeCall,
                    isTranslating = isTranslating,
                    isRecording = isRecording,
                    phase = phase,
                    statusNote = statusNote,
                    errorMessage = errorMessage,
                    audioWarning = translationUiState.audioWarning,
                    recordingError = recordingError,
                    captions = captions,
                    showOriginalSpeech = showOriginalSpeech,
                    localTtsPlaybackEnabled = localTtsPlaybackEnabled,
                    autoStartTranslation = autoStartTranslation,
                    currentAudioSource = audioSourceOption,
                    suggestions = suggestions,
                    suggestionHistory = suggestionHistory,
                    isSuggesting = isSuggesting,
                    suggestionError = suggestionError,
                    aiSuggestionsEnabled = aiSuggestionsEnabled,
                    suggestionLanguage = aiSuggestionLanguage,
                    suggestionTone = aiSuggestionTone,
                    aiContextProfiles = aiContextState.profiles,
                    activeProfileId = aiContextState.activeProfile?.id.orEmpty(),
                    activeProfileTitle = aiContextState.activeProfile?.title.orEmpty(),
                    intentionPresets = intentionPresets,
                    activeIntention = activeIntention,
                    activeIntentionId = activeIntentionId,
                    onSelectAiContextProfile = { app.translationController.selectAiContextProfile(it) },
                    onSelectAiSuggestionTone = { app.translationController.setAiSuggestionTone(it) },
                    onSelectIntentionPreset = { preset ->
                        app.translationController.setCallIntention(
                            intention = preset.effectivePrompt,
                            presetId = preset.id,
                        )
                    },
                    onApplyCustomIntention = { text, saveAsPreset ->
                        app.translationController.setCallIntention(
                            intention = text,
                            presetId = null,
                            saveAsPreset = saveAsPreset,
                        )
                    },
                    onClearIntention = { app.translationController.clearCallIntention() },
                    onRequestSuggestion = { app.translationController.requestSuggestionNow() },
                    onToggleAiSuggestions = { app.translationController.setAiSuggestionsEnabled(it) },
                    onToggleLocalTtsPlayback = {
                        app.translationController.setLocalTtsPlaybackEnabled(!localTtsPlaybackEnabled)
                    },
                    onAnswer = {
                        CallNotificationHelper.cancelIncomingCallNotification(this@InCallActivity)
                        app.callRepository.answerCall()
                    },
                    onHangup = {
                        CallNotificationHelper.cancelAllCallNotifications(this@InCallActivity)
                        app.callRepository.disconnectOrRejectCall()
                    },
                    onToggleMute = { app.callRepository.toggleMute() },
                    onToggleSpeaker = { app.callRepository.toggleSpeaker() },
                    onToggleTranslate = {
                        if (isTranslating) {
                            CallTranslationService.stop(this@InCallActivity)
                        } else {
                            CallTranslationService.start(this@InCallActivity)
                        }
                    },
                    onToggleRecord = {
                        if (isRecording) {
                            CallTranslationService.stopRecording(this@InCallActivity)
                        } else {
                            CallTranslationService.startRecording(this@InCallActivity)
                        }
                    },
                    onSwitchToVoiceCallAndRetry = {
                        if (isTranslating) {
                            app.translationController.stopTranslation()
                        }
                        app.settingsRepository.setAudioSourceOption(CallAudioSourceOption.VOICE_CALL)
                        CallTranslationService.start(this@InCallActivity)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        CallNotificationHelper.setInCallUiVisible(this, visible = true)
    }

    override fun onResume() {
        super.onResume()
        CallNotificationHelper.setInCallUiVisible(this, visible = true)
    }

    override fun onStop() {
        CallNotificationHelper.setInCallUiVisible(this, visible = false)
        (application as CallatorApplication).callRepository.syncIncomingNotificationIfRinging(this)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        CallNotificationHelper.setInCallUiVisible(this, visible = true)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InCallScreen(
    call: ActiveCallState?,
    isTranslating: Boolean,
    isRecording: Boolean,
    phase: ConnectionPhase,
    statusNote: String?,
    errorMessage: String?,
    audioWarning: String?,
    recordingError: String?,
    captions: List<CaptionEntry>,
    showOriginalSpeech: Boolean,
    localTtsPlaybackEnabled: Boolean,
    autoStartTranslation: Boolean,
    currentAudioSource: CallAudioSourceOption,
    suggestions: List<ReplySuggestion>,
    suggestionHistory: List<SuggestionTurnGroup>,
    isSuggesting: Boolean,
    suggestionError: String?,
    aiSuggestionsEnabled: Boolean,
    suggestionLanguage: AiSuggestionLanguage,
    suggestionTone: AiSuggestionTone,
    aiContextProfiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    intentionPresets: List<CallIntentionPreset>,
    activeIntention: String,
    activeIntentionId: String?,
    onSelectAiContextProfile: (String) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    onApplyCustomIntention: (String, Boolean) -> Unit,
    onClearIntention: () -> Unit,
    onRequestSuggestion: () -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
    onToggleLocalTtsPlayback: () -> Unit,
    onAnswer: () -> Unit,
    onHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleTranslate: () -> Unit,
    onToggleRecord: () -> Unit,
    onSwitchToVoiceCallAndRetry: () -> Unit,
) {
    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    var aiCardExpanded by remember { mutableStateOf(value = true) }
    var showIntentionSheet by remember { mutableStateOf(value = false) }
    val listState = rememberLazyListState()

    if (showIntentionSheet) {
        CallIntentionSheet(
            presets = intentionPresets,
            activeIntention = activeIntention,
            activeIntentionId = activeIntentionId,
            onSelectPreset = onSelectIntentionPreset,
            onApplyCustom = onApplyCustomIntention,
            onClearIntention = onClearIntention,
        ) { showIntentionSheet = false }
    }

    LaunchedEffect(call?.status, call?.connectedAtMillis) {
        if ((call?.status == CallUiStatus.ACTIVE) && (call.connectedAtMillis != null)) {
            while (true) {
                elapsedSeconds = ((System.currentTimeMillis() - call.connectedAtMillis) / 1000L)
                    .coerceAtLeast(0L)
                delay(1000.milliseconds)
            }
        } else {
            elapsedSeconds = 0L
        }
    }

    LaunchedEffect(captions.size, captions.lastOrNull()?.translatedEnglish) {
        if (captions.isNotEmpty()) {
            listState.animateScrollToItem(captions.lastIndex)
        }
    }

    val badgeContainer by animateColorAsState(
        targetValue = when (phase) {
            ConnectionPhase.READY -> MaterialTheme.colorScheme.primaryContainer
            ConnectionPhase.CONNECTING -> MaterialTheme.colorScheme.secondaryContainer
            ConnectionPhase.ERROR -> MaterialTheme.colorScheme.errorContainer
            ConnectionPhase.DISCONNECTED -> MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "phase_badge_bg",
    )
    val badgeContent by animateColorAsState(
        targetValue = when (phase) {
            ConnectionPhase.READY -> MaterialTheme.colorScheme.onPrimaryContainer
            ConnectionPhase.CONNECTING -> MaterialTheme.colorScheme.onSecondaryContainer
            ConnectionPhase.ERROR -> MaterialTheme.colorScheme.onErrorContainer
            ConnectionPhase.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "phase_badge_fg",
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        if (call?.status == CallUiStatus.RINGING) {
            IncomingCallContent(
                call = call,
                autoStartTranslation = autoStartTranslation,
                aiContextProfiles = aiContextProfiles,
                activeProfileId = activeProfileId,
                activeProfileTitle = activeProfileTitle,
                intentionPresets = intentionPresets,
                activeIntention = activeIntention,
                activeIntentionId = activeIntentionId,
                aiSuggestionsEnabled = aiSuggestionsEnabled,
                suggestionLanguage = suggestionLanguage,
                suggestionTone = suggestionTone,
                suggestions = suggestions,
                isSuggesting = isSuggesting,
                suggestionError = suggestionError,
                onSelectAiContextProfile = onSelectAiContextProfile,
                onSelectAiSuggestionTone = onSelectAiSuggestionTone,
                onSelectIntentionPreset = onSelectIntentionPreset,
                onClearIntention = onClearIntention,
                onOpenIntentionSheet = { showIntentionSheet = true },
                onRequestSuggestion = onRequestSuggestion,
                onToggleAiSuggestions = onToggleAiSuggestions,
                onDecline = onHangup,
                onAnswer = onAnswer,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            )
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = call?.callerName?.takeIf { it.isNotBlank() } ?: call?.phoneNumber ?: "Call Ended",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!call?.callerName.isNullOrBlank() && call.phoneNumber.isNotBlank()) {
                        Text(
                            text = call.phoneNumber,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        text = when (call?.status) {
                            CallUiStatus.RINGING -> "Incoming Call"
                            CallUiStatus.DIALING -> "Calling..."
                            CallUiStatus.HOLDING -> "On Hold"
                            CallUiStatus.ACTIVE -> formatDuration(elapsedSeconds)
                            CallUiStatus.DISCONNECTED, null -> "Disconnected"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLarge,
                tonalElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .heightIn(min = 130.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Translate,
                            contentDescription = "Live translation",
                            tint = if (phase == ConnectionPhase.READY) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                onClick = onToggleLocalTtsPlayback,
                                color = if (localTtsPlaybackEnabled) {
                                    MaterialTheme.colorScheme.tertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                        contentDescription = "Toggle spoken TTS",
                                        tint = if (localTtsPlaybackEnabled) {
                                            MaterialTheme.colorScheme.onTertiaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (localTtsPlaybackEnabled) "TTS On" else "TTS",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (localTtsPlaybackEnabled) {
                                            MaterialTheme.colorScheme.onTertiaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        softWrap = false,
                                        maxLines = 1,
                                    )
                                }
                            }

                            if (isRecording) {
                                Surface(
                                    color = Color(0xFFDC2626),
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.height(32.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.FiberManualRecord,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(10.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "REC",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            softWrap = false,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            Surface(
                                color = badgeContainer,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (phase == ConnectionPhase.CONNECTING) {
                                        LoadingIndicator(
                                            color = badgeContent,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text(
                                        text = when (phase) {
                                            ConnectionPhase.READY -> "LIVE"
                                            ConnectionPhase.CONNECTING -> "CONNECTING"
                                            ConnectionPhase.ERROR -> "ERROR"
                                            ConnectionPhase.DISCONNECTED -> "OFF"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeContent,
                                        softWrap = false,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = phase == ConnectionPhase.READY) {
                        Column {
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearWavyProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    if (!statusNote.isNullOrBlank() && (phase != ConnectionPhase.READY)) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = statusNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = errorMessage,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        onClick = onToggleTranslate,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Retry")
                                    }
                                    if (currentAudioSource == CallAudioSourceOption.VOICE_DOWNLINK) {
                                        FilledTonalButton(
                                            onClick = onSwitchToVoiceCallAndRetry,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Text("Try VOICE_CALL")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!audioWarning.isNullOrBlank() && errorMessage.isNullOrBlank() && captions.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = audioWarning,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    if (!recordingError.isNullOrBlank() && (recordingError != errorMessage)) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Recording: $recordingError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    if (captions.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                Text(
                                    text = when {
                                        !audioWarning.isNullOrBlank() ->
                                            audioWarning
                                        phase == ConnectionPhase.CONNECTING ->
                                            "Preparing on-device Italian→English translator..."
                                        isTranslating ->
                                            "Listening to caller..."
                                        call?.status == CallUiStatus.DIALING ->
                                            "Calling... Choose an intention in the dropdown below to prepare your opening."
                                        else ->
                                            "Tap Translate below to start caller-only English captions."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (!audioWarning.isNullOrBlank()) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    textAlign = TextAlign.Center,
                                )
                                if (!audioWarning.isNullOrBlank() && (currentAudioSource == CallAudioSourceOption.VOICE_DOWNLINK)) {
                                    FilledTonalButton(
                                        onClick = onSwitchToVoiceCallAndRetry,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text("Try VOICE_CALL")
                                    }
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(captions, key = { (id) -> id }) { (_, translatedEnglish, originalSpeech) ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = MaterialTheme.shapes.large,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem(
                                            fadeInSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                            placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                        ),
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                        if (showOriginalSpeech && originalSpeech.isNotBlank()) {
                                            Text(
                                                text = originalSpeech.trim(),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                        }
                                        Text(
                                            text = translatedEnglish.ifBlank { "..." }.trim(),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            AiReplySuggestionCard(
                aiContextProfiles = aiContextProfiles,
                activeProfileId = activeProfileId,
                activeProfileTitle = activeProfileTitle,
                intentionPresets = intentionPresets,
                activeIntention = activeIntention,
                activeIntentionId = activeIntentionId,
                suggestions = suggestions,
                suggestionHistory = suggestionHistory,
                isSuggesting = isSuggesting,
                suggestionError = suggestionError,
                suggestionLanguage = suggestionLanguage,
                suggestionTone = suggestionTone,
                aiSuggestionsEnabled = aiSuggestionsEnabled,
                expanded = aiCardExpanded,
                onExpandedChange = { aiCardExpanded = it },
                isTranslating = isTranslating,
                canSuggest = aiSuggestionsEnabled,
                onSelectAiContextProfile = onSelectAiContextProfile,
                onSelectAiSuggestionTone = onSelectAiSuggestionTone,
                onSelectIntentionPreset = onSelectIntentionPreset,
                onClearIntention = onClearIntention,
                onOpenIntentionSheet = { showIntentionSheet = true },
                onRequestSuggestion = onRequestSuggestion,
                onToggleAiSuggestions = onToggleAiSuggestions,
                modifier = if (aiSuggestionsEnabled && aiCardExpanded) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .heightIn(min = 130.dp)
                } else {
                    Modifier.fillMaxWidth()
                },
            )

            Spacer(modifier = Modifier.height(10.dp))

            ActiveCallControlDock(
                isMuted = call?.isMuted == true,
                isTranslating = isTranslating,
                isRecording = isRecording,
                isSpeakerOn = call?.isSpeakerOn == true,
                onToggleMute = onToggleMute,
                onToggleTranslate = onToggleTranslate,
                onToggleRecord = onToggleRecord,
                onToggleSpeaker = onToggleSpeaker,
                onHangup = onHangup,
            )
        }
    }
}

@Composable
private fun IncomingCallContent(
    call: ActiveCallState,
    autoStartTranslation: Boolean,
    aiContextProfiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    intentionPresets: List<CallIntentionPreset>,
    activeIntention: String,
    activeIntentionId: String?,
    aiSuggestionsEnabled: Boolean,
    suggestionLanguage: AiSuggestionLanguage,
    suggestionTone: AiSuggestionTone,
    suggestions: List<ReplySuggestion>,
    isSuggesting: Boolean,
    suggestionError: String?,
    onSelectAiContextProfile: (String) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    onClearIntention: () -> Unit,
    onOpenIntentionSheet: () -> Unit,
    onRequestSuggestion: () -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
    onDecline: () -> Unit,
    onAnswer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayName = call.callerName?.takeIf { it.isNotBlank() } ?: call.phoneNumber
    val secondaryNumber = call.phoneNumber.takeIf {
        !call.callerName.isNullOrBlank() && it.isNotBlank() && (it != call.callerName)
    }
    val initials = remember(call.callerName) {
        call.callerName
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.asSequence()
            ?.filter { it.isNotEmpty() }
            ?.take(2)
            ?.mapNotNull { it.firstOrNull()?.uppercaseChar() }
            ?.joinToString("")
            .orEmpty()
    }

    val infiniteTransition = rememberInfiniteTransition(label = "incoming_ring_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.32f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_scale",
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.36f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_alpha",
    )

    var previewExpanded by remember { mutableStateOf(value = false) }
    LaunchedEffect(activeIntention) {
        if (activeIntention.isNotBlank()) {
            previewExpanded = true
        }
    }
    val showPreCallPreview = (aiSuggestionsEnabled || activeIntention.isNotBlank()) && previewExpanded
    val heroRingSize = if (showPreCallPreview) 112.dp else 140.dp
    val avatarSize = if (showPreCallPreview) 84.dp else 102.dp

    Column(
        modifier = modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        // Top Incoming Status Pill
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(50),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF22C55E)),
                )
                Text(
                    text = if (autoStartTranslation) {
                        "Incoming call · Auto-translate ready"
                    } else {
                        "Incoming call"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // Centered Hero Caller Identity
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(heroRingSize),
            ) {
                Box(
                    modifier = Modifier
                        .size(avatarSize)
                        .graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                            alpha = pulseAlpha
                        }
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    tonalElevation = 4.dp,
                    modifier = Modifier.size(avatarSize),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        if (initials.isNotEmpty()) {
                            Text(
                                text = initials,
                                style = if (showPreCallPreview) {
                                    MaterialTheme.typography.headlineMedium
                                } else {
                                    MaterialTheme.typography.displaySmall
                                },
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(if (showPreCallPreview) 40.dp else 48.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(if (showPreCallPreview) 12.dp else 22.dp))

            Text(
                text = displayName,
                style = if (showPreCallPreview) {
                    MaterialTheme.typography.headlineMediumEmphasized
                } else {
                    MaterialTheme.typography.displaySmallEmphasized
                },
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (secondaryNumber != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = secondaryNumber,
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Compact single-card AI Reply bar (collapsed by default on ringing to avoid clutter)
        IncomingAiReplyCard(
            aiContextProfiles = aiContextProfiles,
            activeProfileId = activeProfileId,
            activeProfileTitle = activeProfileTitle,
            intentionPresets = intentionPresets,
            activeIntention = activeIntention,
            activeIntentionId = activeIntentionId,
            aiSuggestionsEnabled = aiSuggestionsEnabled,
            suggestionLanguage = suggestionLanguage,
            suggestionTone = suggestionTone,
            suggestions = suggestions,
            isSuggesting = isSuggesting,
            suggestionError = suggestionError,
            expanded = showPreCallPreview,
            onExpandedChange = { previewExpanded = it },
            onSelectAiContextProfile = onSelectAiContextProfile,
            onSelectAiSuggestionTone = onSelectAiSuggestionTone,
            onSelectIntentionPreset = onSelectIntentionPreset,
            onClearIntention = onClearIntention,
            onOpenIntentionSheet = onOpenIntentionSheet,
            onRequestSuggestion = onRequestSuggestion,
            onToggleAiSuggestions = onToggleAiSuggestions,
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Intuitive Decline (Left) & Answer (Right) Action Dock
        RingingActionDock(
            onDecline = onDecline,
            onAnswer = onAnswer,
        )

        // Reserve clearance above bottom gesture bar and system voice-action ("Answer phone") pills.
        Spacer(modifier = Modifier.height(56.dp))
    }
}

@Composable
private fun RingingActionDock(
    onDecline: () -> Unit,
    onAnswer: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IncomingCallCircleAction(
            label = "Decline",
            icon = Icons.Default.CallEnd,
            containerColor = Color(0xFFDC2626),
            contentColor = Color.White,
            pulseHighlight = false,
            onClick = onDecline,
        )
        IncomingCallCircleAction(
            label = "Answer",
            icon = Icons.Default.Call,
            containerColor = Color(0xFF19B75A),
            contentColor = Color.White,
            pulseHighlight = true,
            onClick = onAnswer,
        )
    }
}

@Composable
private fun IncomingCallCircleAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    containerColor: Color,
    contentColor: Color,
    pulseHighlight: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed) 22.dp else 40.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "incoming_circle_corner",
    )
    val buttonScale = if (pressed) 0.94f else 1f

    val pulseScale: Float
    val pulseAlpha: Float
    if (pulseHighlight) {
        val infiniteTransition = rememberInfiniteTransition(label = "answer_pulse")
        pulseScale = infiniteTransition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.24f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200),
                repeatMode = RepeatMode.Restart,
            ),
            label = "answer_pulse_scale",
        ).value
        pulseAlpha = infiniteTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200),
                repeatMode = RepeatMode.Restart,
            ),
            label = "answer_pulse_alpha",
        ).value
    } else {
        pulseScale = 1f
        pulseAlpha = 0f
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(92.dp),
        ) {
            if (pulseHighlight) {
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                            alpha = pulseAlpha
                        }
                        .clip(CircleShape)
                        .background(containerColor),
                )
            }
            Button(
                onClick = onClick,
                interactionSource = interaction,
                shape = RoundedCornerShape(corner),
                colors = ButtonDefaults.buttonColors(
                    containerColor = containerColor,
                    contentColor = contentColor,
                ),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .size(76.dp)
                    .graphicsLayer {
                        scaleX = buttonScale
                        scaleY = buttonScale
                    },
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@Composable
private fun ActiveCallControlDock(
    isMuted: Boolean,
    isTranslating: Boolean,
    isRecording: Boolean,
    isSpeakerOn: Boolean,
    onToggleMute: () -> Unit,
    onToggleTranslate: () -> Unit,
    onToggleRecord: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangup: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ActiveCallIconButton(
            icon = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
            contentDescription = if (isMuted) "Unmute" else "Mute",
            containerColor = if (isMuted) Color(0xFF3A3A42) else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (isMuted) Color.White else MaterialTheme.colorScheme.onSurface,
            onClick = onToggleMute,
        )
        ActiveCallIconButton(
            icon = Icons.Default.Translate,
            contentDescription = if (isTranslating) "Stop Live Translation" else "Start Live Translation",
            containerColor = if (isTranslating) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (isTranslating) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            onClick = onToggleTranslate,
        )
        ActiveCallIconButton(
            icon = if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
            contentDescription = if (isRecording) "Stop Recording" else "Record Call",
            containerColor = if (isRecording) Color(0xFFDC2626) else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (isRecording) Color.White else MaterialTheme.colorScheme.onSurface,
            onClick = onToggleRecord,
        )
        ActiveCallIconButton(
            icon = Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = if (isSpeakerOn) "Speaker Off" else "Speaker On",
            containerColor = if (isSpeakerOn) Color(0xFF3A3A42) else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (isSpeakerOn) Color.White else MaterialTheme.colorScheme.onSurface,
            onClick = onToggleSpeaker,
        )
        ActiveCallIconButton(
            icon = Icons.Default.CallEnd,
            contentDescription = "End Call",
            containerColor = Color(0xFFDC2626),
            contentColor = Color.White,
            onClick = onHangup,
            width = 62.dp,
        )
    }
}

@Composable
private fun ActiveCallIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    width: androidx.compose.ui.unit.Dp = 52.dp,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.size(width = width, height = 52.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun IncomingAiReplyCard(
    aiContextProfiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    intentionPresets: List<CallIntentionPreset>,
    activeIntention: String,
    activeIntentionId: String?,
    aiSuggestionsEnabled: Boolean,
    suggestionLanguage: AiSuggestionLanguage,
    suggestionTone: AiSuggestionTone,
    suggestions: List<ReplySuggestion>,
    isSuggesting: Boolean,
    suggestionError: String?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectAiContextProfile: (String) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    onClearIntention: () -> Unit,
    onOpenIntentionSheet: () -> Unit,
    onRequestSuggestion: () -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (aiSuggestionsEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "AI Reply",
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                        softWrap = false,
                        maxLines = 1,
                    )
                    AiContextAndToneDropdownChip(
                        profiles = aiContextProfiles,
                        activeProfileId = activeProfileId,
                        activeProfileTitle = activeProfileTitle,
                        selectedTone = suggestionTone,
                        intentionPresets = intentionPresets,
                        activeIntention = activeIntention,
                        activeIntentionId = activeIntentionId,
                        includeIntentionsInDropdown = true,
                        onSelectProfile = onSelectAiContextProfile,
                        onSelectTone = onSelectAiSuggestionTone,
                        onSelectIntentionPreset = onSelectIntentionPreset,
                        onClearIntention = onClearIntention,
                        onOpenIntentionSheet = onOpenIntentionSheet,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }

                Surface(
                    onClick = { onToggleAiSuggestions(!aiSuggestionsEnabled) },
                    shape = RoundedCornerShape(50),
                    color = if (aiSuggestionsEnabled) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    modifier = Modifier.height(32.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = if (aiSuggestionsEnabled) "On" else "Off",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (aiSuggestionsEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            softWrap = false,
                            maxLines = 1,
                        )
                    }
                }

                if (aiSuggestionsEnabled || activeIntention.isNotBlank()) {
                    IconButton(
                        onClick = { onExpandedChange(!expanded) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expanded) "Hide opening suggestion" else "Show opening suggestion",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded && (aiSuggestionsEnabled || activeIntention.isNotBlank())) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = if (activeIntention.isNotBlank()) {
                                    "Prepared Opening"
                                } else {
                                    "Opening Suggestion"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activeIntention.isNotBlank()) {
                                Surface(
                                    onClick = onClearIntention,
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                ) {
                                    Text(
                                        text = "Clear",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = onRequestSuggestion,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh opening suggestion",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    if (isSuggesting && suggestions.isEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 4.dp),
                        ) {
                            LoadingIndicator(modifier = Modifier.size(16.dp))
                            Text(
                                text = "Preparing opening sentence...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if ((suggestionError != null) && suggestions.isEmpty()) {
                        Text(
                            text = suggestionError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (suggestions.isNotEmpty()) {
                        suggestions.take(1).forEach { item ->
                            SuggestionItemCard(
                                item = item,
                                suggestionLanguage = suggestionLanguage,
                            )
                        }
                    } else {
                        Text(
                            text = "Choose an intention in the menu above to prepare what to say first.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SuggestionItemCard(
    item: ReplySuggestion,
    suggestionLanguage: AiSuggestionLanguage,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when (suggestionLanguage) {
                AiSuggestionLanguage.BILINGUAL_IT_EN -> {
                    Text(
                        text = item.italian.ifBlank { item.english },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (item.english.isNotBlank() && item.italian.isNotBlank()) {
                        Text(
                            text = item.english,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                AiSuggestionLanguage.ITALIAN_ONLY -> {
                    Text(
                        text = item.italian.ifBlank { item.english },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                AiSuggestionLanguage.ENGLISH_ONLY -> {
                    Text(
                        text = item.english.ifBlank { item.italian },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun AiContextAndToneDropdownChip(
    profiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    selectedTone: AiSuggestionTone,
    onSelectProfile: (String) -> Unit,
    onSelectTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    modifier: Modifier = Modifier,
    intentionPresets: List<CallIntentionPreset> = emptyList(),
    activeIntention: String = "",
    activeIntentionId: String? = null,
    includeIntentionsInDropdown: Boolean = true,
    onClearIntention: () -> Unit = {},
    onOpenIntentionSheet: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(value = false) }
    val activeIntentionLabel = remember(activeIntention, activeIntentionId, intentionPresets) {
        if (activeIntention.isBlank()) {
            null
        } else {
            intentionPresets.firstOrNull {
                (it.id == activeIntentionId) ||
                    it.effectivePrompt.equals(activeIntention, ignoreCase = true)
            }?.title ?: activeIntention.trim().let { raw ->
                if (raw.length > 18) "${raw.take(18)}…" else raw
            }
        }
    }
    val hasActiveIntention = includeIntentionsInDropdown && (activeIntentionLabel != null)
    val chipText = buildString {
        append(activeProfileTitle.ifBlank { "Notes" })
        append(" · ")
        append(activeIntentionLabel ?: selectedTone.chipLabel)
    }

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(50),
            color = if (hasActiveIntention) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            modifier = Modifier.height(32.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(start = 10.dp, end = 8.dp),
            ) {
                if (hasActiveIntention) {
                    Icon(
                        imageVector = Icons.Default.Flag,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = chipText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (hasActiveIntention) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = "Select Call Intention, AI Notes, and Tone",
                    tint = if (hasActiveIntention) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(22.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(min = 252.dp, max = 296.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // 1. Compact segmented Tone selector row
                Text(
                    text = "Reply Tone",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AiSuggestionTone.entries.forEach { tone ->
                        val isSelected = tone == selectedTone
                        Surface(
                            onClick = {
                                expanded = false
                                onSelectTone(tone)
                            },
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = tone.chipLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // 2. Call Intention section with inline Custom / Clear header actions
                if (includeIntentionsInDropdown) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Intention",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (activeIntention.isNotBlank()) {
                                Surface(
                                    onClick = {
                                        expanded = false
                                        onClearIntention()
                                    },
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                                ) {
                                    Text(
                                        text = "Clear",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            Surface(
                                onClick = {
                                    expanded = false
                                    onOpenIntentionSheet()
                                },
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Text(
                                    text = if (activeIntention.isNotBlank()) "Edit" else "Custom",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }

                    val matchesPreset = intentionPresets.any {
                        (it.id == activeIntentionId) ||
                            (activeIntention.isNotBlank() &&
                                it.effectivePrompt.equals(activeIntention, ignoreCase = true))
                    }
                    if (activeIntention.isNotBlank() && !matchesPreset) {
                        CompactDropdownOptionRow(
                            label = activeIntention,
                            selected = true,
                        ) {
                            expanded = false
                            onOpenIntentionSheet()
                        }
                    }

                    intentionPresets.forEach { preset ->
                        val isSelected = (preset.id == activeIntentionId) ||
                            (activeIntention.isNotBlank() &&
                                activeIntention.equals(preset.effectivePrompt, ignoreCase = true))
                        CompactDropdownOptionRow(
                            label = preset.title,
                            selected = isSelected,
                        ) {
                            expanded = false
                            if (isSelected) onClearIntention() else onSelectIntentionPreset(preset)
                        }
                    }
                }

                // 3. AI Notes section
                if (profiles.isNotEmpty()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                    Text(
                        text = "AI Notes",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    profiles.forEach { (id, title) ->
                        CompactDropdownOptionRow(
                            label = title,
                            selected = id == activeProfileId,
                        ) {
                            expanded = false
                            onSelectProfile(id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactDropdownOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            Color.Transparent
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AiReplySuggestionCard(
    aiContextProfiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    intentionPresets: List<CallIntentionPreset>,
    activeIntention: String,
    activeIntentionId: String?,
    suggestions: List<ReplySuggestion>,
    suggestionHistory: List<SuggestionTurnGroup>,
    isSuggesting: Boolean,
    suggestionError: String?,
    suggestionLanguage: AiSuggestionLanguage,
    suggestionTone: AiSuggestionTone,
    aiSuggestionsEnabled: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    isTranslating: Boolean,
    canSuggest: Boolean,
    onSelectAiContextProfile: (String) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    onClearIntention: () -> Unit,
    onOpenIntentionSheet: () -> Unit,
    onRequestSuggestion: () -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val suggestionListState = rememberLazyListState()

    val displayGroups = remember(suggestionHistory, suggestions) {
        if (suggestionHistory.isNotEmpty()) {
            suggestionHistory
        } else if (suggestions.isNotEmpty()) {
            listOf(
                SuggestionTurnGroup(
                    id = "latest",
                    triggerPrompt = "Suggested reply",
                    suggestions = suggestions,
                ),
            )
        } else {
            emptyList()
        }
    }

    LaunchedEffect(
        displayGroups.size,
        displayGroups.lastOrNull()?.suggestions?.size,
        expanded,
        aiSuggestionsEnabled,
    ) {
        if (aiSuggestionsEnabled && expanded && displayGroups.isNotEmpty()) {
            suggestionListState.animateScrollToItem(displayGroups.lastIndex)
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (aiSuggestionsEnabled && expanded) Modifier.fillMaxSize() else Modifier)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    AiContextAndToneDropdownChip(
                        profiles = aiContextProfiles,
                        activeProfileId = activeProfileId,
                        activeProfileTitle = activeProfileTitle,
                        selectedTone = suggestionTone,
                        intentionPresets = intentionPresets,
                        activeIntention = activeIntention,
                        activeIntentionId = activeIntentionId,
                        includeIntentionsInDropdown = true,
                        onSelectProfile = onSelectAiContextProfile,
                        onSelectTone = onSelectAiSuggestionTone,
                        onSelectIntentionPreset = onSelectIntentionPreset,
                        onClearIntention = onClearIntention,
                        onOpenIntentionSheet = onOpenIntentionSheet,
                    )
                }

                if (aiSuggestionsEnabled) {
                    Surface(
                        onClick = onRequestSuggestion,
                        enabled = canSuggest,
                        shape = RoundedCornerShape(50),
                        color = if (canSuggest) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.height(32.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Generate reply suggestion",
                                tint = if (canSuggest) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                },
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Suggest",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (canSuggest) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                },
                                softWrap = false,
                                maxLines = 1,
                            )
                        }
                    }

                    Surface(
                        onClick = { onToggleAiSuggestions(false) },
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "On",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                softWrap = false,
                                maxLines = 1,
                            )
                        }
                    }

                    IconButton(
                        onClick = { onExpandedChange(!expanded) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (expanded) "Collapse suggestions" else "Expand suggestions",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Surface(
                        onClick = {
                            onExpandedChange(true)
                            onToggleAiSuggestions(true)
                        },
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "Turn On",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                softWrap = false,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            if (aiSuggestionsEnabled && expanded) {
                if (isSuggesting) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(16.dp))
                        Text(
                            text = if (displayGroups.isEmpty()) "Thinking..." else "Updating...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (!isSuggesting && (suggestionError != null)) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = suggestionError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (displayGroups.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = when {
                                isSuggesting -> "Generating reply ideas..."
                                isTranslating ->
                                    "AI Reply is active — replies for each caller sentence appear here, or tap Suggest now."
                                else ->
                                    "AI Reply is active — tap Suggest now or turn on Live Translate."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    }
                } else {
                    LazyColumn(
                        state = suggestionListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(displayGroups, key = { (id) -> id }) { (_, triggerPrompt, groupSuggestions) ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = when {
                                        (triggerPrompt == "Call opening") ||
                                            triggerPrompt.startsWith("Opening · ") ->
                                            triggerPrompt
                                        else -> "Caller: \"$triggerPrompt\""
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                groupSuggestions.forEach { item ->
                                    SuggestionItemCard(
                                        item = item,
                                        suggestionLanguage = suggestionLanguage,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDuration(totalSeconds: Long): String {
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}
