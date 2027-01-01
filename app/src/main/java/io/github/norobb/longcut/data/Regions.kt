package io.github.norobb.longcut.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.norobb.longcut.core.AppJson
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.map.MapFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Lives under `filesDir/regions/<id>/`. */
fun regionRoot(ctx: Context) = File(ctx.filesDir, "regions").apply { mkdirs() }

/** Map files carry their date in the name, because MapLibre does not re-read a file swapped at the same path. */
fun mapFiles(ctx: Context, metas: List<Meta>): List<MapFiles> = metas.mapNotNull { m ->
    val files = File(regionRoot(ctx), m.id).listFiles().orEmpty().sortedByDescending { it.name }
    fun find(prefix: String) = files.firstOrNull { it.name.startsWith(prefix) && it.extension == "pmtiles" }?.path
    find("map-")?.let { MapFiles(m.id, it, find("relief-")) }
}

@Serializable
data class RegionFile(val name: String, val size: Long, val sha256: String = "")

/** Here and only here is where regions come from. Format: docs/CATALOG.md. */
const val CATALOG_URL = "https://github.com/norobb/longcut/releases/download/regions/catalog.json"

/** Version of graph.bin that the bundled core reads (`format::MAGIC`). */
const val GRAPH_FORMAT = 2
private const val CATALOG_FORMAT = 1

/** `region.json` of a package; in the catalogue the file names additionally carry `<id>-`. */
@Serializable
data class RegionInfo(
    val id: String,
    /** Language → name. */
    val name: Map<String, String> = emptyMap(),
    @SerialName("osm_date") val osmDate: String = "",
    /** South, west, north, east; empty in old packages. */
    val bbox: List<Double> = emptyList(),
    val format: Int = GRAPH_FORMAT,
    val files: List<RegionFile> = emptyList(),
    /** ISO country code, only in the catalog; for the order of the list. */
    val country: String = "",
) {
    val size get() = files.sumOf { it.size }
    /** This app cannot read the package yet. */
    val tooNew get() = format > GRAPH_FORMAT
    /** Whether this offer replaces an installed region of [date]; [changed]: a better search.bin may come with the same map date. */
    fun newerThan(date: String, changed: (RegionInfo) -> Boolean) = !tooNew && (osmDate > date || osmDate == date && changed(this))
    fun covers(at: List<Double>) = bbox.size == 4 && at[0] in bbox[0]..bbox[2] && at[1] in bbox[1]..bbox[3]
    fun label(language: String = Locale.getDefault().language) = name[language] ?: name["en"] ?: name.values.firstOrNull() ?: id
}

@Serializable
private data class CatalogFile(val format: Int, val regions: List<RegionInfo> = emptyList())

/** [NEWER]: only a newer app can read this. [GONE]: the region is no longer in the catalogue. */
enum class LoadError { NET, SPACE, CORRUPT, NEWER, GONE }

class RegionException(val error: LoadError) : Exception(error.name)

private val ID = Regex("[a-z0-9_-]{1,64}")
/** Allow list: only these names end up on disk, which rules out paths. */
private val NAME = Regex("""graph\.bin|search\.bin|NOTICE|(map|relief)-[0-9-]{1,20}\.pmtiles""")
private val SHA = Regex("[0-9a-f]{64}")
private const val MAX_REGION = 4L shl 30
private const val MAX_INFO = 64 * 1024
private const val MAX_CATALOG = 256 * 1024
/** Always stays free on the device. */
private const val SPARE = 64L shl 20
private const val INFO = "region.json"
private val installing = Any()

fun validId(id: String) = ID.matches(id)

private fun corrupt(): Nothing = throw RegionException(LoadError.CORRUPT)

private fun <T> parse(bytes: ByteArray, s: kotlinx.serialization.KSerializer<T>): T =
    runCatching { AppJson.decodeFromString(s, bytes.decodeToString()) }.getOrElse { corrupt() }

private fun valid(i: RegionInfo) = validId(i.id) && (i.bbox.isEmpty() || i.bbox.size == 4) && i.files.map { it.name }.toSet().size == i.files.size &&
    i.files.all { NAME.matches(it.name) && it.size in 0..MAX_REGION && (it.sha256.isEmpty() || SHA.matches(it.sha256)) } &&
    i.size <= MAX_REGION

fun parseInfo(bytes: ByteArray): RegionInfo = parse(bytes, RegionInfo.serializer()).also { if (!valid(it)) corrupt() }

