package com.battlesbudz.jarvis.v2.voice

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream

/** Pinned English weights, installed only after every archive member passes its manifest. */
class PhononModelStore(context: Context) {
    private val root = File(context.filesDir, "voice-models")
    suspend fun prepare(status: (String) -> Unit): File = withContext(Dispatchers.IO) {
        RecognitionModelStore.lock.withLock {
            val destination = File(root, DIRECTORY)
            if (FILES.all { valid(File(destination, it.name), it) }) {
                status("Phonon-2.5 English ready (about 178 MB installed).")
                return@withLock destination
            }
            root.mkdirs()
            val archive = File(root, "phonon-2.5-en.part")
            val staging = File(root, "phonon-2.5-en.staging")
            staging.deleteRecursively(); staging.mkdirs()
            try {
                download(archive, status)
                status("Installing Phonon-2.5 English…")
                val seen = mutableSetOf<String>()
                TarArchiveInputStream(ZstdCompressorInputStream(archive.inputStream().buffered())).use { tar ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = tar.nextTarEntry ?: break
                        val spec = FILES.singleOrNull { it.name == entry.name }
                            ?: error("Unexpected Phonon archive entry")
                        check(seen.add(spec.name) && validEntry(entry.name, entry.isFile, entry.isLink || entry.isSymbolicLink, entry.size)) {
                            "Invalid Phonon model archive entry"
                        }
                        val out = File(staging, spec.name)
                        out.outputStream().use { target ->
                            val buffer = ByteArray(65536); var count = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = tar.read(buffer); if (n < 0) break
                                count += n; check(count <= spec.bytes) { "Phonon archive entry exceeds expected size" }
                                target.write(buffer, 0, n)
                            }
                        }
                        check(valid(out, spec)) { "Phonon model integrity check failed" }
                    }
                }
                check(seen == FILES.map { it.name }.toSet()) { "Phonon archive is incomplete" }
                val backup = File(root, "phonon-2.5-en.previous")
                backup.deleteRecursively()
                if (destination.exists()) check(destination.renameTo(backup)) { "Cannot stage existing Phonon model" }
                if (!staging.renameTo(destination)) {
                    if (backup.exists()) backup.renameTo(destination)
                    error("Cannot install Phonon model")
                }
                backup.deleteRecursively()
            } finally { archive.delete(); staging.deleteRecursively() }
            status("Phonon-2.5 English ready (about 178 MB installed).")
            destination
        }
    }

    private suspend fun download(target: File, status: (String) -> Unit) {
        val connection = (URL(URL_STRING).openConnection() as HttpURLConnection).apply { connectTimeout = 30_000; readTimeout = 30_000 }
        try {
            check(connection.responseCode == 200) { "Phonon model download failed: HTTP ${connection.responseCode}" }
            var bytes = 0L; var reportAt = 0L; val digest = MessageDigest.getInstance("SHA-256")
            connection.inputStream.use { input -> target.outputStream().use { output ->
                val buffer = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer); if (n < 0) break
                    bytes += n; check(bytes <= ARCHIVE_BYTES) { "Phonon archive exceeds expected size" }
                    digest.update(buffer, 0, n); output.write(buffer, 0, n)
                    if (bytes >= reportAt) { status("Downloading Phonon-2.5 English: ${bytes / 1_000_000}/${ARCHIVE_BYTES / 1_000_000} MB"); reportAt = bytes + 2_000_000 }
                }
                output.fd.sync()
            } }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            check(bytes == ARCHIVE_BYTES && hash == ARCHIVE_HASH) { "Phonon download integrity check failed; retry" }
        } finally { connection.disconnect() }
    }
    private fun valid(file: File, spec: Spec): Boolean = file.isFile && file.length() == spec.bytes && sha(file) == spec.hash
    internal fun validEntry(name: String, isFile: Boolean, isLink: Boolean, bytes: Long): Boolean {
        val spec = FILES.singleOrNull { it.name == name } ?: return false
        return isFile && !isLink && bytes == spec.bytes
    }
    private fun sha(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if(n < 0) break; md.update(buffer,0,n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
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
