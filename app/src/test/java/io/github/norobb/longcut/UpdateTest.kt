package io.github.norobb.longcut

import io.github.norobb.longcut.core.AppJson
import io.github.norobb.longcut.data.Channel
import io.github.norobb.longcut.data.Installed
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.buildName
import io.github.norobb.longcut.data.channel
import io.github.norobb.longcut.data.installable
import io.github.norobb.longcut.data.isNewer
import io.github.norobb.longcut.data.parseRelease
import io.github.norobb.longcut.data.waitsForRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DOWNLOAD = "https://github.com/norobb/longcut/releases/download"
private val SHA = "sha256:" + "a".repeat(64)

private fun asset(name: String, digest: String = SHA, url: String = "$DOWNLOAD/v1.2.0/$name") =
    """{"name":"$name","digest":"$digest","size":1000,"browser_download_url":"$url"}"""

private fun answer(tag: String, vararg assets: String) =
    """{"tag_name":"$tag","body":"Neu:\r\n- alles","assets":[${assets.joinToString()}]}""".encodeToByteArray()

private fun release(tag: String = "v1.2.0", name: String = "longcut-1.2.0.apk", digest: String = SHA, url: String = "$DOWNLOAD/v1.2.0/longcut-1.2.0.apk") =
    answer(tag, asset(name, digest, url))

/** A full release: the debug APK comes first, so "the first .apk" would be the wrong one. */
private val full = answer("v1.2.0", asset("longcut-1.2.0-debug.apk"), asset("longcut-1.2.0.apk"))
private fun ci(vararg names: String) = answer("ci", *names.map { asset(it) }.toTypedArray())

/** One channel's own answer, the other one missing. */
private fun offered(bytes: ByteArray, want: Channel, have: Installed) =
    parseRelease(bytes.takeUnless { want.ci }, bytes.takeIf { want.ci }, want, have)

private fun dated(name: String, at: String) = asset(name).dropLast(1) + ""","created_at":"$at"}"""
private fun released(at: String, tag: String = "v1.2.0") =
    answer(tag, dated("longcut-${tag.drop(1)}.apk", at), dated("longcut-${tag.drop(1)}-debug.apk", at))
private fun built(at: String, run: Int = 10, name: String = "CI build 1.2.0 ($run)") =
    """{"tag_name":"ci","name":"$name","assets":[${dated("longcut-ci-$run.apk", at)}]}""".encodeToByteArray()

private const val EARLY = "2026-01-01T10:00:00Z"
private const val LATE = "2026-01-02T10:00:00Z"

private val NORMAL = Channel(ci = false, debug = false)
private val DEBUG = Channel(ci = false, debug = true)
private val CI = Channel(ci = true, debug = false)
private fun have(version: String = "1.1.0", run: Int = 0, debug: Boolean = false) = Installed(version, run, debug)

class UpdateTest {
    @Test fun versionsCompareByNumber() {
        assertTrue(isNewer("v1.10.0", "1.9.3"))
        assertFalse(isNewer("v1.1.0", "1.1.0"))
        assertFalse(isNewer("v1.0.9", "1.1.0"))
        assertFalse(isNewer("nightly", "1.1.0"))
        assertFalse(isNewer("v1.1.0", "1.1.0-ci.7"))
    }

    @Test fun onlyAVerifiableApkFromThisRepository() {
        val r = offered(release(), NORMAL, have())!!
        assertEquals("1.2.0", r.version)
        assertEquals("Neu:\n- alles", r.notes)
        assertNull(offered(release(), NORMAL, have("1.2.0")))
        assertNull(offered(release(digest = ""), NORMAL, have()))
        assertNull(offered(release(digest = "md5:abc"), NORMAL, have()))
        assertNull(offered(release(name = "catalog.json"), NORMAL, have()))
        assertNull(offered(release(name = "longcut.apk"), NORMAL, have()))
        assertNull(offered(release(url = "https://evil.example/longcut.apk"), NORMAL, have()))
        assertNull(offered(release(url = "http://github.com/norobb/longcut/releases/download/v1.2.0/longcut.apk"), NORMAL, have()))
        assertNull(offered("{}".encodeToByteArray(), NORMAL, have()))
    }

    @Test fun aNewerReleaseKeepsItsKind() {
        val normal = offered(full, NORMAL, have())!!
        assertTrue(normal.url.endsWith("/longcut-1.2.0.apk"))
        assertFalse(normal.sameCode)
        val debug = offered(full, DEBUG, have(debug = true))!!
        assertTrue(debug.url.endsWith("/longcut-1.2.0-debug.apk"))
        assertFalse(debug.sameCode)
    }

    @Test fun anotherVariantIsOfferedAtTheSameVersionButNeverAnOlderOne() {
        val debug = offered(full, DEBUG, have("1.2.0"))!!
        assertTrue(debug.debug && debug.sameCode)
        assertNull(offered(full, DEBUG, have("1.3.0")))
        assertNull(offered(full, NORMAL, have("1.2.0")))
    }

