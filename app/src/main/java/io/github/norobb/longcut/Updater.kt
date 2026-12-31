package io.github.norobb.longcut

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.norobb.longcut.data.CI_URL
import io.github.norobb.longcut.data.INSTALLED
import io.github.norobb.longcut.data.LATEST_URL
import io.github.norobb.longcut.data.Release
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.channel
import io.github.norobb.longcut.data.installable
import io.github.norobb.longcut.data.waitsForRelease
import io.github.norobb.longcut.data.RegionException
import io.github.norobb.longcut.data.fetch
import io.github.norobb.longcut.data.latest
import io.github.norobb.longcut.data.parseRelease
import io.github.norobb.longcut.data.sha256
import io.github.norobb.longcut.nav.Guide
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** NET: GitHub nicht erreichbar. BAD: Datei passt nicht. OLDER: lower versionCode. INSTALL: Android hat abgelehnt. */
enum class UpdateError { NET, BAD, OLDER, INSTALL }

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    /** The normal build is older than the installed CI build: it comes with the next release. */
    data object NextRelease : UpdateState
    data class Available(val release: Release) : UpdateState
    /** [progress]: 0 to 1. */
    data class Downloading(val release: Release, val progress: Float = 0f) : UpdateState
    data class Ready(val release: Release) : UpdateState
    /** Being written for Android's installer, which takes a moment; [Ready] again once handed over. */
    data class Installing(val release: Release) : UpdateState
    /** [release]: what was being fetched or installed, so the dialog can say what went wrong and offer it again. */
    data class Failed(val error: UpdateError, val release: Release? = null) : UpdateState
}

private const val DAY_MS = 24 * 3600_000L

