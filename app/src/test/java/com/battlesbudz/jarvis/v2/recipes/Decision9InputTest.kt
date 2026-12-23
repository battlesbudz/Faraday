package com.battlesbudz.jarvis.v2.recipes

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class Decision9InputTest {
    @Test fun ctrlNamesMapToAndroidKeysAndUnknownIsNull() {
        assertEquals(KeyEvent.KEYCODE_A, CtrlKeys.keyCode("ctrl_a"))
        assertEquals(KeyEvent.KEYCODE_C, CtrlKeys.keyCode("ctrl_c"))
        assertEquals(KeyEvent.KEYCODE_V, CtrlKeys.keyCode("ctrl_v"))
        assertEquals(KeyEvent.KEYCODE_X, CtrlKeys.keyCode("ctrl_x"))
        assertEquals(KeyEvent.KEYCODE_Z, CtrlKeys.keyCode("ctrl_z"))
        assertNull(CtrlKeys.keyCode("ctrl_q"))
        assertTrue(CtrlKeys.metaState() and KeyEvent.META_CTRL_ON != 0)
    }

    @Test fun sensitiveClipboardMarksApi33AndNewer() {
        assertFalse(SensitiveClipboard.shouldMark(32))
        assertTrue(SensitiveClipboard.shouldMark(33))
        assertTrue(SensitiveClipboard.shouldMark(35))
        assertEquals("android.content.extra.IS_SENSITIVE", SensitiveClipboard.EXTRA_KEY)
    }

    @Test fun clipboardWriteClassificationDistinguishesVerifiedUnavailableAndFailure() {
        assertEquals(ClipboardWriteResult.VERIFIED,
            ClipboardWriteClassification.classify(true, "secret-marker", "secret-marker"))
        assertEquals(ClipboardWriteResult.SET_READBACK_UNAVAILABLE,
            ClipboardWriteClassification.classify(true, null, "secret-marker"))
        assertEquals(ClipboardWriteResult.SET_READBACK_UNAVAILABLE,
            ClipboardWriteClassification.classify(true, "", "secret-marker"))
        assertEquals(ClipboardWriteResult.FAILED,
            ClipboardWriteClassification.classify(true, "other", "secret-marker"))
        assertEquals(ClipboardWriteResult.FAILED,
            ClipboardWriteClassification.classify(false, null, "secret-marker"))
    }

    @Test fun importAndValidatorAcceptCtrlAndFinishDisplayAndRejectBadPackage() {
        val recipeJson = """{"name":"finish-apps","version":1,"title":"Finish apps","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"press_key":{"key":"ctrl_v"}},{"finish_display":{"keep_open":"com.example.app"}}],"verify":[{"manual":"done"}]}"""
        val accepted = RecipeImport.validate(recipeJson) as RecipeImport.Validation.Accepted
        assertTrue(RecipeValidator.validate(accepted.recipe).isEmpty())
        val invalid = recipeJson.replace("com.example.app", "not a package")
        val rejected = RecipeImport.validate(invalid) as RecipeImport.Validation.Rejected
        assertTrue(rejected.errors.any { it.contains("step 1") && it.contains("finish_display") })
        val parsedInvalid = RecipeJson.parse(invalid) as RecipeJson.Result.Parsed
        assertTrue(RecipeValidator.validate(parsedInvalid.recipe).any { it.contains("step 1") && it.contains("finish_display") })
    }
}
