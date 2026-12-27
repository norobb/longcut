package io.github.norobb.longcut.map

import io.github.norobb.longcut.core.LatLon
import kotlinx.serialization.json.JsonPrimitive

enum class TrafficKind { JAM, ROADWORKS, CLOSED, ACCIDENT, HAZARD }

/** Verkehrsmeldung entlang eines Straßenstücks. */
data class Traffic(val line: List<LatLon>, val kind: TrafficKind)

data class SpeedCamera(val at: LatLon)

enum class ShopCategory { SUPERMARKET, BAKERY, PHARMACY, FUEL, CHARGING, PARKING, OTHER }

/** `id` kommt beim Antippen zurück. */
data class Shop(val id: String, val at: LatLon, val category: ShopCategory, val name: String = "")

private fun collection(f: List<String>) = f.joinToString(",", """{"type":"FeatureCollection","features":[""", "]}")
private fun text(s: String) = JsonPrimitive(s).toString()
private fun point(at: LatLon, props: String) = """{"type":"Feature","properties":{$props},"geometry":{"type":"Point","coordinates":[${at[1]},${at[0]}]}}"""

fun trafficJson(list: List<Traffic>) = collection(
    list.filter { it.line.isNotEmpty() }.map { t ->
        // Many reports are a single spot: a sign without a line.
        if (t.line.size == 1) return@map point(t.line[0], """"kind":"${t.kind.name}"""")
        val line = t.line.joinToString(",", "[", "]") { "[${it[1]},${it[0]}]" }
        """{"type":"Feature","properties":{"kind":"${t.kind.name}"},"geometry":{"type":"LineString","coordinates":$line}}"""
    },
)

fun camerasJson(list: List<SpeedCamera>) = collection(list.map { point(it.at, "") })

fun shopsJson(list: List<Shop>) = collection(list.map { point(it.at, """"id":${text(it.id)},"name":${text(it.name)},"icon":"shop-${it.category.name}"""") })
