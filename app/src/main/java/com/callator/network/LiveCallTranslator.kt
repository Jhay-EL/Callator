package com.callator.network

enum class ConnectionPhase {
    DISCONNECTED,
    CONNECTING,
    READY,
    ERROR
}

interface TranslatorListener {
    fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String? = null)
    fun onInputTranscript(text: String)
    fun onPendingInputTranscript(text: String) {}
    fun onOutputTranslation(text: String, isTurnComplete: Boolean)
    fun onSegmentUpdate(
        segmentId: String,
        originalSpeech: String? = null,
        translatedEnglish: String? = null,
        isTurnComplete: Boolean = false,
        deferTts: Boolean = false,
    ) {}
}

interface LiveCallTranslator {
    fun connect(
        targetLanguageCode: String = "en",
        contextNote: String = "",
        listener: TranslatorListener,
    )

    fun updateContextNote(contextNote: String) {}
    fun sendPcm16kChunk(pcmBytes: ByteArray)
    fun disconnect()
}
