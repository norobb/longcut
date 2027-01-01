package io.github.norobb.longcut.map

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * South, west, north, east from the header of a PMTiles file (version 3, from byte 102: west, south, east, north in
 * 1e-7 degrees).
 */
fun tileBounds(path: String): DoubleArray? = runCatching {
    val head = ByteArray(118)
    RandomAccessFile(path, "r").use { it.readFully(head) }
    check(String(head, 0, 7) == "PMTiles" && head[7].toInt() == 3)
    val b = ByteBuffer.wrap(head, 102, 16).order(ByteOrder.LITTLE_ENDIAN)
    val (w, s, e, n) = List(4) { b.int / 1e7 }
    doubleArrayOf(s, w, n, e)
}.getOrNull()

/** Only a view that no region fully contains needs network tiles. `view` like `boxes`: south, west, north, east. */
fun needsOnline(view: DoubleArray, boxes: List<DoubleArray>) =
    boxes.none { it[0] <= view[0] && it[1] <= view[1] && it[2] >= view[2] && it[3] >= view[3] }

/** Is part of a region inside the view? Only then does the map name its source. */
fun touches(view: DoubleArray, boxes: List<DoubleArray>) =
    boxes.any { it[0] < view[2] && it[2] > view[0] && it[1] < view[3] && it[3] > view[1] }

fun boxesJson(boxes: List<DoubleArray>) = boxes.joinToString(",", """{"type":"FeatureCollection","features":[""", "]}") { (s, w, n, e) ->
    """{"type":"Feature","properties":{},"geometry":{"type":"Polygon","coordinates":[[[$w,$s],[$e,$s],[$e,$n],[$w,$n],[$w,$s]]]}}"""
}
