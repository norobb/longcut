package io.github.norobb.longcut

import io.github.norobb.longcut.data.covers
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.OnlineHit
import io.github.norobb.longcut.ui.search.Ordered
import io.github.norobb.longcut.ui.search.Web
import io.github.norobb.longcut.ui.search.enterTarget
import io.github.norobb.longcut.ui.search.exactOnline
import io.github.norobb.longcut.ui.search.order
import io.github.norobb.longcut.ui.search.ranked
import io.github.norobb.longcut.data.Source
import io.github.norobb.longcut.data.asksTown
import io.github.norobb.longcut.data.cartoUrl
import io.github.norobb.longcut.data.houseNumber
import io.github.norobb.longcut.data.needsOnline
import io.github.norobb.longcut.data.online
import io.github.norobb.longcut.data.parseCarto
import io.github.norobb.longcut.data.parsePhoton
import io.github.norobb.longcut.data.photonUrl
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val PHOTON = """{"features":[
 {"geometry":{"coordinates":[0.1064,38.8426]},"properties":{"name":"Castell de Dénia","osm_value":"castle","type":"house","city":"Dénia","country":"Spain"}},
 {"geometry":{"coordinates":[0.11,38.84]},"properties":{"street":"Carrer Major","housenumber":"3","type":"house","city":"Dénia"}},
 {"geometry":{"coordinates":[999,38.84]},"properties":{"name":"kaputt"}},
 {"geometry":{"coordinates":[0.1,38.8]},"properties":{}},
 7]}""".encodeToByteArray()

private fun portal(number: Int, ext: String, lat: Double = 38.84, type: String = "portal") =
    """{"type":"$type","address":"CALLE DE LA PRUEBA $number$ext, Villa","portalNumber":$number,"extension":"$ext","muni":"Villa","lat":$lat,"lng":0.1}"""

private fun feature(name: String, city: String? = null, rest: String = "", at: String = "10.0,50.0") =
    """{"geometry":{"coordinates":[$at]},"properties":{"name":"$name"${city?.let { ""","city":"$it"""" }.orEmpty()}${if (rest.isEmpty()) "" else ",$rest"}}}"""

private fun answer(vararg features: String) = """{"features":[${features.joinToString(",")}]}""".encodeToByteArray()

class OnlineTest {
    @Test fun theAskedAddressFoundOnlineComesFirst() {
        val at = listOf(53.55, 9.99)
        fun web(name: String, area: String = "Hamburg", kind: String = "address") = OnlineHit(Hit(name, area, kind, at), Source.PHOTON)
        val local = listOf(Hit("Jungfernstieg 7", "Neustadt, Hamburg", "address", at, missing = "3a"))
        val neighbour = web("Jungfernstieg 3")
        val exact = web("Jungfernstieg 3a")
        val shop = web("Laden", "Jungfernstieg 3a, Hamburg", "place")
        val elsewhere = web("Ballindamm 3a")
        val otherTown = OnlineHit(Hit("Jungfernstieg 3a", "Kiel", "address", listOf(54.32, 10.14)), Source.PHOTON)
        val q = "Jungfernstieg 3a"

        val ordered = order(q, local, Web(q, listOf(neighbour, exact, elsewhere, shop)))
        assertEquals(listOf(exact, shop), ordered.top)
        assertEquals(listOf(neighbour, elsewhere), ordered.rest)
        assertEquals(local, ordered.local)
        // Nothing is presented while the web is asked, and without an exact address all stays as it was.
        assertEquals(Ordered(emptyList(), emptyList(), emptyList()), order(q, local, Web(q, busy = true)))
        assertEquals(Ordered(emptyList(), local, listOf(neighbour)), order(q, local, Web(q, listOf(neighbour))))
        assertEquals(Ordered(emptyList(), local, emptyList()), order(q, local, null))
        // A map that has the number needs no rearranging.
        assertTrue(exactOnline(q, local[0].copy(missing = null), listOf(exact)).isEmpty())
        assertTrue(exactOnline(q, local[0], listOf(otherTown)).isEmpty())
    }

    @Test fun onlyTheRoughAreaAndKnownLanguagesGoOut() {
        val url = photonUrl("Burg & Meer", listOf(38.84267, 0.10643), "es")
        assertEquals("https://photon.komoot.io/api?q=Burg+%26+Meer&limit=6&lat=38.8&lon=0.1", url)
        assertTrue(photonUrl("x", null, "de").endsWith("&lang=de"))
        assertTrue(cartoUrl("Calle  Mayor, 3,Villa").endsWith("q=Calle+Mayor+3+Villa"))
    }

