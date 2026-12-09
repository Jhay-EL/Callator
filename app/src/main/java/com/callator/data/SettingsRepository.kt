package com.callator.data

import android.content.Context
import android.media.MediaRecorder
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LiveTranslationEngine(
    val shortLabel: String,
    val description: String,
) {
    ON_DEVICE_FAST(
        shortLabel = "On-Device Fast (Recommended)",
        description = "Streaming Italian speech + instant offline ML Kit IT→EN (~20ms), keeping Gemini Nano NPU free for replies.",
    ),
    ON_DEVICE_CONTEXT_NANO(
        shortLabel = "On-Device Context (Nano)",
        description = "Streaming Italian speech + Gemini Nano context translation on AICore (uses AI Notes for names & terms).",
    ),
    ON_DEVICE_GEMMA4_AUDIO(
        shortLabel = "Gemma 4 E2B Audio (Multimodal)",
        description = "Single-model audio transcription + IT→EN translation on GPU/CPU (~2.59 GB). Auto-initializes when ringing.",
    ),
}

enum class RingtoneMode(
    val shortLabel: String,
    val description: String,
) {
    SYSTEM_DEFAULT(
        shortLabel = "System Default",
        description = "Use your device's default incoming call ringtone.",
    ),
    CUSTOM(
        shortLabel = "Custom Ringtone",
        description = "Play a specific ringtone chosen from your device.",
    ),
    SILENT(
        shortLabel = "Silent",
        description = "Mute incoming call ringtone audio.",
    ),
}

enum class CallAudioSourceOption(
    val audioSource: Int,
    val label: String,
    val description: String,
) {
    VOICE_DOWNLINK(
        audioSource = MediaRecorder.AudioSource.VOICE_DOWNLINK,
        label = "VOICE_DOWNLINK (Caller Only)",
        description = "Captures only the remote caller's voice via Shizuku (recommended).",
    ),
    VOICE_CALL(
        audioSource = MediaRecorder.AudioSource.VOICE_CALL,
        label = "VOICE_CALL (Fallback)",
        description = "Fallback for OEM audio HALs that reject VOICE_DOWNLINK.",
    ),
}

enum class AiSuggestionLanguage(
    val shortLabel: String,
    val description: String,
) {
    BILINGUAL_IT_EN(
        shortLabel = "Both (IT + EN)",
        description = "Shows the Italian reply to speak and its English meaning.",
    ),
    ITALIAN_ONLY(
        shortLabel = "Italian",
        description = "Shows only the Italian reply to speak.",
    ),
    ENGLISH_ONLY(
        shortLabel = "English",
        description = "Shows only the English suggested reply.",
    ),
}

enum class AiSuggestionTone(
    val shortLabel: String,
    val chipLabel: String,
    val description: String,
) {
    BALANCED(
        shortLabel = "Auto (Match Caller)",
        chipLabel = "Auto",
        description = "Adapts automatically to the caller's formality and your AI Notes.",
    ),
    FORMAL(
        shortLabel = "Formal (Employer / Legal)",
        chipLabel = "Formal",
        description = "Polite, professional tone (Italian 'Lei') for employers, lawyers, clinics, and offices.",
    ),
    INFORMAL(
        shortLabel = "Informal (Friends / Casual)",
        chipLabel = "Informal",
        description = "Warm, casual tone (Italian 'tu') for talking with friends and family.",
    ),
}

enum class AiSuggestionEngine(
    val shortLabel: String,
    val description: String,
) {
    NANO_FAST(
        shortLabel = "Nano Fast (NPU)",
        description = "Uses ModelPreference.FAST for lowest latency on flagship NPUs (e.g. Galaxy S25+).",
    ),
    NANO_FULL(
        shortLabel = "Nano Full Quality",
        description = "Uses the full Gemini Nano AICore model for richer phrasing.",
    ),
    GEMMA4(
        shortLabel = "Gemma 4 E2B (On-Device)",
        description = "Uses your local Gemma-4-E2B model for replies, falling back to Nano if unavailable.",
    ),
}

