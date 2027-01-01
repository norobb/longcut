package io.github.norobb.longcut

import com.sun.net.httpserver.HttpServer
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.data.GRAPH_FORMAT
import io.github.norobb.longcut.data.Catalog
import io.github.norobb.longcut.data.LoadError
import io.github.norobb.longcut.data.RegionException
import io.github.norobb.longcut.data.RegionInfo
import io.github.norobb.longcut.data.RegionLoader
import io.github.norobb.longcut.data.catalog
import io.github.norobb.longcut.data.download
import io.github.norobb.longcut.data.importRegion
import io.github.norobb.longcut.data.parseCatalog
import io.github.norobb.longcut.data.parseInfo
import io.github.norobb.longcut.data.recoverRegions
import io.github.norobb.longcut.data.removeRegion
import io.github.norobb.longcut.ui.regions.regionRows
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private fun graphFile(size: Int, fill: (Int) -> Byte, format: Int = GRAPH_FORMAT) =
    "LONGCUT".encodeToByteArray() + byteArrayOf(format.toByte()) + ByteArray(size, fill)

class RegionsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val graph = graphFile(300_000, { it.toByte() })
    private val search = byteArrayOf(1, 2, 3)
    /** What lies under `/assets/<Name>`. */
    private val served = mutableMapOf<String, ByteArray>()
    private val ranges = mutableListOf<String?>()
    /** The server delivers this many bytes of the graph file before it aborts. */
    private var cut = Int.MAX_VALUE
    /** Holds back the graph file until the test releases it. */
    private var gate: CountDownLatch? = null
    private val asked = CountDownLatch(1)
    private lateinit var server: HttpServer
    private val pool = Executors.newCachedThreadPool()
    /** As on GitHub: the address in the release redirects to the actual storage. */
    private val url get() = "http://127.0.0.1:${server.address.port}/release/catalog.json"
    private val root by lazy { tmp.newFolder("regions") }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun entry(files: List<Pair<String, ByteArray>>, id: String = "denia", date: String = "2026-12-01", prefix: String = "$id-", format: Int = GRAPH_FORMAT) =
        """{"id":"$id","name":{"en":"Test","de":"Probe"},"country":"ES","bbox":[0,0,1,1],"osm_date":"$date","format":$format,"size":0,
            "files":[${files.joinToString { (n, b) -> """{"name":"$prefix$n","size":${b.size},"sha256":"${sha(b)}"}""" }}]}"""

    private fun publish(graph: ByteArray, date: String = "2026-12-01", served: ByteArray = graph) {
        val files = listOf("graph.bin" to graph, "search.bin" to search)
        this.served["catalog.json"] = """{"format":1,"regions":[${entry(files, date = date)}]}""".encodeToByteArray()
        this.served["denia-graph.bin"] = served
        this.served["denia-search.bin"] = search
    }

    private fun errorOf(f: () -> Unit) = try { f(); null } catch (e: RegionException) { e.error }

    @Before fun start() {
        publish(graph)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/release/") { x ->
            x.responseHeaders.add("Location", "/assets/" + x.requestURI.path.substringAfterLast('/'))
            x.sendResponseHeaders(302, -1)
            x.close()
        }
        server.createContext("/assets/") { x ->
            val name = x.requestURI.path.substringAfterLast('/')
            val body = served[name]
            if (body == null) x.sendResponseHeaders(404, -1) else {
                val range = x.requestHeaders.getFirst("Range")
                val isGraph = name.endsWith("graph.bin")
                if (isGraph) {
                    ranges += range
                    asked.countDown()
                    gate?.await(5, TimeUnit.SECONDS)
                }
                val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                if (range != null) x.responseHeaders.add("Content-Range", "bytes $from-${body.size - 1}/${body.size}")
                x.sendResponseHeaders(if (range != null) 206 else 200, (body.size - from).toLong())
                val n = if (isGraph) minOf(cut, body.size - from) else body.size - from
                runCatching { x.responseBody.write(body, from, n); x.responseBody.close() }
            }
            x.close()
        }
        server.start()
    }

    @After fun stop() {
        server.stop(0)
        pool.shutdownNow()
    }

    @Test fun resumesAfterABreakAndThroughTheRedirect() {
        cut = 100_000
        assertEquals(LoadError.NET, errorOf { download(url, "denia", root) })
        assertFalse(File(root, "denia").exists())
        // Half downloads must never look like a region.
        assertFalse(File(root, ".denia.part/graph.bin").exists())
        assertEquals(100_000L, recoverRegions(root).getValue("denia").done)
        cut = Int.MAX_VALUE
        download(url, "denia", root)
        assertEquals("bytes=100000-", ranges.last())
        assertArrayEquals(graph, File(root, "denia/graph.bin").readBytes())
        assertFalse(File(root, ".denia.part").exists())
    }

    @Test fun damagedUpdateKeepsOldRegion() {
        download(url, "denia", root)
        val newer = graphFile(1000, { 7 })
        publish(newer, "2026-12-24", served = graphFile(1000, { 8 }))
        assertEquals(LoadError.CORRUPT, errorOf { download(url, "denia", root) })
        assertArrayEquals(graph, File(root, "denia/graph.bin").readBytes())
        publish(newer, "2026-12-24")
        download(url, "denia", root)
        assertArrayEquals(newer, File(root, "denia/graph.bin").readBytes())
        removeRegion(root, "denia")
        assertEquals(emptyList<String>(), root.list()!!.toList())
    }

    @Test fun namesEveryFailure() {
        assertEquals(LoadError.SPACE, errorOf { download(url, "denia", root, free = { 1000 }) })
        assertTrue(ranges.isEmpty())
        assertEquals(LoadError.GONE, errorOf { download(url, "hamburg", root) })
        publish(graphFile(10, { 0 }, format = GRAPH_FORMAT + 1))
        assertEquals(LoadError.NEWER, errorOf { download(url, "denia", root) })
        served["catalog.json"] = """{"format":2}""".encodeToByteArray()
        assertEquals(LoadError.NEWER, errorOf { catalog(url) })
        served["catalog.json"] = "<html>".encodeToByteArray()
        assertEquals(LoadError.CORRUPT, errorOf { catalog(url) })
        served.remove("catalog.json")
        assertEquals(emptyList<RegionInfo>(), catalog(url))
        server.stop(0)
        assertEquals(LoadError.NET, errorOf { catalog(url) })
    }

    @Test fun catalogIsStrict() {
        fun read(vararg entries: String) = parseCatalog("""{"format":1,"regions":[${entries.joinToString()}]}""".encodeToByteArray())
        val good = listOf("graph.bin" to graph, "search.bin" to search)
        assertEquals("Probe", read(entry(good)).single().label("de"))
        assertEquals("Test", read(entry(good)).single().label("fr"))
        for (bad in listOf(
            entry(good, prefix = ""),
            entry(good, prefix = "denia-../"),
            entry(good + ("run.sh" to search)),
            entry(listOf("graph.bin" to graph)),
            entry(good, id = "../x"),
        )) assertEquals(bad, LoadError.CORRUPT, errorOf { read(bad) })
        assertEquals(LoadError.CORRUPT, errorOf { read(entry(good), entry(good)) })
        // A newer package with unknown files does not make the list unreadable.
        val newer = read(entry(good + ("cameras.bin" to search), format = GRAPH_FORMAT + 1)).single()
        assertTrue(newer.tooNew && newer.files.isEmpty())
    }

    @Test fun deletingStopsARunningUpdate() {
        download(url, "denia", root)
        publish(graphFile(300_000, { 3 }), "2026-12-24")
        gate = CountDownLatch(1)
        ranges.clear()
        val deleted = CountDownLatch(1)
        val loader = RegionLoader(root, url) {}
        loader.onChange = { deleted.countDown() }
        loader.start("denia")
        while (ranges.isEmpty()) Thread.sleep(5)
        loader.delete("denia")
        gate!!.countDown()
        assertTrue(deleted.await(5, TimeUnit.SECONDS))
        Thread.sleep(200)
        assertEquals(emptyList<String>(), root.list()!!.toList())
        assertEquals(Catalog.IDLE, loader.catalog)
    }

    private fun eventually(what: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!what()) { assertTrue("in time", System.nanoTime() < end); Thread.sleep(5) }
    }

    @Test fun installedRegionsUpdateThemselvesOnceADay() {
        val stamp = File(tmp.root, "checked")
        val loader = RegionLoader(root, url, Dispatchers.Unconfined) {}
        fun date() = parseInfo(File(root, "denia/region.json").readBytes()).osmDate
        // Nothing installed: nothing is asked or loaded.
        publish(graph)
        loader.autoUpdate(stamp) { false }
        Thread.sleep(200)
        assertEquals(Catalog.IDLE, loader.catalog)
        assertEquals(emptyList<String>(), root.list()!!.toList())

        download(url, "denia", root)
        publish(graphFile(300_000, { 3 }), "2026-12-24")
        loader.autoUpdate(stamp) { true }
        Thread.sleep(200)
        assertEquals("2026-12-01", date())

        // Leaving the Wi-Fi halfway stops it without a fault, and the day does not count.
        var held = false
        gate = CountDownLatch(1)
        ranges.clear()
        loader.autoUpdate(stamp) { held }
        eventually { ranges.isNotEmpty() }
        held = true
        gate!!.countDown()
        eventually { loader.loads["denia"]?.running == false }
        Thread.sleep(200)
        assertNull(loader.loads["denia"]!!.error)
        assertEquals("2026-12-01", date())
        assertFalse(stamp.exists())

        loader.autoUpdate(stamp) { false }
        eventually { stamp.exists() }
        assertEquals("2026-12-24", date())
        assertTrue(loader.loads.isEmpty())

        publish(graph, "2026-12-25")
        loader.autoUpdate(stamp) { false }
        Thread.sleep(200)
        assertEquals("2026-12-24", date())
    }

    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b) } }
    }.toByteArray().inputStream()

    @Test fun importsOnlyCleanArchives() {
        val json = entry(listOf("graph.bin" to graph), id = "hamburg", prefix = "").encodeToByteArray()
        assertEquals("hamburg", importRegion(zip("region.json" to json, "graph.bin" to graph, "NOTICE" to byteArrayOf(1)), root))
        assertArrayEquals(graph, File(root, "hamburg/graph.bin").readBytes())
        for (bad in listOf(
            zip("region.json" to json, "graph.bin" to graph, "../evil" to byteArrayOf(1)),
            zip("region.json" to json, "graph.bin" to ByteArray(graph.size)),
            zip("region.json" to json),
            zip("graph.bin" to graph),
            "kein zip".encodeToByteArray().inputStream(),
        )) assertEquals(LoadError.CORRUPT, errorOf { importRegion(bad, root) })
        val newer = entry(listOf("graph.bin" to graph), id = "hamburg", prefix = "", format = GRAPH_FORMAT + 1).encodeToByteArray()
        assertEquals(LoadError.NEWER, errorOf { importRegion(zip("cameras.bin" to search, "region.json" to newer), root) })
        assertEquals(listOf("hamburg"), root.list()!!.toList())
        assertFalse(File(root.parentFile, "evil").exists())
    }

    @Test fun rejectsBadNames() {
        for (bad in listOf("""{"id":"../x"}""", """{"id":"Denia"}""", """{"id":"a","files":[{"name":"../graph.bin","size":1}]}""", "nix"))
            assertEquals(bad, LoadError.CORRUPT, errorOf { parseInfo(bad.encodeToByteArray()) })
        assertEquals("a", parseInfo("""{"id":"a","files":[{"name":"map-2026-12-24.pmtiles","size":1}]}""".encodeToByteArray()).id)
    }

    @Test fun rowsAreOrderedByWhereOneIs() {
        fun offer(id: String, country: String, lat: Double) = RegionInfo(id, bbox = listOf(lat - 0.2, 9.0, lat + 0.2, 10.0), country = country)
        val offers = listOf(offer("amsterdam", "NL", 52.3), offer("denia", "ES", 38.8), offer("hamburg", "DE", 53.5))
        fun ids(at: List<Double>?, country: String) = regionRows(emptyList(), { 0 }, offers, emptyMap(), at, country).map { it.id }
        assertEquals(listOf("hamburg", "amsterdam", "denia"), ids(listOf(53.55, 9.99), ""))
        assertTrue(regionRows(emptyList(), { 0 }, offers, emptyMap(), listOf(53.55, 9.99))[0].here)
        assertEquals(listOf("denia", "amsterdam", "hamburg"), ids(null, "ES"))
        // Neither position nor a known country: by name, and nothing is marked.
        assertEquals(listOf("amsterdam", "denia", "hamburg"), ids(null, "XX"))
        assertTrue(regionRows(emptyList(), { 0 }, offers, emptyMap()).none { it.here })
    }

    @Test fun rowsMarkNewerData() {
        val have = listOf(Meta("denia", "Dénia", bbox = listOf(0.0, 0.0, 0.0, 0.0), osmDate = "2026-12-01"))
        val offers = listOf(RegionInfo("denia", osmDate = "2026-12-24"), RegionInfo("hamburg", mapOf("en" to "Hamburg"), format = GRAPH_FORMAT + 1))
        val rows = regionRows(have, { 5 }, offers, emptyMap())
        assertEquals(listOf("denia", "hamburg"), rows.map { it.id })
        assertTrue(rows[0].installed && rows[0].newer)
        assertTrue(!rows[1].installed && rows[1].needsApp)
        assertNull(rows[1].load)
        // The same map date with other files, e.g. a better search.bin, is newer too; an older offer never is.
        fun newer(date: String, changed: Boolean) =
            regionRows(have, { 5 }, listOf(RegionInfo("denia", osmDate = date)), emptyMap(), changed = { changed })[0].newer
        assertTrue(newer("2026-12-01", true))
        assertTrue(!newer("2026-12-01", false) && !newer("2026-11-01", true))
    }
}
