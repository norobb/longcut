package io.github.norobb.longcut.data

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.norobb.longcut.core.AppJson
import io.github.norobb.longcut.core.Avoid
import io.github.norobb.longcut.core.Feat
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.NavState
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.live.CameraLaw
import io.github.norobb.longcut.ui.units
import io.github.norobb.longcut.voice.Gender
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** Preferences from the first start. Each acts on one or two features. */
@Serializable
enum class Like(val feats: List<Int>) {
    SEA(listOf(Feat.SEA, Feat.WATER)),
    GREEN(listOf(Feat.GREEN, Feat.FOREST)),
    HISTORIC(listOf(Feat.HISTORIC)),
    VIEW(listOf(Feat.VIEW)),
    QUIET(listOf(Feat.QUIET)),
    SHADE(listOf(Feat.TREE_SHADE, Feat.CANYON)),
}

/** [AUTO]: miles and mph only where the device or the place expects them. */
@Serializable
enum class Units { AUTO, METRIC, MILES_FEET, MILES_YARDS }

/** Destinations that are remembered. */
@Serializable
enum class Spot { HOME, WORK, SCHOOL }

/** What stands for the own position on the map while driving. */
@Serializable
enum class Vehicle { ARROW, CITY, ESTATE, SPORT, VAN, SNAIL }

@Serializable
enum class VehicleColour { BLUE, YELLOW, GREEN, RED, DARK, GREY }

/** Light or dark for the phone app; Android Auto follows the car. */
@Serializable
enum class Appearance { SYSTEM, LIGHT, DARK }

/** What the voice says; [WARNINGS] keeps closures, cameras, leaving the route and the arrival. */
enum class VoiceMode { ALL, WARNINGS, OFF }

@Serializable
enum class Volume { SOFT, NORMAL, LOUD }

@Serializable
enum class Pace(val rate: Float) { SLOW(0.88f), NORMAL(1f), FAST(1.15f) }

/** Where the car stands. It never leaves the device by itself. */
@Serializable
data class Parked(val at: LatLon, val time: Long, val name: String = "")

@Serializable
data class Settings(
    val welcomed: Boolean = false,
    val profile: Profile = Profile.FOOT,
    val likes: Set<Like> = emptySet(),
    /** Learned from feedback, −1..1 per feature. */
    val learned: List<Float> = List(Feat.COUNT) { 0f },
    /** From the image pairs of the introduction, −1..1 per feature. */
    val pictures: List<Float> = List(Feat.COUNT) { 0f },
    /** Off keeps [warningsOnly], so that the mute button brings back what was chosen. */
    val voice: Boolean = true,
    val warningsOnly: Boolean = false,
    val volume: Volume = Volume.NORMAL,
    val speakInCalls: Boolean = false,
    val pace: Pace = Pace.NORMAL,
    /** A voice of the system picked by hand; null = the best one there is. */
    val systemVoice: String? = null,
    /** Remember by itself where the car was left: on arriving by car and when it lets go of the phone. */
    val autoPark: Boolean = false,
    val vehicle: Vehicle = Vehicle.ARROW,
    val vehicleColour: VehicleColour = VehicleColour.BLUE,
    val avoid: Set<Avoid> = emptySet(),
    /** The map while being guided. */
    val mapTilt: Boolean = true,
    val headingUp: Boolean = true,
    val autoZoom: Boolean = true,
    val appearance: Appearance = Appearance.SYSTEM,
    val gender: Gender = Gender.FEMALE,
    val units: Units = Units.AUTO,
    val satellite: Boolean = false,
    /** What is on by default sends little and only on use; each can be switched off. */
    val onlineSearch: Boolean = true,
    val onlinePlaces: Boolean = true,
    /** The line that says whole sentences need an AI key was closed. */
    val aiSearchHintClosed: Boolean = false,
    val autoUpdate: Boolean = true,
    val autoRegions: Boolean = true,
    /** Which builds the updater offers: from CI, and debug ones. Null = the kind that is installed. */
    val ci: Boolean? = null,
    val debugApk: Boolean? = null,
    /** Everything below goes online or is legally delicate and stays off by default. */
    val onlineMap: Boolean = false,
    val liveTraffic: Boolean = false,
    /** Spain's official list of cameras, once a week, besides those that come with the region. */
    val cameraList: Boolean = false,
    /** Speed camera warning per country; where one is missing, [CameraLaw.enabledByDefault] applies. */
    val cameraWarn: Map<String, Boolean> = emptyMap(),
) {
    val voiceMode get() = if (!voice) VoiceMode.OFF else if (warningsOnly) VoiceMode.WARNINGS else VoiceMode.ALL
    fun withVoice(m: VoiceMode) = copy(voice = m != VoiceMode.OFF, warningsOnly = if (m == VoiceMode.OFF) warningsOnly else m == VoiceMode.WARNINGS)

    /** What a request for [profile] has to stay off. */
    fun avoiding(profile: Profile) = Avoid.entries.filter { it in avoid && (profile == Profile.CAR || !it.carOnly) }

    fun warnsAt(country: String) = cameraWarn[country] ?: CameraLaw.enabledByDefault(country)

    val taste: List<Float>
        get() = List(Feat.COUNT) { f -> (learned[f] + 0.5f * pictures[f] + if (likes.any { f in it.feats }) 0.6f else 0f).coerceIn(-1f, 1f) }
}