data class AppSettings(
    val translationEngine: LiveTranslationEngine = LiveTranslationEngine.ON_DEVICE_FAST,
    val useAiNotesForTranslation: Boolean = true,
    val ringtoneMode: RingtoneMode = RingtoneMode.SYSTEM_DEFAULT,
    val customRingtoneUri: String = "",
    val customRingtoneTitle: String = "",
    val vibrateOnRing: Boolean = true,
    val audioSourceOption: CallAudioSourceOption = CallAudioSourceOption.VOICE_DOWNLINK,
    val autoStartTranslation: Boolean = true,
    val autoRecordCalls: Boolean = false,
    val showOriginalSpeech: Boolean = false,
    val aiSuggestionsEnabled: Boolean = true,
    val aiSuggestionLanguage: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
    val aiSuggestionTone: AiSuggestionTone = AiSuggestionTone.BALANCED,
    val aiSuggestionEngine: AiSuggestionEngine = AiSuggestionEngine.NANO_FAST,
    val localTtsPlaybackEnabled: Boolean = false,
)

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("callator_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun loadSettings(): AppSettings {
        val translationEngineName = prefs.getString(
            KEY_TRANSLATION_ENGINE,
            LiveTranslationEngine.ON_DEVICE_FAST.name,
        )
        val translationEngine = LiveTranslationEngine.entries.firstOrNull {
            it.name == translationEngineName
        } ?: LiveTranslationEngine.ON_DEVICE_FAST
        val useAiNotesForTranslation = prefs.getBoolean(KEY_USE_AI_NOTES_FOR_TRANSLATION, true)
        val ringtoneModeName = prefs.getString(KEY_RINGTONE_MODE, RingtoneMode.SYSTEM_DEFAULT.name)
        val ringtoneMode = RingtoneMode.entries.firstOrNull {
            it.name == ringtoneModeName
        } ?: RingtoneMode.SYSTEM_DEFAULT
        val customRingtoneUri = prefs.getString(KEY_CUSTOM_RINGTONE_URI, "").orEmpty().trim()
        val customRingtoneTitle = prefs.getString(KEY_CUSTOM_RINGTONE_TITLE, "").orEmpty().trim()
        val vibrateOnRing = prefs.getBoolean(KEY_VIBRATE_ON_RING, true)
        val sourceName = prefs.getString(KEY_AUDIO_SOURCE, CallAudioSourceOption.VOICE_DOWNLINK.name)
        val source = CallAudioSourceOption.entries.firstOrNull { it.name == sourceName }
            ?: CallAudioSourceOption.VOICE_DOWNLINK
        val autoStart = prefs.getBoolean(KEY_AUTO_START, true)
        val autoRecord = prefs.getBoolean(KEY_AUTO_RECORD, false)
        val showOriginal = prefs.getBoolean(KEY_SHOW_ORIGINAL, false)
        val aiSuggestions = prefs.getBoolean(KEY_AI_SUGGESTIONS_ENABLED, true)
        val langName = prefs.getString(KEY_AI_SUGGESTION_LANGUAGE, AiSuggestionLanguage.BILINGUAL_IT_EN.name)
        val suggestionLang = AiSuggestionLanguage.entries.firstOrNull { it.name == langName }
            ?: AiSuggestionLanguage.BILINGUAL_IT_EN
        val toneName = prefs.getString(KEY_AI_SUGGESTION_TONE, AiSuggestionTone.BALANCED.name)
        val suggestionTone = AiSuggestionTone.entries.firstOrNull { it.name == toneName }
            ?: AiSuggestionTone.BALANCED
        val engineName = prefs.getString(KEY_AI_SUGGESTION_ENGINE, AiSuggestionEngine.NANO_FAST.name)
        val suggestionEngine = AiSuggestionEngine.entries.firstOrNull { it.name == engineName }
            ?: AiSuggestionEngine.NANO_FAST
        val localTtsPlayback = prefs.getBoolean(KEY_LOCAL_TTS_PLAYBACK_ENABLED, false)
        return AppSettings(
            translationEngine = translationEngine,
            useAiNotesForTranslation = useAiNotesForTranslation,
            ringtoneMode = ringtoneMode,
            customRingtoneUri = customRingtoneUri,
            customRingtoneTitle = customRingtoneTitle,
            vibrateOnRing = vibrateOnRing,
            audioSourceOption = source,
            autoStartTranslation = autoStart,
            autoRecordCalls = autoRecord,
            showOriginalSpeech = showOriginal,
            aiSuggestionsEnabled = aiSuggestions,
            aiSuggestionLanguage = suggestionLang,
            aiSuggestionTone = suggestionTone,
            aiSuggestionEngine = suggestionEngine,
            localTtsPlaybackEnabled = localTtsPlayback,
        )
    }

    fun setTranslationEngine(engine: LiveTranslationEngine) {
        prefs.edit { putString(KEY_TRANSLATION_ENGINE, engine.name) }
        _settings.value = _settings.value.copy(translationEngine = engine)
    }

    fun setUseAiNotesForTranslation(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_USE_AI_NOTES_FOR_TRANSLATION, enabled) }
        _settings.value = _settings.value.copy(useAiNotesForTranslation = enabled)
    }

    fun setRingtoneSelection(
        mode: RingtoneMode,
        customUri: String = _settings.value.customRingtoneUri,
        customTitle: String = _settings.value.customRingtoneTitle,
    ) {
        val trimmedUri = customUri.trim()
        val trimmedTitle = customTitle.trim()
        prefs.edit {
            putString(KEY_RINGTONE_MODE, mode.name)
            putString(KEY_CUSTOM_RINGTONE_URI, trimmedUri)
            putString(KEY_CUSTOM_RINGTONE_TITLE, trimmedTitle)
        }
        _settings.value = _settings.value.copy(
            ringtoneMode = mode,
            customRingtoneUri = trimmedUri,
            customRingtoneTitle = trimmedTitle,
        )
    }

    fun setVibrateOnRing(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_VIBRATE_ON_RING, enabled) }
        _settings.value = _settings.value.copy(vibrateOnRing = enabled)
    }

    fun setAudioSourceOption(option: CallAudioSourceOption) {
        prefs.edit { putString(KEY_AUDIO_SOURCE, option.name) }
        _settings.value = _settings.value.copy(audioSourceOption = option)
    }

    fun setAutoStartTranslation(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_START, enabled) }
        _settings.value = _settings.value.copy(autoStartTranslation = enabled)
    }

    fun setAutoRecordCalls(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_RECORD, enabled) }
        _settings.value = _settings.value.copy(autoRecordCalls = enabled)
    }

    fun setShowOriginalSpeech(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SHOW_ORIGINAL, enabled) }
        _settings.value = _settings.value.copy(showOriginalSpeech = enabled)
    }

    fun setAiSuggestionsEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AI_SUGGESTIONS_ENABLED, enabled) }
        _settings.value = _settings.value.copy(aiSuggestionsEnabled = enabled)
    }

    fun setAiSuggestionLanguage(language: AiSuggestionLanguage) {
        prefs.edit { putString(KEY_AI_SUGGESTION_LANGUAGE, language.name) }
        _settings.value = _settings.value.copy(aiSuggestionLanguage = language)
    }

    fun setAiSuggestionTone(tone: AiSuggestionTone) {
        prefs.edit { putString(KEY_AI_SUGGESTION_TONE, tone.name) }
        _settings.value = _settings.value.copy(aiSuggestionTone = tone)
    }

    fun setAiSuggestionEngine(engine: AiSuggestionEngine) {
        prefs.edit { putString(KEY_AI_SUGGESTION_ENGINE, engine.name) }
        _settings.value = _settings.value.copy(aiSuggestionEngine = engine)
    }

    fun setLocalTtsPlaybackEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_LOCAL_TTS_PLAYBACK_ENABLED, enabled) }
        _settings.value = _settings.value.copy(localTtsPlaybackEnabled = enabled)
    }

    fun autoSelectGemma4OnceIfNeeded() {
        if (!prefs.getBoolean(KEY_GEMMA4_AUTO_SELECTED, false)) {
            prefs.edit { putBoolean(KEY_GEMMA4_AUTO_SELECTED, true) }
            setTranslationEngine(LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO)
        }
    }

    private companion object {
        const val KEY_TRANSLATION_ENGINE = "translation_engine"
        const val KEY_USE_AI_NOTES_FOR_TRANSLATION = "use_ai_notes_for_translation"
        const val KEY_RINGTONE_MODE = "ringtone_mode"
        const val KEY_CUSTOM_RINGTONE_URI = "custom_ringtone_uri"
        const val KEY_CUSTOM_RINGTONE_TITLE = "custom_ringtone_title"
        const val KEY_VIBRATE_ON_RING = "vibrate_on_ring"
        const val KEY_AUDIO_SOURCE = "audio_source_option"
        const val KEY_AUTO_START = "auto_start_translation"
        const val KEY_AUTO_RECORD = "auto_record_calls"
        const val KEY_SHOW_ORIGINAL = "show_original_speech"
        const val KEY_AI_SUGGESTIONS_ENABLED = "ai_suggestions_enabled"
        const val KEY_AI_SUGGESTION_LANGUAGE = "ai_suggestion_language"
        const val KEY_AI_SUGGESTION_TONE = "ai_suggestion_tone"
        const val KEY_AI_SUGGESTION_ENGINE = "ai_suggestion_engine"
        const val KEY_LOCAL_TTS_PLAYBACK_ENABLED = "local_tts_playback_enabled"
        const val KEY_GEMMA4_AUTO_SELECTED = "gemma4_auto_selected"
    }
}
