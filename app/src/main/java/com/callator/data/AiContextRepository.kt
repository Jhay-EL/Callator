package com.callator.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class AiContextProfile(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val content: String,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

data class AiContextState(
    val profiles: List<AiContextProfile>,
    val activeProfileId: String
) {
    val activeProfile: AiContextProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()
}

/**
 * Persists multiple switchable notepad-style AI context profiles locally.
 */
class AiContextRepository(
    private val storageFile: File
) {
    constructor(context: Context) : this(
        File(File(context.filesDir, "ai_context"), "profiles.json")
    )

    private val lock = Any()
    private val _state = MutableStateFlow(loadOrCreateDefault())
    val state: StateFlow<AiContextState> = _state.asStateFlow()

    fun selectProfile(id: String) {
        synchronized(lock) {
            if (_state.value.profiles.none { it.id == id }) return
            val updated = _state.value.copy(activeProfileId = id)
            persist(updated)
            _state.value = updated
        }
    }

    fun createProfile(title: String, initialContent: String = ""): AiContextProfile {
        val cleanTitle = title.trim().ifEmpty { "New Profile" }
        val profile = AiContextProfile(
            title = cleanTitle,
            content = initialContent
        )
        synchronized(lock) {
            val updated = _state.value.copy(
                profiles = _state.value.profiles + profile,
                activeProfileId = profile.id
            )
            persist(updated)
            _state.value = updated
        }
        return profile
    }

    fun renameProfile(id: String, newTitle: String) {
        val cleanTitle = newTitle.trim()
        if (cleanTitle.isEmpty()) return
        synchronized(lock) {
            val updatedList = _state.value.profiles.map { profile ->
                if (profile.id == id) {
                    profile.copy(title = cleanTitle, updatedAtMillis = System.currentTimeMillis())
                } else {
                    profile
                }
            }
            val updated = _state.value.copy(profiles = updatedList)
            persist(updated)
            _state.value = updated
        }
    }

    fun updateProfileContent(id: String, content: String) {
        synchronized(lock) {
            val updatedList = _state.value.profiles.map { profile ->
                if (profile.id == id) {
                    profile.copy(content = content, updatedAtMillis = System.currentTimeMillis())
                } else {
                    profile
                }
            }
            val updated = _state.value.copy(profiles = updatedList)
            persist(updated)
            _state.value = updated
        }
    }

    fun deleteProfile(id: String) {
        synchronized(lock) {
            if (_state.value.profiles.size <= 1) return
            val remaining = _state.value.profiles.filterNot { it.id == id }
            val nextActive = if (_state.value.activeProfileId == id) {
                remaining.first().id
            } else {
                _state.value.activeProfileId
            }
            val updated = AiContextState(profiles = remaining, activeProfileId = nextActive)
            persist(updated)
            _state.value = updated
        }
    }

    fun getActiveContextText(): String = _state.value.activeProfile?.content.orEmpty().trim()

    fun getActiveProfileTitle(): String = _state.value.activeProfile?.title.orEmpty()

    fun hasMeaningfulActiveContext(): Boolean = hasPopulatedContent(getActiveContextText())

    private fun loadOrCreateDefault(): AiContextState {
        if (storageFile.exists()) {
            try {
                val parsed = parseJson(storageFile.readText())
                if (parsed.profiles.isNotEmpty()) {
                    return parsed
                }
            } catch (_: Throwable) {
            }
        }
        val defaultState = defaultInitialState()
        persist(defaultState)
        return defaultState
    }

    private fun persist(state: AiContextState) {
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
        const val JOB_INTERVIEW_TEMPLATE = """Name: 
City / Address: 
Current Role: 
Work Experience: 
Key Skills: 
Hobbies & Interests: 
Availability / Notice Period: 
Extra Notes: """

        /**
         * Returns true when [raw] contains at least one non-empty line with actual content
         * rather than only blank lines or unfilled `Label:` template placeholders.
         */
        fun hasPopulatedContent(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.lines().any { line ->
                val clean = line.trim()
                if (clean.isEmpty()) return@any false
                val colonIdx = clean.indexOf(':')
                if (colonIdx >= 0 && clean.substring(0, colonIdx).length <= 40) {
                    clean.substring(colonIdx + 1).isNotBlank()
                } else {
                    true
                }
            }
        }

        internal fun defaultInitialState(): AiContextState {
            val interview = AiContextProfile(
                id = "default_interview",
                title = "Job Interview",
                content = ""
            )
            val personal = AiContextProfile(
                id = "default_personal",
                title = "Personal",
                content = ""
            )
            return AiContextState(
                profiles = listOf(interview, personal),
                activeProfileId = interview.id
            )
        }

        internal fun serializeJson(state: AiContextState): String {
            val profilesArray = JSONArray()
            state.profiles.forEach { profile ->
                profilesArray.put(
                    JSONObject().apply {
                        put("id", profile.id)
                        put("title", profile.title)
                        put("content", profile.content)
                        put("updatedAtMillis", profile.updatedAtMillis)
                    }
                )
            }
            return JSONObject().apply {
                put("activeProfileId", state.activeProfileId)
                put("profiles", profilesArray)
            }.toString()
        }

        internal fun parseJson(raw: String): AiContextState {
            val root = JSONObject(raw)
            val profilesJson = root.optJSONArray("profiles") ?: JSONArray()
            val profiles = mutableListOf<AiContextProfile>()
            for (i in 0 until profilesJson.length()) {
                val obj = profilesJson.getJSONObject(i)
                profiles.add(
                    AiContextProfile(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        title = obj.optString("title", "Profile"),
                        content = obj.optString("content", ""),
                        updatedAtMillis = obj.optLong("updatedAtMillis", 0L)
                    )
                )
            }
            val activeId = root.optString("activeProfileId")
                .takeIf { id -> profiles.any { it.id == id } }
                ?: profiles.firstOrNull()?.id.orEmpty()
            return AiContextState(profiles = profiles, activeProfileId = activeId)
        }
    }
}
