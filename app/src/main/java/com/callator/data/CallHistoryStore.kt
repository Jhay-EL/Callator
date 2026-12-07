package com.callator.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.abs

enum class CallDirection {
    INCOMING,
    OUTGOING
}

data class SavedCaption(
    val translatedEnglish: String,
    val originalSpeech: String = "",
    val timestampMillis: Long = 0L
)

data class SavedCallRecord(
    val id: String = UUID.randomUUID().toString(),
    val phoneNumber: String,
    val callerName: String?,
    val direction: CallDirection,
    val startedAtMillis: Long,
    val durationSeconds: Long,
    val captions: List<SavedCaption>,
    val recordingPath: String? = null,
    val intention: String? = null
) {
    val hasTranscript: Boolean
        get() = captions.any { it.translatedEnglish.isNotBlank() || it.originalSpeech.isNotBlank() }

    val hasRecording: Boolean
        get() = !recordingPath.isNullOrBlank() && File(recordingPath).exists()
}

class CallHistoryStore(
    private val storageFile: File
) {
    constructor(context: Context) : this(
        File(File(context.filesDir, "call_history"), "records.json")
    )

    private val lock = Any()
    private val _records = MutableStateFlow(loadFromDisk())
    val records: StateFlow<List<SavedCallRecord>> = _records.asStateFlow()

    fun saveRecord(record: SavedCallRecord) {
        if (!record.hasTranscript && !record.hasRecording) return
        synchronized(lock) {
            val updated = (_records.value.filterNot { it.id == record.id } + record)
                .sortedByDescending { it.startedAtMillis }
                .take(MAX_RECORDS)
            persist(updated)
            _records.value = updated
        }
    }

    fun deleteRecord(id: String) {
        synchronized(lock) {
            val target = _records.value.firstOrNull { it.id == id }
            target?.recordingPath?.let { path ->
                runCatching { File(path).delete() }
            }
            val updated = _records.value.filterNot { it.id == id }
            persist(updated)
            _records.value = updated
        }
    }

    fun findMatchForSystemCall(phoneNumber: String, callLogTimestampMillis: Long): SavedCallRecord? {
        val targetDigits = phoneNumber.filter { it.isDigit() }
        if (targetDigits.isEmpty()) return null
        return _records.value.firstOrNull { record ->
            val timeClose = abs(record.startedAtMillis - callLogTimestampMillis) <= MATCH_WINDOW_MS
            if (!timeClose) return@firstOrNull false
            val recordDigits = record.phoneNumber.filter { it.isDigit() }
            if (recordDigits.isEmpty()) return@firstOrNull false
            val minLen = minOf(targetDigits.length, recordDigits.length)
            if (minLen >= 6) {
                recordDigits.endsWith(targetDigits) || targetDigits.endsWith(recordDigits)
            } else {
                recordDigits == targetDigits
            }
        }
    }

    private fun loadFromDisk(): List<SavedCallRecord> {
        if (!storageFile.exists()) return emptyList()
        return try {
            val text = storageFile.readText()
            parseJson(text)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun persist(list: List<SavedCallRecord>) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.writeText(serializeJson(list))
        if (!tmp.renameTo(storageFile)) {
            storageFile.writeText(tmp.readText())
            tmp.delete()
        }
    }

    internal companion object {
        private const val MAX_RECORDS = 200
        private const val MATCH_WINDOW_MS = 120_000L

        fun serializeJson(records: List<SavedCallRecord>): String {
            val array = JSONArray()
            records.forEach { rec ->
                val captionsArray = JSONArray()
                rec.captions.forEach { cap ->
                    captionsArray.put(
                        JSONObject().apply {
                            put("translatedEnglish", cap.translatedEnglish)
                            put("originalSpeech", cap.originalSpeech)
                            put("timestampMillis", cap.timestampMillis)
                        }
                    )
                }
                array.put(
                    JSONObject().apply {
                        put("id", rec.id)
                        put("phoneNumber", rec.phoneNumber)
                        put("callerName", rec.callerName ?: JSONObject.NULL)
                        put("direction", rec.direction.name)
                        put("startedAtMillis", rec.startedAtMillis)
                        put("durationSeconds", rec.durationSeconds)
                        put("captions", captionsArray)
                        put("recordingPath", rec.recordingPath ?: JSONObject.NULL)
                        put("intention", rec.intention?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                    }
                )
            }
            return array.toString()
        }

        fun parseJson(raw: String): List<SavedCallRecord> {
            val array = JSONArray(raw)
            val result = mutableListOf<SavedCallRecord>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val captionsJson = obj.optJSONArray("captions") ?: JSONArray()
                val captions = mutableListOf<SavedCaption>()
                for (j in 0 until captionsJson.length()) {
                    val capObj = captionsJson.getJSONObject(j)
                    captions.add(
                        SavedCaption(
                            translatedEnglish = capObj.optString("translatedEnglish"),
                            originalSpeech = capObj.optString("originalSpeech"),
                            timestampMillis = capObj.optLong("timestampMillis", 0L)
                        )
                    )
                }
                val direction = runCatching {
                    CallDirection.valueOf(obj.optString("direction", CallDirection.INCOMING.name))
                }.getOrDefault(CallDirection.INCOMING)

                val callerName = if (obj.isNull("callerName")) null else obj.optString("callerName")
                val recordingPath = if (obj.isNull("recordingPath")) null else obj.optString("recordingPath")
                val intention = if (obj.isNull("intention")) {
                    null
                } else {
                    obj.optString("intention").trim().takeIf { it.isNotEmpty() }
                }

                result.add(
                    SavedCallRecord(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        phoneNumber = obj.optString("phoneNumber"),
                        callerName = callerName,
                        direction = direction,
                        startedAtMillis = obj.optLong("startedAtMillis", 0L),
                        durationSeconds = obj.optLong("durationSeconds", 0L),
                        captions = captions,
                        recordingPath = recordingPath,
                        intention = intention
                    )
                )
            }
            return result.sortedByDescending { it.startedAtMillis }
        }
    }
}
