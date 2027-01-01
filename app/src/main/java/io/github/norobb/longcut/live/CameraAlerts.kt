package io.github.norobb.longcut.live

import kotlin.math.max

enum class CameraKind { Fixed, Average }
enum class CameraDirection { Both, Forward, Backward }
enum class AlertStage { Early, Near, Passed }

/**
 * [routeM] is the position on the route, for average speed checks the start, with [endM] as the end.
 * [limitKmh] 0 means unknown.
 */
data class CameraPoint(
    val id: String,
    val routeM: Double,
    val limitKmh: Int,
    val kind: CameraKind,
    val direction: CameraDirection,
    val endM: Double? = null,
)

data class CameraAlert(
    val camera: CameraPoint,
    val distanceM: Double,
    val stage: AlertStage,
    val speeding: Boolean,
    val playTone: Boolean,
    /** Average since entry, only inside a section. */
    val averageKmh: Double? = null,
)

/** Belongs to one trip; [reset] on a new route. */
class CameraAlerts {
    private val played = mutableSetOf<Pair<String, AlertStage>>()
    private val entered = mutableMapOf<String, Pair<Double, Double>>()

    /** [timeS] is a steadily running clock in seconds. */
    fun next(
        cameras: List<CameraPoint>,
        positionM: Double,
        speedKmh: Double,
        limitKmh: Int,
        timeS: Double,
        headingForward: Boolean = true,
    ): CameraAlert? {
        val ahead = cameras.filter {
            it.direction == CameraDirection.Both || (it.direction == CameraDirection.Forward) == headingForward
        }
        ahead.firstOrNull { it.endM != null && positionM in it.routeM..it.endM }?.let { camera ->
            val (startM, startS) = entered.getOrPut(camera.id) { positionM to timeS }
            val average = averageSpeed(startM, positionM, timeS - startS)
            val limit = camera.limitKmh.takeIf { it > 0 } ?: limitKmh
            return alert(camera, camera.endM!! - positionM, AlertStage.Near, over(average ?: speedKmh, limit), average)
        }
        val prewarn = prewarningDistance(speedKmh)
        // What lies ahead takes priority; „passed“ only for announced cameras.
        val upcoming = ahead.filter { it.routeM - positionM in 0.0..prewarn }.minByOrNull { it.routeM }
        val camera = upcoming ?: ahead
            .filter { positionM - (it.endM ?: it.routeM) in 0.0..PASSED_M && warned(it.id) }
            .maxByOrNull { it.routeM } ?: return null
        val distance = camera.routeM - positionM
        val stage = when {
            upcoming == null -> AlertStage.Passed
            distance <= nearDistance(speedKmh) -> AlertStage.Near
            else -> AlertStage.Early
        }
        val limit = listOf(limitKmh, camera.limitKmh).filter { it > 0 }.minOrNull() ?: 0
        return alert(camera, max(0.0, distance), stage, over(speedKmh, limit), null)
    }

    fun reset() {
        played.clear()
        entered.clear()
    }

    private fun warned(id: String) = AlertStage.entries.any { id to it in played }

    private fun over(speedKmh: Double, limitKmh: Int) = limitKmh > 0 && speedKmh > limitKmh + 1

    private fun alert(camera: CameraPoint, distanceM: Double, stage: AlertStage, speeding: Boolean, average: Double?) =
        CameraAlert(camera, distanceM, stage, speeding, played.add(camera.id to stage), average)

    companion object {
        private const val PASSED_M = 150.0

        /** Twelve seconds of driving, at least 80 and at most 500 m. */
        fun prewarningDistance(speedKmh: Double) = (speedKmh.coerceAtLeast(0.0) / 3.6 * 12).coerceIn(80.0, 500.0)

        private fun nearDistance(speedKmh: Double) = (speedKmh.coerceAtLeast(0.0) / 3.6 * 3).coerceIn(25.0, 100.0)

        fun averageSpeed(startM: Double, endM: Double, elapsedSeconds: Double): Double? =
            if (endM <= startM || !(elapsedSeconds > 0)) null else (endM - startM) / elapsedSeconds * 3.6
    }
}
