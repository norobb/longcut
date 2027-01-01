package io.github.norobb.longcut.data

import io.github.norobb.longcut.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** Names only the app: nothing about device or user. */
val AGENT = "Longcut/${BuildConfig.VERSION_NAME} (Android)"

/**
 * A response from the network, https only, with deadline and size cap; null on 404.
 * [on] receives the connection, so a cancellation can cut it.
 */
fun get(url: String, max: Int = 512 * 1024, on: (HttpURLConnection) -> Unit = {}): ByteArray? {
    require(url.startsWith("https://"))
    val c = connect(url)
    c.readTimeout = 12_000
    c.setRequestProperty("User-Agent", AGENT)
    on(c)
    try {
        return when (val code = c.responseCode) {
            200 -> c.inputStream.use { it.readAtMost(max) }
            404 -> null
            else -> throw IOException("HTTP $code")
        }
    } catch (e: RegionException) {
        throw IOException("zu groß")
    } finally {
        c.disconnect()
    }
}

/** Where an address sends one on to, null if nowhere. Only the header is asked for, and nothing is followed. Blocking. */
fun location(url: String): String? {
    require(url.startsWith("https://"))
    val c = connect(url)
    try {
        c.requestMethod = "HEAD"
        c.instanceFollowRedirects = false
        c.readTimeout = 12_000
        c.setRequestProperty("User-Agent", AGENT)
        return when (val code = c.responseCode) {
            in 300..399 -> c.getHeaderField("Location")
            200, 404, 410 -> null
            else -> throw IOException("HTTP $code")
        }
    } finally {
        c.disconnect()
    }
}

/** Blocking. False if it did not arrive. */
internal fun post(url: String, body: String, vararg headers: Pair<String, String>): Boolean = try {
    val c = URI(url).toURL().openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.instanceFollowRedirects = false
        c.doOutput = true
        headers.forEach { (name, value) -> c.setRequestProperty(name, value) }
        c.setRequestProperty("User-Agent", AGENT)
        c.outputStream.use { it.write(body.encodeToByteArray()) }
        c.responseCode == 200
    } finally {
        c.disconnect()
    }
} catch (_: IOException) {
    false
}

/** Foreign text: without control characters and shortened. */
fun clean(s: String?, max: Int = 120): String =
    s.orEmpty().map { if (it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069') ' ' else it }.joinToString("").trim().take(max)