/** Checks every entry strictly; what needs a newer app stays visible without files. */
fun parseCatalog(bytes: ByteArray): List<RegionInfo> {
    val catalog = parse(bytes, CatalogFile.serializer())
    if (catalog.format > CATALOG_FORMAT) throw RegionException(LoadError.NEWER)
    if (catalog.format != CATALOG_FORMAT || catalog.regions.map { it.id }.toSet().size != catalog.regions.size) corrupt()
    return catalog.regions.map { r ->
        if (!validId(r.id)) corrupt()
        if (r.tooNew) return@map r.copy(files = emptyList())
        val files = r.files.map { if (it.name.startsWith("${r.id}-")) it.copy(name = it.name.removePrefix("${r.id}-")) else corrupt() }
        val i = r.copy(files = files)
        val complete = files.all { it.sha256.isNotEmpty() } && files.map { it.name }.containsAll(listOf("graph.bin", "search.bin"))
        if (valid(i) && complete) i else corrupt()
    }
}

/** Unfinished data is never called `graph.bin`, otherwise the core loads the half folder as a region. */
private fun partName(n: String) = if (n == "graph.bin") "graph.bin.tmp" else n

internal fun sha256(f: File): String {
    val d = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { s ->
        val b = ByteArray(1 shl 16)
        while (true) d.update(b, 0, s.read(b).takeIf { it >= 0 } ?: break)
    }
    return d.digest().joinToString("") { "%02x".format(it) }
}

internal fun connect(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 8_000
    readTimeout = 30_000
    // Otherwise Android repacks, and range requests no longer match the file.
    setRequestProperty("Accept-Encoding", "identity")
}

internal fun InputStream.readAtMost(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val b = ByteArray(8192)
    while (true) {
        val n = read(b)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > max) corrupt()
        out.write(b, 0, n)
    }
}

/** Offer in the release; empty while nothing is published yet. */
fun catalog(url: String): List<RegionInfo> = try {
    val c = connect(url)
    when (c.responseCode) {
        200 -> parseCatalog(c.inputStream.use { it.readAtMost(MAX_CATALOG) })
        404 -> emptyList()
        else -> throw IOException("HTTP ${c.responseCode}")
    }
} catch (e: IOException) {
    throw RegionException(LoadError.NET)
}

/** Fetches the rest of a file; what is already there is kept on interruption. */
internal fun fetch(url: String, f: File, size: Long, check: () -> Unit, at: (Long) -> Unit) {
    if (f.length() > size) f.delete()
    var have = f.length()
    if (f.exists() && have == size) return
    val c = connect(url)
    if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
    val append = when (c.responseCode) {
        206 -> c.getHeaderField("Content-Range")?.startsWith("bytes $have-") == true || run { f.delete(); corrupt() }
        200 -> false
        416 -> { f.delete(); corrupt() }
        else -> throw IOException("HTTP ${c.responseCode}")
    }
    if (!append) have = 0
    c.inputStream.use { input ->
        FileOutputStream(f, append).use { out ->
            val b = ByteArray(1 shl 16)
            while (true) {
                check()
                val n = input.read(b)
                if (n < 0) break
                if (have + n > size) { f.delete(); corrupt() }
                out.write(b, 0, n)
                have += n
                at(have)
            }
        }
    }
    if (have < size) throw IOException("kurz")
}

/** Identifier `LONGCUT` and the version in the eighth byte. */
private fun checkGraph(f: File) {
    val head = ByteArray(8)
    if (f.length() < head.size) corrupt()
    RandomAccessFile(f, "r").use { it.readFully(head) }
    if (head.copyOf(7).decodeToString() != "LONGCUT") corrupt()
    if (head[7] > GRAPH_FORMAT) throw RegionException(LoadError.NEWER)
    if (head[7].toInt() != GRAPH_FORMAT) corrupt()
}

/** Replaces the region only once the new one is fully verified. */
private fun install(root: File, id: String, part: File) = synchronized(installing) {
    val tmp = File(part, partName("graph.bin"))
    checkGraph(tmp)
    val target = File(root, id)
    val old = File(root, ".$id.old")
    old.deleteRecursively()
    if (!tmp.renameTo(File(part, "graph.bin"))) throw IOException("rename")
    if (target.exists() && !target.renameTo(old)) throw IOException("rename")
    if (!part.renameTo(target)) {
        old.renameTo(target)
        throw IOException("rename")
    }
    old.deleteRecursively()
}

fun removeRegion(root: File, id: String) = synchronized(installing) {
    if (!validId(id)) return@synchronized
    val old = File(root, ".$id.old")
    old.deleteRecursively()
    if (File(root, id).renameTo(old)) old.deleteRecursively()
}

