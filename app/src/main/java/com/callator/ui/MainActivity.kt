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
import androidx.activity.SystemBarStyle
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.callator.CallatorApplication
import com.callator.data.AiSuggestionEngine
import com.callator.data.ContactItem
import com.callator.data.LiveTranslationEngine
import com.callator.data.MyProfileInfo
import com.callator.data.RingtoneMode
import com.callator.network.Gemma4ModelStatus
import com.callator.network.OnDeviceAiStatus
import com.callator.network.OnDeviceLocalStatus
import com.callator.telecom.CallNotificationHelper
import com.callator.telecom.CallRingtonePlayer
import com.callator.telecom.DefaultDialerHelper
import com.callator.telecom.RecentCallItem
import com.callator.ui.components.OneUiPopupMenu
import com.callator.ui.components.OneUiPopupMenuDivider
import com.callator.ui.components.OneUiPopupMenuItem
import com.callator.ui.components.SetupStatusIndicator
import com.callator.ui.screens.AiContextScreen
import com.callator.ui.screens.ContactDetailScreen
import com.callator.ui.screens.ContactSearchOverlay
import com.callator.ui.screens.ContactsScreen
import com.callator.ui.screens.KeypadScreen
import com.callator.ui.screens.RecentsFilter
import com.callator.ui.screens.RecentsScreen
import com.callator.ui.screens.SettingsPage
import com.callator.ui.screens.SettingsScreen
import com.callator.ui.theme.CallatorTheme

private enum class MainDestination {
    Tabs,
    AiNotes,
    Settings
}

class MainActivity : ComponentActivity() {

