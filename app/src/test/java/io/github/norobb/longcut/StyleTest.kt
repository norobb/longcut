package io.github.norobb.longcut

import io.github.norobb.longcut.map.*
import io.github.norobb.longcut.ui.Day
import io.github.norobb.longcut.ui.Night
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class StyleTest {
    private val files = listOf(MapFiles("denia", "/d/map.pmtiles", "/d/relief.pmtiles"), MapFiles("hamburg", "/h/map.pmtiles", null))
    private val styles = listOf(Day, Night).map { Json.parseToJsonElement(mapStyle(mapColors(it), files, "de")).jsonObject }

    @Test fun ebenenSindEindeutigUndHabenEineQuelle() = styles.forEach { s ->
        val sources = s["sources"]!!.jsonObject.keys
        val layers = s["layers"]!!.jsonArray.map { it.jsonObject }
        assertEquals(layers.size, layers.map { it["id"] }.toSet().size)
        assertTrue(layers.filter { "source" in it }.all { it["source"]!!.jsonPrimitive.content in sources })
        assertFalse("relief-hamburg" in sources)
    }

    /** MapLibre looks for several fonts in one layer as one common folder; offline it does not exist. */
    @Test fun schriftenLiegenBei() = styles.forEach { s ->
        s["layers"]!!.jsonArray.mapNotNull { it.jsonObject["layout"]?.jsonObject?.get("text-font")?.jsonArray }.forEach {
            assertEquals(1, it.size)
            assertTrue(File("src/main/assets/fonts/${it[0].jsonPrimitive.content}/0-255.pbf").exists())
        }
    }
}
