package com.callator.service

import com.callator.data.AppSettings
import com.callator.network.ReplySuggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallTranslationControllerTest {

    @Test
    fun aiReplySuggestionsDefaultToOffInSettings() {
        assertFalse(AppSettings().aiSuggestionsEnabled)
    }

    @Test
    fun partialTranslationUpdatesSameSegmentLiveWhileSpeakerContinues() {
        var captions = emptyList<CaptionEntry>()

        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Buongiorno come",
            isTurnComplete = false
        )
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            translatedEnglish = "Good morning how",
            isTurnComplete = false
        )

        assertEquals(1, captions.size)
        assertEquals("Buongiorno come", captions[0].originalSpeech)
        assertEquals("Good morning how", captions[0].translatedEnglish)
        assertFalse(captions[0].isFinal)

        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Buongiorno come posso aiutarla",
            isTurnComplete = false
        )
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            translatedEnglish = "Good morning how can I help you",
            isTurnComplete = false
        )

        assertEquals(1, captions.size)
        assertEquals("Buongiorno come posso aiutarla", captions[0].originalSpeech)
        assertEquals("Good morning how can I help you", captions[0].translatedEnglish)
        assertFalse(captions[0].isFinal)
    }

    @Test
    fun overlappingNextUtteranceDoesNotClobberFinalizingPreviousUtterance() {
        var captions = emptyList<CaptionEntry>()

        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Come si chiama?",
            translatedEnglish = "What's your name?",
            isTurnComplete = false
        )
        // Caller immediately starts the next sentence before local-1 finishes finalizing.
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-2",
            originalSpeech = "Dove abita?",
            translatedEnglish = "Where do you live?",
            isTurnComplete = false
        )
        // Finalization of local-1 arrives with null translation fallback -> keeps live partial.
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Come si chiama?",
            translatedEnglish = null,
            isTurnComplete = true
        )

        assertEquals(2, captions.size)
        assertEquals("What's your name?", captions[0].translatedEnglish)
        assertTrue(captions[0].isFinal)
        assertEquals("Where do you live?", captions[1].translatedEnglish)
        assertFalse(captions[1].isFinal)
    }

    @Test
    fun upsertSuggestionHistoryPreservesTurnsPerQuestionAndUpdatesInPlace() {
        var history = emptyList<SuggestionTurnGroup>()

        // Streaming partial for first question
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-1",
            triggerPrompt = "What is your name?",
            suggestions = listOf(ReplySuggestion("Mi chiamo Marco.", "My name is Marco."))
        )
        // Finalized second option for first question
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-1",
            triggerPrompt = "What is your name?",
            suggestions = listOf(
                ReplySuggestion("Mi chiamo Marco.", "My name is Marco."),
                ReplySuggestion("Sono Marco Rossi.", "I am Marco Rossi.")
            )
        )
        assertEquals(1, history.size)
        assertEquals(2, history[0].suggestions.size)

        // Caller asks a second question -> preserved as a new scrollable turn group
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-2",
            triggerPrompt = "Where do you live?",
            suggestions = listOf(ReplySuggestion("Abito a Milano.", "I live in Milan."))
        )
        assertEquals(2, history.size)
        assertEquals("What is your name?", history[0].triggerPrompt)
        assertEquals("Where do you live?", history[1].triggerPrompt)

        // Manual refresh on the exact same question updates the latest group in place
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-3",
            triggerPrompt = "Where do you live?",
            suggestions = listOf(ReplySuggestion("Vivo a Milano centro.", "I live in central Milan."))
        )
        assertEquals(2, history.size)
        assertEquals("sug-3", history[1].id)
        assertEquals("Vivo a Milano centro.", history[1].suggestions[0].italian)
    }
}
