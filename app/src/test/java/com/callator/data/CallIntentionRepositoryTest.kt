package com.callator.data

import com.callator.network.ReplyPromptSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CallIntentionRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun initializesWithStarterIntentionsIncludingJobOfferAndPersistsCrud() {
        val file = File(tempFolder.root, "ai_context/intentions.json")
        val repo = CallIntentionRepository(file)

        assertTrue(file.exists())
        assertEquals(4, repo.state.value.presets.size)
        val first = repo.state.value.presets.first()
        assertEquals("Job offer", first.title)
        assertTrue(first.intentionText.length <= ReplyPromptSupport.MAX_INTENTION_CHARS)
        assertTrue(first.intentionText.contains("INPS"))
        assertTrue(first.intentionText.contains("Via Carlo Valvassori Peroni 84, Milano (Zona Lambrate)"))
        assertTrue(first.intentionText.contains("27 years old"))
        assertTrue(first.intentionText.contains("Teller"))
        assertTrue(first.intentionText.contains("Technical Support"))
        assertTrue(first.intentionText.contains("5 years"))
        assertTrue(first.intentionText.contains("bankruptcy"))
        assertTrue(first.intentionText.contains("cleaning"))
        assertTrue(first.intentionText.contains("cooking"))
        assertTrue(first.intentionText.contains("driver's license"))
        assertTrue(first.intentionText.contains("Fluent in English"))
        assertTrue(first.intentionText.contains("part-time, full-time"))
        assertTrue(first.intentionText.contains("weekends, holidays, overtime"))
        assertTrue(first.intentionText.contains("NASpI"))
        assertTrue(first.intentionText.contains("Lambrate metro/train/bus"))
        assertTrue(first.intentionText.contains("CCNL"))
        assertTrue(first.intentionText.contains("trial shift"))
        assertTrue(first.intentionText.contains("WhatsApp"))

        val created = repo.createIntention(
            title = "  Pharmacy Pickup ",
            intentionText = "  Asking if my prescription is ready  "
        )
        assertEquals("Pharmacy Pickup", created.title)
        assertEquals("Asking if my prescription is ready", created.effectivePrompt)
        assertEquals(5, repo.state.value.presets.size)

        repo.updateIntention(created.id, "Pharmacy", "")
        val updated = repo.state.value.presets.first { it.id == created.id }
        assertEquals("Pharmacy", updated.title)
        assertEquals("Pharmacy", updated.effectivePrompt)

        val reloaded = CallIntentionRepository(file)
        assertEquals(5, reloaded.state.value.presets.size)
        assertEquals("Pharmacy", reloaded.state.value.presets.last().title)

        // All presets can be deleted down to an empty list and stay deleted on reload.
        reloaded.state.value.presets.map { it.id }.forEach { reloaded.deleteIntention(it) }
        assertTrue(reloaded.state.value.presets.isEmpty())

        val reloadedEmpty = CallIntentionRepository(file)
        assertTrue(reloadedEmpty.state.value.presets.isEmpty())
    }

    @Test
    fun seedsJobOfferOnceIntoExistingInstallAndRespectsLaterDeletion() {
        val file = File(tempFolder.root, "ai_context/intentions.json")
        file.parentFile?.mkdirs()
        // Legacy intentions.json written before built-in Job offer seed existed.
        file.writeText(
            """{"presets":[{"id":"default_medical_cert","title":"Medical Certificate","intentionText":"Calling a doctor","updatedAtMillis":1}]}"""
        )

        val migrated = CallIntentionRepository(file)
        assertEquals(2, migrated.state.value.presets.size)
        assertEquals("Job offer", migrated.state.value.presets.first().title)
        assertEquals("Medical Certificate", migrated.state.value.presets[1].title)

        // Deleting Job offer should persist across reloads and not re-seed.
        migrated.deleteIntention(CallIntentionRepository.JOB_OFFER_INTENTION_ID)
        val reloaded = CallIntentionRepository(file)
        assertEquals(1, reloaded.state.value.presets.size)
        assertFalse(reloaded.state.value.presets.any { it.title == "Job offer" })
    }

    @Test
    fun upgradesUneditedV1JobOfferToEnhancedV2WhilePreservingCustomEdits() {
        val uneditedFile = File(tempFolder.root, "ai_context/intentions_v1_unedited.json")
        uneditedFile.parentFile?.mkdirs()
        uneditedFile.writeText(
            """{"presets":[{"id":"default_job_offer","title":"Job offer","intentionText":"Goal: Responding to a job offer. Agree positively and accept any job offer with helpful, polite answers to their questions.\nExperience: Confirm I have experience in the sector offered (if cleaning, say I have cleaning experience; if cooking/kitchen, say I have cooking experience). Last job: worked 5 years as a Teller at a remittance center and Technical Support fixing software and hardware; the company recently closed due to bankruptcy.\nStatus & Documents: Currently free and not working (receiving INPS unemployment benefits). I have all valid documents and a valid permit to work in Italy.\nPersonal Details: 27 years old, living at Via Carlo Valvassori Peroni 84, Milano (Zona Lambrate). I do not have a driver's license.\nLanguages: Fluent in English. I understand Italian well, though I sometimes pause while speaking and am actively working to improve my spoken Italian.\nAvailability: Open to part-time or full-time work. Can start immediately / whenever available. Available for weekends, holidays, and overtime.","updatedAtMillis":1}],"seededBuiltInIds":["default_job_offer"]}"""
        )

        val upgraded = CallIntentionRepository(uneditedFile)
        val upgradedText = upgraded.state.value.presets.single().intentionText
        assertEquals(CallIntentionRepository.JOB_OFFER_INTENTION_TEXT, upgradedText)

        // Custom user edits on V1 must not be overwritten.
        val editedFile = File(tempFolder.root, "ai_context/intentions_v1_edited.json")
        editedFile.writeText(
            """{"presets":[{"id":"default_job_offer","title":"Job offer","intentionText":"My custom edited notes","updatedAtMillis":2}],"seededBuiltInIds":["default_job_offer"]}"""
        )
        val preserved = CallIntentionRepository(editedFile)
        assertEquals("My custom edited notes", preserved.state.value.presets.single().intentionText)
    }
}
