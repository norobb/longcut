package io.github.norobb.longcut.ui.search

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.contactQuery
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.github.norobb.longcut.core.Core
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.LatLon
import io.github.norobb.longcut.core.PlaceReq
import io.github.norobb.longcut.core.SearchReq
import io.github.norobb.longcut.data.AiException
import io.github.norobb.longcut.data.AiSearch
import io.github.norobb.longcut.data.AiSources
import io.github.norobb.longcut.data.Spot
import io.github.norobb.longcut.data.addressOnly
import io.github.norobb.longcut.data.aiCall
import androidx.compose.runtime.DisposableEffect
import io.github.norobb.longcut.ui.home.Access
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import io.github.norobb.longcut.data.get
import io.github.norobb.longcut.data.hasLink
import io.github.norobb.longcut.data.isSentence
import io.github.norobb.longcut.data.linkCode
import io.github.norobb.longcut.data.longLink
import io.github.norobb.longcut.data.lookUp
import io.github.norobb.longcut.data.mapLink
import io.github.norobb.longcut.data.mapTarget
import io.github.norobb.longcut.data.needsOnline
import io.github.norobb.longcut.data.online
import io.github.norobb.longcut.data.parsePhoton
import io.github.norobb.longcut.data.photonUrl
import io.github.norobb.longcut.data.shortLink
import io.github.norobb.longcut.data.understand
import io.github.norobb.longcut.data.wantsOnline
import io.github.norobb.longcut.data.wordCount
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.home.contains
import io.github.norobb.longcut.ui.home.rememberLocationStep
import io.github.norobb.longcut.ui.place.Nearby
import io.github.norobb.longcut.ui.place.NearbyResult
import io.github.norobb.longcut.ui.place.hit
import io.github.norobb.longcut.ui.place.inBrowser
import io.github.norobb.longcut.ui.place.named
import io.github.norobb.longcut.ui.place.nearby
import io.github.norobb.longcut.ui.place.offsetAt
import io.github.norobb.longcut.ui.place.title
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** `start` = the starting point is being chosen, otherwise the destination; with `setting` a saved place is set. */
@Composable
fun SearchPage(m: AppModel, start: Boolean, setting: Spot? = null, center: LatLon? = null) {
    val field = rememberTextFieldState()
    /** What another app opened: a point it leads to is shown at once, as with a link that names its point itself. */
    var outside by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(m.searchText) { m.searchText?.let { field.setTextAndPlaceCursorAtEnd(it); outside = it; m.searchText = null } }
    val q = field.text.toString()
    var found by remember { mutableStateOf<Found?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var recents by remember { mutableStateOf(m.store.recents()) }
    val scope = rememberCoroutineScope()
    val res = LocalResources.current

    val here = if (start) m.here?.at else m.searchOrigin
    suspend fun search(q: String) = try {
        Found(q, linked(q, res) ?: m.core.search(SearchReq(q, here)).map { it.named(res) })
    } catch (e: CoreError) {
        Found(q, err = e.err)
    }
    var web by remember { mutableStateOf<Web?>(null) }
    /** A link's name and address, and the address alone, should both together find nothing. */
    var instead by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    /** An address from the contacts or the calendar stays on the device: neither the web nor the AI gets to see it unasked. */
    var quiet by rememberSaveable { mutableStateOf<String?>(null) }
    val private = quiet != null && q == quiet
    val online = m.settings.onlineSearch && !private && !hasLink(q)
    val ctx = LocalContext.current
    fun quietly(address: String) {
        quiet = address
        field.setTextAndPlaceCursorAtEnd(address)
    }
    val contact = rememberLauncherForActivityResult(PickAddress()) { uri ->
        uri?.let { readAddress(ctx, it) }?.let(::contactQuery)?.takeIf { it.isNotBlank() }?.let(::quietly)
    }
    LaunchedEffect(Unit) { m.google.load() }
    val lang = LocalConfiguration.current.locales[0].language
    // IME submit skips the debounce and joins the same request as suggestions.
    val localQuery = remember(q, attempt, online, start) { scope.async(start = CoroutineStart.LAZY) { search(q) } }
    val remoteQuery = remember(localQuery) {
        scope.async(start = CoroutineStart.LAZY) { askOnline(q, here, lang, localQuery.await().hits) }
    }
    DisposableEffect(localQuery) { onDispose { localQuery.cancel(); remoteQuery.cancel() } }
    // Each input cancels the previous search, so only the latest one counts.
    LaunchedEffect(localQuery) {
        web = null
        // A pasted trip link is opened, and never sent to a search service: it holds the whole route.
        val link = linkCode(q)
        link?.takeIf { it.isNotEmpty() }?.let(m::openLink)
        if (q.isBlank() || link != null) {
            found = null
            return@LaunchedEffect
        }
        // Where a short Google link leads only Google knows. Without a connection the words before it have to do.
        if (!private && shortLink(q) != null) {
            delay(300)
            val long = try { withContext(Dispatchers.IO) { longLink(q) } } catch (_: IOException) { null }
            if (long == null && mapTarget(q) == null) {
                found = Found(q)
                web = Web(q, failed = true)
                return@LaunchedEffect
            }
            if (long != null && long != q) {
                val target = mapTarget(long)
                val at = target?.at
                if (at != null && q == outside) m.showPoint(Hit(target.text ?: res.getString(R.string.map_point), kind = "point", at = at))
                else field.setTextAndPlaceCursorAtEnd(long)
                return@LaunchedEffect
            }
        }
        // A map link without a point: search for what it names.
        mapTarget(q)?.takeIf { it.at == null }?.text?.let {
            if (private) quiet = it else instead = addressOnly(it)?.let { address -> it to address }
            return@LaunchedEffect field.setTextAndPlaceCursorAtEnd(it)
        }
        val local = localQuery.await().also { found = it }
        if (online && wantsOnline(q, local.hits)) {
            // Asked only for a town of that name, the web has nothing one should wait for.
            if (needsOnline(q, local.hits)) web = Web(q, busy = true)
            // The text goes to the web only once typing pauses.
            delay(180)
            web = remoteQuery.await()
        }
        val nothing = needsOnline(q, local.hits) && web?.failed != true && web?.hits.isNullOrEmpty()
        instead?.takeIf { nothing && it.first == q }?.let { field.setTextAndPlaceCursorAtEnd(it.second) }
    }

    val spots = m.store.spots().mapValues { it.value.named(res) }
    val names = Spot.entries.associateWith { stringResource(it.label) + " " + stringResource(it.words) }
    var dialog by remember { mutableStateOf<Spot?>(null) }
    val favourites = m.store.favourites()
    var renaming by remember { mutableStateOf<Hit?>(null) }

    // The nearest places for the selected kind; `null` = still loading.
    val category = m.category
    var near by remember(category, m.openNow) { mutableStateOf<NearbyResult?>(null) }
    // Without a position: around the middle of the map if a region covers it, else the middle of the region.
    val around = here ?: center?.takeIf { c -> m.regions.orEmpty().any { it.contains(c) } }
        ?: m.regions?.firstOrNull()?.let { listOf((it.bbox[0] + it.bbox[2]) / 2, (it.bbox[1] + it.bbox[3]) / 2) }
    val step = rememberLocationStep(m)
    var choosingLocation by remember { mutableStateOf(false) }
    LaunchedEffect(step.access, choosingLocation) {
        if (choosingLocation && step.access in listOf(Access.FOUND, Access.SEARCHING) && m.pages.last() == Page.Search(start = true)) {
            choosingLocation = false
            m.startFrom(null)
        }
    }

    // The AI search: offered from two words on, asked by itself for a sentence once typing rests.
    val account = m.ai?.takeIf { it.model.isNotBlank() }
    val asked = q.trim()
    val typed = linkCode(q) == null && !private && !hasLink(q)
    fun askAi(again: Boolean) {
        val a = account ?: return
        val text = field.text.toString().trim()
        val from = here
        val middle = around
        m.askAi(text, again) {
            try {
                // Only the town goes out, never the street or the position.
                val town = from?.let { try { m.core.reverse(it)?.area?.substringAfterLast(',')?.trim() } catch (_: CoreError) { null } }
                val u = aiCall { on -> understand(a, text, m.regions.orEmpty().map { it.name }, town.orEmpty(), lang, on) }
                val now = System.currentTimeMillis() / 1000
                AiSearch(text, say = u.say, hits = lookUp(u, from, middle, now, { m.zone(it).offsetAt(now) }, aiSources(m.core, res, lang, online)))
            } catch (e: AiException) {
                AiSearch(text, error = e.error)
            }
        }
    }
    LaunchedEffect(asked, account) {
        m.dropAi(asked)
        if (account != null && typed && isSentence(asked)) {
            delay(700)
            askAi(again = false)
        }
    }
    val aiPanel = if (account == null || !typed || wordCount(asked) < 2) null else m.aiFound?.takeIf { it.q == asked } ?: AiSearch(asked)
    val aiHint = account == null && typed && !m.settings.aiSearchHintClosed && isSentence(asked)

    // Ask again only after about 100 m of movement, not on every reading.
    val spot = around?.map { (it * 1000).roundToInt() }
    LaunchedEffect(category, m.openNow, spot, attempt) {
        if (category == null || around == null) return@LaunchedEffect
        near = try {
            NearbyResult(nearby(m.core, category, around, m.openNow, System.currentTimeMillis() / 1000, m.zone(around)))
        } catch (e: CoreError) {
            NearbyResult(err = e.err)
        }
    }
    BackHandler(category != null) { m.category = null }

    fun pick(hit: Hit?) {
        if (setting != null) {
            hit?.let { m.store.setSpot(setting, it) }
            m.back()
        } else if (!start) m.show(hit!!) else {
            if (hit == null && step.access !in listOf(Access.FOUND, Access.SEARCHING)) {
                choosingLocation = true
                return step.go()
            }
            hit?.let { m.store.remember(it.copy(id = null)) }
            m.startFrom(hit)
        }
    }

    val focusManager = LocalFocusManager.current
    // Without the focus the keyboard does not come back over the map when "choose on the map" follows.
    fun edit(s: Spot) { focusManager.clearFocus(); dialog = s }
    fun favourite(h: Hit) { if (start) pick(h) else m.goTo(h) }
    fun spot(s: Spot) {
        val hit = spots[s]
        if (hit == null) edit(s) else if (start) pick(hit) else m.goTo(hit)
    }

    SearchContent(
        field, found?.takeIf { it.q == q }, recents.map { it.named(res) }, start, m.regions?.isEmpty() == true,
        spots = spots, matched = matchSpots(q, names), web = web, setting = setting, online = m.settings.onlineSearch, quiet = private,
        nearby = category?.let { Nearby(it, m.openNow, here != null, near, step) },
        ai = aiPanel, aiHint = aiHint,
        events = m.google.events,
        favourites = favourites, matchedFavourites = matchFavourites(q, favourites),
        on = SearchActions(
            back = { if (m.category != null) m.category = null else m.back() },
            category = { field.clearText(); m.category = it },
            openNow = { m.openNow = it },
            place = { p -> if (start) pick(p.hit(res)) else m.open(Page.Place(p.id)) },
            onMap = { m.closePlaces(); m.mapPlaces = it; m.fitPlaces = true; while (m.pages.size > 1) m.back() },
            pick = ::pick,
            enter = {
                if (q.isNotBlank() && linkCode(q) == null) scope.launch {
                    matchSpots(q, names).firstOrNull { it in spots && setting == null }?.let { return@launch spot(it) }
                    matchFavourites(q, favourites).firstOrNull()?.takeIf { setting == null }?.let { return@launch favourite(it) }
                    // A sentence is never opened blindly: the AI reads it and the list shows what there is.
                    if (account != null && typed && isSentence(q)) {
                        focusManager.clearFocus()
                        return@launch askAi(again = true)
                    }
                    val local = localQuery.await()
                    val remote = when {
                        !online || !wantsOnline(q, local.hits) -> null
                        needsOnline(q, local.hits) -> remoteQuery.await()
                        // The own maps have an answer: a slow web must not hold it back.
                        else -> withTimeoutOrNull(2_000) { remoteQuery.await() }
                    }
                    if (field.text.toString() != q || m.pages.last() != Page.Search(start, setting)) return@launch
                    web = remote
                    enterTarget(q, local.hits, remote?.hits.orEmpty())?.let(::pick)
                }
            },
            retry = { found = null; attempt++ },
            contact = { try { contact.launch(Unit) } catch (_: ActivityNotFoundException) { Toast.makeText(ctx, R.string.places_no_app, Toast.LENGTH_LONG).show() } },
            event = { quietly(it.query) },
            askWeb = { quiet = null },
            browser = { try { ctx.startActivity(inBrowser(mapLink(q)!!)) } catch (_: ActivityNotFoundException) { Toast.makeText(ctx, R.string.places_no_app, Toast.LENGTH_LONG).show() } },
            saved = { m.open(Page.Saved) },
            ai = { focusManager.clearFocus(); askAi(again = true) },
            aiKeys = { m.open(Page.Keys) },
            aiHintClose = { m.update { it.copy(aiSearchHintClosed = true) } },
            clearRecents = { m.store.clearRecents(); recents = emptyList() },
            regions = { m.open(Page.Regions) },
            spot = ::spot,
            editSpot = ::edit,
            favourite = ::favourite,
            editFavourite = { focusManager.clearFocus(); renaming = it },
        ),
    )
    renaming?.let { h ->
        FavouriteDialog(
            h.name, true,
            save = { m.store.setFavourite(h.at, h.copy(name = it)); renaming = null },
            delete = { m.store.setFavourite(h.at, null); renaming = null },
            close = { renaming = null },
        )
    }
    dialog?.let { s ->
        SpotDialog(
            s, s in spots,
            bySearch = { dialog = null; field.clearText(); m.open(Page.Search(spot = s)) },
            byMap = { dialog = null; m.pickOnMap(s) },
            delete = { dialog = null; m.store.setSpot(s, null) },
            close = { dialog = null },
        )
    }
}

/**
 * One postal address, picked in the contacts app itself. That app shows the list and lends just the chosen entry,
 * so no permission for the address book is needed.
 */
private class PickAddress : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit) = Intent(Intent.ACTION_PICK).setType(StructuredPostal.CONTENT_TYPE)
    override fun parseResult(resultCode: Int, intent: Intent?) = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

