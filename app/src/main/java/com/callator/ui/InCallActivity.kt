package com.callator.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.core.net.toUri
import com.callator.CallatorApplication
import com.callator.data.AiContextProfile
import com.callator.data.AiSuggestionEngine
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallAudioSourceOption
import com.callator.data.CallIntentionPreset
import com.callator.data.ContactItem
import com.callator.data.LiveTranslationEngine
import com.callator.network.ConnectionPhase
import com.callator.network.Gemma4ModelStatus
import com.callator.network.ReplySuggestion
import com.callator.service.CallTranslationService
import com.callator.service.CaptionEntry
import com.callator.service.SuggestionTurnGroup
import com.callator.telecom.ActiveCallState
import com.callator.telecom.CallNotificationHelper
import com.callator.telecom.CallUiStatus
import com.callator.ui.components.AddCallSheet
import com.callator.ui.components.AiContextAndToneDropdownChip
import com.callator.ui.components.CallIntentionSheet
import com.callator.ui.components.DtmfKeypadSheet
import com.callator.ui.components.InCallPrimaryPage
import com.callator.ui.components.InCallTranslateAiPage
import com.callator.ui.components.SuggestionItemCard
import com.callator.ui.theme.CallatorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
                val settings by app.settingsRepository.settings.collectAsState()
                val gemma4Status by app.gemma4AudioModelManager.status.collectAsState()
                val usesGemma4 =
                    (settings.translationEngine == LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO) ||
                        (settings.aiSuggestionsEnabled && (settings.aiSuggestionEngine == AiSuggestionEngine.GEMMA4))
                val aiContextState by app.aiContextRepository.state.collectAsState()
                val (intentionPresets) = app.callIntentionRepository.state.collectAsState().value
                var contactsList by remember { mutableStateOf<List<ContactItem>>(emptyList()) }
                LaunchedEffect(Unit) {
                    contactsList = withContext(Dispatchers.IO) {
                        runCatching { app.contactsRepository.loadContacts() }.getOrDefault(emptyList())
                    }
                }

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
                    showOriginalSpeech = settings.showOriginalSpeech,
                    localTtsPlaybackEnabled = settings.localTtsPlaybackEnabled,
                    autoStartTranslation = settings.autoStartTranslation,
                    currentAudioSource = settings.audioSourceOption,
                    usesGemma4 = usesGemma4,
                    gemma4Status = gemma4Status,
                    suggestions = suggestions,
                    suggestionHistory = suggestionHistory,
                    isSuggesting = isSuggesting,
                    suggestionError = suggestionError,
                    aiSuggestionsEnabled = settings.aiSuggestionsEnabled,
                    suggestionLanguage = settings.aiSuggestionLanguage,
                    suggestionTone = settings.aiSuggestionTone,
                    aiContextProfiles = aiContextState.profiles,
                    activeProfileId = aiContextState.activeProfile?.id.orEmpty(),
                    activeProfileTitle = aiContextState.activeProfile?.title.orEmpty(),
                    intentionPresets = intentionPresets,
                    activeIntention = activeIntention,
                    activeIntentionId = activeIntentionId,
                    contacts = contactsList,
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
                        app.translationController.setLocalTtsPlaybackEnabled(!settings.localTtsPlaybackEnabled)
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
                    onToggleBluetooth = { app.callRepository.toggleBluetooth() },
                    onToggleHold = { app.callRepository.toggleHold() },
                    onPlaceSecondCall = { number -> app.callRepository.addCall(number) },
                    onMergeCalls = { app.callRepository.mergeCalls() },
                    onSwapCalls = { app.callRepository.swapCalls() },
                    onPlayDtmf = { digit -> app.callRepository.playDtmfTone(digit) },
                    onStopDtmf = { app.callRepository.stopDtmfTone() },
                    onSetLowSignal = { active -> app.callRepository.setLowSignalActive(active) },
                    onSendMessage = {
                        val number = activeCall?.phoneNumber?.takeIf { it.isNotBlank() && it != "Unknown" }
                        if (number != null) {
                            runCatching {
                                startActivity(
                                    Intent(Intent.ACTION_SENDTO, "smsto:${Uri.encode(number)}".toUri()),
                                )
                            }
                        }
                    },
                    onAddToContacts = {
                        val number = activeCall?.phoneNumber?.takeIf { it.isNotBlank() && it != "Unknown" }
                        if (number != null) {
                            runCatching {
                                startActivity(
                                    Intent(Intent.ACTION_INSERT_OR_EDIT).apply {
                                        type = ContactsContract.Contacts.CONTENT_ITEM_TYPE
                                        putExtra(ContactsContract.Intents.Insert.PHONE, number)
                                    },
                                )
                            }
                        }
                    },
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
        (application as CallatorApplication).callRepository.refreshContactStatus()
    }

    override fun onStop() {
        CallNotificationHelper.setInCallUiVisible(this, visible = false)
        (application as CallatorApplication).callRepository.setLowSignalActive(false)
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
    usesGemma4: Boolean,
    gemma4Status: Gemma4ModelStatus,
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
    contacts: List<ContactItem>,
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
    onToggleBluetooth: () -> Unit,
    onToggleHold: () -> Unit,
    onPlaceSecondCall: (String) -> Unit,
    onMergeCalls: () -> Unit,
    onSwapCalls: () -> Unit,
    onPlayDtmf: (Char) -> Unit,
    onStopDtmf: () -> Unit,
    onSetLowSignal: (Boolean) -> Unit,
    onSendMessage: () -> Unit,
    onAddToContacts: () -> Unit,
    onToggleTranslate: () -> Unit,
    onToggleRecord: () -> Unit,
    onSwitchToVoiceCallAndRetry: () -> Unit,
) {
    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    var showIntentionSheet by remember { mutableStateOf(value = false) }
    var showKeypadSheet by remember { mutableStateOf(value = false) }
    var showAddCallSheet by remember { mutableStateOf(value = false) }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })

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

    if (showKeypadSheet) {
        DtmfKeypadSheet(
            onPlayDtmf = onPlayDtmf,
            onStopDtmf = onStopDtmf,
            onDismiss = { showKeypadSheet = false },
        )
    }

    if (showAddCallSheet) {
        AddCallSheet(
            contacts = contacts,
            onPlaceCall = onPlaceSecondCall,
            onDismiss = { showAddCallSheet = false },
        )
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
                .padding(innerPadding),
        ) {
            if (!recordingError.isNullOrBlank() && (recordingError != errorMessage)) {
                Text(
                    text = "Recording: $recordingError",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (page) {
                    0 -> InCallPrimaryPage(
                        call = call,
                        elapsedSeconds = elapsedSeconds,
                        isTranslating = isTranslating,
                        isRecording = isRecording,
                        onToggleMute = onToggleMute,
                        onOpenKeypad = { showKeypadSheet = true },
                        onToggleSpeaker = onToggleSpeaker,
                        onToggleBluetooth = onToggleBluetooth,
                        onToggleHold = onToggleHold,
                        onOpenAddCall = { showAddCallSheet = true },
                        onMergeCalls = onMergeCalls,
                        onSwapCalls = onSwapCalls,
                        onToggleTranslate = onToggleTranslate,
                        onToggleRecord = onToggleRecord,
                        onSendMessage = onSendMessage,
                        onAddToContacts = onAddToContacts,
                        onSetLowSignal = onSetLowSignal,
                        onHangup = onHangup,
                    )

                    1 -> InCallTranslateAiPage(
                        call = call,
                        isTranslating = isTranslating,
                        phase = phase,
                        statusNote = statusNote,
                        errorMessage = errorMessage,
                        audioWarning = audioWarning,
                        captions = captions,
                        showOriginalSpeech = showOriginalSpeech,
                        localTtsPlaybackEnabled = localTtsPlaybackEnabled,
                        currentAudioSource = currentAudioSource,
                        usesGemma4 = usesGemma4,
                        gemma4Status = gemma4Status,
                        suggestions = suggestions,
                        suggestionHistory = suggestionHistory,
                        isSuggesting = isSuggesting,
                        suggestionError = suggestionError,
                        aiSuggestionsEnabled = aiSuggestionsEnabled,
                        suggestionLanguage = suggestionLanguage,
                        suggestionTone = suggestionTone,
                        aiContextProfiles = aiContextProfiles,
                        activeProfileId = activeProfileId,
                        activeProfileTitle = activeProfileTitle,
                        intentionPresets = intentionPresets,
                        activeIntention = activeIntention,
                        activeIntentionId = activeIntentionId,
                        onSelectAiContextProfile = onSelectAiContextProfile,
                        onSelectAiSuggestionTone = onSelectAiSuggestionTone,
                        onSelectIntentionPreset = onSelectIntentionPreset,
                        onClearIntention = onClearIntention,
                        onOpenIntentionSheet = { showIntentionSheet = true },
                        onRequestSuggestion = onRequestSuggestion,
                        onToggleAiSuggestions = onToggleAiSuggestions,
                        onToggleLocalTtsPlayback = onToggleLocalTtsPlayback,
                        onToggleTranslate = onToggleTranslate,
                        onSwitchToVoiceCallAndRetry = onSwitchToVoiceCallAndRetry,
                    )
                }
            }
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

