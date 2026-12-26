package com.battlesbudz.jarvis.v2.voice

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream

/** Pinned English weights, installed only after every archive member passes its manifest. */
class PhononModelStore internal constructor(
    private val root: File,
    private val archiveBytes: Long,
    private val archiveHash: String,
    private val files: List<Spec>,
    private val urlString: String,
    private val openConnection: (String) -> HttpURLConnection,
    private val usableSpace: (File) -> Long = { it.usableSpace }
) {
    constructor(context: Context) : this(File(context.filesDir, "voice-models"), ARCHIVE_BYTES,
        ARCHIVE_HASH, FILES, URL_STRING, { URL(it).openConnection() as HttpURLConnection })

    internal data class InstallState(val stage: String, val bytes: Long = 0, val error: String? = null)
    internal fun installState(): InstallState? = readState()
    internal fun isReady(): Boolean = validDirectory(File(root, DIRECTORY))

    suspend fun prepare(status: (String) -> Unit): File = withContext(Dispatchers.IO) {
        RecognitionModelStore.lock.withLock {
            val destination = File(root, DIRECTORY)
            val previous = readState()
            if (previous != null && previous.stage != "ready") {
                val stoppedStage = previous.stage.removePrefix("failed(").removeSuffix(")")
                status("Previous Phonon attempt stopped during $stoppedStage; resuming.")
            }
            root.mkdirs()
            val archive = File(root, "phonon-2.5-en.part")
            val staging = File(root, "phonon-2.5-en.staging")
            val backup = File(root, "phonon-2.5-en.previous")
            var stage = "recovering"
            try {
                if (readyDirectory(destination)) {
                    backup.deleteRecursively(); staging.deleteRecursively(); archive.delete()
                    writeState("ready", archiveBytes)
                    status("Phonon-2.5 English ready (about 178 MB installed).")
                    return@withLock destination
                }
                if (destination.exists()) destination.deleteRecursively()
                if (readyDirectory(backup)) {
                    check(backup.renameTo(destination)) { "Could not restore the previous Phonon install" }
                    staging.deleteRecursively(); archive.delete()
                    writeState("ready", archiveBytes)
                    status("Phonon-2.5 English ready (about 178 MB installed).")
                    return@withLock destination
                }
                if (readyDirectory(staging)) {
                    stage = "installing"; writeState(stage, archive.length())
                    if (destination.exists()) destination.deleteRecursively()
                    check(staging.renameTo(destination)) { "Could not finish the Phonon install" }
                    backup.deleteRecursively(); archive.delete()
                    writeState("ready", archiveBytes)
                    status("Phonon-2.5 English ready (about 178 MB installed).")
                    return@withLock destination
                }
                val remainingArchiveBytes = (archiveBytes - archive.length()).coerceAtLeast(0L)
                val required = remainingArchiveBytes + files.sumOf { it.bytes } + STORAGE_MARGIN_BYTES
                stage = "checking_storage"
                check(usableSpace(root) >= required) { "Not enough free storage for Phonon-2.5 English. Free space and tap Retry." }
                if (archive.length() > archiveBytes) archive.delete()
                var archiveValid = archive.length() == archiveBytes && archiveHashValid(archive)
                if (!archiveValid) {
                    if (archive.length() == archiveBytes) archive.delete()
                    stage = "downloading"; writeState(stage, archive.length())
                    download(archive) { bytes -> writeState("downloading", bytes); status("Downloading Phonon-2.5 English: ${bytes / 1_000_000}/${(archiveBytes + 999_999) / 1_000_000} MB") }
                }
                stage = "verifying_archive"; writeState(stage, archive.length()); status("Verifying Phonon download…")
                if (!archiveValid) {
                    archiveValid = archive.length() == archiveBytes && archiveHashValid(archive)
                    if (!archiveValid && archive.length() == archiveBytes) archive.delete()
                }
                check(archiveValid) { "Phonon archive integrity check failed" }
                stage = "extracting"; writeState(stage, archiveBytes); status("Extracting Phonon-2.5 English…")
                staging.deleteRecursively(); check(staging.mkdirs()) { "Could not create Phonon staging directory" }
                val seen = mutableSetOf<String>()
                TarArchiveInputStream(ZstdCompressorInputStream(archive.inputStream().buffered())).use { tar ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = tar.nextTarEntry ?: break
                        val spec = files.singleOrNull { it.name == entry.name }
                            ?: error("Unexpected Phonon archive entry")
                        check(seen.add(spec.name) && validEntry(entry.name, entry.isFile, entry.isLink || entry.isSymbolicLink, entry.size)) {
                            "Invalid Phonon model archive entry"
                        }
                        val out = File(staging, spec.name)
                        val digest = MessageDigest.getInstance("SHA-256")
                        out.outputStream().use { target ->
                            val buffer = ByteArray(65536); var count = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = tar.read(buffer); if (n < 0) break
                                count += n; check(count <= spec.bytes) { "Phonon archive entry exceeds expected size" }
                                digest.update(buffer, 0, n); target.write(buffer, 0, n)
                            }
                            target.fd.sync()
                            check(count == spec.bytes && hex(digest.digest()) == spec.hash) { "Phonon model integrity check failed" }
                        }
                    }
                }
                check(seen == files.map { it.name }.toSet()) { "Phonon archive is incomplete" }
                stage = "verifying_files"; writeState(stage, archiveBytes); status("Checking Phonon files…")
                check(files.all { exactSize(File(staging, it.name), it) }) { "Phonon model files are incomplete" }
                writeMarker(staging)
                stage = "installing"; writeState(stage, archiveBytes); status("Installing Phonon-2.5 English…")
                if (destination.exists()) {
                    backup.deleteRecursively()
                    check(destination.renameTo(backup)) { "Could not stage existing Phonon model" }
                }
                check(staging.renameTo(destination)) { "Could not install Phonon model" }
                backup.deleteRecursively(); archive.delete()
                writeState("ready", archiveBytes)
                status("Phonon-2.5 English ready (about 178 MB installed).")
                destination
            } catch (cancelled: CancellationException) {
                writeState("failed($stage)", archive.length(), cancelled.javaClass.simpleName)
                status("Phonon setup stopped during $stage. Download progress is kept. Tap Retry to continue.")
                throw cancelled
            } catch (error: Throwable) {
                writeState("failed($stage)", archive.length(), error.javaClass.simpleName)
                status("Phonon setup failed during $stage. Download progress is kept. Tap Retry to continue.")
                throw IllegalStateException("Phonon setup failed during $stage: ${error.message ?: error.javaClass.simpleName}. Download progress is kept; tap Retry to continue.", error)
            }
        }
    }

    private suspend fun download(target: File, report: (Long) -> Unit) {
        var offset = target.length().coerceAtMost(archiveBytes)
        val connection = openConnection(urlString).apply {
            connectTimeout = 30_000; readTimeout = 30_000
            if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
        }
        try {
            val code = connection.responseCode
            if (code == 416 && offset == archiveBytes) return
            check(code != 416) { "Phonon model download failed: HTTP 416 for incomplete archive at byte $offset" }
            check(code == 200 || code == 206) { "Phonon model download failed: HTTP $code" }
            val append = if (code == 206) {
                check(connection.getHeaderField("Content-Range")?.startsWith("bytes $offset-") == true) {
                    "Phonon model download failed: server returned a mismatched Content-Range for byte $offset"
                }
                true
            } else false
            if (!append) offset = 0
            var bytes = offset; var reportAt = bytes
            connection.inputStream.use { input ->
                java.io.FileOutputStream(target, append).use { output ->
                    if (!append) bytes = 0
                    copyDownload(input, output, bytes) { bytes = it; if (bytes >= reportAt) { report(bytes); reportAt = bytes + 2_000_000 } }
                }
            }
            report(bytes)
            check(bytes <= archiveBytes) { "Phonon archive exceeds expected size" }
            check(bytes == archiveBytes) {
                "Phonon model download incomplete ($bytes/$archiveBytes bytes). Download progress is kept; tap Retry to continue."
            }
        } finally { connection.disconnect() }
    }

    private suspend fun copyDownload(input: java.io.InputStream, output: java.io.FileOutputStream, start: Long, update: (Long) -> Unit) {
        var bytes = start; val buffer = ByteArray(65536)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer); if (n < 0) break
            bytes += n; check(bytes <= archiveBytes) { "Phonon archive exceeds expected size" }
            output.write(buffer, 0, n); update(bytes)
        }
        output.fd.sync()
    }

    private fun validDirectory(directory: File): Boolean = files.all { exactSize(File(directory, it.name), it) } && markerValid(directory)
    private fun readyDirectory(directory: File): Boolean {
        if (!directory.isDirectory) return false
        if (validDirectory(directory)) return true
        // Build 2604 installs predate the marker. Hash once, then make future checks cheap.
        if (directory.listFiles()?.size == files.size && files.all { valid(File(directory, it.name), it) }) {
            writeMarker(directory); return true
        }
        return false
    }
    private fun exactSize(file: File, spec: Spec) = file.isFile && file.length() == spec.bytes
    private fun valid(file: File, spec: Spec) = exactSize(file, spec) && sha(file) == spec.hash
    private fun markerValid(directory: File) = File(directory, READY_MARKER).readTextOrNull()?.trim() == archiveHash
    private fun writeMarker(directory: File) { writeSynced(File(directory, READY_MARKER), "$archiveHash\n") }
    private fun archiveHashValid(file: File) = file.isFile && file.length() == archiveBytes && sha(file) == archiveHash
    internal fun validEntry(name: String, isFile: Boolean, isLink: Boolean, bytes: Long): Boolean {
        val spec = files.singleOrNull { it.name == name } ?: return false
        return isFile && !isLink && bytes == spec.bytes
    }
    private fun sha(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) } }
        return hex(md.digest())
    }
    private fun writeState(stage: String, bytes: Long, error: String? = null) {
        val safe = error?.filter { it.isLetterOrDigit() || it == '_' } ?: ""
        writeSynced(File(root, STATE_FILE), "stage=$stage\nbytes=$bytes\nerror=$safe\n")
    }
    private fun readState(): InstallState? = runCatching {
        val values = File(root, STATE_FILE).readLines().associate { line -> line.substringBefore('=') to line.substringAfter('=', "") }
        InstallState(values["stage"] ?: return null, values["bytes"]?.toLongOrNull() ?: 0, values["error"]?.ifBlank { null })
    }.getOrNull()
    private fun writeSynced(file: File, value: String) {
        file.parentFile?.mkdirs(); val tmp = File(file.parentFile, file.name + ".tmp")
        java.io.FileOutputStream(tmp).use { it.write(value.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        check(tmp.renameTo(file)) { "Could not save Phonon setup state" }
    }
    private fun File.readTextOrNull(): String? = runCatching { readText() }.getOrNull()
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    internal data class Spec(val name: String, val bytes: Long, val hash: String)

    companion object {
        const val DIRECTORY = "phonon-2.5-en"
        const val ARCHIVE_BYTES = 163_693_770L
        const val INSTALLED_BYTES = 177_758_198L
        const val ARCHIVE_HASH = "6bd8119ac5a637e5ece0666f5c1e43dbcd99e1c36b3d0ef3ec5f9b58260a9dd4"
        const val URL_STRING = "https://huggingface.co/FermionResearch/Phonon-2.5-English/resolve/main/phonon-2.5-en.bps.tar.zst"
        internal const val STATE_FILE = "phonon-2.5-en.state"
        private const val READY_MARKER = ".ready"
        private const val STORAGE_MARGIN_BYTES = 32L * 1024 * 1024
        internal val FILES = listOf(
            Spec("bps_manifest.json", 799, "6e21162bb95fc88eb9aef5d1fea3c2dbabf23c21cbe77cdecee181283440ca6b"),
            Spec("config.json", 277_503, "9e5dfcc4e49a6c169d53540f07f4115e591007759b835132c849166b235dac95"),
            Spec("model.fermion", 177_479_389, "c57119c0f04756932acc1d60d90506346e3708d69f00e654084acc7fe507fe27"),
            Spec("packed_manifest.json", 507, "9584d9ad34be1fd5fa1347310fc8c37cd7ee185e10036b2b3615c9f989759ae0"))
    }
}
