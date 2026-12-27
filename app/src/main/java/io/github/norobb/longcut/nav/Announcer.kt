package io.github.norobb.longcut.nav

import android.content.Context
import android.media.AudioAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.voice.closed
import io.github.norobb.longcut.voice.createVoice

/** Sprache und Vibration der Führung. Alle Aufrufe im Main-Thread. */
class Announcer(ctx: Context, settings: () -> Settings) {
    private val vibrator = ctx.getSystemService(Vibrator::class.java)
    private val locale = ctx.resources.configuration.locales[0]
    private val voice = createVoice(ctx, settings)

    fun say(text: String, urgent: Boolean = false) = voice.speak(closed(text), locale, urgent)

    /** Rechnet die nächste Ansage vor, damit die natürliche Stimme rechtzeitig fertig ist. */
    fun prepare(text: String) = voice.prepare(closed(text), locale)

    /** Stumm schalten wirkt sofort. */
    fun hush() = voice.stop()

    fun buzz(b: Buzz) {
        @Suppress("DEPRECATION") // Der Ersatz braucht API 33; die Nutzungsart lässt auch im Hintergrund vibrieren.
        vibrator.vibrate(
            VibrationEffect.createWaveform(b.ms, -1),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_REQUEST).build(),
        )
    }

    /** Die letzte Ansage („Du bist da“) darf noch zu Ende klingen. */
    fun close() = voice.close()
}
