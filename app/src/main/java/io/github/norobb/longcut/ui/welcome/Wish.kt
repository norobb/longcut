package io.github.norobb.longcut.ui.welcome

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.ui.place.named
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Route
import io.github.norobb.longcut.core.SearchReq
import io.github.norobb.longcut.data.AiError
import io.github.norobb.longcut.data.AiException
import io.github.norobb.longcut.data.Nearby
import io.github.norobb.longcut.data.aiCall
import io.github.norobb.longcut.data.wantsOnline
import io.github.norobb.longcut.data.Wish
import io.github.norobb.longcut.data.wish
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.place.hit
import io.github.norobb.longcut.ui.place.offsetAt
import io.github.norobb.longcut.ui.place.title
import io.github.norobb.longcut.ui.search.askOnline
import io.github.norobb.longcut.ui.search.enterTarget
import io.github.norobb.longcut.ui.sign.IconTap
import io.github.norobb.longcut.ui.sign.Waiting
import io.github.norobb.longcut.ui.settings.ListPage
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.Plate
import io.github.norobb.longcut.ui.sign.speech
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What can be planned from a wish. */
enum class Goal { PLACE, ROUND, NOTHING }

val Wish.goal get() = when {
    destination != null -> Goal.PLACE
    minutes != null || via.isNotEmpty() -> Goal.ROUND
    else -> Goal.NOTHING
}

sealed interface WishState {
    data object Idle : WishState
    data object Busy : WishState
    data class Failed(val error: AiError) : WishState
    /**
     * `place` = match for the named destination, null = nothing found; `stops` = the places for the numbers in [Wish.via].
     */
    data class Ready(val wish: Wish, val place: Hit?, val stops: Map<Int, Hit> = emptyMap()) : WishState
}

@Composable
fun WishPage(m: AppModel) {
    var words by rememberSaveable { mutableStateOf("") }
    var state by remember { mutableStateOf<WishState>(WishState.Idle) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    val res = LocalResources.current
    val lang = LocalConfiguration.current.locales[0].language
    fun cancel(next: WishState = WishState.Idle) { job?.cancel(); state = next }
    WishContent(
        words, state, service = m.ai?.takeIf { it.model.isNotBlank() }?.let { a -> Service.entries.first { it.holds(a) } },
        onWords = { words = it; cancel() },
        onSend = {
            val account = m.ai ?: return@WishContent
            cancel(WishState.Busy)
            job = scope.launch {
                state = try {
                    val here = m.searchOrigin
                    val near = here?.let {
                        val now = System.currentTimeMillis() / 1000
                        around(m.core, it, now, m.zone(it).offsetAt(now))
                    }.orEmpty()
                    val w = aiCall { on -> wish(account, words, near.map { Nearby(it.title(res), it.kind) }, on = on) }
                    val place = w.destination?.let { d ->
                        val local = try { m.core.search(SearchReq(d, here, 3)).map { it.named(res) } } catch (_: CoreError) { emptyList() }
                        val web = if (m.settings.onlineSearch && wantsOnline(d, local)) askOnline(d, here, lang, local).hits else emptyList()
                        enterTarget(d, local, web) ?: local.firstOrNull { !it.partial }
                    }
                    WishState.Ready(w, place, w.via.associateWith { near[it - 1].hit(res) })
                } catch (e: AiException) {
                    WishState.Failed(e.error)
                }
            }
        },
        onConfirm = confirm@{
            val ready = state as? WishState.Ready ?: return@confirm
            val w = ready.wish
            val via = w.via.mapNotNull { ready.stops[it] }
            w.profile?.let { p -> m.update { it.copy(profile = p) } }
            when {
                ready.place != null -> m.goTo(ready.place, w.minutes, w.likes, via)
                w.goal == Goal.ROUND -> {
                    m.pages.retainAll { it == Page.Home }
                    if (via.isEmpty()) m.roundTrip(w.minutes!!, w.likes) else m.tour(via, w.minutes, w.likes)
                }
            }
        },
        onRemove = { n -> (state as? WishState.Ready)?.let { state = it.copy(wish = it.wish.copy(via = it.wish.via - n)) } },
        onCancel = { cancel() },
        onSearch = { m.searchText = (state as? WishState.Ready)?.wish?.destination; m.open(Page.Search()) },
        onKeys = { m.open(Page.Keys) },
        onBack = m::back,
    )
}

@Composable
fun WishContent(
    words: String,
    state: WishState,
    /** Null = no account with a model. */
    service: Service?,
    onWords: (String) -> Unit = {},
    onSend: () -> Unit = {},
    onConfirm: () -> Unit = {},
    onSearch: () -> Unit = {},
    onKeys: () -> Unit = {},
    onBack: () -> Unit = {},
    onRemove: (Int) -> Unit = {},
    onCancel: () -> Unit = {},
) {
    ListPage(stringResource(R.string.ai_wish_title), onBack) {
        item {
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (service == null) {
                    Text(stringResource(R.string.ai_wish_no_key), style = MaterialTheme.typography.bodyLarge)
                    PlainButton(onKeys, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ai_setup)) }
                    return@Column
                }
                OutlinedTextField(
                    words, { if (it.length <= 500) onWords(it) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ai_wish_label)) },
                    placeholder = { Text(stringResource(R.string.ai_wish_example)) },
                    trailingIcon = speech { onWords(it.take(500)) },
                    minLines = 3,
                )
                Text(stringResource(R.string.ai_wish_sends, stringResource(service.title)), style = MaterialTheme.typography.bodyMedium, color = Sign.post)
                PlainButton(onSend, Modifier.fillMaxWidth(), enabled = words.isNotBlank() && state != WishState.Busy) { Text(stringResource(R.string.ai_wish_send)) }
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (state) {
                        WishState.Idle -> Unit
                        WishState.Busy -> AiWaiting(onCancel)
                        is WishState.Failed -> Text(stringResource(state.error.text), color = Sign.rowan, style = MaterialTheme.typography.titleMedium)
                        is WishState.Ready -> Preview(state, onConfirm, onSearch, onRemove)
                    }
                }
            }
        }
    }
}

