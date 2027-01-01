package io.github.norobb.longcut

import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.ui.search.matchFavourites
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.data.Units
import io.github.norobb.longcut.map.IMAGERY
import io.github.norobb.longcut.map.centroid
import io.github.norobb.longcut.map.imageryCredits
import io.github.norobb.longcut.map.inside
import io.github.norobb.longcut.map.remainingVias
import io.github.norobb.longcut.ui.search.matchSpots
import io.github.norobb.longcut.ui.smallImperial
import io.github.norobb.longcut.ui.space.walkingYears
import io.github.norobb.longcut.ui.welcome.roundRobin
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtrasTest {
    @Test fun chosenUnitsBeatTheLanguage() {
        assertNull(smallImperial(Locale.US, Units.METRIC))
        assertEquals(0.3048 to true, smallImperial(Locale.GERMANY, Units.MILES_FEET))
        assertEquals(0.9144 to false, smallImperial(Locale.US, Units.MILES_YARDS))
        assertEquals(0.3048 to true, smallImperial(Locale.US, Units.AUTO))
        assertNull(smallImperial(Locale.GERMANY, Units.AUTO))
    }

    @Test fun savedPlacesByNameOrWord() {
        val names = mapOf(Spot.HOME to "Zuhause zuhause daheim heim", Spot.SCHOOL to "Schule oder Uni schule uni")
        assertEquals(listOf(Spot.HOME), matchSpots(" Zuh", names))
        assertEquals(listOf(Spot.HOME), matchSpots("heim", names))
        assertEquals(listOf(Spot.SCHOOL), matchSpots("uni", names))
        assertTrue(matchSpots("zu", names).isEmpty())
        assertTrue(matchSpots("Hauptstraße", names).isEmpty())
    }

    @Test fun theTappedBuilding() {
        // An L: the mean of the corners would be off it, the centroid counts the area.
        val square = listOf(listOf(38.0, 0.0), listOf(38.0, 0.001), listOf(38.001, 0.001), listOf(38.001, 0.0), listOf(38.0, 0.0))
        val c = centroid(square)
        assertEquals(38.0005, c[0], 1e-7)
        assertEquals(0.0005, c[1], 1e-7)
        assertTrue(inside(square, c))
        assertFalse(inside(square, listOf(38.002, 0.0005)))
        assertEquals(listOf(1.0, 2.0), centroid(listOf(listOf(1.0, 2.0))))
    }

    @Test fun passedStopsAreNotVisitedAgain() {
        // Out to the east and back: the first destination is on the way out, the second at the turning point.
        val line = (0..10).map { listOf(38.0, it * 0.001) } + (9 downTo 0).map { listOf(38.0001, it * 0.001) }
        val vias = listOf(listOf(38.0, 0.003), listOf(38.0, 0.010), listOf(38.0001, 0.002))
        assertEquals(vias, remainingVias(line, vias, 0.0))
        assertEquals(vias.drop(1), remainingVias(line, vias, 400.0))
        assertEquals(vias.drop(2), remainingVias(line, vias, 1000.0))
        assertTrue(remainingVias(line, vias, 1e6).isEmpty())
    }

    @Test fun everyKindGetsATurn() {
        assertEquals(listOf(1, 4, 6, 2, 5), roundRobin(listOf(listOf(1, 2, 3), listOf(4, 5), listOf(6)), 5))
        assertTrue(roundRobin(emptyList<List<Int>>(), 5).isEmpty())
    }

    @Test fun picturesAreCreditedWhereTheyLie() {
        val denia = imageryCredits(doubleArrayOf(38.83, 0.09, 38.85, 0.11), 15.0)
        assertTrue(denia.any { "PNOA" in it })
        assertFalse("unter dem Luftbild verdeckt", denia.any { "EOX" in it })
        assertFalse(denia.any { "Geoportal" in it })
        assertEquals(listOf(IMAGERY.first().credit), imageryCredits(doubleArrayOf(38.83, 0.09, 38.85, 0.11), 3.0))
        assertTrue(imageryCredits(doubleArrayOf(53.54, 9.98, 53.56, 10.0), 15.0).any { "Hamburg" in it })
    }

    @Test fun theMoonIsAlmostNineYearsAway() = assertEquals(8.77, walkingYears(384_400.0), 0.01)

    @Test fun favouritesAreFoundByAnyPartOfTheirName() {
        val all = listOf(Hit("Oma Ilse", kind = "point", at = listOf(0.0, 0.0)), Hit("Tennis", kind = "point", at = listOf(1.0, 1.0)))
        assertEquals(listOf("Oma Ilse"), matchFavourites(" ils", all).map { it.name })
        assertEquals(listOf("Tennis"), matchFavourites("NN", all).map { it.name })
        assertEquals(emptyList<Hit>(), matchFavourites("o", all))
    }
}
