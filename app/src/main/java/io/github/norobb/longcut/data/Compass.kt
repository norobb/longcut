package io.github.norobb.longcut.data

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.nav.azimuth
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Worse than this, in radians, the compass is a guess. */
private const val VAGUE = 0.8f

/**
 * Where the phone points, in degrees from true north; null while that is unknown. Listens only while collected.
 * [at] gives the position for the difference between magnetic and true north.
 */
fun compass(ctx: Context, at: () -> LatLon?): Flow<Double?> = callbackFlow {
    val sensors = ctx.getSystemService(SensorManager::class.java)
    val sensor = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: sensors.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    val r = FloatArray(9)
    var place: LatLon? = null
    var declination = 0.0
    val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if ((e.values.getOrNull(4) ?: -1f) > VAGUE) { trySend(null); return }
            SensorManager.getRotationMatrixFromVector(r, e.values)
            val now = at()
            if (now != null && now != place) {
                place = now
                declination = GeomagneticField(now[0].toFloat(), now[1].toFloat(), 0f, System.currentTimeMillis()).declination.toDouble()
            }
            trySend(azimuth(r, display?.rotation ?: 0)?.let { (it + declination + 360) % 360 })
        }
        override fun onAccuracyChanged(s: Sensor, accuracy: Int) {
            if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) trySend(null)
        }
    }
    if (sensor == null) trySend(null) else sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
    awaitClose { sensors.unregisterListener(listener) }
}.conflate()
