package io.github.norobb.longcut.nav

import io.github.norobb.longcut.core.NavEvent
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Step
import io.github.norobb.longcut.core.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechRulesTest {
    private fun step(turn: Turn = Turn.LEFT, name: String = "Carrer de la Mar", cls: Int = 8, m: Double = 500.0, ref: String? = null) =
        Step(0, m, turn, name, cls, exitRef = ref)

    private fun say(profile: Profile, step: Step = step(), now: Boolean = false, speed: Double? = null) =
        wording(profile, listOf(step), 0, now, speed)

    @Test fun warningsOnlyKeepsLeavingTheWayAndTheArrival() {
        assertTrue(listOf(NavEvent.OffRoute, NavEvent.WeakGps, NavEvent.Arrived).all { it.warns })
        assertFalse(listOf(NavEvent.TurnAhead(0, 2, 10.0), NavEvent.BackOnRoute).any { it.warns })
    }

    @Test fun carNamesStreetsInTownBeforeTheTurnOnly() {
        assertTrue(say(Profile.CAR).onto)
        assertFalse(say(Profile.CAR, now = true).onto)
        assertFalse(say(Profile.CAR, speed = 25.0).onto)
        assertFalse(say(Profile.CAR, step(cls = 9)).onto)
    }

    @Test fun footNamesOnlyWhereTheDirectionIsUnclear() {
        assertFalse(say(Profile.FOOT).onto)
        assertTrue(say(Profile.FOOT, step(Turn.SLIGHT_LEFT)).onto)
        assertFalse(say(Profile.BIKE, step(Turn.SLIGHT_LEFT)).onto)
    }

    @Test fun namelessWaysKeepTheirKind() {
        assertTrue(say(Profile.BIKE, step(name = "", cls = 5)).onto)
    }

    @Test fun motorwayGivesTheExitNumberAndNeverTheName() {
        val steps = listOf(step(cls = 17, m = 0.0), step(Turn.SLIGHT_RIGHT, ref = " 62 ", m = 4000.0))
        assertEquals(Wording(exit = "62"), wording(Profile.CAR, steps, 1, false, 30.0))
        // Without a number the direction remains, the announcement is not dropped.
        val bare = say(Profile.CAR, step(Turn.SLIGHT_RIGHT, cls = 17))
        assertNull(bare.exit)
        assertFalse(bare.onto)
        // Outside the motorway an `exit_ref` does not count.
        assertNull(say(Profile.CAR, step(ref = "3")).exit)
    }

    @Test fun closeTurnsShareOneSentence() {
        fun then(gap: Double, speed: Double? = null, turn: Turn = Turn.RIGHT) =
            wording(Profile.BIKE, listOf(step(m = 100.0), step(turn, m = 100.0 + gap)), 0, true, speed).then?.turn
        assertEquals(Turn.RIGHT, then(35.0))
        assertNull(then(36.0))
        assertEquals(Turn.RIGHT, then(60.0, speed = 8.0))
        assertNull(then(10.0, turn = Turn.ARRIVE))
    }
}
