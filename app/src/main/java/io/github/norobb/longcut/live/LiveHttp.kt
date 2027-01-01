package io.github.norobb.longcut.live

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

data class HttpReply(val status: Int, val headers: Map<String, String>, val body: InputStream)
fun interface LiveHttp { fun get(url: String, headers: Map<String, String>): HttpReply }

internal val defaultHttp = LiveHttp { url, headers ->
    require(url.startsWith("https://"))
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 8_000
    connection.readTimeout = 12_000
    connection.instanceFollowRedirects = false
    connection.setRequestProperty("User-Agent", "Longcut")
    headers.forEach(connection::setRequestProperty)
    val status = connection.responseCode
    HttpReply(
        status,
        connection.headerFields.filterKeys { it != null }
            .map { (name, values) -> name.lowercase() to values.firstOrNull().orEmpty() }.toMap(),
        if (status in 200..299) connection.inputStream else connection.errorStream ?: ByteArrayInputStream(ByteArray(0)),
    )
}

private class TooLargeException : IOException()

/** Aborts as soon as more than [max] bytes arrive or reading takes too long overall. */
private class BoundedStream(input: InputStream, private val max: Long) : FilterInputStream(input) {
    private var count = 0L
    private val deadline = System.nanoTime() + 45_000_000_000L

    private fun counted(bytes: Int) {
        count += bytes
        if (count > max) throw TooLargeException()
        if (System.nanoTime() > deadline) throw SocketTimeoutException()
    }

    override fun read(): Int = super.read().also { if (it >= 0) counted(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) counted(it) }
}

/** Unpacks gzip, detected by content; the limit applies before and after unpacking. */
private fun unpacked(body: InputStream, maxBytes: Long): InputStream {
    val input = PushbackInputStream(BoundedStream(body, maxBytes), 2)
    val magic = ByteArray(2)
    var n = 0
    while (n < 2) n += input.read(magic, n, 2 - n).takeIf { it > 0 } ?: break
    input.unread(magic, 0, n)
    val gzip = n == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
    return if (gzip) BoundedStream(GZIPInputStream(input), maxBytes * 4) else input
}

private class Cached(val at: Instant, val events: List<LiveEvent>, val etag: String?, val modified: String?)
private class Failed(val reason: SourceFailure) : Exception()

abstract class HttpLiveSource(
    final override val id: String,
    private val area: BBox?,
    private val maxBytes: Long,
    private val http: LiveHttp,
    protected val clock: () -> Instant,
) : LiveSource {
    private val cache = ConcurrentHashMap<String, Cached>()

    final override fun covers(bbox: BBox) = area == null || area.intersects(bbox)

    /** Each inner list is loaded one after the other, the lists side by side. */
    protected abstract fun urls(bbox: BBox): List<List<String>>
    protected abstract fun parse(url: String, input: InputStream): List<LiveEvent>
    protected open fun requestHeaders() = emptyMap<String, String>()
    protected open fun current(event: LiveEvent, now: Instant) =
        event.from?.isAfter(now) != true && event.until?.isBefore(now) != true

    override suspend fun fetch(bbox: BBox): FetchResult = withContext(Dispatchers.IO) {
        val area = bbox.rounded()
        try {
            val loaded = coroutineScope {
                urls(area).map { group -> async { group.map(::load) } }.awaitAll().flatten()
            }
            val now = clock()
            FetchResult.Data(
                loaded.flatMap { it.events }.filter { current(it, now) && area.touches(it.line) },
                loaded.minOfOrNull { it.at } ?: now,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Failed) {
            FetchResult.Failure(e.reason)
        }
    }

    // Reasons stay an enum: exception texts could contain the URL or the key.
    private fun load(url: String): Cached = try {
        val saved = cache[url]
        val now = clock()
        if (saved != null && now < saved.at.plusSeconds(180)) saved else request(url, saved, now)
    } catch (e: Failed) {
        throw e
    } catch (_: TooLargeException) {
        throw Failed(SourceFailure.TooLarge)
    } catch (_: SocketTimeoutException) {
        throw Failed(SourceFailure.Timeout)
    } catch (_: ZipException) {
        throw Failed(SourceFailure.Invalid)
    } catch (_: EOFException) {
        throw Failed(SourceFailure.Invalid)
    } catch (_: IOException) {
        throw Failed(SourceFailure.Network)
    } catch (_: Exception) {
        throw Failed(SourceFailure.Invalid)
    }

    private fun request(url: String, saved: Cached?, now: Instant): Cached {
        val headers = buildMap {
            putAll(requestHeaders())
            saved?.etag?.let { put("If-None-Match", it) }
            saved?.modified?.let { put("If-Modified-Since", it) }
        }
        val reply = http.get(url, headers)
        val fresh = reply.body.use { body ->
            when {
                reply.status == 304 && saved != null -> Cached(now, saved.events, saved.etag, saved.modified)
                reply.status in 200..299 -> Cached(
                    now, parse(url, unpacked(body, maxBytes)), reply.headers["etag"], reply.headers["last-modified"],
                )
                else -> throw Failed(SourceFailure.Http)
            }
        }
        // shortcut: changing map views discard everything; LRU if that ever matters.
        if (cache.size >= 32) cache.clear()
        cache[url] = fresh
        return fresh
    }
}