    @Test fun houseNumbersWithSuffix() {
        assertEquals(10 to "D", houseNumber("Calle Mayor 10d"))
        assertEquals(10 to "A", houseNumber("Calle Mayor 10 A, Villa"))
        assertEquals(3 to "", houseNumber("Calle 9 de Octubre 3"))
        assertNull(houseNumber("Calle Mayor"))
        assertNull(houseNumber("B12345"))
    }

    @Test fun photonHitsAreCheckedAndNamed() {
        val hits = parsePhoton(PHOTON)
        assertEquals(listOf("Castell de Dénia", "Carrer Major 3"), hits.map { it.name })
        assertEquals(listOf("castle", "address"), hits.map { it.kind })
        assertEquals("Dénia, Spain", hits[0].area)
        for (junk in listOf("", "<html>", "[]", """{"features":"x"}""")) assertTrue(junk, parsePhoton(junk.encodeToByteArray()).isEmpty())
    }

    @Test fun cartoKeepsOnlyTheAskedNumber() {
        val bytes = "[${portal(10, "A")},${portal(10, "", 38.85)},${portal(41, "D")},${portal(10, "D", type = "callejero")}]".encodeToByteArray()
        assertEquals(listOf("Calle de la Prueba 10A"), parseCarto(bytes, 10 to "A", null).map { it.name.replace("10a", "10A") })
        // There is no suffix D: 10 and 10 A remain to choose from, 41 D does not.
        assertEquals(2, parseCarto(bytes, 10 to "D", null).size)
        assertTrue(parseCarto(bytes, 11 to "", null).isEmpty())
        assertTrue(parseCarto("{}".encodeToByteArray(), 10 to "", null).isEmpty())
    }

    @Test fun cartoOnlyForNumbersInSpain() {
        val asked = mutableListOf<String>()
        fun fetch(url: String): ByteArray {
            asked += url
            return if ("cartociudad" in url) "[${portal(3, "")}]".encodeToByteArray() else PHOTON
        }
        val here = listOf(38.84, 0.1)
        // Only the municipality goes along: the district before it led the service to another end of the street.
        val local = listOf(Hit("Calle Mayor", "Raval, Villa", "street", here, missing = "3"))
        val hits = online("Calle Mayor 3", here, "de", local, ::fetch)
        assertEquals(Source.CARTO, hits.first().source)
        assertTrue(asked.last().endsWith("Calle+Mayor+3+Villa"))
        asked.clear()
        online("Burg", here, "de", emptyList(), ::fetch)
        online("Hauptstraße 3", listOf(53.55, 9.99), "de", emptyList()) { asked += it; """{"features":[]}""".encodeToByteArray() }
        assertFalse(asked.any { "cartociudad" in it })
    }

    @Test fun streetSectionsAppearOnce() {
        val street = """{"geometry":{"coordinates":[0.1,38.8]},"properties":{"name":"Calle Mayor","type":"street","city":"Villa"}}"""
        val answer = """{"features":[$street,${street.replace("38.8", "38.9")}]}""".encodeToByteArray()
        assertEquals(1, online("Calle Mayor", null, "de", emptyList()) { answer }.size)
    }

    @Test fun noAnswerAtAllIsAnError() {
        assertThrows(IOException::class.java) { online("x y z", null, "de", emptyList()) { throw IOException("weg") } }
        assertTrue(online("Burg", null, "de", emptyList()) { null }.isEmpty())
    }

    @Test fun onlineOnlyWhenTheMapsFallShort() {
        fun hit(name: String, kind: String = "place", missing: String? = null) = Hit(name, "Dénia", kind, listOf(0.0, 0.0), missing = missing)
        assertTrue(needsOnline("x", emptyList()))
        assertTrue(needsOnline("Calle Mayor 10d", listOf(hit("Calle Mayor", "street", "10D"))))
        assertFalse(needsOnline("castell denia", listOf(hit("Castell de Dénia", "castle"))))
        assertFalse(needsOnline("calle campo 3", listOf(hit("Carrer Campo 3", "address"))))
        assertFalse(needsOnline("Strand", listOf(hit("Platja A", "beach"), hit("Platja B", "beach"))))
        assertFalse(needsOnline("38.8426, 0.1064", listOf(hit("38.8426, 0.1064", "coordinate"))))
        // Fuzzy matches that have nothing to do with the input.
        assertTrue(needsOnline("Brandenburger Tor", listOf(hit("Torre del Consell", "peak"), hit("Carrer Campo Torres", "street"))))
        // The core says that a word found nothing: ask, whatever the hit looks like.
        assertTrue(needsOnline("Hamburg Rathaus", listOf(hit("Rathaus").copy(partial = true))))
        // Short brands are whole words, and a number stands in the name.
        assertTrue(needsOnline("dm Dénia", listOf(hit("Dmitri-Schule", "school"), hit("Dmitri-Halle", "school"))))
        assertFalse(needsOnline("dm Dénia", listOf(hit("dm-drogerie markt", "shop"))))
        assertFalse(needsOnline("Bar", listOf(hit("Zum Anker", "bar"), hit("Kneipe", "bar"))))
        assertTrue(needsOnline("Straße des 17. Juni 135", listOf(hit("Brücke des 18. Juni", "bridge"))))
        assertFalse(needsOnline("Moenckebergstrasse 7", listOf(hit("Mönckebergstraße 7", "address"))))
    }

