package com.callator.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AiContextRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun initializesWithDefaultJobInterviewAndPersonalProfiles() {
        val file = File(tempFolder.root, "ai_context/profiles.json")
        val repo = AiContextRepository(file)

        val state = repo.state.value
        assertEquals(2, state.profiles.size)
        assertEquals("Job Interview", repo.getActiveProfileTitle())
        assertEquals("", repo.getActiveContextText())
        assertEquals(listOf("Job Interview", "Personal"), state.profiles.map { it.title })
        assertTrue(file.exists())
    }

    @Test
    fun createUpdateRenameSelectAndReloadPersistsAcrossInstances() {
        val file = File(tempFolder.root, "ai_context/profiles.json")
        val repo = AiContextRepository(file)

        val interview = repo.state.value.profiles.first()
        repo.updateProfileContent(interview.id, "  My name is Marco Rossi.\nApplying for Android role.  ")
        assertEquals("My name is Marco Rossi.\nApplying for Android role.", repo.getActiveContextText())

        val created = repo.createProfile("  Doctor Visit ", "Allergic to penicillin")
        assertEquals("Doctor Visit", created.title)
        assertEquals(created.id, repo.state.value.activeProfileId)
        assertEquals("Allergic to penicillin", repo.getActiveContextText())

        repo.renameProfile(created.id, "Clinic Appointment")
        repo.renameProfile(created.id, "   ") // ignored
        assertEquals("Clinic Appointment", repo.getActiveProfileTitle())

        repo.selectProfile(interview.id)
        repo.selectProfile("non-existent-id") // ignored
        assertEquals(interview.id, repo.state.value.activeProfileId)

        val reloaded = AiContextRepository(file)
        assertEquals(3, reloaded.state.value.profiles.size)
        assertEquals(interview.id, reloaded.state.value.activeProfileId)
        assertEquals("Job Interview", reloaded.getActiveProfileTitle())
        assertEquals("My name is Marco Rossi.\nApplying for Android role.", reloaded.getActiveContextText())
        assertEquals(
            "Clinic Appointment",
            reloaded.state.value.profiles.first { it.id == created.id }.title
        )
    }

    @Test
    fun deleteProfileFallsBackActiveAndKeepsLastRemainingProfile() {
        val file = File(tempFolder.root, "ai_context/profiles.json")
        val repo = AiContextRepository(file)

        val firstId = repo.state.value.profiles[0].id
        val secondId = repo.state.value.profiles[1].id

        repo.deleteProfile(firstId)
        assertEquals(1, repo.state.value.profiles.size)
        assertEquals(secondId, repo.state.value.activeProfileId)
        assertEquals("Personal", repo.getActiveProfileTitle())

        // Cannot delete the final remaining profile.
        repo.deleteProfile(secondId)
        assertEquals(1, repo.state.value.profiles.size)
        assertEquals(secondId, repo.state.value.activeProfileId)
    }

    @Test
    fun hasPopulatedContentRejectsBlankAndUnfilledTemplate() {
        assertTrue(!AiContextRepository.hasPopulatedContent(""))
        assertTrue(!AiContextRepository.hasPopulatedContent("   \n  "))
        assertTrue(!AiContextRepository.hasPopulatedContent(AiContextRepository.JOB_INTERVIEW_TEMPLATE))
        assertTrue(
            AiContextRepository.hasPopulatedContent(
                AiContextRepository.JOB_INTERVIEW_TEMPLATE.replace("Name: ", "Name: Marco")
            )
        )
        assertTrue(AiContextRepository.hasPopulatedContent("Looking for a job in Milan"))
    }
}
