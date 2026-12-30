package io.github.norobb.longcut

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.car.app.CarContext
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import io.github.norobb.longcut.core.Hit
import io.github.norobb.longcut.data.Appearance
import io.github.norobb.longcut.data.linkCode
import io.github.norobb.longcut.geo.onEarth
import io.github.norobb.longcut.geo.parseGeo
import io.github.norobb.longcut.data.mapLink
import io.github.norobb.longcut.data.mapTarget
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.widget.ACTION_GO
import io.github.norobb.longcut.widget.EXTRA_AT
import io.github.norobb.longcut.widget.EXTRA_NAME
import android.widget.Toast
import io.github.norobb.longcut.nav.Seen
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.Root
import io.github.norobb.longcut.ui.LongcutTheme
import io.github.norobb.longcut.widget.ACTION_ROUND
import io.github.norobb.longcut.widget.EXTRA_MINUTES
import io.github.norobb.longcut.widget.ROUND_MINUTES

private const val PENDING = "pending"

/** Ein Auftrag von außen (Link, Widget), der wartet, bis die App so weit ist. Übersteht eine Drehung. */
class LaunchModel : ViewModel() {
    var pending by mutableStateOf<Intent?>(null)
}

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppModel>()
    private val launch by viewModels<LaunchModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Nach Drehung oder aus den letzten Apps kommt derselbe Intent erneut; dann nichts wiederholen.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) launch.pending = intent
        // A link that still waits for the welcome steps must survive the process being ended in the meantime.
        @Suppress("DEPRECATION")
        if (savedInstanceState != null && launch.pending == null) launch.pending = savedInstanceState.getParcelable(PENDING)
        setContent {
            val dark = when (model.settings.appearance) {
                Appearance.SYSTEM -> isSystemInDarkTheme()
                Appearance.LIGHT -> false
                Appearance.DARK -> true
            }
            // The bars' icons follow the choice, not only the system. Before [Root], whose effect for aerial images has the last word.
            DisposableEffect(dark) {
                val clear = Color.TRANSPARENT
                enableEdgeToEdge(
                    SystemBarStyle.auto(clear, clear) { dark },
                    // The scrims `enableEdgeToEdge` uses itself behind a button bar.
                    SystemBarStyle.auto(Color.argb(0xe6, 0xff, 0xff, 0xff), Color.argb(0x80, 0x1b, 0x1b, 0x1b)) { dark },
                )
                onDispose {}
            }
            LongcutTheme(dark) {
                Root(model)
                val pending = launch.pending
                val ready = model.settings.welcomed && model.regions != null
                LaunchedEffect(pending, ready) {
                    if (pending != null && ready) {
                        // An interrupted trip first: a received one has to ask before it takes its place.
                        Guide.resume(this@MainActivity).join()
                        // A link may have come in since this was composed: it must not go with the one before it.
                        if (launch.pending === pending) launch.pending = null
                        follow(pending)
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        launch.pending?.let { outState.putParcelable(PENDING, it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        launch.pending = intent
    }

    private fun follow(intent: Intent) {
        when (intent.action) {
            ACTION_ROUND -> {
                val min = intent.getIntExtra(EXTRA_MINUTES, 0)
                if (min !in ROUND_MINUTES) return
                home()
                model.roundTrip(min)
            }
            // A place shared by another map app. The text may be styled.
            Intent.ACTION_SEND -> openText((intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: return).toString())
            ACTION_GO -> {
                val at = intent.getDoubleArrayExtra(EXTRA_AT)?.takeIf { it.size == 2 }?.let { onEarth(it[0], it[1]) } ?: return
                home()
                model.goTo(Hit(intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { getString(R.string.map_point) }, kind = "point", at = at))
            }
            Intent.ACTION_VIEW, CarContext.ACTION_NAVIGATE, "android.intent.action.NAVIGATE" -> {
                intent.dataString?.let(::linkCode)?.let { home(); model.openLink(it); return }
                intent.dataString?.takeIf { mapLink(it) != null }?.let { return openText(it) }
                val target = intent.dataString?.let(::parseGeo) ?: return
                val at = target.at
                home()
                when {
                    at == null -> { model.searchText = target.text; model.open(Page.Search()) }
                    target.text == null -> model.goTo(at)
                    else -> model.goTo(Hit(target.text, kind = "point", at = at))
                }
            }
        }
    }

    /** A text or link that is to lead to a place: at once if it names the point itself, any other map link through the search page. */
    private fun openText(text: String) {
        val target = mapTarget(text)
        val at = target?.at
        home()
        when {
            at != null -> model.showPoint(Hit(target.text ?: getString(R.string.map_point), kind = "point", at = at))
            // The search page asks where a short link leads, and says so if a link leads nowhere.
            target != null || mapLink(text) != null -> { model.searchText = text; model.open(Page.Search()) }
            else -> Toast.makeText(this, R.string.shared_unknown, Toast.LENGTH_LONG).show()
        }
    }

    private fun home() { while (model.pages.size > 1) model.back() }

    override fun onStart() { super.onStart(); Seen.phone = true; model.locate(true); Guide.resume(this) }
    override fun onStop() { Seen.phone = false; model.locate(false); super.onStop() }
}
