package io.github.norobb.longcut.voice

import io.github.norobb.longcut.data.LoadError
import io.github.norobb.longcut.data.RegionException
import io.github.norobb.longcut.data.fetch
import io.github.norobb.longcut.data.sha256
import java.io.File
import java.io.IOException
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * The model of the natural voice: Supertonic 3 (Supertone Inc., OpenRAIL-M), int8 from sherpa-onnx.
 * Download only on tap, and show `assets/licenses/Supertonic-NOTICE.txt` first.
 */
object VoiceModel {
    private const val NAME = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
    private const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$NAME.tar.bz2"
    private const val SHA256 = "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427"

    const val DOWNLOAD_BYTES = 128_774_318L
    const val INSTALLED_BYTES = 145_295_768L

    private val FILES = setOf(
        "duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx", "vocoder.int8.onnx",
        "tts.json", "unicode_indexer.bin", "voice.bin",
    )

    fun dir(root: File) = File(root, "voice/supertonic3")

    fun installed(root: File) = FILES.all { File(dir(root), it).isFile }

    fun delete(root: File) {
        File(root, "voice").deleteRecursively()
    }

    /** `root` is `filesDir`. After an abort the next call resumes. Throws [RegionException]. */
    fun download(root: File, check: () -> Unit = {}, progress: (done: Long, total: Long) -> Unit = { _, _ -> }) =
        download(root, URL, DOWNLOAD_BYTES, SHA256, { root.usableSpace }, check, progress)

    internal fun download(
        root: File,
        url: String,
        size: Long,
        sha: String,
        free: () -> Long,
        check: () -> Unit = {},
        progress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        val target = dir(root)
        val base = target.parentFile!!.apply { mkdirs() }
        val part = File(base, "model.part")
        val tmp = File(base, "model.tmp")
        try {
            if (free() < size - part.length() + INSTALLED_BYTES) throw RegionException(LoadError.SPACE)
            fetch(url, part, size, check) { progress(it, size) }
            if (sha256(part) != sha) {
                part.delete()
                throw RegionException(LoadError.CORRUPT)
            }
            tmp.deleteRecursively()
            tmp.mkdirs()
            unpack(part, tmp, check)
            if (!FILES.all { File(tmp, it).isFile }) throw RegionException(LoadError.CORRUPT)
            target.deleteRecursively()
            if (!tmp.renameTo(target)) throw IOException("rename")
            part.delete()
        } catch (e: IOException) {
            throw RegionException(if (free() < INSTALLED_BYTES) LoadError.SPACE else LoadError.NET)
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** Only the known names, without paths from the archive. */
    private fun unpack(archive: File, into: File, check: () -> Unit) {
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
            generateSequence { tar.nextEntry }.forEach { entry ->
                val name = entry.name.substringAfterLast('/')
                if (!entry.isFile || name !in FILES) return@forEach
                File(into, name).outputStream().use { out ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        check()
                        val n = tar.read(b)
                        if (n < 0) break
                        out.write(b, 0, n)
                    }
                }
            }
        }
    }
}
