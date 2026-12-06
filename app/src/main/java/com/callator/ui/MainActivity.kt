package com.callator.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.callator.CallatorApplication
import com.callator.data.ContactItem
import com.callator.data.RingtoneMode
import com.callator.network.OnDeviceAiStatus
import com.callator.network.OnDeviceLocalStatus
import com.callator.telecom.CallRingtonePlayer
import com.callator.telecom.DefaultDialerHelper
import com.callator.telecom.RecentCallItem
import com.callator.ui.components.SetupStatusIndicator
import com.callator.ui.screens.AiContextScreen
import com.callator.ui.screens.ContactsScreen
import com.callator.ui.screens.KeypadScreen
import com.callator.ui.screens.RecentsScreen
import com.callator.ui.screens.SettingsPage
import com.callator.ui.screens.SettingsScreen
import com.callator.ui.theme.CallatorTheme

class MainActivity : ComponentActivity() {

    private var initialDialNumber by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        extractDialNumber(intent)

        val app = application as CallatorApplication
        setContent {
            CallatorTheme {
                DialerMainScreen(
                    app = app,
                    initialNumber = initialDialNumber,
                    onClearInitialNumber = { initialDialNumber = "" }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractDialNumber(intent)
    }

    private fun extractDialNumber(intent: Intent?) {
        val data = intent?.data
        if (data?.scheme == "tel") {
            initialDialNumber = data.schemeSpecificPart.orEmpty()
        }
    }
}

private data class NavItem(
    val label: String,
    val icon: ImageVector
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DialerMainScreen(
    app: CallatorApplication,
    initialNumber: String,
    onClearInitialNumber: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val shizukuStatus by app.shizukuAudioBridge.status.collectAsState()
    val settings by app.settingsRepository.settings.collectAsState()
    val activeCall by app.callRepository.activeCall.collectAsState()
    val savedRecords by app.callHistoryStore.records.collectAsState()
    val aiContextState by app.aiContextRepository.state.collectAsState()
    val onDeviceStatus by app.onDeviceSuggestionClient.status.collectAsState()
    val onDeviceLocalStatus by app.onDeviceTranslationManager.status.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.Root) }
    var dialedNumber by remember { mutableStateOf("") }
    var isDefaultDialer by remember { mutableStateOf(DefaultDialerHelper.isDefaultDialer(context)) }
    var recentCalls by remember { mutableStateOf<List<RecentCallItem>>(emptyList()) }
    var contacts by remember { mutableStateOf<List<ContactItem>>(emptyList()) }
    var hasAllPermissions by remember { mutableStateOf(checkRequiredPermissions(context)) }

    val ringtonePreviewPlayer = remember(context) { CallRingtonePlayer(context) }
    var isRingtonePreviewPlaying by remember { mutableStateOf(false) }

    val isSettingsSubPage = selectedTab == 4 && settingsPage != SettingsPage.Root
    val isKeyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    BackHandler(enabled = isSettingsSubPage) {
        settingsPage = SettingsPage.Root
    }

    val navItems = remember {
        listOf(
            NavItem("Keypad", Icons.Default.Dialpad),
            NavItem("Recents", Icons.Default.History),
            NavItem("Contacts", Icons.Default.Contacts),
            NavItem("Notes", Icons.Default.EditNote),
            NavItem("Settings", Icons.Default.Settings)
        )
    }

    LaunchedEffect(initialNumber) {
        if (initialNumber.isNotEmpty()) {
            dialedNumber = initialNumber
            selectedTab = 0
            settingsPage = SettingsPage.Root
            onClearInitialNumber()
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 4) {
            app.onDeviceSuggestionClient.refreshStatusAsync()
            app.onDeviceTranslationManager.refreshStatusAsync()
        }
    }

    val defaultDialerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        isDefaultDialer = DefaultDialerHelper.isDefaultDialer(context)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasAllPermissions = checkRequiredPermissions(context)
        recentCalls = app.callRepository.loadRecentCalls()
        contacts = app.contactsRepository.loadContacts()
    }

