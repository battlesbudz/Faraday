package com.battlesbudz.jarvis.v2.privilege

import com.battlesbudz.jarvis.v2.recipes.RecipeExecutor
import com.battlesbudz.jarvis.v2.recipes.RecipeImport
import com.battlesbudz.jarvis.v2.recipes.RecipeValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCommandTest {
    @Test fun validatesOnlyBoundsAndControlCharacters() {
        assertNotNull(ShellCommandPolicy.invalidReason("  ", 1000))
        assertNotNull(ShellCommandPolicy.invalidReason("x".repeat(2001), 1000))
        assertNotNull(ShellCommandPolicy.invalidReason("echo hi\u0000", 1000))
        assertNotNull(ShellCommandPolicy.invalidReason("echo hi\u0007", 1000))
        assertNotNull(ShellCommandPolicy.invalidReason("echo hi", 99))
        assertNotNull(ShellCommandPolicy.invalidReason("echo hi", 60001))
        assertNull(ShellCommandPolicy.invalidReason("printf x | cat; echo done", 1000))
    }

    @Test fun capturesSeparateStreamsAndExitCode() {
        val output = ShellCommandPolicy.run("printf hello; printf oops >&2", 2000)
        assertEquals(0, output.exitCode)
        assertEquals("hello", output.stdout)
        assertEquals("oops", output.stderr)
        val failure = ShellCommandPolicy.run("exit 3", 2000)
        assertEquals(3, failure.exitCode)
    }

    @Test fun timeoutReturnsPromptly() {
        val started = System.nanoTime()
        val result = ShellCommandPolicy.run("sleep 5", 200)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(result.timedOut)
        assertTrue("elapsed=$elapsedMs", elapsedMs < 4000)
    }

    @Test fun redactsSecretsWithoutChangingUidOutput() {
        val text = ShellCommandPolicy.redact("token=abc password: xyz Authorization: Basic123 Bearer abc.def https://user:pass@example.test uid=2000(shell)")
        assertFalse("abc" in text)
        assertFalse("xyz" in text)
        assertFalse("user:pass" in text)
        assertTrue("uid=2000(shell)" in text)
        assertTrue("[REDACTED]" in text)
    }

    @Test fun irreversibleFlagsAreSurfaced() {
        val flags = ShellCommandPolicy.irreversibleFlags("rm -rf /tmp/x; dd if=/dev/zero of=/dev/block/x; reboot")
        assertTrue("rm -rf" in flags)
        assertTrue("dd of=" in flags)
        assertTrue("write to /dev" in flags)
        assertTrue("reboot" in flags)
        assertTrue(ShellCommandPolicy.irreversibleFlags(":(){ :|:& };:").contains("fork bomb"))
        val cases = listOf(
            "mkfs.ext4 /dev/block/x" to "mkfs", "dd if=x of=/dev/block/x" to "dd of=",
            "shutdown -h now" to "shutdown", "pm uninstall x.y" to "pm uninstall/clear",
            "pm clear x.y" to "pm uninstall/clear", "settings put secure x y" to "settings put secure",
            "svc data disable" to "svc data/wifi disable", "svc wifi disable" to "svc data/wifi disable",
            "killall app_process" to "killall", "chmod -R 777 /system/bin" to "recursive chmod/chown on system paths",
            "chown -R 0:0 /vendor/bin" to "recursive chmod/chown on system paths", "echo x > /dev/null" to "write to /dev"
        )
        cases.forEach { (command, flag) -> assertTrue("$command -> $flag", flag in ShellCommandPolicy.irreversibleFlags(command)) }
    }

    @Test fun shellStepIsPresentAtAllThreeBoundaries() {
        assertTrue("shell_command" in RecipeValidator.STEP_TYPES)
        assertTrue("shell_command" in RecipeImport.executableSteps)
        assertTrue("shell_command" in RecipeExecutor.HANDLED_STEP_TYPES)
        assertEquals(RecipeValidator.STEP_TYPES, RecipeImport.executableSteps)
        assertEquals(RecipeValidator.STEP_TYPES, RecipeExecutor.HANDLED_STEP_TYPES)
    }
}
