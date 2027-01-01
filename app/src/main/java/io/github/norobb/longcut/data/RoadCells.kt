package io.github.norobb.longcut.data

import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.map.meters
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A 1/32-degree section in BRouter's indexed RD5 files. */
internal data class RoadCell(val x: Int, val y: Int) {
    val file: String get() {
        val lon = x / 160 * 5 - 180
        val lat = y / 160 * 5 - 90
        return "${if (lon < 0) "W" else "E"}${abs(lon)}_${if (lat < 0) "S" else "N"}${abs(lat)}.rd5"
    }
    val degree get() = x / 32 % 5 * 5 + y / 32 % 5
    val index get() = y % 32 * 32 + x % 32
    val center: LatLon get() = listOf((y + 0.5) / 32 - 90, (x + 0.5) / 32 - 180)

    companion object {
        fun containing(at: LatLon): RoadCell {
            if (at.size != 2 || at[0] !in -85.0..85.0 || at[1] !in -180.0..180.0) throw CoreError(Err.BAD_REQUEST)
            return RoadCell(((at[1] + 180) * 32).toInt().coerceAtMost(11519), ((at[0] + 90) * 32).toInt())
        }

        /** Sample each leg, keeping only cells within the detour margin. */
        fun corridor(points: List<LatLon>, radius: Double? = null, wide: Boolean = false, profile: Profile = Profile.FOOT): List<RoadCell> {
            if (points.size !in 1..12 || radius?.isFinite() == false) throw CoreError(Err.BAD_REQUEST)
            points.forEach { containing(it) }
            val cells = mutableSetOf<RoadCell>()
            var a = points.first()
            for (b in points.drop(1).ifEmpty { points }) {
                val height = 111195.0 / 32
                val width = height * cos(Math.toRadians((a[0] + b[0]) / 2))
                val padding = if (radius != null) {
                    minOf(sqrt(18 * width * height), maxOf(900.0, radius) * if (wide) 1.5 else 1.0)
                } else {
                    val length = meters(a, b)
                    // By bike and car quicker roads and prettier ways lie well off the straight line: in a narrow strip
                    // the fastest drive was often half again as long. Long trips get less, or the roads outgrow a phone.
                    val far = when (profile) {
                        Profile.FOOT -> (length * 0.19).coerceIn(550.0, 1400.0)
                        Profile.CAR -> (length * 0.4).coerceIn(2500.0, 9000.0)
                        else -> (length * 0.3).coerceIn(1500.0, 6000.0)
                    }
                    val near = minOf(far, maxOf(1400.0, 1.2e9 / length))
                    // The retry widens with the length, but not past what a phone holds.
                    if (wide) minOf(12_000.0, maxOf(near * if (profile == Profile.FOOT) 3 else 2, length * 0.1)) else near
                }
                val dx = (b[1] - a[1]) * 32
                val dy = (b[0] - a[0]) * 32
                val steps = maxOf(1, ceil(maxOf(abs(dx), abs(dy)) * 4).toInt())
                if (steps > 4000) throw CoreError(Err.TOO_FAR)
                for (i in 0..steps) {
                    val cx = (a[1] + 180) * 32 + dx * i / steps
                    val cy = (a[0] + 90) * 32 + dy * i / steps
                    for (x in maxOf(0, (cx - padding / width).toInt())..minOf(11519, (cx + padding / width).toInt())) {
                        for (y in (cy - padding / height).toInt()..(cy + padding / height).toInt()) {
                            val mx = maxOf(0.0, abs(x + 0.5 - cx) - 0.5) * width
                            val my = maxOf(0.0, abs(y + 0.5 - cy) - 0.5) * height
                            if (mx * mx + my * my <= padding * padding) cells += RoadCell(x, y)
                            if (cells.size > 3000) throw CoreError(Err.TOO_FAR)
                        }
                    }
                }
                a = b
            }
            return cells.sortedWith(compareBy({ it.y }, { it.x }))
        }

        /** The sections a known way runs through, with [radius] metres to each side. */
        fun beside(line: List<LatLon>, radius: Double): List<RoadCell> =
            line.zipWithNext().flatMapTo(HashSet()) { (a, b) -> corridor(listOf(a, b), radius) }.sortedWith(compareBy({ it.y }, { it.x }))
    }
}

/**
 * A rough way over land from [a] to [b], for trips a straight strip cannot hold. RD5's directories
 * tell how many bytes of roads each section has, none is water; more of them make better country.
 */
