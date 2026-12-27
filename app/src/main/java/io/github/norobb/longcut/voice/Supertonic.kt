package io.github.norobb.longcut.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File
import java.util.concurrent.Executors

/** Sprachen, die Supertonic 3 von unseren kann; Katalanisch fehlt. */
internal val NEURAL_LANGUAGES = setOf("en", "de", "es", "fr", "it", "pt", "nl", "pl", "tr")

/** F1 und M1: in `voice.bin` kommen erst fünf weibliche, dann fünf männliche Stimmen. */
private fun sid(g: Gender) = if (g == Gender.FEMALE) 0 else 5

private const val STEPS = 5
private const val THREADS = 2
private const val KEEP = 8

internal class Supertonic(
    private val root: File, private val attrs: AudioAttributes, private val gender: () -> Gender,
    private val session: Int, private val gain: () -> Float, private val rate: () -> Float = { 1f },
) : NeuralOutput {
    private data class Key(val line: Line, val gender: Gender, val rate: Float)
    private class Pcm(val samples: FloatArray, val rate: Int)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    /** Nur im Main-Thread. */
    private val cache = object : LinkedHashMap<Key, Pcm>(KEEP, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Key, Pcm>) = size > KEEP
    }
    private val pending = mutableMapOf<Key, MutableList<() -> Unit>>()
    /** Nur im Arbeits-Thread. */
    private var engine: OfflineTts? = null
    private var track: AudioTrack? = null
    private var end: Runnable? = null

    override fun speaks(line: Line) = usable(line)

    private fun usable(line: Line) = line.locale.language in NEURAL_LANGUAGES && VoiceModel.installed(root)

    override fun prepare(line: Line, then: () -> Unit) {
        val key = Key(line, gender(), rate())
        if (worker.isShutdown || !usable(line) || key in cache) return then()
        pending[key]?.let { it += then; return }
        pending[key] = mutableListOf(then)
        worker.execute {
            val pcm = runCatching { synthesize(key) }.onFailure { Log.w("Voice", "Synthese", it) }.getOrNull()
            main.post {
                if (pcm != null) cache[key] = pcm
                pending.remove(key)?.forEach { it() }
            }
        }
    }

    private fun synthesize(key: Key): Pcm? {
        val tts = engine ?: load().also { engine = it }
        val config = GenerationConfig(
            sid = sid(key.gender), numSteps = STEPS, speed = key.rate,
            extra = mapOf("lang" to key.line.locale.language),
        )
        val audio = tts.generateWithConfig(key.line.text, config)
        return if (audio.samples.isEmpty()) null else Pcm(FloatArray((audio.sampleRate * LEAD_MS / 1000).toInt()) + audio.samples, audio.sampleRate)
    }

    private fun load(): OfflineTts {
        // Fehlt eine Datei, beendet sich die native Bibliothek samt App, statt zu werfen.
        check(VoiceModel.installed(root))
        fun at(name: String) = File(VoiceModel.dir(root), name).path
        val model = OfflineTtsSupertonicModelConfig(
            durationPredictor = at("duration_predictor.int8.onnx"),
            textEncoder = at("text_encoder.int8.onnx"),
            vectorEstimator = at("vector_estimator.int8.onnx"),
            vocoder = at("vocoder.int8.onnx"),
            ttsJson = at("tts.json"),
            unicodeIndexer = at("unicode_indexer.bin"),
            voiceStyle = at("voice.bin"),
        )
        return OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(supertonic = model, numThreads = THREADS)))
    }

    override fun play(line: Line, done: () -> Unit): Boolean {
        if (!usable(line)) return false
        val pcm = cache[Key(line, gender(), rate())] ?: return false
        stop()
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setSessionId(session)
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(pcm.rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.samples.size * Float.SIZE_BYTES)
                .build()
                .apply {
                    write(pcm.samples, 0, pcm.samples.size, AudioTrack.WRITE_BLOCKING)
                    setVolume(gain())
                    play()
                }
        }.onFailure { Log.w("Voice", "Wiedergabe", it) }.getOrNull() ?: return false
        track = t
        end = Runnable { stop(); done() }.also { main.postDelayed(it, pcm.samples.size * 1000L / pcm.rate + 100) }
        return true
    }

    override fun stop() {
        end?.let(main::removeCallbacks)
        end = null
        track?.release()
        track = null
    }

    override fun close() {
        stop()
        pending.clear()
        worker.execute {
            engine?.release()
            engine = null
        }
        worker.shutdown()
    }
}
