package io.github.norobb.longcut

import io.github.norobb.longcut.core.AppJson
import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Native
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.data.RoadCell
import io.github.norobb.longcut.data.RoadRange
import io.github.norobb.longcut.data.RoadReply
import io.github.norobb.longcut.data.RoadStore
import io.github.norobb.longcut.data.around
import io.github.norobb.longcut.data.overland
import io.github.norobb.longcut.data.widen
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.online
import io.github.norobb.longcut.ui.home.Access
import io.github.norobb.longcut.ui.home.notice
import io.github.norobb.longcut.ui.search.enterTarget
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RoadCellsTest {
    private val from = listOf(0.015, 0.0292)
    private val to = listOf(0.015, 0.0348)

    @Test fun liveMapIsOptInAndSavedChoiceSurvives() {
        fun read(json: String) = AppJson.decodeFromString(Settings.serializer(), json)
        assertFalse(Settings().onlineMap)
        for (on in listOf(true, false)) {
            assertEquals(on, read("""{"onlineMap":$on}""").onlineMap)
            // Written even where it equals the default, so a later change of the default cannot flip it.
            assertTrue("\"onlineMap\":$on" in AppJson.encodeToString(Settings.serializer(), Settings(onlineMap = on)))
        }
        assertEquals(Settings(welcomed = true, satellite = true), read("""{"welcomed":true,"satellite":true}"""))
        assertNull(notice(Access.ASK, null, emptyList(), emptySet(), live = true))
    }

    @Test fun crossesFilesAndIncludesStopsAndLoops() {
        val cells = RoadCell.corridor(listOf(listOf(51.5, -0.003), listOf(51.505, 0.003)))
        assertEquals(4, cells.size)
        assertEquals(setOf("W5_N50.rd5", "E0_N50.rd5"), cells.map { it.file }.toSet())
        val via = listOf(0.1, 0.032)
        assertTrue(RoadCell.containing(via) in RoadCell.corridor(listOf(from, via, to)))
        assertTrue(RoadCell.corridor(listOf(from), radius = 4000.0).size > 2)
        assertEquals(Err.TOO_FAR, assertThrows(CoreError::class.java) { RoadCell.corridor(listOf(from, listOf(45.0, 60.0))) }.err)
        assertThrows(CoreError::class.java) { RoadCell.corridor(listOf(listOf(Double.NaN, 0.0))) }
        assertThrows(CoreError::class.java) { RoadCell.corridor(listOf(emptyList())) }
    }

    @Test fun aKnownWayTakesOnlyTheSectionsBesideIt() {
        val bend = listOf(0.5, 0.0)
        val way = listOf(listOf(0.0, 0.0), bend, listOf(0.5, 0.5))
        val cells = RoadCell.beside(way, 2_000.0)
        assertTrue(way.all { RoadCell.containing(it) in cells })
        assertEquals(cells.distinct().sortedWith(compareBy({ it.y }, { it.x })), cells)
        // The straight line between the ends is not the way.
        assertFalse(RoadCell.containing(listOf(0.25, 0.25)) in cells)
        assertTrue(cells.size < 100)
    }

    @Test fun goesRoundTheWaterAndWidensOnlyWhereTheRoadsBreak() = runBlocking {
        val a = listOf(0.0, 0.0)
        val b = listOf(0.0, 2.0)
        val sea = RoadCell.containing(listOf(0.0, 1.0))
        // A bay across the straight line, open towards the north.
        val way = overland(a, b) { if (it.x == sea.x && it.y <= sea.y + 20) 0 else 50_000 }
        assertEquals(RoadCell.containing(a), way.first())
        assertEquals(RoadCell.containing(b), way.last())
        assertTrue(way.any { it.y > sea.y + 20 })
        way.zipWithNext { p, q -> assertTrue(abs(p.x - q.x) <= 1 && abs(p.y - q.y) <= 1) }
        assertEquals(Err.NO_ROUTE, assertThrows(CoreError::class.java) { runBlocking { overland(a, b) { 0 } } }.err)

        // An island as goal is noticed from its side, long before the mainland is searched through.
        val isle = RoadCell.containing(b)
        var asked = 0
        val none = assertThrows(CoreError::class.java) {
            runBlocking { overland(a, b) { asked++; if (maxOf(abs(it.x - isle.x), abs(it.y - isle.y)) == 2) 0 else 50_000 } }
        }
        assertEquals(Err.NO_ROUTE, none.err)
        assertTrue(asked < 20_000)

        val wide = IntArray(100) { 2 }
        assertFalse(widen(wide, 99, 0))
        assertTrue(widen(wide, 20, 70))
        assertEquals(listOf(2, 5, 5, 2, 5, 2), listOf(4, 5, 35, 36, 55, 86).map { wide[it] })
        while (widen(wide, 20, 70)) Unit
        assertEquals(11, wide[20])
        assertTrue(around(listOf(way), listOf(IntArray(way.size) { 2 })).containsAll(way))
    }

    // Same pair of joined residential links as the web and iOS fixtures.
    private fun fixture(key: RoadRange): RoadReply {
        assertEquals("E0_N0.rd5", key.file)
        assertEquals(if (key.start == 0L) null else "v1", key.version)
        val data = when (key.span) {
            "0-199" -> ByteBuffer.allocate(200).putLong((11L shl 48) + 4328).array()
            "200-4295" -> ByteBuffer.allocate(4096).apply { putInt(4112); repeat(1023) { putInt(4128) } }.array()
            "4296-4311" -> listOf(180, 63, 244, 35, 147, 6, 80, 248, 1, 96, 238, 12, 101, 190, 221, 25).map { it.toByte() }.toByteArray()
            "4312-4327" -> listOf(180, 63, 164, 98, 214, 86, 80, 248, 1, 96, 238, 12, 87, 235, 105, 43).map { it.toByte() }.toByteArray()
            // Both sections in one request.
            "4296-4327" -> fixture(RoadRange(key.file, 4296, 16, "v1")).data + fixture(RoadRange(key.file, 4312, 16, "v1")).data
            else -> error(key.span)
        }
        return RoadReply(data, "v1", "bytes ${key.span}/4328", 206)
    }

    @Test fun sharesIndexesAndAssemblesInOrder() = runBlocking {
        val count = AtomicInteger()
        val store = RoadStore { count.incrementAndGet(); fixture(it) }
        val ids = RoadCell.corridor(listOf(from, to))
        val warm = launch { store.cell(ids.first()) }
        warm.join()
        val packet = store.packet(ids, Profile.SCOOTER, "de")
        assertArrayEquals(packet, store.packet(ids, Profile.SCOOTER, "DE"))
        assertEquals(4, count.get())
        assertArrayEquals(byteArrayOf(0, 68, 69, 3), packet.copyOf(4))
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(4)
        ids.forEach {
            assertEquals(it.x, buf.int)
            assertEquals(it.y, buf.int)
            assertEquals(12, buf.int)
            buf.position(buf.position() + 12)
        }
        assertFalse(buf.hasRemaining())
    }

    @Test fun neighboursTravelInOneRequest() = runBlocking {
        val spans = mutableListOf<String>()
        val store = RoadStore { synchronized(spans) { spans += it.span }; fixture(it) }
        val shares = mutableListOf<Float>()
        val ids = RoadCell.corridor(listOf(from, to))
        val packet = store.packet(ids, Profile.FOOT, "de", progress = { shares += it })
        assertEquals(listOf("0-199", "200-4295", "4296-4327"), spans)
        assertEquals(listOf(1f), shares)
        // Both sections were kept under their own names.
        assertEquals(12, store.cell(ids.last()).size)
        assertArrayEquals(packet, store.packet(ids, Profile.FOOT, "de"))
        assertEquals(3, spans.size)
    }

    @Test fun aRunThatFailsIsReadSectionBySection() = runBlocking {
        var bad = true
        val store = RoadStore { key ->
            fixture(key).let { if (key.span == "4296-4327" && bad) { bad = false; it.copy(version = "v2") } else it }
        }
        val ids = RoadCell.corridor(listOf(from, to))
        assertEquals(4 + ids.size * 24, store.packet(ids, Profile.FOOT, "de").size)
    }

    @Test fun rejectsBadResponsesAndRetries() {
        val faults = listOf<(RoadReply) -> RoadReply>(
            { it.copy(status = 200) }, { it.copy(version = "v2") }, { it.copy(range = "bytes 0-15/4328") },
            { it.copy(data = it.data.copyOf(4)) }, { it.apply { data[2] = 0 } },
        )
        for (fault in faults) {
            var broken = true
            val store = RoadStore { key ->
                val reply = fixture(key)
                if (key.size == 16 && broken) fault(reply).also { broken = false } else reply
            }
            val id = RoadCell.containing(from)
            assertThrows(IOException::class.java) { runBlocking { store.cell(id) } }
            assertEquals(12, runBlocking { store.cell(id) }.size)
        }
    }

    @Test fun enterChoosesExactAddressAndKeepsAmbiguousSuggestionsOpen() {
        fun feature(number: Int) = """{"geometry":{"coordinates":[13.4,52.5]},"properties":{"name":"Shop","street":"Markt","housenumber":"$number","city":"Berlin","countrycode":"DE"}}"""
        val q = "Markt 7 Berlin"
        val remote = online(q, null, "en") { url ->
            assertFalse("lang=" in url)
            """{"features":[${feature(8)},${feature(7)},${feature(7)}]}""".encodeToByteArray()
        }
        assertEquals(2, remote.size)
        val match = enterTarget(q, emptyList(), remote)
        assertEquals("Markt 7", match?.name)
        assertEquals("DE", match?.countryCode)
        assertNull(enterTarget(q, emptyList(), remote.drop(1)))
    }

    @Test fun installedGraphWinsWithEitherSetting() {
        assumeTrue(System.getenv("LONGCUT_LIVE_TEST") == "1")
        val core = Core(File("../web/data"))
        val request = RouteReq(listOf(40.7527, -73.9772), listOf(40.7792, -73.9625), Profile.FOOT, Settings().taste, 1782040000)
        runBlocking {
            val offline = core.route(request)
            assertEquals("new-york", offline.region)
            assertTrue(offline.routes.isNotEmpty())
            assertEquals(offline.routes, core.route(request, online = true).routes)
        }
    }

    @Test fun liveTripsWithNoInstalledRegions() {
        assumeTrue(System.getenv("LONGCUT_LIVE_TEST") == "1")
        val dir = Files.createTempDirectory("longcut").toFile()
        try {
            val core = Core(dir)
            assertEquals(0L, Native.openCells(byteArrayOf(1, 0, 0, 0)))
            fun address(q: String, near: LatLon?): Hit = checkNotNull(enterTarget(q, emptyList(), online(q, near, "en"))) { q }
            val pairs = listOf(
                "Pariser Platz 1 Berlin" to "Alexanderplatz 1 Berlin",
                "89 East 42nd Street New York" to "1000 5th Avenue New York",
                "Rathausmarkt 1 Hamburg" to "Platz der Deutschen Einheit 1 Hamburg",
            )
            for ((start, end) in pairs) runBlocking {
                val begin = System.nanoTime()
                val a = address(start, null)
                val warm = launch(Dispatchers.Default) { core.warm(a.at) }
                val b = address(end, a.at)
                val request = RouteReq(a.at, b.at, Profile.FOOT, Settings().taste, 1782040000)
                val ready = System.nanoTime()
                val first = core.route(request, true, a.countryCode.orEmpty())
                val done = System.nanoTime()
                val again = core.route(request, true, a.countryCode.orEmpty())
                val repeat = System.nanoTime()
                println("$start, ${first.routes.size} routes. Search ${(ready - begin) / 1000000} ms, plan ${(done - ready) / 1000000} ms, repeat ${(repeat - done) / 1000000} ms")
                warm.join()
                assertEquals("corridor", first.region)
                assertTrue(first.routes.isNotEmpty())
                assertEquals(first.routes, again.routes)
                assertTrue(core.regions().isEmpty())
                assertEquals(Err.OUTSIDE_REGION, (runCatching { core.route(request) }.exceptionOrNull() as CoreError).err)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