internal suspend fun overland(
    a: LatLon, b: LatLon, progress: (Float) -> Unit = {}, size: suspend (RoadCell) -> Int,
): List<RoadCell> {
    val start = RoadCell.containing(a)
    val goal = RoadCell.containing(b)
    val best = hashMapOf(start to 0.0)
    val came = HashMap<RoadCell, RoadCell>()
    val sizes = HashMap<RoadCell, Int>()
    val open = PriorityQueue<Pair<Double, RoadCell>>(compareBy { it.first })
    open.add(0.0 to start)
    var seen = 0
    // How near the goal the search has come, for the progress bar.
    val length = meters(start.center, goal.center)
    var nearest = length
    suspend fun roads(m: RoadCell) = sizes[m] ?: size(m).also { sizes[m] = it }
    // The goal's side is searched towards the start too, only to notice an island: it runs out long before a continent does.
    val back = PriorityQueue<Pair<Double, RoadCell>>(compareBy { it.first }).apply { add(0.0 to goal) }
    val reached = hashSetOf(goal)
    var joined = false
    while (true) {
        val c = (open.poll() ?: throw CoreError(Err.NO_ROUTE)).second
        if (c == goal) break
        val left = meters(c.center, goal.center)
        if (left < nearest - length / 100) {
            nearest = left
            progress((1 - left / length).toFloat())
        }
        if (++seen > 400_000) throw CoreError(Err.TOO_FAR)
        currentCoroutineContext().ensureActive()
        for (dx in -1..1) for (dy in -1..1) {
            val m = RoadCell(c.x + dx, c.y + dy)
            if (m == c || m.x !in 0..11519 || m.y !in 0..5759) continue
            val n = roads(m)
            if (n == 0 && m != goal) continue
            val cost = best.getValue(c) + meters(c.center, m.center) * (1 + 3 * maxOf(0.0, 1 - n / 20_000.0))
            if (cost < (best[m] ?: Double.MAX_VALUE)) {
                best[m] = cost
                came[m] = c
                open.add(cost + meters(m.center, goal.center) to m)
            }
        }
        if (joined) continue
        val d = (back.poll() ?: throw CoreError(Err.NO_ROUTE)).second
        for (dx in -1..1) for (dy in -1..1) {
            val m = RoadCell(d.x + dx, d.y + dy)
            if (m.x !in 0..11519 || m.y !in 0..5759) continue
            if (m in best) joined = true
            else if (m !in reached && roads(m) > 0) {
                reached += m
                back.add(meters(m.center, start.center) to m)
            }
        }
    }
    return generateSequence(goal) { came[it] }.toList().asReversed()
}

/** The sections around the legs of a rough way, `wide[leg][i]` of them to each side of its i-th one. */
internal fun around(legs: List<List<RoadCell>>, wide: List<IntArray>): List<RoadCell> {
    val cells = HashSet<RoadCell>()
    legs.forEachIndexed { leg, way ->
        way.forEachIndexed { i, c ->
            val r = wide[leg][i]
            for (x in maxOf(0, c.x - r)..minOf(11519, c.x + r)) for (y in c.y - r..c.y + r) cells += RoadCell(x, y)
            if (cells.size > 8000) throw CoreError(Err.TOO_FAR)
        }
    }
    return cells.sortedWith(compareBy({ it.y }, { it.x }))
}

/**
 * Widens a leg where the core found it broken: [from] is the last section reached from its start,
 * [to] the first one that reaches its end. False: not broken, or wide enough already.
 */
internal fun widen(wide: IntArray, from: Int, to: Int): Boolean {
    if (from == wide.lastIndex && to == 0) return false
    var more = false
    for (i in ((from - 15..from + 15) + (to - 15..to + 15)).toSet()) {
        if (i !in wide.indices || wide[i] >= 11) continue
        wide[i] += 3
        more = true
    }
    return more
}

internal data class RoadRange(val file: String, val start: Long, val size: Int, val version: String?) {
    val span get() = "$start-${start + size - 1}"
}

internal data class RoadReply(val data: ByteArray, val version: String, val range: String, val status: Int)

/** Cuts sorted ranges into runs that one request can fetch: neighbours in a file, half a megabyte at most. */
private fun runs(keys: List<RoadRange>): List<List<RoadRange>> {
    val out = mutableListOf<MutableList<RoadRange>>()
    for (key in keys) {
        val run = out.lastOrNull()
        val last = run?.last()
        if (last != null && key.file == last.file && key.version == last.version &&
            key.start - last.start - last.size in 0..4096 && key.start + key.size - run.first().start <= 524_288
        ) run += key else out += mutableListOf(key)
    }
    return out
}