/** A way in the history. */
@Serializable
data class Walk(
    /** Start time in Unix milliseconds, also the key. */
    val id: Long,
    val end: Long,
    val profile: Profile,
    /** Empty for a round trip. */
    val to: String,
    val route: Route,
    val walkedM: Double,
    val arrived: Boolean,
    val liked: Boolean? = null,
    /** How far along [route] one got; `walkedM` also counts detours. Older walks only have the latter. */
    val passedM: Double = walkedM,
    /** Followed from a link: the route carries no scenery features, so it teaches nothing about taste. */
    val shared: Boolean = false,
)

/** Running guidance, so that it survives the end of the process. */
@Serializable
data class Session(
    val route: Route,
    val profile: Profile,
    val to: Hit?,
    val state: NavState?,
    val started: Long,
    /** What was travelled on earlier routes; after a recalculation [route] only begins there. */
    val done: Route? = null,
    /** Metres the core counts although they were only a GPS jump. */
    val skippedM: Double = 0.0,
    /** Intermediate stops on [route]; a recalculation keeps the ones still open. */
    val via: List<LatLon> = emptyList(),
    /** A route received in a link: leaving it leads back to it instead of replacing it. */
    val shared: Boolean = false,
    /** Metres at the start of [route] that only lead to the shared route. */
    val lead: Double = 0.0,
    /** What was wished for this trip only; a reroute asks for it again. */
    val likes: Set<Like> = emptySet(),
) {
    /** Another way or a stop makes sense. A round trip has no destination to lead to, and a shared route stays as it was sent. */
    val swappable get() = !shared && route.kind != Kind.ROUND
    val walkedM get() = ((state?.walkedM ?: 0.0) - skippedM).coerceAtLeast(0.0)
}

/** Small JSON files in private storage; writing replaces the file in one step. */
class Store(ctx: Context, private val onPlaces: () -> Unit = {}) {
    private val dir = ctx.filesDir
    private val walks = File(dir, "walks").apply { mkdirs() }

    /** UI and guidance service change the same copy, otherwise a stale copy overwrites the other. */
    private var current by mutableStateOf(read(File(dir, "settings.json"), Settings.serializer()) ?: Settings())
    init { units = current.units }

    fun settings() = current
    fun save(s: Settings) {
        current = s
        units = s.units
        write(File(dir, "settings.json"), Settings.serializer(), s)
    }

    fun recents() = read(File(dir, "recents.json"), HITS) ?: emptyList()
    fun remember(h: Hit): List<Hit> =
        (listOf(h.copy(distM = null)) + recents().filter { it.at != h.at }).take(12).also { write(File(dir, "recents.json"), HITS, it); onPlaces() }
    fun clearRecents() { File(dir, "recents.json").delete(); onPlaces() }

    private var spots by mutableStateOf(read(File(dir, "spots.json"), SPOTS) ?: emptyMap())
    /** Home, work, university. They stay on the device. */
    fun spots() = spots
    fun setSpot(s: Spot, h: Hit?) {
        spots = if (h == null) spots - s else spots + (s to h.copy(id = null, distM = null, missing = null))
        write(File(dir, "spots.json"), SPOTS, spots)
        onPlaces()
    }

    private var favourites by mutableStateOf(read(File(dir, "favourites.json"), HITS) ?: emptyList())
    /** Places saved under an own name. They stay on the device. */
    fun favourites() = favourites
    /** Puts [h] in place of the favourite at [at], or at the end; null removes it. */
    fun setFavourite(at: LatLon, h: Hit?) {
        val new = h?.copy(id = null, distM = null, missing = null)
        favourites = if (favourites.none { it.at == at }) favourites + listOfNotNull(new)
        else favourites.mapNotNull { if (it.at == at) new else it }
        write(File(dir, "favourites.json"), HITS, favourites)
        onPlaces()
    }

