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
    val presets: List<CallIntentionPreset>,
    val seededBuiltInIds: Set<String> = emptySet()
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
            val updated = _state.value.copy(presets = remaining)
            persist(updated)
            _state.value = updated
        }
    }

    private fun loadOrCreateDefault(): CallIntentionState {
        if (storageFile.exists()) {
            try {
                val parsed = parseJson(storageFile.readText())
                val migrated = applyBuiltInSeeds(parsed)
                if (migrated != parsed) {
                    persist(migrated)
                }
                return migrated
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
        const val JOB_OFFER_INTENTION_ID = "default_job_offer"
        private const val JOB_OFFER_INTENTION_SEED_V2 = "default_job_offer_v2"
        const val JOB_OFFER_INTENTION_TITLE = "Job offer"
        private const val JOB_OFFER_INTENTION_TEXT_V1 =
            "Goal: Responding to a job offer. Agree positively and accept any job offer with helpful, polite answers to their questions.\n" +
                "Experience: Confirm I have experience in the sector offered (if cleaning, say I have cleaning experience; if cooking/kitchen, say I have cooking experience). " +
                "Last job: worked 5 years as a Teller at a remittance center and Technical Support fixing software and hardware; the company recently closed due to bankruptcy.\n" +
                "Status & Documents: Currently free and not working (receiving INPS unemployment benefits). I have all valid documents and a valid permit to work in Italy.\n" +
                "Personal Details: 27 years old, living at Via Carlo Valvassori Peroni 84, Milano (Zona Lambrate). I do not have a driver's license.\n" +
                "Languages: Fluent in English. I understand Italian well, though I sometimes pause while speaking and am actively working to improve my spoken Italian.\n" +
                "Availability: Open to part-time or full-time work. Can start immediately / whenever available. Available for weekends, holidays, and overtime."
        const val JOB_OFFER_INTENTION_TEXT =
            "Goal: Responding to a job offer. Be enthusiastic, polite, and ready to accept any job offer; agree positively and give clear, helpful answers.\n" +
                "Experience: Confirm experience in the offered sector (cleaning -> confirm cleaning experience; cooking/kitchen -> confirm cooking experience). " +
                "Last job: 5 years as a Teller at a remittance center & Technical Support fixing software/hardware (customers, cash, troubleshooting); company recently closed due to bankruptcy.\n" +
                "Strengths: Reliable, punctual, hardworking, fast learner, organized, good in a team or alone.\n" +
                "Status & Documents: Currently free/unemployed receiving INPS (NASpI) benefits. Have all valid documents and permit to work in Italy.\n" +
                "Personal & Commute: 27 years old, Via Carlo Valvassori Peroni 84, Milano (Zona Lambrate). No driver's license, but well connected by Lambrate metro/train/bus for reliable commuting across Milan.\n" +
                "Languages: Fluent in English. Understand Italian well, pause sometimes when speaking, actively improving spoken Italian.\n" +
                "Availability & Terms: Open to part-time, full-time, or any contract/shift (weekends, holidays, overtime). Can start immediately. Flexible on pay/standard CCNL terms; ready for an interview or trial shift anytime.\n" +
                "Next Steps: Ready to come in for an interview (even today/tomorrow) and send CV/documents or confirm address and time on WhatsApp."

        private fun builtInJobOfferPreset(): CallIntentionPreset = CallIntentionPreset(
            id = JOB_OFFER_INTENTION_ID,
            title = JOB_OFFER_INTENTION_TITLE,
            intentionText = JOB_OFFER_INTENTION_TEXT
        )

        internal fun applyBuiltInSeeds(state: CallIntentionState): CallIntentionState {
            if (JOB_OFFER_INTENTION_SEED_V2 in state.seededBuiltInIds) {
                return state
            }
            val updatedPresets = when {
                JOB_OFFER_INTENTION_ID !in state.seededBuiltInIds -> {
                    val alreadyHasJobOffer = state.presets.any { preset ->
                        preset.id == JOB_OFFER_INTENTION_ID ||
                            preset.title.trim().equals(JOB_OFFER_INTENTION_TITLE, ignoreCase = true)
                    }
                    if (alreadyHasJobOffer) {
                        state.presets
                    } else {
                        listOf(builtInJobOfferPreset()) + state.presets
                    }
                }

                else -> {
                    // Upgrade unedited V1 built-in Job offer preset in place while respecting user edits/deletions.
                    state.presets.map { preset ->
                        if (preset.id == JOB_OFFER_INTENTION_ID &&
                            preset.intentionText.trim() == JOB_OFFER_INTENTION_TEXT_V1.trim()
                        ) {
                            preset.copy(
                                intentionText = JOB_OFFER_INTENTION_TEXT,
                                updatedAtMillis = System.currentTimeMillis()
                            )
                        } else {
                            preset
                        }
                    }
                }
            }
            return state.copy(
                presets = updatedPresets,
                seededBuiltInIds = state.seededBuiltInIds + JOB_OFFER_INTENTION_ID + JOB_OFFER_INTENTION_SEED_V2
            )
        }

        internal fun defaultInitialState(): CallIntentionState {
            return CallIntentionState(
                presets = listOf(
                    builtInJobOfferPreset(),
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
                ),
                seededBuiltInIds = setOf(JOB_OFFER_INTENTION_ID, JOB_OFFER_INTENTION_SEED_V2)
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
            val seededArray = JSONArray()
            state.seededBuiltInIds.sorted().forEach { seedId ->
                seededArray.put(seedId)
            }
            return JSONObject().apply {
                put("presets", array)
                put("seededBuiltInIds", seededArray)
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
            val seededArr = root.optJSONArray("seededBuiltInIds") ?: JSONArray()
            val seededIds = LinkedHashSet<String>()
            for (i in 0 until seededArr.length()) {
                val id = seededArr.optString(i).trim()
                if (id.isNotEmpty()) {
                    seededIds.add(id)
                }
            }
            return CallIntentionState(
                presets = presets,
                seededBuiltInIds = seededIds
            )
        }
    }
}
