package io.github.norobb.longcut.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import io.github.norobb.longcut.core.Fix
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull

fun canLocate(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

fun Location.toFix() = Fix(
    at = listOf(latitude, longitude),
    acc = if (hasAccuracy()) accuracy.toDouble() else 50.0,
    t = time,
    speed = if (hasSpeed()) speed.toDouble() else null,
    // Manche Empfänger melden ohne Kurs genau 0.
    bearing = if (hasBearing() && bearing != 0f) bearing.toDouble() else null,
    elapsedMs = elapsedRealtimeNanos / 1_000_000,
)

/** Standorte direkt vom System, ohne Play-Dienste. Ohne Berechtigung bleibt der Fluss leer. */
@SuppressLint("MissingPermission")
fun fixes(ctx: Context, everyMs: Long): Flow<Fix> = callbackFlow {
    val lm = ctx.getSystemService(LocationManager::class.java)
    // „fused“ gehört seit Android 12 zum System; davor GPS plus Netz für den ersten Treffer.
    val want = if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER)
    else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
    var gps = 0L
    val l = LocationListener { p ->
        // Kommt GPS regelmäßig, sind die gröberen Quellen nur noch Störung.
        if (p.provider == LocationManager.GPS_PROVIDER) gps = p.elapsedRealtimeNanos
        if (p.provider == LocationManager.GPS_PROVIDER || p.elapsedRealtimeNanos - gps > 5_000_000_000) trySend(p.toFix())
    }
    if (canLocate(ctx)) {
        val known = lm.allProviders
        want.filter { it in known }.forEach { p ->
            // Asked for more than once a second, a receiver that can do it delivers more often; the others stay at theirs.
            if (Build.VERSION.SDK_INT >= 31) lm.requestLocationUpdates(
                p, LocationRequest.Builder(everyMs).setMinUpdateIntervalMillis(everyMs / 2).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), ctx.mainExecutor, l,
            ) else lm.requestLocationUpdates(p, everyMs, 0f, l, Looper.getMainLooper())
        }
        want.filter { it in known }.mapNotNull(lm::getLastKnownLocation).maxByOrNull { it.time }?.let { trySend(it.toFix()) }
    }
    awaitClose { lm.removeUpdates(l) }
}

/** A position of now, not the last one of yesterday; after [waitMs] any that is known. Null without permission or signal. */
suspend fun freshFix(ctx: Context, waitMs: Long, maxAgeMs: Long = 20_000): Fix? {
    var old: Fix? = null
    return withTimeoutOrNull(waitMs) { fixes(ctx, 1_000).onEach { old = it }.first { SystemClock.elapsedRealtime() - it.elapsedMs < maxAgeMs } } ?: old
}
