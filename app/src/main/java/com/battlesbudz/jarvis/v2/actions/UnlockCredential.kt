package com.battlesbudz.jarvis.v2.actions

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/** The format used for a credential that unlocks this phone. */
enum class UnlockCredentialKind { PIN, PASSWORD, PATTERN }

/** A short-lived copy of the phone credential. Its contents are never printed. */
class DeviceCredential(kind: UnlockCredentialKind, chars: CharArray) {
    val kind: UnlockCredentialKind = kind
    private val value = chars.copyOf()

    /** Gives the entry mechanism its own temporary copy. */
    internal fun copyChars(): CharArray = value.copyOf()

    /** Clears this credential from memory after an entry attempt. */
    fun wipe() { value.fill('\u0000') }

    override fun toString(): String = when (kind) {
        UnlockCredentialKind.PIN -> "DeviceCredential(Pin, redacted)"
        UnlockCredentialKind.PASSWORD -> "DeviceCredential(Password, redacted)"
        UnlockCredentialKind.PATTERN -> "DeviceCredential(Pattern, redacted)"
    }
}

/** Encrypted bytes and the value needed to open them. */
data class EncryptedBlob(val iv: ByteArray, val ciphertext: ByteArray) {
    override fun toString(): String = "EncryptedBlob(redacted)"
}

/** Encrypts credential bytes with a key held outside the credential file. */
interface UnlockCipher {
    fun encrypt(plain: ByteArray): EncryptedBlob
    fun decrypt(blob: EncryptedBlob): ByteArray
    fun deleteKey()
}

/** The safe status shown by settings. A missing kind means stored data could not be read. */
data class UnlockCredentialState(
    val isSet: Boolean,
    val kind: UnlockCredentialKind?,
    val enabled: Boolean,
    val paused: Boolean,
    val attemptInProgress: Boolean,
)

/** Keeps the encrypted credential and the safety switches in one private file. */
class UnlockCredentialStore(private val file: File, private val cipher: UnlockCipher) {
    private data class Record(
        val kind: UnlockCredentialKind,
        val enabled: Boolean,
        val paused: Boolean,
        val attemptInProgress: Boolean,
        val blob: EncryptedBlob,
    )

    @Volatile private var revoked = false

    /** Returns a paused, set status for an unreadable file so corruption never enables an unsafe reset. */
    @Synchronized fun state(): UnlockCredentialState {
        if (revoked || !file.exists()) return EMPTY
        val record = readRecord() ?: return CORRUPT
        return UnlockCredentialState(true, record.kind, record.enabled, record.paused, record.attemptInProgress)
    }

    /** Saves a PIN or password after checking its shape. The caller must clear its input array. */
    @Synchronized fun set(kind: UnlockCredentialKind, chars: CharArray) {
        validate(kind, chars)
        val oldRecord = if (file.exists()) readRecord() else null
        val plain = String(chars).toByteArray(StandardCharsets.UTF_8)
        try {
            val blob = cipher.encrypt(plain)
            writeRecord(Record(kind, true, false, false, blob))
            revoked = false
            oldRecord?.let(::unregisterSecret)
            SecretRedactor.registerSecret(String(chars))
        } finally {
            plain.fill(0)
        }
    }

    /** Turns use on or off without opening the encrypted credential. */
    @Synchronized fun setEnabled(enabled: Boolean) = rewrite { it.copy(enabled = enabled) }

    /** Records that the single permitted attempt has begun. */
    @Synchronized fun markAttemptInProgress() = rewrite { it.copy(attemptInProgress = true) }

    /** Clears a prior attempt and pause after the owner confirms the credential in settings. */
    @Synchronized fun clearAttemptAndPause() = rewrite { it.copy(attemptInProgress = false, paused = false) }

    /** Stops attempts until the owner confirms the credential again. */
    @Synchronized fun pause() = rewrite { it.copy(paused = true) }

