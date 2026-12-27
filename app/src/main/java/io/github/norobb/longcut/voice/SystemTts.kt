package io.github.norobb.longcut.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import android.speech.tts.Voice
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class VoiceInfo(
    val name: String,
    val locale: Locale,
    val quality: Int,
    val latency: Int,
    val network: Boolean,
    val features: Set<String>,
)

private val WORD = Regex("[a-z]+")

/** Android nennt kein Geschlecht; nur manche Stimmen verraten es im Namen oder in den Merkmalen. */
internal fun genderOf(v: VoiceInfo): Gender? {
    val words = (v.features + v.name).flatMap { WORD.findAll(it.lowercase()).map { m -> m.value }.toList() }
    return when {
        "female" in words -> Gender.FEMALE
        "male" in words -> Gender.MALE
        else -> null
    }
}

/** The voices that speak [locale]'s language on the device itself, best first within their country. */
internal fun offlineVoices(all: Collection<VoiceInfo>, locale: Locale): List<VoiceInfo> = all
    .filter { it.locale.language == locale.language && !it.network && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
    .sortedWith(compareBy<VoiceInfo> { it.locale.country != locale.country }.thenByDescending { it.quality }.thenBy { it.name })

/**
 * Beste installierte Offline-Stimme: Geschlecht vor Land, Land vor Güte. A tinny voice (below normal quality) only where
 * there is no other; [wanted] is the one picked by hand, as long as it is there.
 */
internal fun pickVoice(all: Collection<VoiceInfo>, locale: Locale, gender: Gender, wanted: String? = null): VoiceInfo? = offlineVoices(all, locale).let { mine ->
    mine.firstOrNull { it.name == wanted } ?: mine.minWithOrNull(
        compareBy<VoiceInfo> { it.quality < Voice.QUALITY_NORMAL }.thenBy { when (genderOf(it)) { gender -> 0; null -> 1; else -> 2 } }
            .thenBy { it.locale.country != locale.country }
            .thenByDescending { it.quality }
            .thenBy { it.latency }
            .thenBy { it.name },
    )
}

/** Bluetooth and car loudspeakers wake up late: without this the first syllable is gone. */
internal const val LEAD_MS = 200L

/** Asks the system once which voices speak [locale] offline. Empty without a speech engine. */
suspend fun systemVoices(ctx: Context, locale: Locale): List<String> = suspendCancellableCoroutine { go ->
    var tts: TextToSpeech? = null
    tts = TextToSpeech(ctx.applicationContext) { status ->
        // The engine may answer before the constructor returns.
        Handler(Looper.getMainLooper()).post {
            val all = if (status != TextToSpeech.SUCCESS) emptyList() else runCatching { tts?.voices.orEmpty() }.getOrDefault(emptySet())
                .map { VoiceInfo(it.name, it.locale, it.quality, it.latency, it.isNetworkConnectionRequired, it.features.orEmpty()) }
            tts?.shutdown()
            if (go.isActive) go.resume(offlineVoices(all, locale).map { it.name })
        }
    }
    go.invokeOnCancellation { tts?.shutdown() }
}

internal class SystemTts(
    ctx: Context, attrs: AudioAttributes, private val gender: () -> Gender,
    private val session: Int, private val gain: () -> Float,
    private val wanted: () -> String? = { null }, private val rate: () -> Float = { 1f },
) : SystemOutput {
    private val main = Handler(Looper.getMainLooper())
    private var status: Int? = null
    private var waiting: (() -> Unit)? = null
    private var done: Pair<String, (Boolean) -> Unit>? = null
    private var count = 0
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { s -> main.post { onReady(s, attrs) } }

    private fun onReady(s: Int, attrs: AudioAttributes) {
        status = s
        if (s == TextToSpeech.SUCCESS) {
            tts.setAudioAttributes(attrs)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) = report(id, true)
                @Deprecated("Alt", ReplaceWith("onError(id, code)"))
                override fun onError(id: String) = report(id, false)
                override fun onError(id: String, code: Int) = report(id, false)
            })
        }
        waiting?.invoke()
        waiting = null
    }

    private fun report(id: String, heard: Boolean) {
        main.post { done?.takeIf { it.first == id }?.let { done = null; it.second(heard) } }
    }

    override fun play(line: Line, done: (Boolean) -> Unit) {
        when (status) {
            null -> waiting = { play(line, done) }
            TextToSpeech.SUCCESS -> {
                if (!choose(line.locale)) return done(false)
                val id = (++count).toString()
                this.done = id to done
                val how = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, gain())
                    putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session)
                }
                tts.setSpeechRate(rate())
                tts.playSilentUtterance(LEAD_MS, TextToSpeech.QUEUE_FLUSH, null)
                if (tts.speak(line.text, TextToSpeech.QUEUE_ADD, how, id) != TextToSpeech.SUCCESS) report(id, false)
            }
            else -> done(false)
        }
    }

    private fun choose(locale: Locale): Boolean {
        // Manche Engines werfen hier, solange Sprachdaten fehlen.
        val all = runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
        val info = all.map { VoiceInfo(it.name, it.locale, it.quality, it.latency, it.isNetworkConnectionRequired, it.features.orEmpty()) }
        val best = pickVoice(info, locale, gender(), wanted())
        return when {
            best != null -> tts.setVoice(all.first { it.name == best.name }) == TextToSpeech.SUCCESS
            // Nur Netzstimmen: lieber nichts von hier als eine Verbindung nach außen.
            info.any { it.locale.language == locale.language } -> false
            // Manche Engines nennen keine Stimmen.
            else -> tts.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE
        }
    }

    override fun stop() {
        waiting = null
        done = null
        if (status == TextToSpeech.SUCCESS) tts.stop()
    }

    override fun close() {
        stop()
        tts.shutdown()
    }
}
