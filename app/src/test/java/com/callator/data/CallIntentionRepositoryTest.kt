package com.callator.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CallIntentionRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun initializesWithStarterIntentionsAndPersistsCrud() {
        val file = File(tempFolder.root, "ai_context/intentions.json")
        val repo = CallIntentionRepository(file)

        assertTrue(file.exists())
        assertEquals(3, repo.state.value.presets.size)
        assertEquals("Medical Certificate", repo.state.value.presets.first().title)

        val created = repo.createIntention(
            title = "  Pharmacy Pickup ",
            intentionText = "  Asking if my prescription is ready  "
        )
        assertEquals("Pharmacy Pickup", created.title)
        assertEquals("Asking if my prescription is ready", created.effectivePrompt)
        assertEquals(4, repo.state.value.presets.size)

        repo.updateIntention(created.id, "Pharmacy", "")
        val updated = repo.state.value.presets.first { it.id == created.id }
        assertEquals("Pharmacy", updated.title)
        assertEquals("Pharmacy", updated.effectivePrompt)

        val reloaded = CallIntentionRepository(file)
        assertEquals(4, reloaded.state.value.presets.size)
        assertEquals("Pharmacy", reloaded.state.value.presets.last().title)

        // All presets can be deleted down to an empty list.
        reloaded.state.value.presets.map { it.id }.forEach { reloaded.deleteIntention(it) }
        assertTrue(reloaded.state.value.presets.isEmpty())

        val reloadedEmpty = CallIntentionRepository(file)
        assertTrue(reloadedEmpty.state.value.presets.isEmpty())
    }
}
