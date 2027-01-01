package io.github.norobb.longcut

import io.github.norobb.longcut.map.*
import io.github.norobb.longcut.ui.Day
import kotlinx.serialization.json.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MapStyleTest {
    private val regions = listOf(MapFiles("hh", "/a.pmtiles", "/r.pmtiles"), MapFiles("d", "/b.pmtiles", null))
    private fun layers(json: String) = Json.parseToJsonElement(json).jsonObject["layers"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.text(key: String) = get(key)!!.jsonPrimitive.content

    @Test fun liveMapShowsBothEndpointsEvenBeforeSymbolsLoad() {
        val style = layers(mapStyle(mapColors(Day), emptyList(), "en", online = true))
        for (icon in listOf("start", "pin")) {
            val dot = style.single { it.text("id") == "m-dot-$icon" }
            assertEquals("circle", dot.text("type"))
            assertEquals(SRC_PLACES, dot.text("source"))
            assertEquals(icon, dot["filter"]!!.jsonArray.last().jsonPrimitive.content)
        }
    }

    @Test fun offlineStyleNamesNoServer() {
        val json = mapStyle(mapColors(Day), regions, "de")
        assertFalse(json.contains("http"))
        assertFalse(json.contains(ONLINE))
        assertFalse(json.contains("sprite"))
    }

    @Test fun onlineLayersStartHiddenAndLookLikeTheRegions() {
        val json = mapStyle(mapColors(Day), regions, "de", online = true)
        assertTrue(json.contains(ONLINE_TILES))
        val all = layers(json)
        val ids = all.map { it.text("id") }
        assertEquals(ids.size, ids.toSet().size)
        val net = all.filter { it.text("id").endsWith(ONLINE) }
        assertTrue(net.all { it["layout"]!!.jsonObject.text("visibility") == "none" })
        // Every layer from the network has an identically painted counterpart in the region.
        for (l in net) {
            val twin = all.firstOrNull { it.text("id") == l.text("id").removeSuffix(ONLINE) + "@hh" } ?: continue
            // Height fields are named differently per schema; what determines the look is compared.
            fun look(o: JsonObject) = o["paint"]!!.jsonObject.filterKeys { !it.endsWith("-height") && !it.endsWith("-base") }
            assertEquals(l.text("id"), look(twin), look(l))
        }
        assertTrue(net.size > 20)
    }

    @Test fun farOutTheWorldTileFillsInForTheMissingOnes() {
        val json = mapStyle(mapColors(Day), regions, "de", online = true)
        val world = Json.parseToJsonElement(json).jsonObject["sources"]!!.jsonObject["world"]!!.jsonObject
        assertEquals("0", world.text("maxzoom"))
        val ids = layers(json).map { it.text("id") }
        // Coarse sea, then the region's own land over it, then the net, then the region.
        assertEquals(listOf("bg", "world", "earth@hh", "earth@d"), ids.take(4))
        // Relief ends with the region's tiles: not drawn far out, where that edge would show.
        assertTrue(layers(json).filter { it.text("type") == "hillshade" }.all { it.text("minzoom") == "7" })
        assertFalse(mapStyle(mapColors(Day), emptyList(), "de").contains("world"))
    }

    @Test fun regionsWinOverTheNet() {
        val box = doubleArrayOf(53.0, 9.0, 54.0, 11.0)
        assertFalse(needsOnline(doubleArrayOf(53.5, 9.9, 53.6, 10.0), listOf(box)))
        assertTrue(needsOnline(doubleArrayOf(53.9, 9.9, 54.1, 10.0), listOf(box)))
        assertTrue(needsOnline(doubleArrayOf(52.5, 13.3, 52.6, 13.4), listOf(box)))
        assertTrue(touches(doubleArrayOf(53.9, 9.9, 54.1, 10.0), listOf(box)))
        assertFalse(touches(doubleArrayOf(52.5, 13.3, 52.6, 13.4), listOf(box)))
    }

    @Test fun boundsComeFromTheTileHeader() {
        val head = ByteArray(127)
        "PMTiles".toByteArray().copyInto(head)
        head[7] = 3
        ByteBuffer.wrap(head, 102, 16).order(ByteOrder.LITTLE_ENDIAN).putInt(95_500_000).putInt(533_600_000).putInt(104_200_000).putInt(538_000_000)
        val f = File.createTempFile("map", ".pmtiles").apply { writeBytes(head); deleteOnExit() }
        assertArrayEquals(doubleArrayOf(53.36, 9.55, 53.8, 10.42), tileBounds(f.path)!!, 1e-9)
        assertEquals(null, tileBounds("/nicht/da"))
    }
}
