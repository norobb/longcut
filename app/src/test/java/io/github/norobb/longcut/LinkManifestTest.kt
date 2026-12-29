package io.github.norobb.longcut

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Which links the system may hand to this app. */
class LinkManifestTest {
    private fun Element.all(tag: String) = getElementsByTagName(tag).let { l -> List(l.length) { l.item(it) as Element } }
    private fun Element.data(key: String) = all("data").map { it.getAttribute("android:$key") }.filter { it.isNotEmpty() }

    private val filters = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml")).documentElement
        .all("intent-filter").filter { f -> f.data("host").any { "goo" in it } }

    @Test fun googlesHostsAreOffered() = assertEquals(
        setOf("maps.app.goo.gl", "goo.gl", "google.com") + listOf("com", "de", "es").flatMap { listOf("maps.google.$it", "www.google.$it") },
        filters.flatMap { it.data("host") }.toSet(),
    )

    /** The system lists only filters for both schemes that a browser may use, and would fail to verify what is Google's. */
    @Test fun theUserCanTickThem() = filters.forEach { f ->
        assertEquals("", f.getAttribute("android:autoVerify"))
        assertEquals(setOf("http", "https"), f.data("scheme").toSet())
        assertEquals(setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"), f.all("category").map { it.getAttribute("android:name") }.toSet())
    }

    @Test fun googlesSearchStaysInTheBrowser() = filters.filter { f -> f.data("host").any { it == "goo.gl" || it == "google.com" || it.startsWith("www.") } }.forEach { f ->
        val paths = f.data("path") + f.data("pathPrefix")
        assertTrue(paths.isNotEmpty() && paths.all { it == "/maps" || it.startsWith("/maps/") })
        assertTrue(f.data("host").none { it.startsWith("maps.") })
        // All of /maps/ would take My Maps, the timeline and shared lists too, which only Google can show.
        if ("google.com" in f.data("host")) assertTrue("/maps/" !in f.data("pathPrefix"))
    }
}
