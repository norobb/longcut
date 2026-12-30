package io.github.norobb.longcut

import android.app.Application
import android.net.ConnectivityManager
import io.github.norobb.longcut.core.Camera
import io.github.norobb.longcut.core.CameraReq
import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Meta
import io.github.norobb.longcut.data.Store
import io.github.norobb.longcut.data.regionRoot
import io.github.norobb.longcut.data.KeyVault
import io.github.norobb.longcut.data.keepCrashes
import io.github.norobb.longcut.live.AutobahnSource
import io.github.norobb.longcut.live.BisonFuteSource
import io.github.norobb.longcut.live.CameraList
import io.github.norobb.longcut.live.DgtSource
import io.github.norobb.longcut.live.SctSource
import io.github.norobb.longcut.live.LiveRepository
import io.github.norobb.longcut.live.NdwSource
import io.github.norobb.longcut.live.NycSpeedSource
import io.github.norobb.longcut.live.TomTomSource
import io.github.norobb.longcut.live.withListed
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.nav.allowedCameras
import io.github.norobb.longcut.widget.PlacesWidget
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre

const val TOMTOM_FILE = "tomtom.bin"

class App : Application() {
    val store by lazy { Store(this) { PlacesWidget.refresh(this) } }
    /** Einmal je Prozess: Oberfläche und Führungsdienst teilen sich den Kern. */
    val core by lazy { Core(regionRoot(this)) }

    val regionLoader by lazy { io.github.norobb.longcut.data.RegionLoader(regionRoot(this)) { core.reload() } }

    /** New map data, by itself: only while it costs nothing and nobody is being guided. */
    fun updateRegions() {
        val net = getSystemService(ConnectivityManager::class.java)
        regionLoader.autoUpdate(File(noBackupFilesDir, "regions.checked")) {
            !store.settings().autoRegions || net.isActiveNetworkMetered || Guide.state.value != null
        }
    }

    val updater by lazy { Updater(this) }

    /** Autobahnen der geplanten oder laufenden Fahrt; mehr fragt die Autobahn GmbH nicht ab. */
    @Volatile var motorways = emptyList<String>()

    /** Planung und Führung teilen sich Meldungen und Zwischenspeicher. Der TomTom-Schlüssel wird je Abruf gelesen. */
    val live by lazy {
        LiveRepository(
            listOf(
                AutobahnSource({ motorways }), DgtSource(), SctSource(), BisonFuteSource(), NdwSource(), NycSpeedSource(),
                TomTomSource({ KeyVault(File(filesDir, TOMTOM_FILE)).loadText().orEmpty() }),
            ),
        )
    }

    val cameraList by lazy { CameraList(filesDir) }

    /** Only where it is switched on. Blocking. True if the list is new. */
    fun updateCameras() = store.settings().cameraList && cameraList.refresh()

    /** The downloaded regions with every camera known there, for the maps of phone and car. Which may be shown says [allowedCameras]. */
    val cameras = MutableStateFlow(emptyList<Meta>() to emptyList<Camera>())

    suspend fun loadCameras(regions: List<Meta>) {
        val found = regions.flatMap { try { core.cameras(CameraReq(bbox = it.bbox)) } catch (_: CoreError) { emptyList() } }.distinctBy { it.at }
        cameras.value = regions to if (!store.settings().cameraList) found else withContext(Dispatchers.IO) { withListed(found, cameraList.all()) }
    }

    override fun onCreate() {
        super.onCreate()
        keepCrashes(filesDir)
        // Auch Auto und Widget zeigen Entfernungen: die gewählten Einheiten gelten ab dem Start.
        store
        MapLibre.getInstance(this)
    }
}