    /** Opens one temporary credential copy for the entry seam. */
    @Synchronized fun loadForAttempt(): DeviceCredential? {
        if (revoked || !file.exists()) return null
        val record = readRecord() ?: return null
        val plain = try { cipher.decrypt(record.blob) } catch (_: Exception) { return null }
        return try {
            val value = String(plain, StandardCharsets.UTF_8)
            SecretRedactor.registerSecret(value)
            val chars = value.toCharArray()
            try { DeviceCredential(record.kind, chars) } finally { chars.fill('\u0000') }
        } catch (_: Exception) {
            null
        } finally {
            plain.fill(0)
        }
    }

    /** Revokes use immediately, then best-effort removes the file and its key. */
    @Synchronized fun delete() {
        revoked = true
        val record = if (file.exists()) readRecord() else null
        record?.let(::unregisterSecret)
        runCatching { file.delete() }
        runCatching { cipher.deleteKey() }
    }

    private fun rewrite(change: (Record) -> Record) {
        if (revoked || !file.exists()) return
        val record = readRecord() ?: return
        writeRecord(change(record))
    }

    private fun unregisterSecret(record: Record) {
        val plain = try { cipher.decrypt(record.blob) } catch (_: Exception) { return }
        try { SecretRedactor.unregisterSecret(String(plain, StandardCharsets.UTF_8)) }
        catch (_: Exception) { }
        finally { plain.fill(0) }
    }

    private fun readRecord(): Record? {
        return try {
            val lines = file.readLines(Charsets.UTF_8)
            if (lines.size != 7 || lines[0] != VERSION) return null
            val kind = UnlockCredentialKind.valueOf(lines[1])
            val enabled = lines[2].toBooleanStrict()
            val paused = lines[3].toBooleanStrict()
            val inProgress = lines[4].toBooleanStrict()
            val iv = Base64.getDecoder().decode(lines[5])
            val ciphertext = Base64.getDecoder().decode(lines[6])
            if (iv.isEmpty() || ciphertext.isEmpty()) return null
            Record(kind, enabled, paused, inProgress, EncryptedBlob(iv, ciphertext))
        } catch (_: Exception) { null }
    }

