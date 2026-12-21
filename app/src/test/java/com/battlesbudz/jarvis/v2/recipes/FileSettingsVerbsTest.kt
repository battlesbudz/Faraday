package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class FileSettingsVerbsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun confinesPathsIncludingSymlinks() {
        val root = temp.newFolder("workspace")
        val outside = temp.newFile("escape.txt")
        listOf("../escape.txt", "a/../../escape.txt", "/etc/passwd", "~/x", "C:\\x", "", "bad\u0000name").forEach {
            assertNull(it, WorkspaceFiles.resolve(root, it))
            assertFalse(WorkspaceFiles.read(root, it).ok)
        }
        val nested = WorkspaceFiles.resolve(root, "a/b.txt")!!
        assertTrue(nested.path.startsWith(root.canonicalPath + java.io.File.separator))
        val link = root.toPath().resolve("link")
        try { Files.createSymbolicLink(link, outside.toPath()) }
        catch (e: Exception) { assumeNoException(e) }
        assertNull(WorkspaceFiles.resolve(root, "link"))
        assertFalse(WorkspaceFiles.read(root, "link").ok)
    }

    @Test fun rejectsSecretNamesAndRedactsContent() {
        listOf(".env", "config/api_token.txt", "key.pem", "id_rsa", ".ssh/config").forEach {
            assertTrue(it, WorkspaceFiles.isSecretName(it))
        }
        assertFalse(WorkspaceFiles.isSecretName("notes/todo.txt"))
        val root = temp.newFolder("secret-root")
        assertFalse(WorkspaceFiles.read(root, ".env").ok)
        assertFalse(WorkspaceFiles.write(root, "config/api_token.txt", "secret", false).ok)
        assertFalse(java.io.File(root, "config/api_token.txt").exists())
        val opaque = "a".repeat(48)
        val text = "api_key=abc123\nBearer xyzvalue\n$opaque\nOrdinary sentence and 123 stay."
        val redacted = WorkspaceFiles.redactSecrets(text)
        assertTrue(redacted.contains("api_key=[redacted]"))
        assertTrue(redacted.contains("Bearer [redacted]"))
        assertFalse(redacted.contains(opaque))
        assertTrue(redacted.contains("Ordinary sentence and 123 stay."))
    }

    @Test fun readsWritesAppendsAndCaps() {
        val root = temp.newFolder("rw-root")
        assertTrue(WorkspaceFiles.write(root, "nested/file.txt", "hello", false).ok)
        assertTrue(WorkspaceFiles.write(root, "nested/file.txt", " world", true).ok)
        assertEquals("hello world", WorkspaceFiles.read(root, "nested/file.txt").message)
        val binary = java.io.File(root, "binary.bin").apply { writeBytes(byteArrayOf(1, 0, 2)) }
        assertFalse(WorkspaceFiles.read(root, binary.name).ok)
        java.io.File(root, "large.txt").writeText("x".repeat(WorkspaceFiles.MAX_READ_CHARS + 10))
        assertTrue(WorkspaceFiles.read(root, "large.txt").message.contains("[truncated]"))
        assertFalse(WorkspaceFiles.write(root, "too-large.txt", "x".repeat(WorkspaceFiles.MAX_WRITE_CHARS + 1), false).ok)
    }

    @Test fun searchesSafelyAndHonorsLimits() {
        val root = temp.newFolder("search-root")
        java.io.File(root, "notes.txt").writeText("first\nFind Me here\nlast")
        java.io.File(root, ".env").writeText("Find Me secret")
        java.io.File(root, "binary.bin").writeBytes(byteArrayOf(0, 1, 2))
        val found = WorkspaceFiles.search(root, "find me", null)
        assertTrue(found.ok)
        assertTrue(found.message.contains("notes.txt:2:"))
        assertFalse(found.message.contains(".env"))
        assertEquals("No matches.", WorkspaceFiles.search(root, "absent", null).message)
        repeat(60) { java.io.File(root, "hit$it.txt").writeText("target") }
        assertTrue(WorkspaceFiles.search(root, "target", null).message.lines().size <= WorkspaceFiles.MAX_SEARCH_RESULTS)
    }

    @Test fun onlyListsAndAcceptsTheThreePhoneSettings() {
        assertEquals(listOf("torch", "brightness", "volume"), FaradaySettings.NAMES)
        assertTrue(FaradaySettings.validValue("torch", "toggle"))
        assertFalse(FaradaySettings.validValue("torch", "yes"))
        assertTrue(FaradaySettings.validValue("brightness", "100"))
        assertFalse(FaradaySettings.validValue("brightness", "101"))
        assertTrue(FaradaySettings.validValue("volume", "15"))
        assertFalse(FaradaySettings.validValue("volume", "-1"))
        listOf("sandbox_network_enabled", "door_token", "api_key").forEach {
            assertFalse(it in FaradaySettings.NAMES)
            assertFalse(FaradaySettings.validValue(it, "true"))
        }
    }
}