private fun fetchRange(key: RoadRange): RoadReply {
    val c = connect("https://brouter.de/brouter/segments4/" + key.file)
    try {
        c.instanceFollowRedirects = false
        c.readTimeout = 8_000
        c.setRequestProperty("User-Agent", AGENT)
        c.setRequestProperty("Range", "bytes=${key.span}")
        key.version?.let { c.setRequestProperty("If-Match", it) }
        val status = c.responseCode
        val bytes = if (status == 206) c.inputStream.use { it.readAtMost(key.size) } else byteArrayOf()
        return RoadReply(bytes, c.getHeaderField("ETag").orEmpty(), c.getHeaderField("Content-Range").orEmpty(), status)
    } finally {
        c.disconnect()
    }
}

private fun verify(valid: Boolean) { if (!valid) throw IOException("Invalid RD5 range") }

/** A bounded, memory-only cache. The start preview and the route can await the same request. */
internal class RoadStore(private val fetch: (RoadRange) -> RoadReply = ::fetchRange) {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(6)
    private data class Entry(val task: Deferred<RoadReply>, val created: Long)
    private val cache = linkedMapOf<RoadRange, Entry>()
    private var bytes = 0

    @Synchronized private fun remove(key: RoadRange) {
        if (cache.remove(key) != null) bytes -= key.size
    }

    private fun get(key: RoadRange): RoadReply {
        val reply = fetch(key)
        if (key.start == 0L && reply.status == 404) return reply // Open water.
        verify(reply.status == 206 && reply.data.size == key.size && reply.range.startsWith("bytes ${key.span}/"))
        verify(reply.version.isNotBlank() && (key.version == null || reply.version == key.version))
        return reply
    }

    private fun request(key: RoadRange) = request(listOf(key)).first()

    /** The answer for each range, kept or on its way. What is missing and lies together travels in one request. */
    @Synchronized private fun request(keys: List<RoadRange>): List<Deferred<RoadReply>> {
        val now = System.nanoTime()
        val tasks = HashMap<RoadRange, Deferred<RoadReply>>()
        for (key in keys) cache[key]?.let { if (now - it.created < 3_600_000_000_000L) tasks[key] = it.task }
        for (run in runs(keys.filter { it !in tasks })) {
            val whole = run.first().let { it.copy(size = (run.last().start + run.last().size - it.start).toInt()) }
            val reply = io.async { slots.withPermit { get(whole) } }
            for (key in run) {
                remove(key)
                while (cache.size >= 6000 || bytes + key.size > 32_000_000) remove(cache.keys.first())
                val from = (key.start - whole.start).toInt()
                val task = if (key == whole) reply else io.async { reply.await().let { it.copy(data = it.data.copyOfRange(from, from + key.size)) } }
                cache[key] = Entry(task, now)
                bytes += key.size
                tasks[key] = task
                task.invokeOnCompletion { error ->
                    if (error != null) synchronized(this) {
                        // A daily update invalidates the offset tables. Start the retry with a new header.
                        if (cache[key]?.task === task) {
                            remove(key)
                            remove(RoadRange(key.file, 0, 200, null))
                        }
                    }
                }
            }
        }
        return keys.map { tasks.getValue(it) }
    }

    /** Where the roads of a section lie; null: there are none. */
    private suspend fun locate(id: RoadCell): RoadRange? {
        currentCoroutineContext().ensureActive()
        val header = request(RoadRange(id.file, 0, 200, null)).await()
        if (header.status == 404) return null
        val head = ByteBuffer.wrap(header.data)
        verify(head.getShort(0).toInt() == 11)
        fun degreeEnd(i: Int) = if (i < 0) 200L else head.getLong(8 * i) and 0xffffffffffffL
        val base = degreeEnd(id.degree - 1)
        val end = degreeEnd(id.degree)
        if (base == end) return null
        verify(base >= 200 && end >= base + 4096)
        val block = ByteBuffer.wrap(request(RoadRange(id.file, base, 4096, header.version)).await().data)
        fun cellEnd(i: Int) = if (i < 0) 4096L else block.getInt(i * 4).toLong() and 0xffffffffL
        val offset = cellEnd(id.index - 1)
        val limit = cellEnd(id.index)
        verify(cellEnd(1023) == end - base && offset >= 4096 && limit in offset..(end - base))
        if (offset == limit) return null
        verify(limit - offset in 5..2_097_152)
        return RoadRange(id.file, base + offset, (limit - offset).toInt(), header.version)
    }