/** Downloads to `.<id>.part/`, resumes there, verifies and installs. The files sit next to the catalogue. */
fun download(
    url: String,
    id: String,
    root: File,
    free: () -> Long = { root.usableSpace },
    check: () -> Unit = {},
    progress: (done: Long, total: Long) -> Unit = { _, _ -> },
) {
    require(validId(id))
    val info = catalog(url).firstOrNull { it.id == id } ?: throw RegionException(LoadError.GONE)
    if (info.tooNew) throw RegionException(LoadError.NEWER)
    try {
        val part = File(root, ".$id.part")
        // New state in the release: leftovers of the old one do not fit it.
        if (File(part, INFO).let { it.exists() && runCatching { parseInfo(it.readBytes()) }.getOrNull() != info }) part.deleteRecursively()
        part.mkdirs()
        File(part, INFO).writeText(AppJson.encodeToString(RegionInfo.serializer(), info))
        fun file(f: RegionFile) = File(part, partName(f.name))
        val missing = info.files.sumOf { it.size - file(it).length().coerceAtMost(it.size) }
        if (free() < missing + SPARE) throw RegionException(LoadError.SPACE)
        val base = url.substringBeforeLast('/')
        var done = 0L
        for (f in info.files) {
            fetch("$base/$id-${f.name}", file(f), f.size, check) { progress(done + it, info.size) }
            done += f.size
            progress(done, info.size)
        }
        for (f in info.files) {
            check()
            if (sha256(file(f)) != f.sha256) { file(f).delete(); corrupt() }
        }
        install(root, id, part)
    } catch (e: IOException) {
        throw RegionException(if (free() < SPARE) LoadError.SPACE else LoadError.NET)
    }
}

/** Reads a `.longcut` file (ZIP with the files of a region) and returns the region ID. */
fun importRegion(input: InputStream, root: File, free: () -> Long = { root.usableSpace }, check: () -> Unit = {}): String {
    val dir = File(root, ".import~")
    dir.deleteRecursively()
    dir.mkdirs()
    try {
        var total = 0L
        var unknown = false
        ZipInputStream(input).use { zip ->
            val b = ByteArray(1 shl 16)
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || (e.name != INFO && !NAME.matches(e.name))) {
                    unknown = true
                    continue
                }
                val f = File(dir, partName(e.name))
                if (f.exists()) corrupt()
                f.outputStream().use { out ->
                    var size = 0L
                    while (true) {
                        check()
                        val n = zip.read(b)
                        if (n < 0) break
                        size += n
                        total += n
                        if (total > MAX_REGION || (e.name == INFO && size > MAX_INFO)) corrupt()
                        if (free() < SPARE) throw RegionException(LoadError.SPACE)
                        out.write(b, 0, n)
                    }
                }
            }
        }
        val json = File(dir, INFO)
        if (!json.exists()) corrupt()
        val bytes = json.readBytes()
        if (parse(bytes, RegionInfo.serializer()).tooNew) throw RegionException(LoadError.NEWER)
        if (unknown || !File(dir, partName("graph.bin")).exists()) corrupt()
        val info = parseInfo(bytes)
        for (f in info.files) {
            val file = File(dir, partName(f.name))
            if (!file.exists() || file.length() != f.size || (f.sha256.isNotEmpty() && sha256(file) != f.sha256)) corrupt()
        }
        install(root, info.id, dir)
        return info.id
    } catch (e: IOException) {
        throw RegionException(if (free() < SPARE) LoadError.SPACE else LoadError.CORRUPT)
    } finally {
        dir.deleteRecursively()
    }
}

/** Cleans up after a process death and reports started downloads. */
fun recoverRegions(root: File): Map<String, Load> {
    val partial = mutableMapOf<String, Load>()
    for (d in root.listFiles().orEmpty()) {
        val name = d.name
        if (name == ".import~") d.deleteRecursively()
        else if (name.startsWith(".") && name.endsWith(".old")) {
            val target = File(root, name.drop(1).removeSuffix(".old"))
            if (target.exists() || !d.renameTo(target)) d.deleteRecursively()
        } else if (name.startsWith(".") && name.endsWith(".part")) {
            File(d, "graph.bin").renameTo(File(d, partName("graph.bin")))
            val i = runCatching { parseInfo(File(d, INFO).readBytes()) }.getOrNull() ?: continue
            val done = i.files.sumOf { File(d, partName(it.name)).length().coerceAtMost(it.size) }
            partial[i.id] = Load(i.label(), done, i.size, running = false)
        }
    }
    return partial
}

data class Load(val name: String, val done: Long, val total: Long, val running: Boolean, val error: LoadError? = null)

/** State of the list on the network; [IDLE] until someone asks for it. */
enum class Catalog { IDLE, LOADING, OK, OFFLINE, BROKEN, NEWER }

