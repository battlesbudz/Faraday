package com.battlesbudz.jarvis.v2.voice

import android.content.Context
import java.io.File
import java.io.FileOutputStream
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

/** Pinned English weights, installed only after the downloaded archive and extracted files validate. */
class PhononModelStore internal constructor(
    private val root: File,
    private val archiveBytes: Long,
    private val archiveHash: String,
    private val files: List<Spec>,
    private val urlString: String,
    private val openConnection: (String) -> HttpURLConnection,
    private val sync: (FileOutputStream) -> Unit = { it.fd.sync() }
) {
    constructor(context: Context) : this(File(context.filesDir, "voice-models"), ARCHIVE_BYTES,
        ARCHIVE_HASH, FILES, URL_STRING, { URL(it).openConnection() as HttpURLConnection })

    internal fun isReady(): Boolean = validDirectory(File(root, DIRECTORY))

    suspend fun prepare(status: (String) -> Unit): File = withContext(Dispatchers.IO) {
        RecognitionModelStore.lock.withLock {
            val destination = File(root, DIRECTORY)
            if (validDirectory(destination)) return@withLock destination

            root.mkdirs()
            val archive = File(root, "phonon-2.5-en.part")
            val staging = File(root, "phonon-2.5-en.staging")
            staging.deleteRecursively()
            try {
                download(archive, status)
                check(archive.length() == archiveBytes && sha(archive) == archiveHash) {
                    "Phonon archive integrity check failed; tap Retry to download again."
                }

                status("Extracting Phonon-2.5 English…")
                check(staging.mkdirs()) { "Could not create Phonon staging directory." }
                val seen = mutableSetOf<String>()
                TarArchiveInputStream(ZstdCompressorInputStream(archive.inputStream().buffered())).use { tar ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = tar.nextTarEntry ?: break
                        val spec = files.singleOrNull { it.name == entry.name }
                            ?: error("Unexpected Phonon archive entry.")
                        check(validEntry(entry.name, entry.isFile, entry.isLink || entry.isSymbolicLink, entry.size)) {
                            "Invalid Phonon model archive entry."
                        }
                        check(seen.add(spec.name)) { "Duplicate Phonon archive entry." }
                        File(staging, spec.name).outputStream().use { tar.copyTo(it) }
                    }
                }
                check(seen == files.map { it.name }.toSet()) { "Phonon archive is incomplete." }
                check(files.all { valid(File(staging, it.name), it) }) {
                    "Phonon model files failed integrity checks."
                }

                status("Installing Phonon-2.5 English…")
                destination.deleteRecursively()
                check(staging.renameTo(destination)) { "Could not install Phonon model." }
                status("Phonon-2.5 English ready (about 178 MB installed).")
                destination
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                throw IllegalStateException(
                    "Phonon setup failed: ${error.message ?: error.javaClass.simpleName} Tap Retry to try again.", error
                )
            } finally {
                archive.delete()
                staging.deleteRecursively()
            }
        }
    }

    private suspend fun download(target: File, status: (String) -> Unit) {
        val connection = openConnection(urlString).apply {
            connectTimeout = 30_000
            readTimeout = 30_000
        }
        try {
            check(connection.responseCode == 200) { "Phonon model download failed: HTTP ${connection.responseCode}." }
            var copied = 0L
            var reportAt = 0L
            connection.inputStream.use { input ->
                FileOutputStream(target, false).use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        check(copied <= archiveBytes) { "Phonon archive exceeds expected size." }
                        output.write(buffer, 0, count)
                        if (copied >= reportAt) {
                            status("Downloading Phonon-2.5 English: ${copied / 1_000_000}/${(archiveBytes + 999_999) / 1_000_000} MB")
                            reportAt = copied + 2_000_000
                        }
                    }
                    sync(output)
                }
            }
            check(copied == archiveBytes) { "Phonon model download was incomplete." }
        } finally {
            connection.disconnect()
        }
    }

    private fun validDirectory(directory: File): Boolean =
        directory.isDirectory && files.all { valid(File(directory, it.name), it) }

    private fun valid(file: File, spec: Spec): Boolean =
        file.isFile && file.length() == spec.bytes && sha(file) == spec.hash

    internal fun validEntry(name: String, isFile: Boolean, isLink: Boolean, bytes: Long): Boolean {
        val spec = files.singleOrNull { it.name == name } ?: return false
        return name.isNotBlank() && !name.startsWith('/') && !name.startsWith("\\") &&
            name == File(name).name && !name.split('/', '\\').any { it == ".." } &&
            isFile && !isLink && bytes == spec.bytes
    }

    private fun sha(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal data class Spec(val name: String, val bytes: Long, val hash: String)

    companion object {
        const val DIRECTORY = "phonon-2.5-en"
        const val ARCHIVE_BYTES = 163_693_770L
        const val INSTALLED_BYTES = 177_758_198L
        const val ARCHIVE_HASH = "6bd8119ac5a637e5ece0666f5c1e43dbcd99e1c36b3d0ef3ec5f9b58260a9dd4"
        const val URL_STRING = "https://huggingface.co/FermionResearch/Phonon-2.5-English/resolve/main/phonon-2.5-en.bps.tar.zst"
        internal val FILES = listOf(
            Spec("bps_manifest.json", 799, "6e21162bb95fc88eb9aef5d1fea3c2dbabf23c21cbe77cdecee181283440ca6b"),
            Spec("config.json", 277_503, "9e5dfcc4e49a6c169d53540f07f4115e591007759b835132c849166b235dac95"),
            Spec("model.fermion", 177_479_389, "c57119c0f04756932acc1d60d90506346e3708d69f00e654084acc7fe507fe27"),
            Spec("packed_manifest.json", 507, "9584d9ad34be1fd5fa1347310fc8c37cd7ee185e10036b2b3615c9f989759ae0"))
    }
}