    private var initialDialNumber by mutableStateOf("")
    private var openRecentsRequestCount by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        val app = application as CallatorApplication
        setContent {
            CallatorTheme(darkTheme = true, dynamicColor = false) {
                DialerMainScreen(
                    app = app,
                    initialNumber = initialDialNumber,
                    openRecentsRequestCount = openRecentsRequestCount,
                ) { initialDialNumber = "" }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data
        if (data?.scheme == "tel") {
            initialDialNumber = data.schemeSpecificPart.orEmpty()
        }
        val shouldOpenRecents = (intent?.action == ACTION_OPEN_RECENTS) ||
            (intent?.getBooleanExtra(EXTRA_OPEN_RECENTS, false) == true)
        if (shouldOpenRecents) {
            CallNotificationHelper.clearMissedCallsInTelecom(this)
            openRecentsRequestCount += 1
        }
    }

    companion object {
        const val ACTION_OPEN_RECENTS = "com.callator.ui.ACTION_OPEN_RECENTS"
        const val EXTRA_OPEN_RECENTS = "com.callator.ui.EXTRA_OPEN_RECENTS"
    }
}

private data class NavItem(
    val label: String,
    val icon: ImageVector,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DialerMainScreen(
    app: CallatorApplication,
    initialNumber: String,
    openRecentsRequestCount: Int,
    onClearInitialNumber: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val shizukuStatus by app.shizukuAudioBridge.status.collectAsState()
    val settings by app.settingsRepository.settings.collectAsState()
    val activeCall by app.callRepository.activeCall.collectAsState()
    val savedRecords by app.callHistoryStore.records.collectAsState()
    val aiContextState by app.aiContextRepository.state.collectAsState()
    val intentionState by app.callIntentionRepository.state.collectAsState()
    val onDeviceStatus by app.onDeviceSuggestionClient.status.collectAsState()
    val onDeviceLocalStatus by app.onDeviceTranslationManager.status.collectAsState()
    val gemma4Status by app.gemma4AudioModelManager.status.collectAsState()
    val parakeetStatus by app.parakeetModelManager.status.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var mainDestination by rememberSaveable { mutableStateOf(MainDestination.Tabs) }
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.Root) }
    var recentsFilter by rememberSaveable { mutableStateOf(RecentsFilter.ALL) }
    var isSearchOpen by rememberSaveable { mutableStateOf(value = false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var dialedNumber by remember { mutableStateOf("") }
    var isDefaultDialer by remember { mutableStateOf(DefaultDialerHelper.isDefaultDialer(context)) }
    var recentCalls by remember { mutableStateOf<List<RecentCallItem>>(emptyList()) }
    var contacts by remember { mutableStateOf<List<ContactItem>>(emptyList()) }
    var myProfile by remember { mutableStateOf<MyProfileInfo?>(null) }
    var hasAllPermissions by remember { mutableStateOf(checkRequiredPermissions(context)) }
    var recentsHeaderCollapsed by remember { mutableStateOf(value = false) }
    var contactsHeaderCollapsed by remember { mutableStateOf(value = false) }
    var showFilterMenu by remember { mutableStateOf(value = false) }
    var showOverflowMenu by remember { mutableStateOf(value = false) }
    var inspectedContact by remember { mutableStateOf<ContactItem?>(null) }
    var pendingDialNumber by remember { mutableStateOf<String?>(null) }
    var showDefaultDialerCallPrompt by remember { mutableStateOf(value = false) }

    val recentsListState = rememberLazyListState()
    val contactsListState = rememberLazyListState()

    val ringtonePreviewPlayer = remember(context) { CallRingtonePlayer(context) }
    var isRingtonePreviewPlaying by remember { mutableStateOf(value = false) }

    val isSettingsSubPage = (mainDestination == MainDestination.Settings) && (settingsPage != SettingsPage.Root)
    val isKeyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showBottomPill = (mainDestination == MainDestination.Tabs) &&
        !isSearchOpen &&
        (inspectedContact == null) &&
        !isKeyboardOpen

    BackHandler(enabled = (inspectedContact != null) || isSearchOpen || (mainDestination != MainDestination.Tabs)) {
        when {
            inspectedContact != null -> {
                inspectedContact = null
            }
            isSearchOpen -> {
                isSearchOpen = false
                searchQuery = ""
            }
            (mainDestination == MainDestination.Settings) && (settingsPage != SettingsPage.Root) -> {
                settingsPage = SettingsPage.Root
            }
            else -> {
                mainDestination = MainDestination.Tabs
            }
        }
    }

    val navItems = remember {
        listOf(
            NavItem("Keypad", Icons.Default.Dialpad),
            NavItem("Recents", Icons.Default.History),
            NavItem("Contacts", Icons.Default.PersonOutline),
        )
    }

    LaunchedEffect(initialNumber) {
        if (initialNumber.isNotEmpty()) {
            dialedNumber = initialNumber
            selectedTab = 0
            mainDestination = MainDestination.Tabs
            settingsPage = SettingsPage.Root
            isSearchOpen = false
            searchQuery = ""
            onClearInitialNumber()
        }
    }

    LaunchedEffect(openRecentsRequestCount) {
        if (openRecentsRequestCount > 0) {
            selectedTab = 1
            mainDestination = MainDestination.Tabs
            settingsPage = SettingsPage.Root
            isSearchOpen = false
            searchQuery = ""
            inspectedContact = null
            CallNotificationHelper.clearMissedCallsInTelecom(context)
        }
    }

    LaunchedEffect(selectedTab, mainDestination) {
        if ((mainDestination == MainDestination.Tabs) && (selectedTab == 1)) {
            CallNotificationHelper.clearMissedCallsInTelecom(context)
        }
    }

    LaunchedEffect(mainDestination, shizukuStatus) {
        if (mainDestination == MainDestination.Settings) {
            app.onDeviceSuggestionClient.refreshStatusAsync()
            app.onDeviceTranslationManager.refreshStatusAsync()
            app.gemma4AudioModelManager.refreshStatusAsync(force = true)
        }
    }

    val gemma4FilePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            app.gemma4AudioModelManager.importFromUriAsync(uri) {
                app.settingsRepository.autoSelectGemma4OnceIfNeeded()
            }
        }
    }

    val defaultDialerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val nowDefault = DefaultDialerHelper.isDefaultDialer(context)
        isDefaultDialer = nowDefault
        val numberToCall = pendingDialNumber
        if (nowDefault && !numberToCall.isNullOrBlank()) {
            pendingDialNumber = null
            showDefaultDialerCallPrompt = false
            app.callRepository.placeOutgoingCall(numberToCall)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasAllPermissions = checkRequiredPermissions(context)
        recentCalls = app.callRepository.loadRecentCalls()
        contacts = app.contactsRepository.loadContacts()
        myProfile = app.contactsRepository.loadMyProfile()
        val hasCallPhone = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED
        val numberToCall = pendingDialNumber
        if (hasCallPhone && !numberToCall.isNullOrBlank()) {
            if (DefaultDialerHelper.isDefaultDialer(context)) {
                pendingDialNumber = null
                app.callRepository.placeOutgoingCall(numberToCall)
            } else {
                isDefaultDialer = false
                showDefaultDialerCallPrompt = true
            }
        }
    }