    val ringtonePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val pickedUri: Uri? = result.data?.let { data ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                }
            }
            when {
                pickedUri == null -> {
                    app.settingsRepository.setRingtoneSelection(
                        mode = RingtoneMode.SILENT,
                        customUri = "",
                        customTitle = ""
                    )
                }

                RingtoneManager.isDefault(pickedUri) -> {
                    app.settingsRepository.setRingtoneSelection(
                        mode = RingtoneMode.SYSTEM_DEFAULT,
                        customUri = "",
                        customTitle = ""
                    )
                }

                else -> {
                    val title = CallRingtonePlayer.resolveTitle(context, pickedUri)
                    app.settingsRepository.setRingtoneSelection(
                        mode = RingtoneMode.CUSTOM,
                        customUri = pickedUri.toString(),
                        customTitle = title
                    )
                }
            }
        }
    }

    DisposableEffect(ringtonePreviewPlayer) {
        onDispose {
            ringtonePreviewPlayer.stop()
            isRingtonePreviewPlaying = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isDefaultDialer = DefaultDialerHelper.isDefaultDialer(context)
                app.shizukuAudioBridge.refreshStatus()
                hasAllPermissions = checkRequiredPermissions(context)
                recentCalls = app.callRepository.loadRecentCalls()
                contacts = app.contactsRepository.loadContacts()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .imePadding()
            ) {
                Spacer(modifier = Modifier.height(8.dp))
                val headerFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                AnimatedContent(
                    targetState = if (isSettingsSubPage) settingsPage else null,
                    transitionSpec = {
                        fadeIn(headerFadeSpec) togetherWith fadeOut(headerFadeSpec)
                    },
                    label = "main_header_transition"
                ) { activeSubPage ->
                    if (activeSubPage != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { settingsPage = SettingsPage.Root }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back to settings"
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeSubPage.title,
                                    style = MaterialTheme.typography.titleLargeEmphasized
                                )
                                activeSubPage.subtitle?.let { subtitle ->
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(MaterialShapes.Cookie9Sided.toShape())
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Translate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Callator",
                                    style = MaterialTheme.typography.headlineMediumEmphasized
                                )
                                Text(
                                    text = "Offline caller-only English translator",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SetupStatusIndicator(
                                isDefaultDialer = isDefaultDialer,
                                shizukuStatus = shizukuStatus,
                                hasAllPermissions = hasAllPermissions,
                                onDeviceLocalStatus = onDeviceLocalStatus,
                                onRequestDefaultDialer = {
                                    DefaultDialerHelper.createRequestDefaultDialerIntent(context)?.let {
                                        defaultDialerLauncher.launch(it)
                                    }
                                },
                                onRequestPermissions = {
                                    permissionLauncher.launch(requiredPermissions())
                                },
                                onGrantShizuku = {
                                    app.shizukuAudioBridge.requestPermission()
                                },
                                onRefreshShizuku = {
                                    app.shizukuAudioBridge.refreshStatus()
                                },
                                onPrepareOnDeviceLocal = {
                                    if (onDeviceLocalStatus is OnDeviceLocalStatus.Downloadable) {
                                        app.onDeviceTranslationManager.prepareModelsAsync()
                                    } else {
                                        app.onDeviceTranslationManager.refreshStatusAsync(force = true)
                                    }
                                }
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = activeCall != null) {
                    Column {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            onClick = {
                                context.startActivity(Intent(context, InCallActivity::class.java))
                            },
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = MaterialTheme.shapes.extraLarge,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(MaterialShapes.SoftBurst.toShape())
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Call,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Return to Active Call (${activeCall?.phoneNumber.orEmpty()})",
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                val tabFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = {
                        fadeIn(tabFadeSpec) togetherWith fadeOut(tabFadeSpec)
                    },
                    label = "dialer_tab_transition",
                    modifier = Modifier.weight(1f)
                ) { tab ->
                    when (tab) {
                        0 -> KeypadScreen(
                            number = dialedNumber,
                            onNumberChange = { dialedNumber = it },
                            onPlaceCall = {
                                app.callRepository.placeOutgoingCall(dialedNumber)
                            },
                            onAddContact = { rawNumber ->
                                val trimmed = rawNumber.trim()
                                if (trimmed.isNotEmpty()) {
                                    val insertIntent = Intent(Intent.ACTION_INSERT_OR_EDIT).apply {
                                        type = ContactsContract.Contacts.CONTENT_ITEM_TYPE
                                        putExtra(ContactsContract.Intents.Insert.PHONE, trimmed)
                                        putExtra("finishActivityOnSaveCompleted", true)
                                    }
                                    runCatching { context.startActivity(insertIntent) }
                                        .onFailure {
                                            Toast.makeText(
                                                context,
                                                "No Contacts app available to save contact",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                }
                            }
                        )

                        1 -> RecentsScreen(
                            calls = recentCalls,
                            savedRecords = savedRecords,
                            callHistoryStore = app.callHistoryStore,
                            onCallNumber = { number ->
                                app.callRepository.placeOutgoingCall(number)
                            },
                            onDeleteSavedRecord = app.callHistoryStore::deleteRecord
                        )

                        2 -> ContactsScreen(
                            contacts = contacts,
                            onCallContact = { contact ->
                                app.callRepository.placeOutgoingCall(contact.phoneNumber)
                            }
                        )

                        3 -> AiContextScreen(
                            contextState = aiContextState,
                            onSelectProfile = app.aiContextRepository::selectProfile,
                            onCreateProfile = app.aiContextRepository::createProfile,
                            onRenameProfile = app.aiContextRepository::renameProfile,
                            onUpdateContent = app.aiContextRepository::updateProfileContent,
                            onDeleteProfile = app.aiContextRepository::deleteProfile,
                            isKeyboardOpen = isKeyboardOpen
                        )

                        else -> SettingsScreen(
                            currentPage = settingsPage,
                            settings = settings,
                            onDeviceStatus = onDeviceStatus,
                            onDeviceLocalStatus = onDeviceLocalStatus,
                            isRingtonePreviewPlaying = isRingtonePreviewPlaying,
                            onNavigate = { settingsPage = it },
                            onSelectTranslationEngine = app.settingsRepository::setTranslationEngine,
                            onToggleUseAiNotesForTranslation = app.settingsRepository::setUseAiNotesForTranslation,
                            onToggleLocalTtsPlayback = app.translationController::setLocalTtsPlaybackEnabled,
                            onPrepareOnDeviceLocalTranslation = {
                                if (onDeviceLocalStatus is OnDeviceLocalStatus.Downloadable) {
                                    app.onDeviceTranslationManager.prepareModelsAsync()
                                } else {
                                    app.onDeviceTranslationManager.refreshStatusAsync(force = true)
                                }
                            },
                            onSelectRingtoneMode = { mode ->
                                ringtonePreviewPlayer.stop()
                                isRingtonePreviewPlaying = false
                                app.settingsRepository.setRingtoneSelection(mode)
                            },
                            onPickCustomRingtone = {
                                ringtonePreviewPlayer.stop()
                                isRingtonePreviewPlaying = false
                                val existingUri: Uri? = when (settings.ringtoneMode) {
                                    RingtoneMode.SILENT -> null
                                    RingtoneMode.SYSTEM_DEFAULT ->
                                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                                    RingtoneMode.CUSTOM ->
                                        settings.customRingtoneUri
                                            .takeIf { it.isNotBlank() }
                                            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                                            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                                }
                                val pickerIntent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_RINGTONE)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select Call Ringtone")
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
                                }
                                runCatching { ringtonePickerLauncher.launch(pickerIntent) }
                                    .onFailure {
                                        Toast.makeText(
                                            context,
                                            "Unable to open ringtone picker",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                            },
                            onToggleRingtonePreview = {
                                if (isRingtonePreviewPlaying) {
                                    ringtonePreviewPlayer.stop()
                                    isRingtonePreviewPlaying = false
                                } else {
                                    isRingtonePreviewPlaying = ringtonePreviewPlayer.startPreview(
                                        mode = settings.ringtoneMode,
                                        customUriString = settings.customRingtoneUri
                                    )
                                }
                            },
                            onStopRingtonePreview = {
                                ringtonePreviewPlayer.stop()
                                isRingtonePreviewPlaying = false
                            },
                            onToggleVibrateOnRing = app.settingsRepository::setVibrateOnRing,
                            onSelectAudioSource = app.settingsRepository::setAudioSourceOption,
                            onToggleAutoStart = app.settingsRepository::setAutoStartTranslation,
                            onToggleAutoRecord = app.settingsRepository::setAutoRecordCalls,
                            onToggleShowOriginal = app.settingsRepository::setShowOriginalSpeech,
                            onToggleAiSuggestions = app.translationController::setAiSuggestionsEnabled,
                            onSelectAiSuggestionLanguage = app.settingsRepository::setAiSuggestionLanguage,
                            onSelectAiSuggestionTone = app.translationController::setAiSuggestionTone,
                            onSelectAiSuggestionEngine = app.translationController::setAiSuggestionEngine,
                            onPrepareOnDeviceAi = {
                                when (onDeviceStatus) {
                                    is OnDeviceAiStatus.Downloadable ->
                                        app.onDeviceSuggestionClient.startDownload()
                                    is OnDeviceAiStatus.Downloading ->
                                        app.onDeviceSuggestionClient.startDownload(forceRestart = true)
                                    else ->
                                        app.onDeviceSuggestionClient.refreshStatusAsync()
                                }
                            }
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = !isSettingsSubPage && !isKeyboardOpen,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(1f)
            ) {
                HorizontalFloatingToolbar(
                    expanded = true,
                    colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        navItems.forEachIndexed { index, item ->
                            val selected = selectedTab == index
                            ToggleButton(
                                checked = selected,
                                onCheckedChange = {
                                    selectedTab = index
                                    if (index == 1) {
                                        recentCalls = app.callRepository.loadRecentCalls()
                                    } else if (index == 2) {
                                        contacts = app.contactsRepository.loadContacts()
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp),
                                colors = ToggleButtonDefaults.colors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0f),
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                                    checkedContentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = item.label,
                                    modifier = Modifier.size(20.dp)
                                )
                                AnimatedVisibility(visible = selected) {
                                    Row {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = item.label,
                                            style = MaterialTheme.typography.labelLargeEmphasized,
                                            maxLines = 1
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
}

private fun requiredPermissions(): Array<String> {
    val list = mutableListOf(
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.WRITE_CALL_LOG,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.RECORD_AUDIO
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        list.add(Manifest.permission.POST_NOTIFICATIONS)
    }
    return list.toTypedArray()
}

private fun checkRequiredPermissions(context: Context): Boolean {
    return requiredPermissions().all { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }
}
