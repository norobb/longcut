package io.github.norobb.longcut.voice

import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Gender { FEMALE, MALE }

enum class VoiceState { IDLE, SPEAKING }

/** Gesprochene Führung. Alle Aufrufe im Main-Thread. */
interface Voice {
    val state: StateFlow<VoiceState>

    /** Rechnet eine absehbare Ansage vor, damit [speak] die natürliche Stimme nehmen kann. */
    fun prepare(text: String, locale: Locale)

    /** Ersetzt, was noch wartet. Mit [urgent] bricht auch die laufende Ansage ab. */
    fun speak(text: String, locale: Locale, urgent: Boolean = false)

    /** Speaks right away, but waits for the natural voice where there is one. */
    fun tryOut(text: String, locale: Locale)

    fun stop()

    /** Lässt Laufendes ausklingen und gibt dann alles frei. */
    fun close()
}

internal data class Line(val text: String, val locale: Locale)

/** Die Stimme des Systems. `done(false)` heißt: Es war nichts zu hören. */
internal interface SystemOutput {
    fun play(line: Line, done: (Boolean) -> Unit)
    fun stop()
    fun close()
}

/** Die vorausberechnete Stimme. */
internal interface NeuralOutput {
    /** Can say this line once it has been computed. */
    fun speaks(line: Line): Boolean = false

    /** `then` kommt immer, auch wenn nichts berechnet werden konnte. */
    fun prepare(line: Line, then: () -> Unit = {})

    /** Nur was fertig ist, sonst `false`. */
    fun play(line: Line, done: () -> Unit): Boolean
    fun stop()
    fun close()
}

/** So long an announcement may be late for the sake of the natural voice. */
private const val PATIENCE_MS = 1_500L

/** Reihenfolge, Rückfall und Audiofokus, ohne Android. */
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
    /** Zählt die Ansagen, damit verspätete Rückmeldungen abgebrochener nichts auslösen. */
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
            // Ohne Systemstimme lieber spät als gar nicht.
            if (heard) finish() else neural.prepare(line) { if (mine == turn && !neural.play(line, done)) finish() }
        }
    }

    private fun finish() {
        val line = next
        next = null
        // Während der Wartezeit kann ein Anruf begonnen haben.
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