/** Lives on the process, so a download survives leaving the page. Call only from the main thread. */
class RegionLoader(
    private val root: File, private val url: String = CATALOG_URL, private val main: CoroutineDispatcher = Dispatchers.Main,
    private val reload: suspend () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()

    val loads = mutableStateMapOf<String, Load>().apply { putAll(recoverRegions(root)) }
    var catalog by mutableStateOf(Catalog.IDLE)
        private set
    var offers by mutableStateOf(emptyList<RegionInfo>())
        private set
    var importing by mutableStateOf(false)
        private set
    var importError by mutableStateOf<LoadError?>(null)
        private set
    /** The UI then reads the regions anew. */
    var onChange: () -> Unit = {}

    /** Whether [offer] holds other files than the installed region: a better search.bin may come with the same map date. */
    fun outdated(offer: RegionInfo) = info(offer.id)?.let { it.files.toSet() != offer.files.toSet() } == true

    private fun info(id: String) = runCatching { parseInfo(File(root, "$id/$INFO").readBytes()) }.getOrNull()

    /**
     * Brings the installed regions up to date, at most once a day; [stamp] remembers when. [hold] = not now: nothing starts,
     * and what runs stops. A download that broke off goes on at the next call.
     */
    fun autoUpdate(stamp: File, hold: () -> Boolean) {
        if (System.currentTimeMillis() - stamp.lastModified() in 0 until 24 * 3600_000L || catalog == Catalog.LOADING || hold()) return
        scope.launch {
            if (root.list().orEmpty().none { info(it) != null }) return@launch
            offers = try { catalog(url) } catch (_: RegionException) { return@launch }
            catalog = Catalog.OK
            val started = withContext(main) {
                offers.filter { o -> info(o.id)?.let { o.newerThan(it.osmDate, ::outdated) } == true }.onEach { start(it.id, hold) }.mapNotNull { jobs[it.id] to it.id }
            }
            started.forEach { (job, _) -> job?.join() }
            // A damaged file would be loaded again at every start: that waits a day, like everything that worked.
            if (started.none { (_, id) -> loads[id]?.let { it.error == null || it.error == LoadError.NET } == true }) {
                stamp.delete()
                stamp.createNewFile()
            }
        }
    }

    fun sizeOf(id: String) = File(root, id).listFiles().orEmpty().sumOf { it.length() }

    private suspend fun changed() {
        runCatching { reload() }
        onChange()
    }

    /** Only on a tap: asks the release. */
    fun refresh() {
        if (catalog == Catalog.LOADING) return
        catalog = Catalog.LOADING
        scope.launch {
            catalog = try {
                offers = catalog(url)
                Catalog.OK
            } catch (e: RegionException) {
                when (e.error) { LoadError.NET -> Catalog.OFFLINE; LoadError.NEWER -> Catalog.NEWER; else -> Catalog.BROKEN }
            }
        }
    }

    fun start(id: String, hold: () -> Boolean = { false }) {
        if (!validId(id) || loads[id]?.running == true) return
        val offer = offers.firstOrNull { it.id == id }
        val before = loads[id]
        loads[id] = Load(offer?.label() ?: before?.name ?: id, before?.done ?: 0, before?.total ?: offer?.size ?: 0, running = true)
        val previous = jobs[id]
        jobs[id] = scope.launch {
            // The old run must no longer write into the same file.
            previous?.join()
            try {
                download(url, id, root, check = { ensureActive(); if (hold()) throw IOException("not now") }) { done, total ->
                    // Locked, so a simultaneous „Pausieren“ is not overwritten.
                    synchronized(loads) {
                        val l = loads[id]
                        if (isActive && l != null && (done == total || done - l.done > total / 500 || total != l.total)) loads[id] = l.copy(done = done, total = total)
                    }
                }
                loads.remove(id)
                changed()
            } catch (e: RegionException) {
                synchronized(loads) { if (isActive) loads[id]?.let { loads[id] = it.copy(running = false, error = e.error.takeUnless { hold() }) } }
            }
        }
    }

    fun pause(id: String) = synchronized(loads) {
        jobs[id]?.cancel()
        loads[id]?.let { loads[id] = it.copy(running = false) }
    }

    fun discard(id: String) {
        val previous = jobs[id]
        synchronized(loads) {
            previous?.cancel()
            loads.remove(id)
        }
        jobs[id] = scope.launch {
            previous?.cancelAndJoin()
            File(root, ".$id.part").deleteRecursively()
        }
    }

    fun delete(id: String) {
        val previous = jobs[id]
        synchronized(loads) {
            previous?.cancel()
            loads.remove(id)
        }
        jobs[id] = scope.launch {
            // Otherwise a running update installs the region again after the deletion.
            previous?.cancelAndJoin()
            File(root, ".$id.part").deleteRecursively()
            removeRegion(root, id)
            changed()
        }
    }

    fun import(open: () -> InputStream?) {
        if (importing) return
        importing = true
        importError = null
        scope.launch {
            try {
                val input = runCatching { open() }.getOrNull() ?: throw RegionException(LoadError.CORRUPT)
                importRegion(input, root)
                changed()
            } catch (e: Exception) {
                // Foreign file: not even a broken file provider may kill the app.
                importError = (e as? RegionException)?.error ?: LoadError.CORRUPT
            } finally {
                importing = false
            }
        }
    }
}