    /** Ask for the directories around a section before the search gets there: one after another is slow. */
    private fun ahead(id: RoadCell) {
        for (dx in -32..32 step 32) for (dy in -32..32 step 32) {
            val next = RoadCell(id.x + dx, id.y + dy)
            if (next.x in 0..11519 && next.y in 0..5759) io.launch {
                try { locate(next) } catch (_: IOException) { } // The search asks again if it needs it.
            }
        }
    }

    suspend fun guide(a: LatLon, b: LatLon, progress: (Float) -> Unit = {}): List<RoadCell> {
        val asked = HashSet<Int>()
        return overland(a, b, progress) { id ->
            if (asked.add(id.x / 32 * 1000 + id.y / 32)) ahead(id)
            twice { locate(id) }?.size ?: 0
        }
    }

    suspend fun cell(id: RoadCell): ByteArray {
        val key = locate(id) ?: return byteArrayOf()
        return checked(key, request(key).await().data)
    }

    /** A long trip needs hundreds of reads: one dropped connection must not end it. */
    private inline fun <T> twice(read: () -> T): T = try { read() } catch (_: IOException) { read() }

    @Synchronized private fun forget(run: List<RoadRange>) {
        run.forEach(::remove)
        remove(RoadRange(run.first().file, 0, 200, null))
    }

    private fun checked(key: RoadRange, data: ByteArray): ByteArray {
        val size = data.size - 4
        val crc = CRC32().apply { update(data, 0, size) }.value.toInt().inv() xor 2
        if (crc != ByteBuffer.wrap(data).getInt(size)) {
            remove(key)
            throw IOException("Invalid RD5 checksum")
        }
        return data.copyOf(size)
    }

    /**
     * [far] sections keep only their bigger roads. [have] spares a repeated plan the sections it has read.
     * [progress] goes from 0 to 1 while the missing ones arrive. Gates and parks close for whoever walks or rides there:
     * around [hoursNear], or around all sections if they are few, their hours come along.
     */
    suspend fun packet(
        ids: List<RoadCell>, profile: Profile, country: String,
        have: MutableMap<RoadCell, ByteArray> = HashMap(), progress: (Float) -> Unit = {}, hoursNear: List<RoadCell> = emptyList(),
        far: (RoadCell) -> Boolean = { false },
    ): ByteArray = coroutineScope {
        val mode = when (profile) { Profile.FOOT -> 0; Profile.BIKE -> 1; Profile.CAR -> 2; Profile.SCOOTER -> 3 }
        val iso = country.uppercase().takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } } ?: "--"
        val workers = Semaphore(6)
        val found = ids.filter { it !in have }.map { id -> async { workers.withPermit { id to twice { locate(id) } } } }.awaitAll()
        // Known before anything big is loaded. Each range carries a checksum of four bytes.
        val estimate = 4L + ids.sumOf { 12L + (have[it]?.size ?: 0) } + found.sumOf { (_, key) -> if (key == null) 0L else key.size - 4L }
        if (estimate > 96_000_000) throw CoreError(Err.TOO_FAR)
        val wanted = HashMap<RoadRange, RoadCell>()
        for ((id, key) in found) if (key == null) have[id] = byteArrayOf() else wanted[key] = id
        val done = AtomicInteger()
        runs(wanted.keys.sortedWith(compareBy({ it.file }, { it.start }))).map { run ->
            async {
                workers.withPermit {
                    val loaded = try {
                        run.zip(request(run)).map { (key, task) -> wanted.getValue(key) to checked(key, task.await().data) }
                    } catch (_: IOException) {
                        // One by one, with fresh offsets: a dropped connection or the daily update.
                        forget(run)
                        run.map { wanted.getValue(it).let { id -> id to cell(id) } }
                    }
                    synchronized(wanted) { have.putAll(loaded) }
                    progress(done.addAndGet(run.size).toFloat() / wanted.size)
                }
            }
        }.awaitAll()
        val total = 4 + ids.sumOf { 12 + have.getValue(it).size }
        // In the same array from the start: adding them later would hold all the roads twice.
        val hours = if (profile == Profile.CAR || hoursNear.isEmpty()) byteArrayOf() else hoursSection(ids, hoursNear)
        val packet = ByteBuffer.allocate(total + hours.size).order(ByteOrder.LITTLE_ENDIAN)
        packet.put(0).put(iso.encodeToByteArray()).put(mode.toByte())
        // The top bit of x marks a far section for the core.
        ids.forEach { id ->
            val data = have.getValue(id)
            packet.putInt(if (far(id)) id.x or Int.MIN_VALUE else id.x).putInt(id.y).putInt(data.size).put(data)
        }
        packet.put(hours).array()
    }
}
