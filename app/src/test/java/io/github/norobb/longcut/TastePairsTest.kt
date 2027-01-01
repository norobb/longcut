package io.github.norobb.longcut

import io.github.norobb.longcut.core.Feat
import io.github.norobb.longcut.ui.welcome.Answer
import io.github.norobb.longcut.ui.welcome.TastePair
import io.github.norobb.longcut.ui.welcome.tasteWeights
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TastePairsTest {
    private val names = mapOf(
        "sea" to Feat.SEA, "water" to Feat.WATER, "green" to Feat.GREEN, "forest" to Feat.FOREST,
        "historic" to Feat.HISTORIC, "view" to Feat.VIEW, "quiet" to Feat.QUIET, "tree_shade" to Feat.TREE_SHADE,
        "lively" to Feat.LIVELY, "remote" to Feat.REMOTE,
    )

    private val sides = Json.parseToJsonElement(File("src/main/assets/photos.json").readText())
        .jsonObject.getValue("pairs").jsonArray.map { it.jsonObject.getValue("left") to it.jsonObject.getValue("right") }

    private fun feats(side: JsonElement) =
        side.jsonObject.getValue("features").jsonArray.map { names.getValue(it.jsonPrimitive.content) }.toSet()

    private val pairs = sides.map { TastePair(feats(it.first), feats(it.second)) }

    @Test fun sevenPairsSeparateTwoOrThreeFeaturesAndShipTheirImages() {
        assertEquals(7, pairs.toSet().size)
        for (p in pairs) assertTrue("$p", (p.left - p.right).size + (p.right - p.left).size in 2..3)
        for (side in sides.flatMap { listOf(it.first, it.second) }) {
            val image = side.jsonObject.getValue("image").jsonPrimitive.content
            assertTrue(image, File("src/main/res/drawable-nodpi/$image.webp").length() in 1..70 * 1024)
        }
    }

    /** Whoever taps by their preference in every matching pair gets the full weight, into the negative too. */
    @Test fun everyTasteIsReachable() {
        for ((name, f) in names) {
            fun answers(like: Boolean) = pairs.associateWith {
                when {
                    (f in it.left) == (f in it.right) -> Answer.EITHER
                    (f in it.left) == like -> Answer.LEFT
                    else -> Answer.RIGHT
                }
            }
            assertEquals(name, 1f, tasteWeights(answers(true))[f])
            assertEquals(name, -1f, tasteWeights(answers(false))[f])
        }
    }

    @Test fun neutralAnswersGiveNeutralWeights() {
        val zero = List(Feat.COUNT) { 0f }
        assertEquals(zero, tasteWeights(pairs.associateWith { Answer.EITHER }))
        assertEquals(zero, tasteWeights(emptyMap()))
    }

    @Test fun orderDoesNotMatter() {
        val answers = pairs.withIndex().associate { (i, p) -> p to Answer.entries[i % 3] }
        val reversed = answers.entries.reversed().associate { it.key to it.value }
        assertEquals(tasteWeights(answers), tasteWeights(reversed))
        assertTrue(tasteWeights(answers).all { it in -1f..1f })
    }
}
