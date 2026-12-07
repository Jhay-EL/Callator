package com.callator.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class CallIntentionPreset(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val intentionText: String = "",
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    /**
     * Prompt text sent to on-device AI; falls back to [title] when no separate detail is set.
     */
    val effectivePrompt: String
        get() = intentionText.trim().ifEmpty { title.trim() }
}

data class CallIntentionState(
    val presets: List<CallIntentionPreset>
)

/**
 * Persists reusable call intention presets locally using atomic file writes.
 */
class CallIntentionRepository(
    private val storageFile: File
) {
    constructor(context: Context) : this(
        File(File(context.filesDir, "ai_context"), "intentions.json")
    )

    private val lock = Any()
    private val _state = MutableStateFlow(loadOrCreateDefault())
    val state: StateFlow<CallIntentionState> = _state.asStateFlow()

    fun createIntention(title: String, intentionText: String = ""): CallIntentionPreset {
        val cleanTitle = title.trim().ifEmpty {
            intentionText.trim().take(32).ifEmpty { "Call Intention" }
        }
        val cleanText = intentionText.trim()
        val preset = CallIntentionPreset(
            title = cleanTitle,
            intentionText = cleanText
        )
        synchronized(lock) {
            val updated = _state.value.copy(presets = _state.value.presets + preset)
            persist(updated)
            _state.value = updated
        }
        return preset
    }

    fun updateIntention(id: String, title: String, intentionText: String = "") {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        val cleanText = intentionText.trim()
        synchronized(lock) {
            val updatedList = _state.value.presets.map { preset ->
                if (preset.id == id) {
                    preset.copy(
                        title = cleanTitle,
                        intentionText = cleanText,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                } else {
                    preset
                }
            }
            val updated = _state.value.copy(presets = updatedList)
            persist(updated)
            _state.value = updated
        }
    }

    fun deleteIntention(id: String) {
        synchronized(lock) {
            val remaining = _state.value.presets.filterNot { it.id == id }
            val updated = CallIntentionState(presets = remaining)
            persist(updated)
            _state.value = updated
        }
    }

    private fun loadOrCreateDefault(): CallIntentionState {
        if (storageFile.exists()) {
            try {
                return parseJson(storageFile.readText())
            } catch (_: Throwable) {
            }
        }
        val defaultState = defaultInitialState()
        persist(defaultState)
        return defaultState
    }

    private fun persist(state: CallIntentionState) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.writeText(serializeJson(state))
        if (!tmp.renameTo(storageFile)) {
            storageFile.writeText(tmp.readText())
            tmp.delete()
        }
    }

    companion object {
        internal fun defaultInitialState(): CallIntentionState {
            return CallIntentionState(
                presets = listOf(
                    CallIntentionPreset(
                        id = "default_medical_cert",
                        title = "Medical Certificate",
                        intentionText = "Calling a doctor to request a medical certificate because I am sick"
                    ),
                    CallIntentionPreset(
                        id = "default_appointment",
                        title = "Book Appointment",
                        intentionText = "Calling to schedule or confirm an appointment"
                    ),
                    CallIntentionPreset(
                        id = "default_follow_up",
                        title = "Follow Up",
                        intentionText = "Calling to follow up on an earlier request or inquiry"
                    )
                )
            )
        }

        internal fun serializeJson(state: CallIntentionState): String {
            val array = JSONArray()
            state.presets.forEach { preset ->
                array.put(
                    JSONObject().apply {
                        put("id", preset.id)
                        put("title", preset.title)
                        put("intentionText", preset.intentionText)
                        put("updatedAtMillis", preset.updatedAtMillis)
                    }
                )
            }
            return JSONObject().apply {
                put("presets", array)
            }.toString()
        }

        internal fun parseJson(raw: String): CallIntentionState {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("presets") ?: JSONArray()
            val presets = mutableListOf<CallIntentionPreset>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                presets.add(
                    CallIntentionPreset(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        title = obj.optString("title", "Intention"),
                        intentionText = obj.optString("intentionText", ""),
                        updatedAtMillis = obj.optLong("updatedAtMillis", 0L)
                    )
                )
            }
            return CallIntentionState(presets = presets)
        }
    }
}