    private fun writeRecord(record: Record) {
        val parent = file.absoluteFile.parentFile ?: throw IllegalStateException("Credential storage has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IllegalStateException("Could not prepare credential storage")
        val temp = File(parent, "${file.name}.tmp")
        try {
            java.io.FileOutputStream(temp).use { output ->
                val bytes = listOf(
                    VERSION, record.kind.name, record.enabled.toString(), record.paused.toString(),
                    record.attemptInProgress.toString(), Base64.getEncoder().encodeToString(record.blob.iv),
                    Base64.getEncoder().encodeToString(record.blob.ciphertext),
                ).joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            try {
                java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (failure: Exception) {
            runCatching { temp.delete() }
            throw failure
        }
    }

    private fun validate(kind: UnlockCredentialKind, chars: CharArray) {
        val valid = when (kind) {
            UnlockCredentialKind.PIN -> chars.size in 4..16 && chars.all { it in '0'..'9' }
            UnlockCredentialKind.PASSWORD -> chars.size in 4..64
            // Pattern points are stored as grid indexes 0-8, each at most once, Android minimum four.
            UnlockCredentialKind.PATTERN -> chars.size in 4..9 && chars.all { it in '0'..'8' } && chars.toSet().size == chars.size
        }
        require(valid) { when (kind) {
            UnlockCredentialKind.PIN -> "PIN must be 4 to 16 digits."
            UnlockCredentialKind.PASSWORD -> "Password must be 4 to 64 characters."
            UnlockCredentialKind.PATTERN -> "Pattern must connect 4 to 9 different points."
        } }
    }

    companion object {
        const val FILE_NAME = "unlock_credential.bin"
        private const val VERSION = "1"
        private val EMPTY = UnlockCredentialState(false, null, false, false, false)
        private val CORRUPT = UnlockCredentialState(true, null, false, true, true)
    }
}

enum class UnlockEntryResult { ENTERED, WRONG_CREDENTIAL, LOCKOUT, REFUSED, UNAVAILABLE }

/** Entry implementations must confirm SystemUI's password field, send keys only there, and not retain the credential. */
interface UnlockEntryMechanism {
    fun isAvailable(): Boolean
    suspend fun enter(credential: DeviceCredential): UnlockEntryResult
}

/** The helper cannot yet address the lock screen, so this refuses rather than typing anywhere else. */
object UnavailableUnlockEntryMechanism : UnlockEntryMechanism {
    override fun isAvailable() = false
    override suspend fun enter(credential: DeviceCredential) = UnlockEntryResult.UNAVAILABLE
}

/** Makes one guarded unlock request and pauses after any unsuccessful attempt. */
class UnlockController(
    private val store: UnlockCredentialStore,
    private val entry: UnlockEntryMechanism,
    private val isLocked: () -> Boolean,
    private val userActive: () -> Boolean,
    private val audit: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : UnlockExceptionSeam {
    private val inProgress = AtomicBoolean(false)

    override suspend fun requestUnlock(reason: String): Boolean {
        if (!inProgress.compareAndSet(false, true)) return refuse(reason, "already in progress")
        try {
            val state = store.state()
            if (!state.isSet || state.kind == null) return refuse(reason, "credential not set or unreadable")
            if (!state.enabled) return refuse(reason, "credential disabled")
            if (state.paused || state.attemptInProgress) return refuse(reason, "confirmation required in settings")
            if (userActive()) return refuse(reason, "Battles is using the phone")
            if (!entry.isAvailable()) return refuse(reason, "unlock entry unavailable")

            store.markAttemptInProgress()
            val credential = store.loadForAttempt() ?: run {
                store.pause()
                return refuse(reason, "credential could not be opened")
            }
            val result = try { entry.enter(credential) } catch (_: Exception) { UnlockEntryResult.REFUSED }
            finally { credential.wipe() }
            if (result == UnlockEntryResult.ENTERED && !isLocked()) {
                store.clearAttemptAndPause()
                auditLine(reason, "unlock succeeded")
                return true
            }
            store.pause()
            val outcome = if (result == UnlockEntryResult.WRONG_CREDENTIAL)
                "unlock failed — the stored credential may be out of date" else "unlock failed"
            auditLine(reason, outcome)
            return false
        } finally {
            inProgress.set(false)
        }
    }

    private fun refuse(reason: String, outcome: String): Boolean {
        auditLine(reason, "refused: $outcome")
        return false
    }

    private fun auditLine(reason: String, outcome: String) {
        val safeReason = SecretRedactor.scrub(reason).replace('\n', ' ').replace('\r', ' ')
        audit(SecretRedactor.scrub("${clock()} unlock request ($safeReason): $outcome"))
    }
}

/** Pure pattern geometry: grid index (0-8, row-major) to a point inside the pattern view bounds. */
object PatternGeometry {
    fun cellCenters(left: Int, top: Int, right: Int, bottom: Int, points: IntArray): List<Pair<Float, Float>> {
        require(right > left && bottom > top) { "Pattern view has no area." }
        val cellW = (right - left) / 3f
        val cellH = (bottom - top) / 3f
        return points.map { point ->
            require(point in 0..8) { "Pattern point out of range." }
            (left + cellW * (point % 3) + cellW / 2f) to (top + cellH * (point / 3) + cellH / 2f)
        }
    }

    fun decode(chars: CharArray): IntArray? {
        if (chars.size !in 4..9 || chars.any { it !in '0'..'8' }) return null
        val points = IntArray(chars.size) { chars[it] - '0' }
        return if (points.toSet().size == points.size) points else null
    }
}
