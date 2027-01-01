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
    // Some receivers report exactly 0 without a course.
    bearing = if (hasBearing() && bearing != 0f) bearing.toDouble() else null,
    elapsedMs = elapsedRealtimeNanos / 1_000_000,
)

/** Locations straight from the system, without Play services. Without permission the flow stays empty. */
@SuppressLint("MissingPermission")
fun fixes(ctx: Context, everyMs: Long): Flow<Fix> = callbackFlow {
    val lm = ctx.getSystemService(LocationManager::class.java)
    // „fused“ is part of the system since Android 12; before that GPS plus network for the first fix.
    val want = if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER)
    else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
    var gps = 0L
    val l = LocationListener { p ->
        // If GPS arrives regularly, the coarser sources are only interference.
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
