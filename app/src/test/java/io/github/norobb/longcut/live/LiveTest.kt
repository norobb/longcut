package io.github.norobb.longcut.live

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val NOW = Instant.parse("2026-12-25T18:00:00Z")
private val GERMANY = BBox(47.0, 5.0, 55.0, 15.0)
private val SPAIN = BBox(35.0, -10.0, 44.0, 5.0)
private val DUTCH = BBox(50.0, 3.0, 54.0, 8.0)
private val NEW_YORK = BBox(40.4, -74.3, 40.9, -73.6)

private fun fixture(name: String) = LiveTest::class.java.getResourceAsStream("/io/github/norobb/longcut/live/$name")!!.readBytes()

private fun reply(body: ByteArray, status: Int = 200, headers: Map<String, String> = emptyMap()) =
    HttpReply(status, headers, ByteArrayInputStream(body))

private fun serving(body: ByteArray) = LiveHttp { _, _ -> reply(body) }

private suspend fun LiveSource.events(bbox: BBox) = (fetch(bbox) as FetchResult.Data).events
private suspend fun LiveSource.failure(bbox: BBox) = (fetch(bbox) as FetchResult.Failure).reason

class LiveTest {
    @Test fun autobahnAsksEveryServicePerRoad() = runBlocking {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val source = AutobahnSource({ listOf("A 1", "B27", "A1") }, { url, _ ->
            seen += url
            val service = url.substringAfterLast('/')
            reply(if (service == "closure") """{"closure":[]}""".encodeToByteArray() else fixture("autobahn-$service.json"))
        }, { NOW })
        val events = source.events(GERMANY)
        assertEquals(
            listOf("warning", "roadworks", "closure").map { "https://verkehr.autobahn.de/o/autobahn/A1/services/$it" },
            seen,
        )
        // The roadworks of the sample file only begin in 2027.
        assertTrue(events.none { it.kind == LiveKind.Works })
        val jam = events.single { it.kind == LiveKind.Jam }
        assertEquals(660, jam.delayS)
        assertEquals("A1", jam.road)
        assertTrue(jam.line.size > 1)
    }

    @Test fun nycKeepsOnlyFreshSlowLinks() = runBlocking {
        val body = """[
            {"id":"1","status":"0","speed":"5","travel_time":"100","data_as_of":"2026-12-25T12:50:00.000",
             "link_points":"40.63,-74.14 40.629,-74.141 40.62,-7"},
            {"id":"2","status":"0","speed":"45","travel_time":"100","data_as_of":"2026-12-25T12:50:00.000","link_points":"40.63,-74.14"},
            {"id":"3","status":"-101","speed":"0","travel_time":"0","data_as_of":"2026-12-25T12:50:00.000","link_points":"40.63,-74.14"},
            {"id":"4","status":"0","speed":"5","travel_time":"100","data_as_of":"2026-12-25T12:20:00.000","link_points":"40.63,-74.14"}
        ]""".encodeToByteArray()
        val jam = NycSpeedSource(serving(body)) { NOW }.events(NEW_YORK).single()
        assertEquals("1", jam.id)
        assertEquals(80, jam.delayS)
        assertEquals(2, jam.line.size)
        assertTrue(NycSpeedSource(serving(fixture("nyc-speeds.json"))) { NOW }.events(NEW_YORK).isEmpty())
    }

    @Test fun dgtReadsLinesAndClosures() = runBlocking {
        val events = DgtSource(serving(fixture("dgt-situations.xml"))) { NOW }.events(SPAIN)
        assertEquals(3, events.size)
        assertTrue(events.any { it.closed && it.kind == LiveKind.Closure && it.road != null })
        // „from“ comes after „to“ in the file and must end up in front.
        assertEquals(41.34348, events.first { it.closed }.line.first()[0], 1e-5)
    }

    @Test fun ndwReadsGzipAndSkipsRecordsWithoutCoordinates() = runBlocking {
        val events = NdwSource(serving(fixture("ndw-actueel-beeld.xml.gz"))) { NOW }.events(DUTCH)
        assertTrue(events.any { it.kind == LiveKind.Jam && it.line.size > 2 })
        assertTrue(events.any { it.closed })
        assertEquals(4, events.size)
    }

    @Test fun brokenEmptyHugeAndHostileAnswersFail() = runBlocking {
        val hostile = """<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/hostname">]>
            <a><publicationTime>&x;</publicationTime></a>"""
        for (body in listOf("", "<broken", "<html></html>", hostile)) {
            assertEquals(body, SourceFailure.Invalid, DgtSource(serving(body.encodeToByteArray())).failure(SPAIN))
        }
        val spaces = object : InputStream() { override fun read() = ' '.code }
        val endless = SequenceInputStream("<a>".byteInputStream(), spaces)
        val huge = DgtSource({ _, _ -> HttpReply(200, emptyMap(), endless) })
        assertEquals(SourceFailure.TooLarge, huge.failure(SPAIN))
        assertEquals(SourceFailure.Http, DgtSource({ _, _ -> reply(ByteArray(0), 500) }).failure(SPAIN))
        assertEquals(SourceFailure.Invalid, TomTomSource({ "k" }, serving("[]".encodeToByteArray())).failure(SPAIN))
    }

