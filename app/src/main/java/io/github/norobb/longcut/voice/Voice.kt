package io.github.norobb.longcut.voice

import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Gender { FEMALE, MALE }

enum class VoiceState { IDLE, SPEAKING }

/** Spoken guidance. All calls on the main thread. */
interface Voice {
    val state: StateFlow<VoiceState>

    /** Computes a foreseeable announcement in advance, so that [speak] can use the natural voice. */
    fun prepare(text: String, locale: Locale)

    /** Replaces what is still waiting. With [urgent] the running announcement is cut off too. */
    fun speak(text: String, locale: Locale, urgent: Boolean = false)

    /** Speaks right away, but waits for the natural voice where there is one. */
    fun tryOut(text: String, locale: Locale)

    fun stop()

    /** Lets what is running finish and then releases everything. */
    fun close()
}

internal data class Line(val text: String, val locale: Locale)

/** The system's voice. `done(false)` means: nothing was heard. */
internal interface SystemOutput {
    fun play(line: Line, done: (Boolean) -> Unit)
    fun stop()
    fun close()
}

/** The precomputed voice. */
internal interface NeuralOutput {
    /** Can say this line once it has been computed. */
    fun speaks(line: Line): Boolean = false

    /** `then` always comes, even if nothing could be computed. */
    fun prepare(line: Line, then: () -> Unit = {})

    /** Only what is ready, otherwise `false`. */
    fun play(line: Line, done: () -> Unit): Boolean
    fun stop()
    fun close()
}

/** So long an announcement may be late for the sake of the natural voice. */
private const val PATIENCE_MS = 1_500L

/** Order, fallback and audio focus, without Android. */
internal class Speaker(
    private val system: SystemOutput,
    private val neural: NeuralOutput,
    private val duck: (Boolean) -> Unit,
    private val allowed: () -> Boolean,
    private val released: () -> Unit = {},
    /** Calls back after some milliseconds. */
    private val later: (Long, () -> Unit) -> Unit = { _, _ -> },
) : Voice {
    private val mutable = MutableStateFlow(VoiceState.IDLE)
    override val state = mutable.asStateFlow()
    private var next: Line? = null
    /** Counts the announcements, so that late callbacks of cancelled ones trigger nothing. */
    private var turn = 0
    private var closing = false

    private val busy get() = mutable.value == VoiceState.SPEAKING

    override fun prepare(text: String, locale: Locale) = neural.prepare(Line(text, locale))

    override fun tryOut(text: String, locale: Locale) = neural.prepare(Line(text, locale)) { speak(text, locale, true) }

    override fun speak(text: String, locale: Locale, urgent: Boolean) {
        if (closing || !allowed()) return
        val line = Line(text, locale)
        if (busy && !urgent) {
            next = line
            neural.prepare(line)
            return
        }
        if (busy) silence()
        next = null
        start(line, urgent)
    }

    private fun start(line: Line, urgent: Boolean = false) {
        val mine = ++turn
        mutable.value = VoiceState.SPEAKING
        duck(true)
        val done = { if (mine == turn) finish() }
        if (neural.play(line, done)) return
        if (urgent || !neural.speaks(line)) return bySystem(line, mine, done)
        // One voice for the whole drive: what is not urgent waits a moment for it rather than coming from another mouth.
        var open = true
        val go = {
            if (open && mine == turn) {
                open = false
                if (!neural.play(line, done)) bySystem(line, mine, done)
            }
        }
        neural.prepare(line, go)
        later(PATIENCE_MS, go)
    }

    private fun bySystem(line: Line, mine: Int, done: () -> Unit) {
        system.play(line) { heard ->
            if (mine != turn) return@play
            // Without a system voice, better late than never.
            if (heard) finish() else neural.prepare(line) { if (mine == turn && !neural.play(line, done)) finish() }
        }
    }

    private fun finish() {
        val line = next
        next = null
        // A call may have started during the wait.
        if (line != null && allowed()) return start(line)
        idle()
        if (closing) release()
    }

    private fun idle() {
        turn++
        mutable.value = VoiceState.IDLE
        duck(false)
    }

    private fun silence() {
        turn++
        system.stop()
        neural.stop()
    }

    override fun stop() {
        next = null
        silence()
        idle()
        if (closing) release()
    }

    override fun close() {
        closing = true
        if (!busy) release()
    }

    private fun release() {
        system.close()
        neural.close()
        released()
    }
}
