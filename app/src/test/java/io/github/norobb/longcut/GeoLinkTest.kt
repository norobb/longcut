package io.github.norobb.longcut

import io.github.norobb.longcut.geo.GeoTarget
import io.github.norobb.longcut.geo.onEarth
import io.github.norobb.longcut.geo.parseGeo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeoLinkTest {
    private val denia = listOf(38.8404, 0.1057)

    @Test fun points() {
        assertEquals(GeoTarget(denia), parseGeo("geo:38.8404,0.1057"))
        assertEquals(GeoTarget(denia), parseGeo("geo:38.8404,0.1057,12;u=35?z=15"))
        assertEquals(GeoTarget(denia, "Castell (Nord)"), parseGeo("geo:0,0?q=38.8404,0.1057(Castell%20(Nord))"))
        assertEquals(GeoTarget(denia), parseGeo("geo:0,0?z=3&q=38.8404%2C0.1057"))
        assertEquals(GeoTarget(listOf(-33.5, -70.0)), parseGeo("geo:-33.5,-70"))
        assertEquals(GeoTarget(denia), parseGeo("google.navigation:q=38.8404,0.1057&mode=w"))
    }

    @Test fun onlyPointsOnEarth() {
        assertEquals(denia, onEarth(denia[0], denia[1]))
        for ((lat, lon) in listOf(Double.NaN to 0.0, 0.0 to Double.NaN, 91.0 to 0.0, 0.0 to Double.POSITIVE_INFINITY)) assertNull(onEarth(lat, lon))
    }

    @Test fun searches() {
        assertEquals(GeoTarget(text = "Planten un Blomen"), parseGeo("geo:0,0?q=Planten+un+Blomen"))
        assertEquals(GeoTarget(text = "Café (Hafen)"), parseGeo("geo:53.5,9.9?q=Caf%C3%A9%20(Hafen)"))
        assertEquals(GeoTarget(text = "Carrer de la Mar 3"), parseGeo("google.navigation:q=Carrer+de+la+Mar+3"))
        assertEquals(200, parseGeo("geo:0,0?q=" + "a".repeat(5000))!!.text!!.length)
    }

    @Test fun nonsense() {
        for (s in listOf(
            "", "geo:", "geo:0,0", "geo:abc", "geo:38.8", "geo:91,0", "geo:0,181", "geo:NaN,NaN",
            "geo:0,0?q=", "geo:0,0?q=99,200", "geo:0,0?q=%zz", "google.navigation:", "https://example.org/?q=1,2",
        )) assertNull(s, parseGeo(s))
    }
}
