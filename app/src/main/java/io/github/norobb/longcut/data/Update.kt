package io.github.norobb.longcut.data

import io.github.norobb.longcut.BuildConfig
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Here, and only here, is where new versions of the app come from. */
const val LATEST_URL = "https://api.github.com/repos/norobb/longcut/releases/latest"
/** The one prerelease that always holds the newest build of main. */
const val CI_URL = "https://api.github.com/repos/norobb/longcut/releases/tags/ci"
private const val ASSETS = "https://github.com/norobb/longcut/releases/download/"
private const val MAX_APK = 500L shl 20
private val SHA = Regex("sha256:([0-9a-f]{64})")

/** Which kind of build: [ci] = the newest of main instead of a release, [debug] = the debug APK. */
data class Channel(val ci: Boolean, val debug: Boolean)

/** The build that runs; [run] is its CI run, 0 for any other build. */
data class Installed(val version: String, val run: Int, val debug: Boolean) {
    val channel get() = Channel(run > 0, debug)
}

val INSTALLED = Installed(BuildConfig.VERSION_NAME, BuildConfig.CI_RUN, BuildConfig.DEBUG)
/**
 * The one way a build is named, installed or offered: "1.5.2", "1.5.2 · CI 51", "1.5.2 · Debug".
 * [version] may carry the "-ci.51" of a CI build, and is empty for a CI build whose version GitHub does not say.
 */
fun buildName(version: String, run: Int, debug: Boolean) = listOfNotNull(
    version.substringBefore('-').ifEmpty { null }, if (run > 0) "CI $run" else null, if (debug) "Debug" else null,
).joinToString(" · ")

/** The installed version as it is shown. */
val SHOWN_VERSION = buildName(BuildConfig.VERSION_NAME, BuildConfig.CI_RUN, BuildConfig.DEBUG)

/** What the settings ask for; without a choice, the kind that is installed. */
fun Settings.channel(now: Channel = INSTALLED.channel) = Channel(ci ?: now.ci, debugApk ?: now.debug)

/**
 * [sameCode]: may carry the installed versionCode, being a deliberate switch or a newer CI run.
 * [ci]: offered on the CI channel, which also offers releases.
 */
data class Release(
    val version: String, val notes: String, val url: String, val sha256: String, val size: Long,
    val run: Int = 0, val debug: Boolean = false, val sameCode: Boolean = false, val ci: Boolean = run > 0,
) {
    val channel get() = Channel(ci, debug)
}

private fun numbers(version: String): List<Int>? =
    Regex("""^v?(\d{1,4})\.(\d{1,4})\.(\d{1,4})""").find(version)?.groupValues?.drop(1)?.map(String::toInt)

/** `tag` like „v1.2.0“ against `versionName`; anything unreadable is never newer. */
fun isNewer(tag: String, current: String): Boolean {
    val a = numbers(tag) ?: return false
    val b = numbers(current) ?: return false
    return a.indices.firstOrNull { a[it] != b[it] }?.let { a[it] > b[it] } == true
}

private val JsonElement?.obj get() = this as? JsonObject
private val JsonElement?.str get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** One of GitHub's answers, read once. */
private class Answer(bytes: ByteArray) {
    val o = runCatching { Json.parseToJsonElement(bytes.decodeToString()) }.getOrNull().obj
    val assets = (o?.get("assets") as? JsonArray)?.mapNotNull { it.obj }.orEmpty()
    val notes = o?.get("body").str.orEmpty().lineSequence().joinToString("\n") { clean(it, 200) }.trim().take(2000)
}

/** A downloadable APK and when it went up: GitHub's time stamps, which compare as text. */
private class Found(val release: Release, val at: String)

private fun Answer.found(a: JsonObject, version: String, run: Int, want: Channel, sameCode: Boolean): Found? {
    // Nothing is downloaded without a checksum from the server.
    val sha = a["digest"].str?.let { SHA.matchEntire(it) }?.groupValues?.get(1) ?: return null
    val url = a["browser_download_url"].str?.takeIf { it.startsWith(ASSETS) && ".." !in it } ?: return null
    val size = (a["size"] as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it in 1..MAX_APK } ?: return null
    return Found(Release(version, notes, url, sha, size, run, want.debug, sameCode, want.ci), a["created_at"].str.orEmpty())
}

private val Channel.suffix get() = if (debug) "-debug" else ""

/** The highest run of the CI prerelease that is complete: during an upload old and new files lie side by side. */
private fun Answer.newestRun(want: Channel): Found? {
    val name = Regex("""longcut-ci-(\d{1,9})${want.suffix}\.apk""")
    // The workflow writes the version into the title of the prerelease.
    val version = Regex("""\d+\.\d+\.\d+""").find(o?.get("name").str.orEmpty())?.value.orEmpty()
    return assets.mapNotNull { a ->
        val run = name.matchEntire(a["name"].str.orEmpty())?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
        found(a, version, run, want, sameCode = true)
    }.maxByOrNull { it.release.run }
}

/** The APK of a release, if it is one to move to: a newer one, or the same version as another kind of build. */
private fun Answer.releaseFor(want: Channel, have: Installed): Found? {
    val tag = o?.get("tag_name").str ?: return null
    val same = numbers(tag).let { it != null && it == numbers(have.version) }
    // Only these change the file: the channel alone would offer the installed release again.
    val switch = want.debug != have.debug || have.run > 0
    if (!isNewer(tag, have.version) && !(switch && same)) return null
    val version = tag.removePrefix("v")
    val a = assets.firstOrNull { it["name"].str == "longcut-$version${want.suffix}.apk" } ?: return null
    return found(a, version, 0, want, sameCode = switch)
}

/**
 * The build of `want` to offer from GitHub's answers, the latest release and the CI prerelease; null when there is
 * nothing to offer. The CI channel takes whichever of the two went up last.
 * A newer one always, and the same version resp. run only when the kind of build changes.
 */
fun parseRelease(latest: ByteArray?, ci: ByteArray?, want: Channel, have: Installed): Release? {
    val release = latest?.let(::Answer)
    if (!want.ci) return release?.releaseFor(want, have)?.release
    val run = ci?.let(::Answer)?.newestRun(want)
    // Its own file, not the version, says when the release came out; asked for even if it is the installed one.
    val published = release?.releaseFor(want, Installed("0.0.0", 0, want.debug))
    // shortcut: upload order stands for commit order; wrong only if main moves on while a tag is still building.
    if (run != null && (published == null || run.at >= published.at)) {
        val n = run.release.run
        return run.release.takeIf { n > have.run || want != have.channel && n == have.run }
    }
    return release?.releaseFor(want, have)?.release
}

/** From CI back to normal while the last release is older: Android does not go back, so it takes the next one. */
fun waitsForRelease(found: Release?, want: Channel, have: Installed) = found == null && !want.ci && have.run > 0

/** Android refuses a lower versionCode; an equal one is only taken for a switch or a newer CI run. */
fun installable(new: Long, old: Long, sameCode: Boolean) = new > old || sameCode && new == old

/** Throws on network errors; „no release yet“ (404) is simply nothing. */
@Throws(IOException::class)
fun latest(url: String): ByteArray? = get(url, 1024 * 1024) { it.setRequestProperty("Accept", "application/vnd.github+json") }