    private var parked by mutableStateOf(read(File(dir, "parked.json"), Parked.serializer()))
    fun parked() = parked
    fun park(p: Parked?) {
        parked = p
        File(dir, "parked.json").let { if (p == null) AtomicFile(it).delete() else write(it, Parked.serializer(), p) }
    }

    private var google by mutableStateOf(read(File(dir, "google.json"), GoogleAccount.serializer()))
    /** The signed-in Google account, or none. */
    fun google() = google
    fun keepGoogle(a: GoogleAccount?) {
        google = a
        File(dir, "google.json").let { if (a == null) AtomicFile(it).delete() else write(it, GoogleAccount.serializer(), a) }
    }

    /** Several places at once, from a file; those already there stay as they are. Returns how many are new. */
    fun addFavourites(list: List<Hit>): Int {
        val new = list.map { it.copy(id = null, distM = null, missing = null) }.distinctBy { it.at }.filter { h -> favourites.none { it.at == h.at } }
        favourites = favourites + new
        if (new.isNotEmpty()) { write(File(dir, "favourites.json"), HITS, favourites); onPlaces() }
        return new.size
    }

    private var asked by mutableStateOf(read(File(dir, "asked.json"), ASKED) ?: emptyList())
    /** Maps asked for, newest first. */
    fun asked() = asked
    fun keepAsked(r: MapRequest) {
        asked = listOf(r) + openRequests(asked, r.time, emptyList())
        write(File(dir, "asked.json"), ASKED, asked)
    }

    /**
     * Trips are megabytes: they are read and written away from the screen's thread, one after another and in the order asked
     * for, so that nothing late brings back what is finished or deleted.
     */
    private val line = Dispatchers.IO.limitedParallelism(1)
    private val trips = CoroutineScope(SupervisorJob() + line)
    /** The trip as it was handed over last, null once it is over. What waits behind it is out of date and never written. */
    @Volatile private var newest: Session? = null

    suspend fun session() = withContext(line) { load(File(dir, "session.json"), Session.serializer()) }
    fun save(s: Session?) {
        newest = s
        trips.launch { if (newest === s) keep(s) }
    }
    /** The trip [s] is over. It goes only once [w], the look back at it, lies on the disk. */
    fun finish(s: Session, w: Walk?) {
        newest = null
        trips.launch {
            val saved = w == null || store(File(walks, "${w.id}.json"), Walk.serializer(), w)
            // Another one may have started meanwhile.
            if (newest == null) keep(if (saved) null else s)
        }
    }
    private fun keep(s: Session?) { File(dir, "session.json").let { if (s == null) it.delete() else store(it, Session.serializer(), s) } }

    suspend fun walks(): List<Walk> = withContext(line) {
        walks.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { load(it, Walk.serializer()) }.sortedByDescending { it.id }
    }
    suspend fun walk(id: Long): Walk? = withContext(line) { load(File(walks, "$id.json"), Walk.serializer()) }
    fun save(w: Walk) { trips.launch { store(File(walks, "${w.id}.json"), Walk.serializer(), w) } }
    fun delete(w: Walk) { trips.launch { File(walks, "${w.id}.json").delete() } }

    @Synchronized
    private fun <T> read(f: File, s: KSerializer<T>): T? = load(f, s)

    @Synchronized
    private fun <T> write(f: File, s: KSerializer<T>, v: T) = store(f, s, v)

    /** Without the lock, for [trips]: a setting changed on the screen must not wait for a long one. */
    private fun <T> load(f: File, s: KSerializer<T>): T? =
        runCatching { AppJson.decodeFromString(s, AtomicFile(f).readFully().decodeToString()) }.getOrNull()

    /** False if nothing was written, for example when storage is full; the old file then remains. */
    private fun <T> store(f: File, s: KSerializer<T>, v: T): Boolean {
        val a = AtomicFile(f)
        var out: java.io.FileOutputStream? = null
        return try {
            out = a.startWrite()
            out.write(AppJson.encodeToString(s, v).encodeToByteArray())
            // `finishWrite` swallows errors; only `sync` tells whether the data is really stored.
            out.fd.sync()
            a.finishWrite(out)
            true
        } catch (e: java.io.IOException) {
            out?.let(a::failWrite)
            false
        }
    }

    private companion object {
        val HITS = kotlinx.serialization.builtins.ListSerializer(Hit.serializer())
        val ASKED = kotlinx.serialization.builtins.ListSerializer(MapRequest.serializer())
        val SPOTS = kotlinx.serialization.builtins.MapSerializer(Spot.serializer(), Hit.serializer())
    }
}
