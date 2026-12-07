package com.callator.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallTranslationEnhancerTest {

    @Test
    fun normalizesItalianPhoneGreetingsHomophonesAndQuestions() {
        val greeting = CallTranslationEnhancer.normalizeItalianForTranslation(
            "ehm pronto buongiorno mi sente"
        )
        assertEquals("Pronto, buongiorno. Mi sente?", greeting)

        val homophone = CallTranslationEnhancer.normalizeItalianForTranslation(
            "non o capito bene ce qualcuno disponibile"
        )
        assertEquals("Non ho capito bene c'è qualcuno disponibile", homophone)

        val stutter = CallTranslationEnhancer.normalizeItalianForTranslation("sì sì sì va bene")
        assertEquals("Sì va bene", stutter)

        val checkQuestion = CallTranslationEnhancer.normalizeItalianForTranslation("va bene così")
        assertEquals("Va bene così?", checkQuestion)
    }

    @Test
    fun polishesLiteralPhoneIdiomsAndPreservesAiNotesEntities() {
        assertEquals(
            "Hello, good morning.",
            CallTranslationEnhancer.polishEnglishPhoneTranslation("Pronto, buongiorno.", "Ready, good morning.")
        )
        assertEquals(
            "How can I help?",
            CallTranslationEnhancer.polishEnglishPhoneTranslation("Mi dica.", "Tell me.")
        )

        val hints = CallTranslationEnhancer.extractEntityHints(
            "Company: Monte dei Paschi di Siena\nCity: Milano"
        )
        assertTrue(hints.contains("Monte dei Paschi di Siena"))
        val polished = CallTranslationEnhancer.polishEnglishPhoneTranslation(
            italianNormalized = "Chiamo per il colloquio al monte dei paschi di siena",
            englishRaw = "I am calling for the interview at monte dei paschi di siena",
            entityHints = hints
        )
        assertTrue(polished.contains("Monte dei Paschi di Siena"))
    }

    @Test
    fun needsSemanticRefinementSkipsSimpleGreetingsAndFlagsComplexTurns() {
        assertFalse(
            CallTranslationEnhancer.needsSemanticRefinement(
                italianNormalized = "Grazie, buongiorno.",
                englishDraft = "Thank you, good morning."
            )
        )
        assertTrue(
            CallTranslationEnhancer.needsSemanticRefinement(
                italianNormalized = "La chiamo per sapere se è disponibile domani mattina.",
                englishDraft = "I am calling her to know if available tomorrow morning."
            )
        )
    }
}
