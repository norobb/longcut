package io.github.norobb.longcut.ui.route

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.AiException
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.data.Nearby
import io.github.norobb.longcut.data.Wish
import io.github.norobb.longcut.data.aiCall
import io.github.norobb.longcut.data.along
import io.github.norobb.longcut.data.fitVia
import io.github.norobb.longcut.data.understandWay
import io.github.norobb.longcut.data.wish
import io.github.norobb.longcut.map.meters
import io.github.norobb.longcut.map.running
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Plan
import io.github.norobb.longcut.ui.PlanStatus
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.place.hit
import io.github.norobb.longcut.ui.place.offsetAt
import io.github.norobb.longcut.ui.place.title
import io.github.norobb.longcut.ui.sign.PlainButton
import io.github.norobb.longcut.ui.sign.speech
import io.github.norobb.longcut.ui.welcome.text
import io.github.norobb.longcut.ui.welcome.AiWaiting
import io.github.norobb.longcut.ui.welcome.Service
import io.github.norobb.longcut.ui.welcome.alongWay
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "How do you want to go?": a wish in words for the planned way, and what of it now counts. */
@Composable
fun WayWishRow(m: AppModel, plan: Plan) {
    var open by rememberSaveable { mutableStateOf(false) }
    var words by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<Int?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    val language = LocalConfiguration.current.locales[0].language
    val account = m.ai?.takeIf { it.model.isNotBlank() }
    fun show(on: Boolean) { open = on }
    val ask = if (m.settings.profile == Profile.FOOT) R.string.way_wish_ask else R.string.way_wish_ask_ride

    fun send() {
        if (words.isBlank() || busy) return
        busy = true
        said = null
        job = scope.launch {
            var stops = emptyList<Hit>()
            try {
                val w = understandWay(words, language, account?.let { a ->
                    suspend {
                        val from = plan.from?.at ?: plan.route?.line?.firstOrNull() ?: m.here?.at
                        val to = plan.to?.at
                        // Along the direct way where there is one, else along the straight line.
                        val line = if (from == null || to == null || meters(from, to) < 1) emptyList()
                        else plan.routes.lastOrNull()?.line?.takeIf { it.size > 1 } ?: listOf(from, to)
                        val places = if (line.isEmpty()) emptyList() else {
                            val now = System.currentTimeMillis() / 1000
                            withContext(Dispatchers.Default) { alongWay(line, now, m.zone(line.first()).offsetAt(now), m.core::places) }
                        }
                        val sent = withContext(Dispatchers.Default) {
                            val run = running(line)
                            places.map {
                                val at = along(line, it.at, run)
                                Nearby(it.title(res), it.kind, "${(at.share * 10).roundToInt() * 10}% along, ${(at.offM / 100).roundToInt() * 100} m off")
                            }
                        }
                        val answer: Wish = aiCall { on -> wish(a, words, sent, way = true, on = on) }
                        if (line.isNotEmpty()) stops = withContext(Dispatchers.Default) { fitVia(line, answer.via.map { places[it - 1].hit(res) }) }
                        answer
                    }
                })
                // Another way has been planned meanwhile: the answer is not about it.
                val now = m.plan?.takeIf { it.to == plan.to && it.from == plan.from } ?: return@launch
                when {
                    w == null -> said = R.string.way_wish_simple
                    w.likes.isEmpty() && stops.isEmpty() && w.profile == null && w.minutes == null -> said = R.string.way_wish_nothing
                    else -> {
                        m.wishWay(w.likes, stops, w.minutes, w.profile?.takeIf { now.received == null })
                        words = ""
                        show(false)
                    }
                }
            } catch (e: AiException) {
                said = e.error.text
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!open) PlainButton({ show(true) }, Modifier.fillMaxWidth(), filled = false) {
            Icon(painterResource(R.drawable.ic_route), null, Modifier.size(20.dp))
            Text(stringResource(ask))
        }
        else {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            // The keyboard covers much of the sheet: keep the buttons and messages of the field above it, not only the field.
            val inView = remember { BringIntoViewRequester() }
            val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
            LaunchedEffect(keyboard, said, busy) {
                delay(300) // until the sheet and the keyboard rest
                inView.bringIntoView()
            }
            Column(Modifier.bringIntoViewRequester(inView), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    words, { words = it.take(500); said = null }, Modifier.fillMaxWidth().focusRequester(focus),
                    label = { Text(stringResource(ask)) },
                    placeholder = { Text(stringResource(R.string.way_wish_example)) },
                    trailingIcon = speech { words = it.take(500); said = null },
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
                // What went wrong takes the place of the note: below the buttons it would end up under the keyboard.
                val note: @Composable () -> Unit = {
                    val message = said
                    if (message != null) Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
                    else account?.let { a ->
                        val service = Service.entries.first { it.holds(a) }
                        Text(stringResource(R.string.way_wish_sends, stringResource(service.title)), style = MaterialTheme.typography.bodySmall, color = Sign.post)
                    }
                }
                // With large type the note alone would push the buttons under the keyboard.
                val large = LocalDensity.current.fontScale > 1.3f
                if (!large) note()
                if (busy) AiWaiting { job?.cancel() }
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlainButton({ send() }, enabled = words.isNotBlank()) { Text(stringResource(R.string.ai_wish_send)) }
                    TextButton({ said = null; show(false) }) { Text(stringResource(R.string.cancel)) }
                }
                if (large) note()
            }
        }
        Wished(m, plan)
    }
}

/** What was wished for this way, each to be taken back on its own, and what of it cannot be had. */
@Composable
private fun Wished(m: AppModel, plan: Plan) {
    // A round trip already shows its likes as switches.
    val likes = if (plan.roundMin == null) plan.likes else emptySet()
    // Without a destination the last stop is the whole way.
    val stops = if (plan.to != null || plan.via.size > 1) plan.via else emptyList()
    if (likes.isNotEmpty() || stops.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        likes.forEach { like: Like -> Chip(stringResource(like.label)) { m.likeForTrip(like) } }
        stops.forEachIndexed { i, stop -> Chip(stop.name) { m.dropVia(i) } }
    }
    if (plan.status == PlanStatus.READY && Like.SEA in plan.likes && plan.routes.none { r -> r.why.any { it.k == "sea" } }) {
        Text(stringResource(R.string.way_wish_no_sea), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun Chip(name: String, remove: () -> Unit) {
    val spoken = stringResource(R.string.ai_wish_remove_stop, name)
    PlainButton(remove, Modifier.semantics { contentDescription = spoken }, filled = false) {
        Text(name, maxLines = 1)
        Icon(painterResource(R.drawable.ic_close), null, Modifier.size(18.dp))
    }
}
