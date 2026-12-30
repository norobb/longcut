package io.github.norobb.longcut.live

import io.github.norobb.longcut.core.AppJson
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.nav.RouteIndex
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.serialization.builtins.ListSerializer
import kotlin.math.abs

/** Closer than this a camera belongs to this carriageway; the opposite one lies further off. */
private const val ON_ROAD_M = 14.0
/** The same camera from two sources: map and list rarely agree to the metre. */
private const val SAME_M = 250.0

/** [found] by the core along the route, plus those of [list] that stand on it and are not among them. */
fun withListed(found: List<Camera>, list: List<Camera>, line: List<LatLon>): List<Camera> {
    if (list.isEmpty() || line.size < 2) return found
    val s = line.minOf { it[0] } - 0.01
    val n = line.maxOf { it[0] } + 0.01
    val w = line.minOf { it[1] } - 0.01
    val e = line.maxOf { it[1] } + 0.01
    val index = RouteIndex(line)
    val more = list.filter { it.at[0] in s..n && it.at[1] in w..e }.mapNotNull { c ->
        val m = index.project(c.at, 0.0, ON_ROAD_M, first = true) ?: return@mapNotNull null
        if (found.any { it.m != null && abs(it.m - m) < SAME_M }) return@mapNotNull null
        val end = c.end ?: return@mapNotNull c.copy(m = m)
        // Against its direction a section is none; leaving it early there is no average either.
        val endM = index.project(end, 0.0, ON_ROAD_M, first = true)?.takeIf { it > m } ?: return@mapNotNull null
        c.copy(m = m, endM = endM)
    }
    return (found + more).sortedBy { it.m ?: 0.0 }
}

/** The same without a route: [found] in the regions, plus those of [list] that are not among them. */
fun withListed(found: List<Camera>, list: List<Camera>) = found + list.filter { c -> found.none { meters(it.at, c.at) < SAME_M } }

/**
 * Official camera lists kept on the device, so that they also warn without a network. The whole list of a country is
 * loaded, so nobody learns where one drives.
 */
class CameraList(private val dir: File, private val http: LiveHttp = defaultHttp, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, "cameras-dgt.json")
    private val tried = File(dir, "cameras-dgt.tried")
    @Volatile private var cached: List<Camera>? = null

    val updated: Long? get() = file.lastModified().takeIf { it > 0 }

    /** Once read, it does not wait for a running [refresh]. */
    fun all(): List<Camera> = cached ?: read()

    @Synchronized private fun read() = cached ?: (runCatching { AppJson.decodeFromString(LIST, file.readText()) }.getOrNull() ?: emptyList()).also { cached = it }

    /** Blocking. Once a week, and after a failure not again before an hour. True if the list is new. */
    @Synchronized fun refresh(): Boolean {
        val now = clock()
        if (now - (updated ?: 0) < WEEK_MS || now - tried.lastModified() < HOUR_MS) return false
        runCatching { tried.writeText(""); tried.setLastModified(now) }
        return try {
            val reply = http.get(URL, emptyMap())
            val list = reply.body.use { if (reply.status == 200) parseRadares(limited(it)) else return false }
            // An empty answer is a fault over there, not a country without cameras.
            if (list.isEmpty()) return false
            val tmp = File(file.path + ".tmp")
            tmp.writeText(AppJson.encodeToString(LIST, list))
            if (!tmp.renameTo(file)) return false
            file.setLastModified(now)
            cached = list
            true
        } catch (_: IOException) { false } catch (_: org.xml.sax.SAXException) { false }
    }

    @Synchronized fun clear() { file.delete(); tried.delete(); cached = emptyList() }

    private fun limited(input: InputStream) = object : java.io.FilterInputStream(input) {
        var left = 12L shl 20
        private fun took(n: Int) = n.also { if (it > 0) { left -= it; if (left < 0) throw IOException("too large") } }
        override fun read() = super.read().also { if (it >= 0) took(1) }
        override fun read(b: ByteArray, off: Int, len: Int) = took(super.read(b, off, len))
    }

    private companion object {
        const val URL = "https://nap.dgt.es/datex2/dgt/PredefinedLocationsPublication/radares/content.xml"
        const val HOUR_MS = 3_600_000L
        const val WEEK_MS = 7 * 24 * HOUR_MS
        val LIST = ListSerializer(Camera.serializer())
    }
}
