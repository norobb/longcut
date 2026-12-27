package io.github.norobb.longcut.live

import io.github.norobb.longcut.core.AppJson
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.map.nearest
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
    val more = list.filter { it.at[0] in s..n && it.at[1] in w..e }.mapNotNull { c ->
        val a = nearest(line, c.at)?.takeIf { it.off <= ON_ROAD_M } ?: return@mapNotNull null
        if (found.any { it.m != null && abs(it.m - a.m) < SAME_M }) return@mapNotNull null
        val end = c.end ?: return@mapNotNull c.copy(m = a.m)
        // Against its direction a section is none; leaving it early there is no average either.
        val b = nearest(line, end)?.takeIf { it.off <= ON_ROAD_M && it.m > a.m } ?: return@mapNotNull null
        c.copy(m = a.m, endM = b.m)
    }
    return (found + more).sortedBy { it.m ?: 0.0 }
}

/**
 * Official camera lists kept on the device, so that they also warn without a network. The whole list of a country is
 * loaded, so nobody learns where one drives.
 */
class CameraList(private val dir: File, private val http: LiveHttp = defaultHttp, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, "cameras-dgt.json")
    private val tried = File(dir, "cameras-dgt.tried")
    @Volatile private var cached: List<Camera>? = null

    val updated: Long? get() = file.lastModified().takeIf { it > 0 }

    @Synchronized fun all(): List<Camera> = cached ?: (runCatching { AppJson.decodeFromString(LIST, file.readText()) }.getOrNull() ?: emptyList()).also { cached = it }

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
