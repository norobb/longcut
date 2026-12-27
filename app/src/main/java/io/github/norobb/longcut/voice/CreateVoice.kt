package io.github.norobb.longcut.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.Volume

private const val BOOST_MB = 800

/** Natürliche Stimme, wo das Modell geladen ist und rechtzeitig fertig wird, sonst die des Systems. */
fun createVoice(ctx: Context, settings: () -> Settings): Voice {
    val app = ctx.applicationContext
    val audio = app.getSystemService(AudioManager::class.java)
    val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
    val gender = { settings().gender }
    // Both voices play in one session, so that one amplifier can make them louder than full volume.
    val session = audio.generateAudioSessionId()
    val boost = runCatching { LoudnessEnhancer(session).apply { setTargetGain(BOOST_MB) } }.getOrNull()
    val gain = { if (settings().volume == Volume.SOFT) 0.4f else 1f }
    val rate = { settings().pace.rate }
    val main = Handler(Looper.getMainLooper())
    return Speaker(
        system = SystemTts(app, attrs, gender, session, gain, { settings().systemVoice }, rate),
        neural = Supertonic(app.filesDir, attrs, gender, session, gain, rate),
        duck = {
            if (it) {
                runCatching { boost?.enabled = settings().volume == Volume.LOUD }
                audio.requestAudioFocus(focus)
            } else audio.abandonAudioFocusRequest(focus)
        },
        // Während eines Anrufs (auch VoIP) nur, wenn es so gewollt ist.
        allowed = { settings().speakInCalls || audio.mode == AudioManager.MODE_NORMAL },
        released = { boost?.release() },
        later = { ms, then -> main.postDelayed(then, ms) },
    )
}