    @Test fun ciTakesTheHighestCompleteRun() {
        val both = ci("longcut-ci-9.apk", "longcut-ci-10.apk", "longcut-ci-10-debug.apk", "longcut-ci-9-debug.apk")
        val r = offered(both, CI, have())!!
        assertEquals(10, r.run)
        assertEquals("", r.version)
        assertTrue(r.sameCode && r.url.endsWith("/longcut-ci-10.apk"))
        assertEquals(10, offered(both, Channel(true, true), have())!!.run)
        // The new file is still on its way up and has no checksum yet.
        val uploading = answer("ci", asset("longcut-ci-10.apk"), asset("longcut-ci-11.apk", digest = ""))
        assertEquals(10, offered(uploading, CI, have())!!.run)
        assertNull(offered(ci("longcut-1.2.0.apk", "x-longcut-ci-10.apk"), CI, have()))
    }

    @Test fun ciToCiNeedsAHigherRunUnlessTheVariantChanges() {
        val both = ci("longcut-ci-10.apk", "longcut-ci-10-debug.apk")
        val on10 = have("1.1.0-ci.10", run = 10)
        assertNull(offered(both, CI, on10))
        assertEquals(10, offered(both, CI, have("1.1.0-ci.9", run = 9))!!.run)
        assertTrue(offered(both, Channel(true, true), on10)!!.sameCode)
        assertNull(offered(both, Channel(true, true), have("1.1.0-ci.11", run = 11)))
    }

    @Test fun backFromCiOnlyToAReleaseThatIsNotOlder() {
        val onCi = have("1.2.0-ci.10", run = 10)
        val same = offered(full, NORMAL, onCi)!!
        assertTrue(same.sameCode)
        assertFalse(waitsForRelease(same, NORMAL, onCi))
        val older = offered(full, NORMAL, have("1.3.0-ci.10", run = 10))
        assertNull(older)
        assertTrue(waitsForRelease(older, NORMAL, onCi))
        // Not said to anyone who is not on a CI build or wants to stay there.
        assertFalse(waitsForRelease(null, NORMAL, have()))
        assertFalse(waitsForRelease(null, CI, onCi))
    }

    @Test fun theCiChannelTakesAReleaseThatIsNewerThanTheLastBuild() {
        val onCi = have("1.2.0-ci.10", run = 10)
        val r = parseRelease(released(LATE), built(EARLY), CI, onCi)!!
        assertEquals("1.2.0", r.version)
        assertEquals(0, r.run)
        // It stays on the CI channel, and may carry the versionCode of the CI build.
        assertEquals(CI, r.channel)
        assertTrue(r.sameCode)
        // Also from an older run that had not been updated to the newest one.
        assertEquals("1.2.0", parseRelease(released(LATE), built(EARLY), CI, have("1.1.0-ci.8", run = 8))!!.version)
        // But never back to an older version.
        assertNull(parseRelease(released(LATE), built(EARLY), CI, have("1.3.0-ci.12", run = 12)))
    }

    @Test fun theCiChannelTakesTheBuildThatIsNewerThanTheRelease() {
        val r = parseRelease(released(EARLY), built(LATE), CI, have("1.2.0"))!!
        assertEquals(10, r.run)
        assertEquals("1.2.0", r.version)
        assertNull(parseRelease(released(EARLY), built(LATE), CI, have("1.2.0-ci.10", run = 10)))
    }

    @Test fun anInstalledReleaseIsNotTakenBackToAnOlderBuild() {
        assertNull(parseRelease(released(LATE), built(EARLY), CI, have("1.2.0")))
        // The newer one is the release, so that is also where a switch of the variant goes.
        val debug = parseRelease(released(LATE), built(EARLY), Channel(true, true), have("1.2.0"))!!
        assertTrue(debug.run == 0 && debug.debug && debug.sameCode)
        // An older release is offered first, the build comes after it.
        assertEquals(0, parseRelease(released(LATE), built(EARLY), CI, have("1.1.0"))!!.run)
    }

    @Test fun theNormalChannelNeverTakesACiBuild() {
        assertEquals(0, parseRelease(released(EARLY), built(LATE), NORMAL, have())!!.run)
        assertNull(parseRelease(released(EARLY), built(LATE), NORMAL, have("1.2.0")))
    }

    @Test fun buildsAreNamedOneWay() {
        assertEquals("1.5.2", buildName("1.5.2", 0, false))
        assertEquals("1.5.2 · CI 51 · Debug", buildName("1.5.2-ci.51", 51, true))
        assertEquals("CI 51", buildName("", 51, false))
    }

    @Test fun anEqualVersionCodeOnlyOnPurpose() {
        assertTrue(installable(3, 2, false))
        assertFalse(installable(2, 2, false))
        assertTrue(installable(2, 2, true))
        assertFalse(installable(1, 2, true))
    }

    @Test fun theChoiceFollowsWhatIsInstalledUntilOneIsMade() {
        // Settings saved before there was a choice still load.
        val old = AppJson.decodeFromString(Settings.serializer(), """{"welcomed":true,"autoUpdate":false}""")
        assertEquals(Channel(true, false), old.channel(Channel(ci = true, debug = false)))
        assertEquals(Channel(false, true), old.channel(Channel(ci = false, debug = true)))
        assertEquals(Channel(false, false), old.copy(ci = false).channel(Channel(ci = true, debug = false)))
    }
}
