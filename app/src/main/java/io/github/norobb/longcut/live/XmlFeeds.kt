package io.github.norobb.longcut.live

import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.CameraType
import io.github.norobb.longcut.core.LatLon
import java.io.InputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

/** Hands out every element's text; without a DTD, so no foreign or growing entities. */
private abstract class Texts : DefaultHandler2() {
    private val value = StringBuilder()
    override fun startDTD(name: String?, publicId: String?, systemId: String?): Unit = throw SAXException("DTD")
    override fun resolveEntity(publicId: String?, systemId: String?) = InputSource("".reader())
    open fun open(name: String, a: Attributes) {}
    abstract fun close(name: String, text: String)
    override fun startElement(uri: String, localName: String, qName: String, a: Attributes) { value.setLength(0); open(localName, a) }
    override fun characters(ch: CharArray, start: Int, length: Int) { if (value.length < 10_000) value.appendRange(ch, start, start + length) }
    override fun endElement(uri: String, localName: String, qName: String) { val t = value.toString().trim(); value.setLength(0); close(localName, t) }
}

private fun read(input: InputStream, handler: DefaultHandler2) {
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
    parser.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
    parser.parse(input, handler)
}

internal fun parseSct(input: InputStream, source: String): List<LiveEvent> {
    val out = mutableListOf<LiveEvent>()
    var known = false
    read(input, object : Texts() {
        val f = mutableMapOf<String, String>()
        override fun open(name: String, a: Attributes) { if (name == "FeatureCollection") known = true; if (name == "featureMember") f.clear() }
        override fun close(name: String, text: String) {
            if (name != "featureMember") { f[name] = text; return }
            val at = f["coordinates"]?.split(',')?.let { point(it.getOrNull(1)?.toDoubleOrNull(), it.getOrNull(0)?.toDoubleOrNull()) } ?: return
            val type = f["descripcio_tipus"].orEmpty()
            val text2 = f["descripcio"].orEmpty()
            // "Creixent" and "Decreixent" name one side by its kilometre posts, which a point on the map cannot tell apart.
            val closed = text2.startsWith("Calçada tallada") && f["sentit"].orEmpty().startsWith("Ambd")
            out += LiveEvent(
                id = f["identificador"] ?: return,
                kind = when {
                    closed -> LiveKind.Closure
                    "accident" in "$type ${f["causa"]}".lowercase() -> LiveKind.Accident
                    type == "Retenció" -> LiveKind.Jam
                    type == "Obres" || type == "Cons" -> LiveKind.Works
                    else -> LiveKind.Hazard
                },
                line = listOf(at), closed = closed, road = f["carretera"]?.ifEmpty { null },
                text = listOf(text2, f["causa"].orEmpty()).filter { it.isNotEmpty() }.joinToString(", ").take(300).ifEmpty { null }, source = source,
            )
        }
    })
    if (!known) throw SAXException("not SCT")
    return out
}

/** The Spanish traffic authority's list of its fixed cameras and section controls (DATEX II 1.0). It names no limits. */
internal fun parseRadares(input: InputStream): List<Camera> {
    val out = mutableListOf<Camera>()
    var known = false
    read(input, object : Texts() {
        var depth = 0
        var lat: Double? = null
        var from: LatLon? = null
        var to: LatLon? = null
        var spot: LatLon? = null
        var side = ""
        override fun open(name: String, a: Attributes) {
            when (name) {
                "predefinedLocationSet" -> known = true
                "predefinedLocation" -> if (depth++ == 0) { from = null; to = null; spot = null }
                "from", "to", "point" -> side = name
            }
        }
        override fun close(name: String, text: String) {
            when (name) {
                "latitude" -> lat = text.toDoubleOrNull()
                "longitude" -> point(lat, text.toDoubleOrNull())?.let { when (side) { "from" -> from = it; "to" -> to = it; "point" -> spot = it } }
                "predefinedLocation" -> if (--depth == 0) {
                    val a = from
                    val b = to
                    if (a != null && b != null) out += Camera(a, kind = CameraType.SECTION, end = b) else spot?.let { out += Camera(it) }
                }
            }
        }
    })
    if (!known) throw SAXException("no camera list")
    return out
}
