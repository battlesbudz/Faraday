package com.battlesbudz.jarvis.v2.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalContentMaskerTest {
    @Test fun masksKnownValuesAndPersonalFieldsWithoutLosingStructure() {
        assertEquals("to [masked len=6] body [masked len=4]", PersonalContentMasker.mask("to Andrea body hiya", listOf("Andrea", "hiya")))
        assertEquals("userText=[masked len=7] outcome=Completed", PersonalContentMasker.mask("userText=call me outcome=Completed"))
        assertEquals("query=[masked len=10] outcome=Completed", PersonalContentMasker.mask("query=lofi beats outcome=Completed"))
        assertEquals("recipient=[masked len=6] surface=com.app", PersonalContentMasker.mask("recipient=Andrea surface=com.app"))
    }

    @Test fun masksMultiplePersonalFieldsOnOneLineAndPreservesStructuralFields() {
        assertEquals(
            "recipient=[masked len=6] query=[masked len=10] userText=[masked len=4] outcome=Completed",
            PersonalContentMasker.mask("recipient=Andrea query=lofi beats userText=call outcome=Completed"),
        )
    }

    @Test fun masksEmailPhoneOtpAndSendProse() {
        val value = PersonalContentMasker.mask("mail me at avery@example.com or +1 (206) 555-0134; OTP: 123456")
        assertTrue(value.contains("[masked email len="))
        assertTrue(value.contains("[masked phone len="))
        assertTrue(value.contains("OTP: [masked len=6]"))
        assertEquals("Message sent to [masked len=6]: \"[masked len=3]\"", PersonalContentMasker.mask("Message sent to Andrea: \"hey\""))
    }

    @Test fun ordinaryWordsAndStructuralNumbersSurvive() {
        val input = "outcome=Completed score=0.541 package=com.example.app build=202612251 typing=12 spinner=running"
        assertEquals(input, PersonalContentMasker.mask(input))
        assertFalse(PersonalContentMasker.mask("find podcasts and jazz").contains("masked"))
    }

    @Test fun maskingIsIdempotentForKeyedEmailPhoneAndOtpValues() {
        val inputs = listOf(
            "userText=call me at avery@example.com outcome=Completed",
            "contact=avery@example.com",
            "phone=+1 (206) 555-0134",
            "OTP: 123456",
        )
        inputs.forEach { input ->
            val once = PersonalContentMasker.mask(input)
            assertEquals(once, PersonalContentMasker.mask(once))
        }
    }

    @Test fun maskingPreservesExistingMarkerInsideKeyedValue() {
        val value = "userText=[masked len=29] outcome=Completed"
        assertEquals(value, PersonalContentMasker.mask(value))
    }
}
