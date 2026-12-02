package com.battlesbudz.jarvis.v2.chat

import org.junit.Assert.*
import org.junit.Test

class TurnContinuityTest {
    @Test fun preferenceSurvivesLongExchangeWithoutBeingApprovedMemory() {
        val history = listOf("You" to "I like apricots") + (1..30).flatMap { listOf("You" to "Question $it", "Jarvis" to "Answer $it") }
        val section = TurnContinuity.section("what fruit do I like?", history)
        assertTrue(section.contains("I like apricots"))
        assertTrue(section.contains("not approved saved memory"))
        assertTrue(section.length <= 1600)
    }
    @Test fun correctionMarksAssistantClaimAsDisputedAndKeepsTopic() {
        val section = TurnContinuity.section("No, I was asking you to debate that", listOf("You" to "I'm making nutrients using Korean Natural Farming", "Jarvis" to "FPJ is a politician."))
        assertTrue(section.contains("claim is superseded"))
        assertTrue(section.contains("Korean Natural Farming"))
        assertTrue(TurnContinuity.isCorrection("no"))
        assertFalse(TurnContinuity.isCorrection("No problem, tell me a story"))
    }
    @Test fun acronymUsesDeclaredDomainAfterSeveralGenericQuestions() {
        val history = listOf("You" to "I'm making nutrients using Korean Natural Farming", "You" to "how do I make any of it? ingredients and ratios?")
        assertTrue(TurnContinuity.lookupContext("what is fpj", history)!!.contains("Korean Natural Farming"))
        assertNull(TurnContinuity.lookupContext("Who is Jack Herer?", history))
    }
    @Test fun restrictedInputIsNotCopiedAndCutoffHistoryCannotReappear() {
        assertFalse(TurnContinuity.section("recall", listOf("You" to "My password is superSecret123!")).contains("superSecret"))
        assertEquals("", TurnContinuity.section("what fruit do I like?", emptyList()))
    }
    @Test fun topicSwitchIncludesNewDeclarationAndExcludesPriorDomain() {
        val history = listOf("You" to "I'm making dinner using Italian cooking", "You" to "Let's talk about Korean Natural Farming")
        val domain = TurnContinuity.lookupContext("what is fpj?", history)!!
        assertTrue(domain.contains("Korean Natural Farming"))
        assertFalse(domain.contains("Italian"))
        assertTrue(TurnContinuity.lookupContext("what is fpj?", listOf("You" to "New topic: Korean Natural Farming"))!!.contains("Korean Natural Farming"))
        assertEquals("Let's talk about Korean Natural Farming", TurnContinuity.precedingSubstantiveRequest("https://example.org/ref.pdf", history + listOf("You" to "no")))
    }
    @Test fun disputedAsrDateIsCorrectionAndSourceSelectionIsNotAQuestion() {
        assertTrue(TurnContinuity.isCorrection("I didn't say anything about a year."))
        val history = listOf("You" to "Where was the first one opened?", "You" to "Use Wikipedia.")
        assertEquals("Where was the first one opened?", TurnContinuity.precedingSubstantiveRequest("https://example.org/article", history))
    }

    @Test fun explicitCorrectionShapesAreNarrowAndMarkOnlyThePreviousAssistantAnswer() {
        for (correction in listOf(
            "That's not my name.",
            "I only asked for my name.",
            "No, I said I asked for my name.",
            "I meant my name.",
            "Not London, Paris."
        )) assertTrue("Expected explicit correction: $correction", TurnContinuity.explicitlyCorrectsPreviousAnswer(correction))
        assertTrue(TurnContinuity.isCorrection("That's not my name."))

        for (nearMiss in listOf(
            "That's not bad.",
            "That's not his name; it's my brother's.",
            "No, my brother said I meant the other one."
        )) assertFalse("Unexpected correction: $nearMiss", TurnContinuity.explicitlyCorrectsPreviousAnswer(nearMiss))

        val history = listOf("You" to "What's my name?", "Jarvis" to "Your name is Justin.")
        val correctionHistory = TurnContinuity.historyWithSupersededAnswers("That's not my name", history)
        assertTrue(correctionHistory[1].first.contains("superseded"))
        assertEquals("Your name is Justin.", correctionHistory[1].second)
        assertEquals(history, TurnContinuity.historyWithSupersededAnswers("Tell me more", history))
    }

    @Test fun correctionRuleIsIncludedForCurrentAndPersistedCorrections() {
        val wrong = listOf("You" to "What's my name?", "Jarvis" to "Your name is Justin.")
        val current = TurnContinuity.section("That's not my name", wrong)
        assertTrue(current.contains("Never repeat a corrected claim."))
        assertTrue(current.contains("When a corrected version is provided, use only that version."))

        val persisted = wrong + listOf("You" to "That's not my name", "Jarvis" to "Your name is Justin Lee Battles.")
        assertTrue(TurnContinuity.section("What is my name?", persisted).contains("Never repeat a corrected claim."))
    }

}
