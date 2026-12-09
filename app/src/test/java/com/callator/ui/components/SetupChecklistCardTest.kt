package com.callator.ui.components

import com.callator.network.Gemma4ModelStatus
import com.callator.network.OnDeviceLocalStatus
import com.callator.shizuku.ShizukuStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupChecklistCardTest {

    private val readyLocal = OnDeviceLocalStatus.Ready(
        asrModeLabel = "Offline Speech",
        translatorLabel = "IT → EN Offline",
    )

    @Test
    fun gemma4InitializingOrNotLoadedDisplaysOrange() {
        val initializing = evaluateSetupChecklist(
            isDefaultDialer = true,
            shizukuStatus = ShizukuStatus.READY,
            hasAllPermissions = true,
            onDeviceLocalStatus = readyLocal,
            usesGemma4 = true,
            gemma4Status = Gemma4ModelStatus.Initializing(modelSizeBytes = 2_588_147_712L),
        )
        assertEquals(HealthLevel.ORANGE, initializing.healthLevel)
        assertEquals("Gemma 4 Loading...", initializing.statusSummary)
        assertEquals("Gemma 4 Initializing...", initializing.gemmaTitle)
        assertFalse(initializing.gemmaOk)

        val readyOnDisk = evaluateSetupChecklist(
            isDefaultDialer = true,
            shizukuStatus = ShizukuStatus.READY,
            hasAllPermissions = true,
            onDeviceLocalStatus = readyLocal,
            usesGemma4 = true,
            gemma4Status = Gemma4ModelStatus.ReadyOnDisk(modelSizeBytes = 2_588_147_712L),
        )
        assertEquals(HealthLevel.ORANGE, readyOnDisk.healthLevel)
        assertEquals("Gemma 4 Not Ready", readyOnDisk.statusSummary)
        assertEquals("Load", readyOnDisk.gemmaActionLabel)
        assertFalse(readyOnDisk.gemmaOk)

        val notDownloaded = evaluateSetupChecklist(
            isDefaultDialer = true,
            shizukuStatus = ShizukuStatus.READY,
            hasAllPermissions = true,
            onDeviceLocalStatus = readyLocal,
            usesGemma4 = true,
            gemma4Status = Gemma4ModelStatus.NotDownloaded(),
        )
        assertEquals(HealthLevel.ORANGE, notDownloaded.healthLevel)
        assertFalse(notDownloaded.gemmaOk)
    }

    @Test
    fun gemma4WarmReadyDisplaysGreenWithLoadedMessage() {
        val loaded = evaluateSetupChecklist(
            isDefaultDialer = true,
            shizukuStatus = ShizukuStatus.READY,
            hasAllPermissions = true,
            onDeviceLocalStatus = readyLocal,
            usesGemma4 = true,
            gemma4Status = Gemma4ModelStatus.WarmReady(
                backendLabel = "GPU + CPU Audio",
                modelSizeBytes = 2_588_147_712L,
            ),
        )
        assertEquals(HealthLevel.GREEN, loaded.healthLevel)
        assertEquals("Gemma 4 Loaded & Ready", loaded.statusSummary)
        assertEquals("Gemma 4 Loaded Completely", loaded.gemmaTitle)
        assertTrue(loaded.gemmaSubtitle?.contains("GPU + CPU Audio") == true)
        assertTrue(loaded.gemmaOk)
        assertNull(loaded.gemmaActionLabel)
    }

    @Test
    fun gemma4ErrorDisplaysRedAndNonGemmaModeStaysGreenWhenBaseReady() {
        val error = evaluateSetupChecklist(
            isDefaultDialer = true,
            shizukuStatus = ShizukuStatus.READY,
            hasAllPermissions = true,
            onDeviceLocalStatus = readyLocal,
            usesGemma4 = true,
            gemma4Status = Gemma4ModelStatus.Error("Init failed"),
        )
        assertEquals(HealthLevel.RED, error.healthLevel)
        assertTrue(error.gemmaCritical)

        val nonGemma = evaluateSetupChecklist(
            isDefaultDialer = true,
            shizukuStatus = ShizukuStatus.READY,
            hasAllPermissions = true,
            onDeviceLocalStatus = readyLocal,
            usesGemma4 = false,
            gemma4Status = Gemma4ModelStatus.NotDownloaded(),
        )
        assertEquals(HealthLevel.GREEN, nonGemma.healthLevel)
        assertEquals("Configured & Ready", nonGemma.statusSummary)
        assertNull(nonGemma.gemmaTitle)
    }
}