    fun requestOutgoingCall(rawNumber: String) {
        val clean = rawNumber.trim()
        if (clean.isEmpty()) return
        val hasCallPhone = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCallPhone) {
            pendingDialNumber = clean
            permissionLauncher.launch(requiredPermissions())
            return
        }
        val defaultNow = DefaultDialerHelper.isDefaultDialer(context)
        isDefaultDialer = defaultNow
        if (!defaultNow) {
            pendingDialNumber = clean
            showDefaultDialerCallPrompt = true
            return
        }
        pendingDialNumber = null
        app.callRepository.placeOutgoingCall(clean)
    }

    if (showDefaultDialerCallPrompt) {
        AlertDialog(
            onDismissRequest = {
                showDefaultDialerCallPrompt = false
                pendingDialNumber = null
            },
            title = { Text("Set Callator as Default Phone") },
            text = {
                Text(
                    "Live translation and AI reply suggestions only appear during calls when Callator is your default Phone app. Without it, calls open in the system Phone screen.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDefaultDialerCallPrompt = false
                        val roleIntent = DefaultDialerHelper.createRequestDefaultDialerIntent(context)
                        if (roleIntent != null) {
                            defaultDialerLauncher.launch(roleIntent)
                        } else {
                            Toast.makeText(
                                context,
                                "Set Callator as default Phone app in system Settings",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                ) {
                    Text("Set as Default")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        val numberToCall = pendingDialNumber
                        showDefaultDialerCallPrompt = false
                        pendingDialNumber = null
                        if (!numberToCall.isNullOrBlank()) {
                            app.callRepository.placeOutgoingCall(numberToCall)
                        }
                    },
                ) {
                    Text("Use System Phone")
                }
            },
        )
    }

    val ringtonePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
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
                        customTitle = "",
                    )
                }

                RingtoneManager.isDefault(pickedUri) -> {
                    app.settingsRepository.setRingtoneSelection(
                        mode = RingtoneMode.SYSTEM_DEFAULT,
                        customUri = "",
                        customTitle = "",
                    )
                }

                else -> {
                    val title = CallRingtonePlayer.resolveTitle(context, pickedUri)
                    app.settingsRepository.setRingtoneSelection(
                        mode = RingtoneMode.CUSTOM,
                        customUri = pickedUri.toString(),
                        customTitle = title,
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
                app.onDeviceTranslationManager.refreshStatusAsync()
                app.onDeviceSuggestionClient.refreshStatusAsync()
                hasAllPermissions = checkRequiredPermissions(context)
                recentCalls = app.callRepository.loadRecentCalls()
                val updatedContacts = app.contactsRepository.loadContacts()
                contacts = updatedContacts
                myProfile = app.contactsRepository.loadMyProfile()
                inspectedContact?.let { current ->
                    inspectedContact = updatedContacts.firstOrNull { (id, _, _, _, _, contactId) ->
                        ((current.contactId > 0L) && (contactId == current.contactId)) ||
                            (id == current.id)
                    } ?: current
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .imePadding(),
            ) {
                Spacer(modifier = Modifier.height(6.dp))
                val headerFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                AnimatedContent(
                    targetState = when {
                        inspectedContact != null -> "contact_detail"
                        isSearchOpen -> "search"
                        mainDestination == MainDestination.AiNotes -> "ai_notes"
                        mainDestination == MainDestination.Settings -> "settings_${settingsPage.name}"
                        else -> "tabs"
                    },
                    transitionSpec = {
                        fadeIn(headerFadeSpec) togetherWith fadeOut(headerFadeSpec)
                    },
                    label = "main_header_transition",
                ) { headerMode ->
                    when {
                        (headerMode == "contact_detail") || (headerMode == "search") -> Unit

                        headerMode == "ai_notes" -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { mainDestination = MainDestination.Tabs }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back",
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "AI Notes",
                                        style = MaterialTheme.typography.titleLargeEmphasized,
                                    )
                                    Text(
                                        text = "Personal profile & call intentions",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        headerMode.startsWith("settings_") -> {
                            val title = if (isSettingsSubPage) settingsPage.title else "Settings"
                            val subtitle = if (isSettingsSubPage) settingsPage.subtitle else null
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = {
                                        if (isSettingsSubPage) {
                                            settingsPage = SettingsPage.Root
                                        } else {
                                            mainDestination = MainDestination.Tabs
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChevronLeft,
                                        contentDescription = "Back",
                                        modifier = Modifier.size(30.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleLargeEmphasized,
                                    )
                                    subtitle?.let { sub ->
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        else -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val collapsedTitle = when (selectedTab) {
                                    1 -> if (recentsHeaderCollapsed) "Phone" else null
                                    2 -> if (contactsHeaderCollapsed) "Phone" else null
                                    else -> null
                                }
                                collapsedTitle?.let { title ->
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleLarge.copy(
                                            fontSize = 21.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.weight(1f))

                                val usesGemma4 =
                                    (settings.translationEngine == LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO) ||
                                        (settings.aiSuggestionsEnabled && (settings.aiSuggestionEngine == AiSuggestionEngine.GEMMA4))

                                SetupStatusIndicator(
                                    isDefaultDialer = isDefaultDialer,
                                    shizukuStatus = shizukuStatus,
                                    hasAllPermissions = hasAllPermissions,
                                    onDeviceLocalStatus = onDeviceLocalStatus,
                                    usesGemma4 = usesGemma4,
                                    gemma4Status = gemma4Status,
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
                                    },
                                    onPrepareGemma4 = {
                                        if (app.gemma4AudioModelManager.isModelAvailableOnDisk()) {
                                            app.gemma4AudioModelManager.ensureInitializedAsync(preferGpu = true)
                                        } else {
                                            app.gemma4AudioModelManager.refreshStatusAsync(force = true)
                                        }
                                    },
                                )

                                if (selectedTab == 1) {
                                    Box {
                                        IconButton(onClick = { showFilterMenu = true }) {
                                            Icon(
                                                imageVector = Icons.Default.FilterList,
                                                contentDescription = "Filter calls",
                                                tint = if (recentsFilter == RecentsFilter.TRANSCRIPTS_AUDIO) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                            )
                                        }
                                        OneUiPopupMenu(
                                            expanded = showFilterMenu,
                                            onDismissRequest = { showFilterMenu = false },
                                            minWidth = 220.dp,
                                            maxWidth = 264.dp,
                                        ) {
                                            RecentsFilter.entries.forEachIndexed { index, option ->
                                                if (index > 0) {
                                                    OneUiPopupMenuDivider()
                                                }
                                                OneUiPopupMenuItem(
                                                    title = option.label,
                                                    selected = recentsFilter == option,
                                                    onClick = {
                                                        recentsFilter = option
                                                        showFilterMenu = false
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }

                                if (selectedTab == 2) {
                                    IconButton(
                                        onClick = {
                                            val insertIntent = Intent(
                                                Intent.ACTION_INSERT,
                                                ContactsContract.Contacts.CONTENT_URI,
                                            ).apply {
                                                putExtra("finishActivityOnSaveCompleted", true)
                                            }
                                            runCatching { context.startActivity(insertIntent) }
                                                .onFailure {
                                                    Toast.makeText(
                                                        context,
                                                        "No Contacts app available",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = "Add contact",
                                            tint = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = {
                                        contacts = app.contactsRepository.loadContacts()
                                        isSearchOpen = true
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "Search contacts",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }

                                Box {
                                    IconButton(onClick = { showOverflowMenu = true }) {
                                        Icon(
                                            imageVector = Icons.Default.MoreVert,
                                            contentDescription = "More options",
                                            tint = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    OneUiPopupMenu(
                                        expanded = showOverflowMenu,
                                        onDismissRequest = { showOverflowMenu = false },
                                    ) {
                                        OneUiPopupMenuItem(
                                            title = "AI Notes",
                                            subtitle = "Profile & call intentions",
                                            icon = Icons.Default.EditNote,
                                            iconTint = Color(0xFFA794F2),
                                            onClick = {
                                                showOverflowMenu = false
                                                mainDestination = MainDestination.AiNotes
                                            },
                                        )
                                        OneUiPopupMenuDivider()
                                        OneUiPopupMenuItem(
                                            title = "Settings",
                                            subtitle = "Translation, AI & audio",
                                            icon = Icons.Default.Settings,
                                            iconTint = Color(0xFF60BBE8),
                                            onClick = {
                                                showOverflowMenu = false
                                                settingsPage = SettingsPage.Root
                                                mainDestination = MainDestination.Settings
                                            },
                                        )
                                    }
                                }
                            }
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
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(MaterialShapes.SoftBurst.toShape())
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Call,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Return to Active Call (${activeCall?.phoneNumber.orEmpty()})",
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                val tabFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                AnimatedContent(
                    targetState = when {
                        inspectedContact != null -> -2
                        isSearchOpen -> -1
                        mainDestination == MainDestination.AiNotes -> 3
                        mainDestination == MainDestination.Settings -> 4
                        else -> selectedTab
                    },
                    transitionSpec = {
                        fadeIn(tabFadeSpec) togetherWith fadeOut(tabFadeSpec)
                    },
                    label = "dialer_tab_transition",
                    modifier = Modifier.weight(1f),
                ) { viewState ->
                    when (viewState) {
                        -2 -> {
                            inspectedContact?.let { selected ->
                                ContactDetailScreen(
                                    contact = selected,
                                    allContactEntries = contacts,
                                    contactsRepository = app.contactsRepository,
                                    recentCalls = recentCalls,
                                    savedRecords = savedRecords,
                                    onBack = { inspectedContact = null },
                                    onCallNumber = { number ->
                                        requestOutgoingCall(number)
                                    },
                                    onDeleteSavedRecord = app.callHistoryStore::deleteRecord,
                                )
                            }
                        }

                        -1 -> ContactSearchOverlay(
                            contacts = contacts,
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            onOpenContact = { contact ->
                                inspectedContact = contact
                            },
                            onCallContact = { (_, _, phoneNumber) ->
                                requestOutgoingCall(phoneNumber)
                            },
                            onClose = {
                                isSearchOpen = false
                                searchQuery = ""
                            },
                        )

                        0 -> KeypadScreen(
                            number = dialedNumber,
                            onNumberChange = { dialedNumber = it },
                            onPlaceCall = {
                                requestOutgoingCall(dialedNumber)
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
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                }
                            },
                        )

                        1 -> RecentsScreen(
                            calls = recentCalls,
                            savedRecords = savedRecords,
                            callHistoryStore = app.callHistoryStore,
                            selectedFilter = recentsFilter,
                            onCallNumber = { number ->
                                requestOutgoingCall(number)
                            },
                            onDeleteSavedRecord = app.callHistoryStore::deleteRecord,
                            onHeaderCollapsedChange = { recentsHeaderCollapsed = it },
                            listState = recentsListState,
                        )

                        2 -> ContactsScreen(
                            contacts = contacts,
                            activeProfileTitle = aiContextState.activeProfile?.title.orEmpty(),
                            myProfilePhotoUri = myProfile?.photoUri,
                            myProfileName = myProfile?.displayName,
                            onOpenContact = { contact ->
                                inspectedContact = contact
                            },
                            onOpenAiNotes = {
                                mainDestination = MainDestination.AiNotes
                            },
                            onOpenFavoritesSetup = {
                                val viewIntent = Intent(
                                    Intent.ACTION_VIEW,
                                    ContactsContract.Contacts.CONTENT_URI,
                                )
                                runCatching { context.startActivity(viewIntent) }
                                    .onFailure {
                                        Toast.makeText(
                                            context,
                                            "No Contacts app available",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                            },
                            onHeaderCollapsedChange = { contactsHeaderCollapsed = it },
                            listState = contactsListState,
                        )

                        3 -> AiContextScreen(
                            contextState = aiContextState,
                            intentionState = intentionState,
                            onSelectProfile = app.aiContextRepository::selectProfile,
                            onCreateProfile = app.aiContextRepository::createProfile,
                            onRenameProfile = app.aiContextRepository::renameProfile,
                            onUpdateContent = app.aiContextRepository::updateProfileContent,
                            onDeleteProfile = app.aiContextRepository::deleteProfile,
                            onCreateIntention = app.callIntentionRepository::createIntention,
                            onUpdateIntention = app.callIntentionRepository::updateIntention,
                            onDeleteIntention = app.callIntentionRepository::deleteIntention,
                            isKeyboardOpen = isKeyboardOpen,
                        )

                        else -> SettingsScreen(
                            currentPage = settingsPage,
                            settings = settings,
                            onDeviceStatus = onDeviceStatus,
                            onDeviceLocalStatus = onDeviceLocalStatus,
                            gemma4Status = gemma4Status,
                            parakeetStatus = parakeetStatus,
                            isRingtonePreviewPlaying = isRingtonePreviewPlaying,
                            onNavigate = { settingsPage = it },
                            onSelectTranslationEngine = app.translationController::setTranslationEngine,
                            onToggleUseAiNotesForTranslation = app.translationController::setUseAiNotesForTranslation,
                            onToggleLocalTtsPlayback = app.translationController::setLocalTtsPlaybackEnabled,
                            onPrepareOnDeviceLocalTranslation = {
                                if (onDeviceLocalStatus is OnDeviceLocalStatus.Downloadable) {
                                    app.onDeviceTranslationManager.prepareModelsAsync()
                                } else {
                                    app.onDeviceTranslationManager.refreshStatusAsync(force = true)
                                }
                            },
                            onImportGemma4FromEdgeGallery = {
                                app.gemma4AudioModelManager.importFromEdgeGalleryAsync {
                                    app.settingsRepository.autoSelectGemma4OnceIfNeeded()
                                }
                            },
                            onPickGemma4File = {
                                gemma4FilePickerLauncher.launch(arrayOf("*/*"))
                            },
                            onDownloadGemma4 = {
                                app.gemma4AudioModelManager.downloadModelAsync {
                                    app.settingsRepository.autoSelectGemma4OnceIfNeeded()
                                }
                            },
                            onWarmupGemma4 = {
                                app.gemma4AudioModelManager.ensureInitializedAsync(preferGpu = true)
                            },
                            onUnloadGemma4 = app.gemma4AudioModelManager::unloadEngine,
                            onCancelGemma4Transfer = app.gemma4AudioModelManager::cancelTransfer,
                            onDeleteGemma4 = {
                                app.gemma4AudioModelManager.deleteModel()
                            },
                            onDownloadParakeet = {
                                app.parakeetModelManager.downloadModelsAsync {
                                    app.translationController.setTranslationEngine(
                                        LiveTranslationEngine.ON_DEVICE_PARAKEET_V3,
                                    )
                                }
                            },
                            onCancelParakeetDownload = app.parakeetModelManager::cancelDownload,
                            onWarmupParakeet = {
                                app.parakeetModelManager.ensureInitializedAsync()
                            },
                            onUnloadParakeet = app.parakeetModelManager::unloadEngine,
                            onDeleteParakeet = {
                                app.parakeetModelManager.deleteModels()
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
                                            ?.let { runCatching { it.toUri() }.getOrNull() }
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
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                            },
                            onToggleRingtonePreview = {
                                isRingtonePreviewPlaying = if (isRingtonePreviewPlaying) {
                                    ringtonePreviewPlayer.stop()
                                    false
                                } else {
                                    ringtonePreviewPlayer.startPreview(
                                        mode = settings.ringtoneMode,
                                        customUriString = settings.customRingtoneUri,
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
                            onSelectAiSuggestionLanguage = app.translationController::setAiSuggestionLanguage,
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
                            },
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = showBottomPill,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(1f),
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(136.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color(0xCC0B0B0D),
                                        Color(0xFF0B0B0D),
                                    ),
                                ),
                            ),
                    )

                    OneUiBottomFloatingPill(
                        navItems = navItems,
                        selectedTab = selectedTab,
                        onSelectTab = { index ->
                            selectedTab = index
                            if (index == 1) {
                                recentCalls = app.callRepository.loadRecentCalls()
                            } else if (index == 2) {
                                contacts = app.contactsRepository.loadContacts()
                            }
                        },
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(bottom = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OneUiBottomFloatingPill(
    navItems: List<NavItem>,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.10f)),
        shadowElevation = 12.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            navItems.forEachIndexed { index, (label, icon) ->
                val selected = selectedTab == index
                val interactionSource = remember { MutableInteractionSource() }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (selected) Color.White.copy(alpha = 0.12f) else Color.Transparent,
                        )
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                        ) { onSelectTab(index) }
                        .padding(horizontal = 22.dp, vertical = 7.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = if (selected) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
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
        Manifest.permission.RECORD_AUDIO,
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