    @Test fun aKindInFrontOfTheNameStaysLocal() {
        val soho = listOf(Hit("Soho", "Dénia", "bar", listOf(38.8, 0.1)), Hit("Simo Barber Shop", "Barri Faroleta, Dénia", "shop", listOf(38.8, 0.1)))
        assertFalse(needsOnline("bar soho", soho))
        assertEquals("Soho", enterTarget("bar soho", soho, emptyList())?.name)
        assertEquals(listOf("Soho", "Simo Barber Shop"), ranked("bar soho", soho, null).map { it.first.name })
    }

    @Test fun aSmallTownFarAwayDoesNotReplaceWhatIsHere() {
        val local = listOf(Hit("Salon du Bloc", "Hamburg", "sports", listOf(53.6, 9.9)), Hit("Svenos Salon", "Hamburg", "shop", listOf(53.6, 9.9)))
        fun town(name: String, value: String, at: String) = feature(name, rest = """"type":"city","osm_value":"$value"""", at = at)
        val far = online("Salon", listOf(53.55, 9.99), "de", local) { answer(town("Salon", "town", "76.0,30.0"), town("Salon-de-Provence", "town", "5.1,43.6")) }
        assertEquals("Salon du Bloc", enterTarget("Salon", local, far)?.name)
        // Still on offer, below the own hits.
        assertEquals(listOf("Salon du Bloc", "Svenos Salon", "Salon", "Salon-de-Provence"), ranked("Salon", local, Web("Salon", far)).map { it.first.name })
        // Near enough, or a city.
        assertEquals("Salon", enterTarget("Salon", local, online("Salon", listOf(53.55, 9.99), "de", local) { answer(town("Salon", "town", "9.7,50.5")) })?.name)
        assertEquals("Salon", enterTarget("Salon", local, online("Salon", listOf(53.55, 9.99), "de", local) { answer(town("Salon", "city", "76.0,30.0")) })?.name)
    }

    @Test fun aServiceThatFailsIsNotAskedAgain() {
        val asked = mutableListOf<String>()
        assertThrows(IOException::class.java) { online("Calle Mayor 3, 03111 Vila", listOf(38.84, 0.1), "es") { asked += it; throw IOException("weg") } }
        assertEquals(listOf("photon.komoot.io", "www.cartociudad.es"), asked.map { it.substringAfter("//").substringBefore('/') })
        asked.clear()
        assertThrows(IOException::class.java) { online("Fulda Hbf", null, "de") { asked += it; throw IOException("weg") } }
        assertEquals(1, asked.size)
    }

    @Test fun townsOutsideTheMapsAreFound() {
        val local = listOf(Hit("Kieler Straße", "Hamburg", "street", listOf(53.6, 9.9)))
        assertFalse(needsOnline("Kiel", local))
        assertTrue(asksTown("Kiel", local))
        assertFalse(asksTown("Kiel 24103", local))
        assertFalse(asksTown("Kiel", listOf(Hit("Kiel", "", "place", listOf(54.3, 10.1)))))
        val town = """"type":"city","osm_value":"%s","countrycode":"DE""""
        val asked = mutableListOf<String>()
        val hits = online("Halle", null, "de", local.map { it.copy(name = "Halle B") }) {
            asked += it
            answer(
                feature("Halle", rest = town.format("village")), feature("Halle an der Ems", rest = town.format("town"), at = "8.4,52.0"),
                feature("Halle (Saale)", rest = town.format("city"), at = "12.0,51.5"), feature("Hallenberg", rest = town.format("town"), at = "8.6,51.1"),
            )
        }
        assertTrue("&layer=city" in asked.single())
        assertEquals(listOf("Halle (Saale)", "Halle an der Ems"), hits.map { it.hit.name })
        assertEquals("Halle (Saale)", enterTarget("Halle", listOf(Hit("Halle B", "Hamburg", "place", listOf(53.6, 9.9))), hits)?.name)
        // The beaches around, not a town called so.
        val beaches = listOf("A", "B").map { Hit("Platja $it", "", "beach", listOf(38.8, 0.1)) }
        val strand = listOf(OnlineHit(Hit("Strand", "Norge", "place", listOf(59.0, 6.0)), Source.PHOTON, town = true))
        assertEquals("Platja A", enterTarget("Strand", beaches, strand)?.name)
        assertEquals(Ordered(emptyList(), beaches, strand), order("Strand", beaches, Web("Strand", strand)))
        // The maps have an answer: no net is no error then.
        assertTrue(online("Kiel", null, "de", local) { throw IOException("weg") }.isEmpty())
    }

    @Test fun whatPhotonMissesIsAskedOnceMore() {
        fun asked(q: String, vararg first: String, then: String): Pair<List<String>, List<OnlineHit>> {
            val urls = mutableListOf<String>()
            val hits = online(q, null, "de") { url ->
                if ("layer=" in url) return@online answer()
                urls += url
                if (urls.size == 1) answer(*first) else answer(then)
            }
            return urls to hits
        }
        val station = asked("Fulda Hbf", feature("Hohes Brauhaus", "Fulda"), then = feature("Fulda", "Fulda", """"street":"Am Bahnhof","osm_value":"station""""))
        assertTrue(station.first.last().contains("q=Fulda+Bahnhof&") && station.first.last().contains("osm_tag=railway%3Astation"))
        assertEquals("Fulda", enterTarget("Fulda Hbf", emptyList(), station.second)?.name)
        assertTrue(asked("Muster & Cie. KG Gütersloh", feature("Muster", "München"), then = feature("Muster", "Gütersloh", at = "8.3,51.9")).first.last().contains("q=Muster+G%C3%BCtersloh&"))
        assertTrue(asked("Media Markt Fulda", feature("MediaMarkt", "Backnang"), then = feature("MediaMarkt", "Fulda", at = "9.6,50.5")).first.last().contains("q=MediaMarkt+Fulda&"))
        // Found at once, or nothing to rewrite: one question.
        assertEquals(1, asked("Hbf Fulda", feature("Fulda Hauptbahnhof", "Fulda"), then = "").first.size)
        assertEquals(1, asked("Burg Fulda", feature("Burg", "Kassel"), then = "").first.size)
    }

    @Test fun shopsAreFoundByNameAndAddress() {
        val shop = feature("Edeka", "Fulda", """"street":"Musterstraße","housenumber":"3","locality":"Westend"""")
        val hits = online("Edeka, Musterstraße 3, 36037 Fulda", null, "de") { answer(shop) }
        assertEquals("Musterstraße 3" to "Edeka, Fulda", hits.single().hit.let { it.name to it.area })
        assertEquals(hits.single().hit, enterTarget("Edeka, Musterstraße 3, 36037 Fulda", emptyList(), hits))
        assertEquals("Westend, Fulda", online("Musterstrasse 3 Westend", null, "de") { answer(shop) }.single().hit.area)
    }

    @Test fun fullSpanishAddresses() {
        fun house(muni: String, code: String) = """{"type":"portal","address":"PARTIDA EXEMPLE 72, Barri ($muni)","portalNumber":72,"muni":"$muni","province":"Alacant/Alicante","postalCode":"$code","lat":38.8,"lng":0.1}"""
        val asked = mutableListOf<String>()
        fun ask(q: String, found: String, on: (String) -> Boolean): List<OnlineHit> {
            asked.clear()
            return online(q, null, "en") { url ->
                if ("cartociudad" !in url) return@online answer(feature("", "Vila", """"street":"Carrer Altre","housenumber":"72","countrycode":"ES","postcode":"03111""""))
                asked += url.substringAfter("&q=")
                "[${if (on(url)) found else ""}]".encodeToByteArray()
            }
        }
        // The postcode filters; neither it nor province or country stand in the text.
        val q = "Partida Exemple, 72, 03111, Alicante, Spain"
        val hits = ask(q, house("Vila", "03111")) { "filter" in it }
        assertEquals(listOf("Partida+Exemple+72&cod_postal_filter=03111"), asked)
        assertEquals("Partida Exemple 72", enterTarget(q, emptyList(), hits)?.name)
        assertEquals("Alacant/Alicante, Vila", hits.first().hit.area)
        // Then the town, then the street alone.
        val far = ask("Partida Exemple 72, 03111 Vila, Alicante, Spain", house("Altra", "03555")) { url -> url.endsWith("Exemple+72") }
        assertEquals(listOf("Partida+Exemple+72&cod_postal_filter=03111", "Partida+Exemple+72+Vila", "Partida+Exemple+72"), asked)
        assertNull(enterTarget("Partida Exemple 72, 03111 Vila, Alicante, Spain", emptyList(), far))
        // The street itself before one that has a word more.
        val two = house("Vila", "03111").let { "${it.replace("EXEMPLE", "MIQUEL EXEMPLE")},$it" }
        assertEquals("Partida Exemple 72", enterTarget(q, emptyList(), ask(q, two) { true })?.name)
        // The same number somewhere else, by its postcode, is offered but never opened.
        val other = ask(q, house("Altra", "03555")) { url -> url.endsWith("Exemple+72") }
        assertTrue(other.single { it.source == Source.CARTO }.elsewhere)
        assertNull(enterTarget(q, emptyList(), other))
    }

    @Test fun enterNeverJumpsBlindly() {
        fun web(name: String, area: String = "", kind: String = "place") = OnlineHit(Hit(name, area, kind, listOf(50.0, 9.0)), Source.PHOTON)
        assertNull(enterTarget("Mirador del Bosc Est, 03111 Vila, Alicante, Spain", emptyList(), listOf(web("Mirador Alt", "Vila"), web("el Bosc", "Vila"))))
        assertEquals("München", enterTarget("Munich", emptyList(), listOf(web("München")))?.name)
        // Not every number is one of a house.
        val terminal = web("Terminal 2", "Flughafen München")
        assertEquals(terminal.hit, enterTarget("Flughafen München Terminal 2", emptyList(), listOf(web("Terminalstraße 2", "Flughafen München", "address"), terminal)))
        // The map has that street here: the same one in another town is not meant.
        val here = Hit("Musterweg", "Hamburg", "street", listOf(53.5, 10.0), missing = "9")
        assertNull(enterTarget("Musterweg 9", listOf(here), listOf(web("Musterweg 9", "Kiel", "address"))))
        // A brand of two letters goes before what only begins alike, on the phone and in the car.
        val lookalike = listOf(Hit("Dmitri-Schule", "Fulda", "school", listOf(50.5, 9.7)))
        val dm = web("dm", "Fulda")
        assertEquals(dm.hit, enterTarget("dm Fulda", lookalike, listOf(dm)))
        assertNull(enterTarget("dm Fulda", lookalike, emptyList()))
        assertEquals(listOf("dm", "Dmitri-Schule"), ranked("dm Fulda", lookalike, Web("dm Fulda", listOf(dm))).map { it.first.name })
    }

    @Test fun enterNeedsEveryWordOfTheQuery() {
        val prado = Hit("Museo Nacional del Prado", "Madrid, Spain", "museum", listOf(0.0, 0.0))
        assertTrue(covers("Madrid Prado", prado))
        fun hit(name: String, area: String, kind: String = "place", country: String? = null) = Hit(name, area, kind, listOf(0.0, 0.0), countryCode = country)
        for ((q, h) in listOf(
            "Musterstrasse 12 Karlsruhe" to hit("Musterstraße 12", "Karlsruhe", "address"),
            "Koenigsallee 6 Duesseldorf" to hit("Königsallee 6", "Düsseldorf", "address"),
            "Mc Donalds Fulda" to hit("McDonald’s", "Fulda"),
            "A.T.U Fulda" to hit("ATU", "Fulda"),
            "C&A Fulda" to hit("C&A", "Fulda"),
            "Beispiel & Co. KG Fulda" to hit("Beispiel GmbH", "Fulda"),
            "Fulda Hbf" to hit("Fulda", "Am Bahnhof 3, Fulda", "station"),
            "Plaza Mayor 3, Villa, Spain" to hit("Plaza Mayor 3", "Villa, España", "address", "ES"),
        )) assertTrue(q, covers(q, h))
        for ((q, h) in listOf(
            "Obi Fulda" to hit("Obinger Weg", "Fulda", "street"),
            "Hamburg Hbf" to hit("Hamburg Dammtor", "Hamburg", "station"),
            "Muster KG Fulda" to hit("Beispiel KG", "Carl-Muster-Straße, Fulda"),
            "Plaza Mayor 3, Villa, Portugal" to hit("Plaza Mayor 3", "Villa, España", "address", "ES"),
        )) assertFalse(q, covers(q, h))
        assertFalse(covers("Hamburg Rathaus", Hit("Rathaus", "Dénia", "place", listOf(0.0, 0.0))))
    }
}
