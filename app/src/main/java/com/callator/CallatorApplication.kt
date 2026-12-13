package com.callator

import android.app.Application
import com.callator.data.AiContextRepository
import com.callator.data.AiSuggestionEngine
import com.callator.data.CallHistoryStore
import com.callator.data.CallIntentionRepository
import com.callator.data.ContactsRepository
import com.callator.data.SettingsRepository
import com.callator.network.Gemma4AudioModelManager
import com.callator.network.LocalTtsAudioPlayer
import com.callator.network.OnDeviceReplySuggestionClient
import com.callator.network.OnDeviceTranslationManager
import com.callator.network.ParakeetModelManager
import com.callator.service.CallTranslationController
import com.callator.shizuku.ShizukuAudioBridge
import com.callator.telecom.CallRepository

class CallatorApplication : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var aiContextRepository: AiContextRepository
        private set

    lateinit var callIntentionRepository: CallIntentionRepository
        private set

    lateinit var contactsRepository: ContactsRepository
        private set

    lateinit var callHistoryStore: CallHistoryStore
        private set

    lateinit var shizukuAudioBridge: ShizukuAudioBridge
        private set

    lateinit var onDeviceSuggestionClient: OnDeviceReplySuggestionClient
        private set

    lateinit var onDeviceTranslationManager: OnDeviceTranslationManager
        private set

    lateinit var gemma4AudioModelManager: Gemma4AudioModelManager
        private set

    lateinit var parakeetModelManager: ParakeetModelManager
        private set

    lateinit var localTtsAudioPlayer: LocalTtsAudioPlayer
        private set

    lateinit var translationController: CallTranslationController
        private set

    lateinit var callRepository: CallRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        aiContextRepository = AiContextRepository(this)
        callIntentionRepository = CallIntentionRepository(this)
        contactsRepository = ContactsRepository(this)
        callHistoryStore = CallHistoryStore(this)
        shizukuAudioBridge = ShizukuAudioBridge(this)

        val currentSettings = settingsRepository.settings.value
        onDeviceSuggestionClient = OnDeviceReplySuggestionClient().apply {
            setPreferFastNpu(currentSettings.aiSuggestionEngine == AiSuggestionEngine.NANO_FAST)
            refreshStatusAsync()
        }
        onDeviceTranslationManager = OnDeviceTranslationManager(onDeviceSuggestionClient).apply {
            refreshStatusAsync()
            warmupAsync()
        }
        gemma4AudioModelManager = Gemma4AudioModelManager(
            context = this,
            shizukuAudioBridge = shizukuAudioBridge,
        ).apply {
            if (isModelAvailableOnDisk()) {
                settingsRepository.autoSelectGemma4OnceIfNeeded()
            }
            refreshStatusAsync()
        }
        onDeviceTranslationManager.attachGemma4ModelManager(gemma4AudioModelManager)
        parakeetModelManager = ParakeetModelManager(context = this).apply {
            refreshStatusAsync()
        }
        localTtsAudioPlayer = LocalTtsAudioPlayer(this).apply {
            setEnabled(currentSettings.localTtsPlaybackEnabled)
        }
        translationController = CallTranslationController(
            context = this,
            settingsRepository = settingsRepository,
            aiContextRepository = aiContextRepository,
            shizukuAudioBridge = shizukuAudioBridge,
            callIntentionRepository = callIntentionRepository,
            onDeviceSuggestionClient = onDeviceSuggestionClient,
            onDeviceTranslationManager = onDeviceTranslationManager,
            gemma4AudioModelManager = gemma4AudioModelManager,
            parakeetModelManager = parakeetModelManager,
            localTtsAudioPlayer = localTtsAudioPlayer
        )
        callRepository = CallRepository(
            context = this,
            callHistoryStore = callHistoryStore,
            translationController = translationController
        )
    }
}