@Composable
private fun Preview(s: WishState.Ready, onConfirm: () -> Unit, onSearch: () -> Unit, onRemove: (Int) -> Unit) {
    val w = s.wish
    val unsaid = stringResource(R.string.ai_wish_unsaid)
    Text(stringResource(R.string.ai_wish_understood), style = MaterialTheme.typography.titleLarge)
    Fact(R.string.ai_wish_mode, w.profile?.let { stringResource(it.label) } ?: unsaid)
    Fact(R.string.ai_wish_time, w.minutes?.let { stringResource(R.string.ai_wish_minutes, it) } ?: unsaid)
    Fact(R.string.ai_wish_to, w.destination ?: unsaid)
    val likes = w.likes.map { stringResource(it.label) }
    Fact(R.string.ai_wish_likes, likes.joinToString("\n").ifEmpty { unsaid })
    val stops = w.via.filter { it in s.stops }
    if (stops.isNotEmpty()) Column {
        Text(stringResource(R.string.ai_wish_stops), style = MaterialTheme.typography.labelMedium, color = Sign.post)
        stops.forEach { n ->
            val name = s.stops.getValue(n).name
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconTap(R.drawable.ic_close, stringResource(R.string.ai_wish_remove_stop, name), { onRemove(n) })
            }
        }
    }
    when {
        w.goal == Goal.NOTHING -> Text(stringResource(R.string.ai_wish_nothing), style = MaterialTheme.typography.bodyLarge)
        w.goal == Goal.PLACE && s.place == null -> {
            Text(stringResource(R.string.ai_wish_not_found), style = MaterialTheme.typography.bodyLarge)
            PlainButton(onSearch, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ai_wish_search)) }
        }
        else -> {
            s.place?.let { Fact(R.string.ai_wish_found, listOf(it.name, it.area).filter(String::isNotEmpty).joinToString(", ")) }
            Plate(Modifier.fillMaxWidth(), onClick = onConfirm) {
                Text(stringResource(if (w.goal == Goal.ROUND) R.string.ai_wish_round else R.string.ai_wish_go), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Fact(label: Int, value: String) = Row(Modifier.semantics(mergeDescendants = true) {}) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = Sign.post)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

/** Counts the seconds and allows cancelling. */
@Composable
internal fun AiWaiting(cancel: () -> Unit) {
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            seconds++
        }
    }
    val spoken = stringResource(R.string.ai_waiting)
    // With large type the button goes below instead of breaking the words.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Waiting()
        // Only the fact that we are waiting is read aloud, not every second.
        Text(stringResource(R.string.ai_waiting_s, seconds), Modifier.weight(1f).clearAndSetSemantics { contentDescription = spoken }, style = MaterialTheme.typography.titleMedium)
        PlainButton(cancel) { Text(stringResource(R.string.cancel)) }
    }
}

/** Description only on tap. The answer is foreign text and is only displayed. */
@Composable
internal fun DescribeWay(route: Route, describe: suspend (Route) -> String) {
    var text by remember(route) { mutableStateOf<String?>(null) }
    var error by remember(route) { mutableStateOf<AiError?>(null) }
    var job by remember(route) { mutableStateOf<Job?>(null) }
    var busy by remember(route) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (text == null) {
            if (busy) AiWaiting { job?.cancel(); busy = false }
            else PlainButton(
                {
                    busy = true
                    error = null
                    job = scope.launch {
                        try { text = describe(route) } catch (e: AiException) { error = e.error }
                        busy = false
                    }
                },
                Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.ai_describe)) }
            Text(stringResource(R.string.ai_describe_sends), style = MaterialTheme.typography.bodySmall, color = Sign.post)
        }
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            text?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.ai_describe_from), style = MaterialTheme.typography.bodySmall, color = Sign.post)
            }
            error?.let { Text(stringResource(it.text), color = Sign.rowan, style = MaterialTheme.typography.titleMedium) }
        }
    }
}