/** Sucht, lädt und prüft neue Fassungen. Installiert wird nur auf einen Tipp und nie während einer Führung. */
class Updater(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(app.cacheDir, "update")
    /** Counts checks: what an earlier one, for another kind of build, still finds or loads no longer matters. */
    @Volatile private var turn = 0

    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    /** „Später“: bis zum nächsten Start nicht mehr melden. */
    var dismissed by mutableStateOf(false)

    /** The installed app, copied for the installer (see [enableForCar]); large, so gone at the next start. */
    private val selfCopy = File(app.cacheDir, "share/longcut.apk")

    init {
        scope.launch { selfCopy.delete() }
    }

    private fun apk(r: Release) = File(dir, "${r.sha256}.apk")
    /** Gemerkt, damit eine unpassende Ausgabe nicht bei jedem Start erneut geladen wird. */
    private fun bad(r: Release) = File(dir, "${r.sha256}.bad")

    /** `manual` = auf Tipp; sonst höchstens einmal am Tag und nur mit eingeschaltetem „automatisch“. */
    fun check(manual: Boolean, settings: Settings) {
        // Play updates the app itself; without a check nothing else here can be reached.
        if (BuildConfig.PLAY) return
        val auto = settings.autoUpdate
        val want = settings.channel()
        val busy = state
        if (Guide.state.value != null || busy is UpdateState.Installing || busy is UpdateState.Downloading && busy.release.channel == want) return
        if (!manual && (!auto || busy is UpdateState.Checking)) return
        val mine = ++turn
        if (manual) { dismissed = false; state = UpdateState.Checking }
        scope.launch {
            dir.mkdirs()
            /** Die letzte Antwort; ihr Alter sagt, wann zuletzt gefragt wurde. */
            fun answer(name: String, url: String): ByteArray {
                val cache = File(dir, name)
                val age = System.currentTimeMillis() - cache.lastModified()
                // An answer from before this installation may rank an older build above the installed one.
                val outdated = cache.lastModified() < app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
                return if (manual || !cache.exists() || outdated || age !in 0 until DAY_MS) (latest(url) ?: ByteArray(0)).also { cache.writeBytes(it) }
                else cache.readBytes()
            }
            // The CI channel needs both: it offers whichever is newer.
            val (released, built) = try {
                answer("latest.json", LATEST_URL) to (if (want.ci) answer("ci.json", CI_URL) else null)
            } catch (_: IOException) {
                if (manual && mine == turn) state = UpdateState.Failed(UpdateError.NET)
                return@launch
            }
            if (mine != turn) return@launch
            val release = parseRelease(released, built, want, INSTALLED)
            // Alte Pakete wegräumen.
            dir.listFiles()?.filter { it.extension != "json" && it.nameWithoutExtension != release?.sha256 }?.forEach { it.delete() }
            state = when {
                release == null -> if (waitsForRelease(release, want, INSTALLED)) UpdateState.NextRelease else UpdateState.Current
                apk(release).length() == release.size -> UpdateState.Ready(release)
                else -> UpdateState.Available(release)
            }
            val unmetered = !app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
            if (release != null && auto && unmetered && state is UpdateState.Available && !bad(release).exists()) download(release)
        }
    }

    fun download(r: Release) {
        if (state is UpdateState.Downloading || Guide.state.value != null) return
        val mine = turn
        state = UpdateState.Downloading(r)
        scope.launch {
            val part = File(dir, "${r.sha256}.part")
            val result = try {
                dir.mkdirs()
                var percent = 0L
                fetch(r.url, part, r.size, { if (mine != turn) throw IOException("superseded") }) { have ->
                    // Only whole steps, so the screen is not redrawn for every block.
                    val now = have * 100 / r.size
                    if (now != percent && mine == turn) {
                        percent = now
                        state = UpdateState.Downloading(r, now / 100f)
                    }
                }
                val wrong = if (sha256(part) != r.sha256) UpdateError.BAD else misfit(part, r.sameCode)
                if (wrong != null || !part.renameTo(apk(r))) {
                    part.delete()
                    bad(r).createNewFile()
                    UpdateState.Failed(wrong ?: UpdateError.BAD, r)
                } else UpdateState.Ready(r)
            } catch (_: RegionException) {
                UpdateState.Failed(UpdateError.BAD, r)
            } catch (_: IOException) {
                UpdateState.Failed(UpdateError.NET, r)
            }
            if (mine == turn) state = result
        }
    }

    /** Dieselbe App und dasselbe Zertifikat wie installiert, und eine Nummer, die Android nimmt; null = passt. */
    private fun misfit(f: File, sameCode: Boolean): UpdateError? {
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val pm = app.packageManager
        val old = pm.getPackageInfo(app.packageName, flags)
        val new = pm.getPackageArchiveInfo(f.path, flags) ?: return UpdateError.BAD
        @Suppress("DEPRECATION")
        fun signers(p: PackageInfo) = (p.signingInfo?.apkContentsSigners ?: p.signatures).orEmpty().map { it.toCharsString() }.toSet()
        return when {
            new.packageName != app.packageName || signers(new).isEmpty() || signers(new) != signers(old) -> UpdateError.BAD
            installable(new.longVersionCode, old.longVersionCode, sameCode) -> null
            new.longVersionCode < old.longVersionCode -> UpdateError.OLDER
            else -> UpdateError.BAD
        }
    }

    fun install(r: Release) {
        if (Guide.state.value != null || state is UpdateState.Installing) return
        state = UpdateState.Installing(r)
        scope.launch {
            // Kept in the car: an app Android Auto takes now is updated the same way, as long as Shizuku can.
            if (CarInstall.accepted(app) && CarInstall.ready() && installAsPlay(apk(r))) return@launch handedOver(r)
            try {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("longcut.apk", 0, r.size).use { out ->
                        apk(r).inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    // Veränderlich, weil das System den Stand hineinschreibt; das Ziel steht fest.
                    val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val done = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                    session.commit(done.intentSender)
                }
                handedOver(r)
            } catch (_: IOException) {
                state = UpdateState.Failed(UpdateError.INSTALL, r)
            } catch (_: SecurityException) {
                state = UpdateState.Failed(UpdateError.INSTALL, r)
            }
        }
    }

    /** Through Shizuku, as if from Play: the only way into Android Auto. Never during guidance, never in a Play build. */
    private suspend fun installAsPlay(apk: File) =
        !BuildConfig.PLAY && Guide.state.value == null && CarInstall.install(app, apk)

    /** The installed app, installed over itself; false if Android's installer did not come up. */
    suspend fun enableForCar(): Boolean = withContext(Dispatchers.IO) {
        val info = app.applicationInfo
        // One file only: a split installation cannot be handed over like this.
        if (info.splitSourceDirs?.isNotEmpty() == true) return@withContext false
        try {
            selfCopy.parentFile?.mkdirs()
            File(info.sourceDir).copyTo(selfCopy, overwrite = true)
        } catch (_: IOException) {
            return@withContext false
        }
        installAsPlay(selfCopy)
    }

    fun failed() {
        val release = (state as? UpdateState.Installing)?.release ?: (state as? UpdateState.Ready)?.release
        state = UpdateState.Failed(UpdateError.INSTALL, release)
    }

    /** The rest is Android's: it may ask, be dismissed or never answer, so "Install" has to work again. */
    private fun handedOver(r: Release) {
        if ((state as? UpdateState.Installing)?.release == r) state = UpdateState.Ready(r)
    }
}

/** Antwort des Paket-Installers: nachfragen lassen oder den Fehler zeigen. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> (ctx.applicationContext as App).updater.failed()
        }
    }
}
