package io.github.norobb.longcut

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalesTest {
    private val res = File("src/main/res")
    private val placeholder = Regex("""%(\d+\$)?[sd]""")

    /** Key → placeholders; for plurals every form counts on its own, so that none differs. */
    private fun strings(dir: File): Map<String, Set<List<String>>> {
        val out = mutableMapOf<String, Set<List<String>>>()
        dir.listFiles { f -> f.name.startsWith("strings") }.orEmpty().forEach { file ->
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
            val nodes = root.childNodes
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as? Element ?: continue
                if (e.getAttribute("translatable") == "false") continue
                val items = e.getElementsByTagName("item")
                val texts = if (items.length == 0) listOf(e.textContent) else List(items.length) { items.item(it).textContent }
                val found = texts.map { t -> placeholder.findAll(t).map { it.value }.sorted().toList() }
                if (e.tagName == "string-array") found.forEachIndexed { n, p -> out["${e.getAttribute("name")}[$n]"] = setOf(p) }
                else out[e.getAttribute("name")] = found.toSet()
            }
        }
        return out
    }

    @Test
    fun everyLanguageHasAllKeysWithTheSamePlaceholders() {
        val base = strings(File(res, "values"))
        val problems = listOf("de", "es", "fr", "it", "pt", "nl", "pl", "tr", "ca").flatMap { lang ->
            val other = strings(File(res, "values-$lang"))
            (base.keys + other.keys).filter { base[it] != other[it] }.map { "$lang: $it ${base[it]} != ${other[it]}" }
        }
        assertEquals("", problems.joinToString("\n"))
    }
}
