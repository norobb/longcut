package io.github.norobb.longcut

import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.ui.home.Access
import io.github.norobb.longcut.ui.home.Notice
import io.github.norobb.longcut.ui.home.access
import io.github.norobb.longcut.ui.home.notice
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStateTest {
    private val denia = listOf(Meta("denia", "Dénia", bbox = listOf(38.50, -0.30, 39.02, 0.26)))
    private fun fix(lat: Double, lon: Double, acc: Double = 10.0) = Fix(listOf(lat, lon), acc, 0)

    @Test fun accessOrder() {
        assertEquals(Access.ASK, access(fine = false, coarse = false, blocked = false, enabled = false, hasFix = true))
        assertEquals(Access.BLOCKED, access(false, false, true, true, false))
        assertEquals(Access.APPROXIMATE, access(false, true, true, true, false))
        assertEquals(Access.OFF, access(true, true, false, false, true))
        assertEquals(Access.SEARCHING, access(true, true, false, true, false))
        assertEquals(Access.FOUND, access(true, true, false, true, true))
    }

    @Test fun onlyTheMostImportantNotice() {
        assertEquals(Notice.NO_REGION, notice(Access.ASK, null, emptyList(), emptySet()))
        assertEquals(Notice.ASK, notice(Access.ASK, null, emptyList(), setOf(Notice.NO_REGION)))
        assertEquals(Notice.OUTSIDE, notice(Access.FOUND, fix(53.55, 9.99), denia, emptySet()))
        assertEquals(Notice.INACCURATE, notice(Access.FOUND, fix(38.84, 0.10, 500.0), denia, emptySet()))
        assertEquals(Notice.LONG_PRESS, notice(Access.FOUND, fix(38.84, 0.10), denia, emptySet()))
        assertEquals(null, notice(Access.FOUND, fix(38.84, 0.10), denia, setOf(Notice.LONG_PRESS)))
        // As long as the regions have not been read, no „keine Region“ and no „außerhalb“.
        assertEquals(null, notice(Access.FOUND, fix(53.55, 9.99), null, emptySet()))
    }
}
