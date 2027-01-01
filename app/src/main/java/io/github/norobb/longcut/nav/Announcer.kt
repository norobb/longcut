package io.github.norobb.longcut.nav

import android.content.Context
import android.media.AudioAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.voice.closed
import io.github.norobb.longcut.voice.createVoice

/** Speech and vibration of the guidance. All calls on the main thread. */
class Announcer(ctx: Context, settings: () -> Settings) {
    private val vibrator = ctx.getSystemService(Vibrator::class.java)
    private val locale = ctx.resources.configuration.locales[0]
    private val voice = createVoice(ctx, settings)

    fun say(text: String, urgent: Boolean = false) = voice.speak(closed(text), locale, urgent)

    /** Computes the next announcement ahead, so that the natural voice is ready in time. */
    fun prepare(text: String) = voice.prepare(closed(text), locale)

    /** Muting works at once. */
    fun hush() = voice.stop()

    fun buzz(b: Buzz) {
        @Suppress("DEPRECATION") // The replacement needs API 33; the usage type also allows vibrating in the background.
        vibrator.vibrate(
            VibrationEffect.createWaveform(b.ms, -1),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_REQUEST).build(),
        )
    }

    /** The last announcement („Du bist da“) may still finish playing. */
    fun close() = voice.close()
}
