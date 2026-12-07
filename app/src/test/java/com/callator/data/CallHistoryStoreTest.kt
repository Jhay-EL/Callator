package com.callator.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CallHistoryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `saves, reloads, matches system calls, and deletes recording files`() {
        val storageFile = File(tempFolder.root, "call_history/records.json")
        val audioFile = File(tempFolder.root, "call_123.wav").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        val store = CallHistoryStore(storageFile)
        val record = SavedCallRecord(
            id = "rec-1",
            phoneNumber = "+39 02 77361",
            callerName = "Marco Rossi",
            direction = CallDirection.INCOMING,
            startedAtMillis = 1_700_000_000_000L,
            durationSeconds = 45L,
            captions = listOf(
                SavedCaption(
                    translatedEnglish = "Hello, can you hear me?",
                    originalSpeech = "Ciao, mi senti?",
                    timestampMillis = 1_700_000_005_000L
                )
            ),
            recordingPath = audioFile.absolutePath,
            intention = "Calling a doctor for a medical certificate"
        )

        store.saveRecord(record)
        assertEquals(1, store.records.value.size)

        // Reload from disk
        val reloaded = CallHistoryStore(storageFile)
        assertEquals(1, reloaded.records.value.size)
        val loaded = reloaded.records.value.first()
        assertEquals("Marco Rossi", loaded.callerName)
        assertEquals("Hello, can you hear me?", loaded.captions.first().translatedEnglish)
        assertEquals("Calling a doctor for a medical certificate", loaded.intention)
        assertTrue(loaded.hasTranscript)
        assertTrue(loaded.hasRecording)

        // Backward compatibility with legacy JSON records lacking "intention"
        val legacyParsed = CallHistoryStore.parseJson(
            """[{"id":"legacy-1","phoneNumber":"123","callerName":null,"direction":"OUTGOING","startedAtMillis":10,"durationSeconds":5,"captions":[],"recordingPath":null}]"""
        )
        assertEquals(1, legacyParsed.size)
        assertNull(legacyParsed.first().intention)

        // System CallLog matching within window
        val match = reloaded.findMatchForSystemCall("0277361", 1_700_000_030_000L)
        assertNotNull(match)
        assertEquals("rec-1", match?.id)

        // Delete removes record and recording file
        reloaded.deleteRecord("rec-1")
        assertTrue(reloaded.records.value.isEmpty())
        assertFalse(audioFile.exists())
        assertNull(reloaded.findMatchForSystemCall("0277361", 1_700_000_030_000L))
    }
}