    @Test fun cachesThreeMinutesThenRevalidates() = runBlocking {
        var time = NOW
        val seen = mutableListOf<Map<String, String>>()
        val source = DgtSource({ _, headers ->
            seen += headers
            if (seen.size == 1) reply(fixture("dgt-situations.xml"), headers = mapOf("etag" to "v1")) else reply(ByteArray(0), 304)
        }, { time })
        val first = source.events(SPAIN)
        time = NOW.plusSeconds(120)
        source.events(SPAIN)
        assertEquals(1, seen.size)
        time = NOW.plusSeconds(200)
        assertEquals(first, source.events(SPAIN))
        assertEquals("v1", seen.last()["If-None-Match"])
    }

    @Test fun tomtomSendsRoundedBoxAndKeyOnlyInHeader() = runBlocking {
        var url = ""
        var header: String? = null
        TomTomSource({ "my-key" }, { u, h ->
            url = u
            header = h["TomTom-Api-Key"]
            reply("""{"incidents":[]}""".encodeToByteArray())
        }).events(BBox(40.01, -74.01, 40.09, -73.91))
        assertEquals("my-key", header)
        assertFalse("my-key" in url)
        assertTrue("bbox=-74.1,40.0,-73.9,40.1" in url)
        assertEquals(SourceFailure.MissingKey, TomTomSource({ "" }).failure(SPAIN))
    }

    @Test fun repositoryMergesDoublesAndKeepsOldEventsOnFailure() = runBlocking {
        fun event(source: String, lat: Double) =
            LiveEvent("$source-$lat", LiveKind.Jam, listOf(listOf(lat, 0.5)), source = source)
        var broken = false
        fun source(name: String, vararg events: LiveEvent) = object : LiveSource {
            override val id = name
            override fun covers(bbox: BBox) = true
            override suspend fun fetch(bbox: BBox) =
                if (broken) FetchResult.Failure(SourceFailure.Network) else FetchResult.Data(events.toList(), NOW)
        }
        val repository = LiveRepository(
            listOf(source("a", event("a", 0.5)), source("b", event("b", 0.5001), event("b", 0.6))),
        )
        val box = BBox(0.0, 0.0, 1.0, 1.0)
        repository.refresh(box)
        assertEquals(listOf("a-0.5", "b-0.6"), repository.state.value.events.map { it.id })
        broken = true
        repository.refresh(box)
        assertEquals(2, repository.state.value.events.size)
        assertEquals(SourceState(NOW, SourceFailure.Network), repository.state.value.sources["a"])
    }
}

class CameraLogicTest {
    @Test fun stagesToneAndSpeed() {
        val logic = CameraAlerts()
        val camera = CameraPoint("c1", 300.0, 50, CameraKind.Fixed, CameraDirection.Both)
        fun at(positionM: Double, speed: Double) = logic.next(listOf(camera), positionM, speed, 0, 0.0)
        assertEquals(AlertStage.Early, at(0.0, 100.0)!!.stage)
        assertFalse(at(0.0, 100.0)!!.playTone)
        val close = at(260.0, 61.0)!!
        assertEquals(AlertStage.Near, close.stage)
        assertTrue(close.speeding)
        assertTrue(close.playTone)
        assertEquals(AlertStage.Passed, at(380.0, 40.0)!!.stage)
        logic.reset()
        assertEquals(null, at(380.0, 40.0))
    }

    @Test fun sectionControlUsesAverageSpeed() {
        val logic = CameraAlerts()
        val section = CameraPoint("s", 100.0, 70, CameraKind.Average, CameraDirection.Forward, endM = 2100.0)
        logic.next(listOf(section), 100.0, 90.0, 70, 0.0)
        val inside = logic.next(listOf(section), 1100.0, 60.0, 70, 50.0)!!
        assertEquals(72.0, inside.averageKmh!!, 0.01)
        assertTrue(inside.speeding)
        assertEquals(1000.0, inside.distanceM, 0.01)
        assertEquals(AlertStage.Passed, logic.next(listOf(section), 2150.0, 60.0, 70, 120.0)!!.stage)
    }

    @Test fun lawIsOffWhereProhibitedOrUnknown() {
        listOf("DE", "CH", "FR", "IT", "XX").forEach { assertFalse(CameraLaw.enabledByDefault(it)) }
        listOf("ES", "GB", "NL", "US").forEach { assertTrue(CameraLaw.enabledByDefault(it)) }
        assertEquals(CameraUse.Unsubstantiated, CameraLaw.forCountry("ZZ").use)
        assertNotNull(CameraLaw.forCountry("de").source)
    }
}