private fun readAddress(ctx: Context, uri: Uri): String? = try {
    ctx.contentResolver.query(uri, arrayOf(StructuredPostal.FORMATTED_ADDRESS), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
} catch (_: RuntimeException) { null } // Whatever a foreign contacts app does wrong must not end this one.

/** The point of a pasted link; empty for a link without one, null for a text to search for. */
private fun linked(q: String, res: Resources): List<Hit>? =
    mapTarget(q)?.let { t -> t.at?.let { listOf(Hit(t.text ?: res.getString(R.string.map_point), kind = "coordinate", at = it)) } } ?: emptyList<Hit>().takeIf { hasLink(q) }

/** The answer from the web; without a connection an empty one with [Web.failed]. */
suspend fun askOnline(q: String, near: LatLon?, lang: String, local: List<Hit>): Web = withContext(Dispatchers.IO) {
    try {
        // Between two requests: whoever typed on wants none of the rest.
        Web(q, online(q, near, lang, local) { ensureActive(); get(it) })
    } catch (_: IOException) {
        Web(q, failed = true)
    }
}

/** The AI search's sources on this phone; a missing region or a silent web just means fewer hits. */
private fun aiSources(core: Core, res: Resources, lang: String, online: Boolean) = AiSources(
    search = { r -> try { core.search(r).map { it.named(res) } } catch (_: CoreError) { emptyList() } },
    places = { r -> try { core.places(r) } catch (_: CoreError) { emptyList() } },
    place = { id, time, tzS -> try { core.place(PlaceReq(id, time, tzS)) } catch (_: CoreError) { null } },
    title = { it.title(res) },
    photon = if (!online) null else { q, near, tag ->
        withContext(Dispatchers.IO) {
            try {
                get(photonUrl(q, near, lang, 10, tag))?.let(::parsePhoton).orEmpty()
            } catch (_: IOException) {
                emptyList()
            }
        }
    },
)
