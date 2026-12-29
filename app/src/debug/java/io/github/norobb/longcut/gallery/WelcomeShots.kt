package io.github.norobb.longcut.gallery

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.AiError
import io.github.norobb.longcut.data.Catalog
import io.github.norobb.longcut.data.Like
import io.github.norobb.longcut.data.Load
import io.github.norobb.longcut.data.LoadError
import io.github.norobb.longcut.data.Wish
import io.github.norobb.longcut.ui.home.HomeActions
import io.github.norobb.longcut.ui.home.HomeContent
import io.github.norobb.longcut.ui.home.HomeUi
import io.github.norobb.longcut.ui.regions.RegionActions
import io.github.norobb.longcut.ui.regions.RegionRow
import io.github.norobb.longcut.ui.regions.RegionsContent
import io.github.norobb.longcut.ui.regions.RegionsState
import io.github.norobb.longcut.ui.welcome.Check
import io.github.norobb.longcut.ui.welcome.DescribeWay
import io.github.norobb.longcut.ui.welcome.Grant
import io.github.norobb.longcut.ui.welcome.KeyContent
import io.github.norobb.longcut.ui.welcome.KeyList
import io.github.norobb.longcut.ui.welcome.Service
import io.github.norobb.longcut.ui.welcome.WelcomeActions
import io.github.norobb.longcut.ui.welcome.WelcomeContent
import io.github.norobb.longcut.ui.welcome.WelcomeState
import io.github.norobb.longcut.ui.welcome.WishContent
import io.github.norobb.longcut.ui.welcome.WishState

// Größen sind Platzhalter für die Galerie.
private val offered = listOf(
    RegionRow("denia", "Dénia", "2026-12-24", 180_000_000, installed = false),
    RegionRow("hamburg", "Hamburg", "2026-12-24", 410_000_000, installed = false),
)
private val mixed = listOf(
    RegionRow("denia", "Dénia", "2026-12-01", 180_000_000, installed = true, newer = true),
    RegionRow("hamburg", "Hamburg", "2026-12-24", 410_000_000, installed = false, load = Load("Hamburg", 150_000_000, 410_000_000, running = true)),
)
private val broken = listOf(
    mixed[0].copy(newer = false),
    mixed[1].copy(load = Load("Hamburg", 150_000_000, 410_000_000, running = false, error = LoadError.NET)),
)

private fun welcome(s: WelcomeState) = @androidx.compose.runtime.Composable { WelcomeContent(s, WelcomeActions()) }
private fun regions(s: RegionsState, ask: String? = null) = @androidx.compose.runtime.Composable { RegionsContent(s, RegionActions(), {}, ask) }

@androidx.compose.runtime.Composable
private fun keyContent(s: Service, saved: Boolean, check: Check?, model: String, base: String) =
    KeyContent(s, rememberTextFieldState(), if (s == Service.OWN) rememberTextFieldState(base) else null, saved, check, model)

private fun key(s: Service, saved: Boolean = false, check: Check? = null, model: String = "", base: String = "") =
    @androidx.compose.runtime.Composable { keyContent(s, saved, check, model, base) }

private fun wish(s: WishState, service: Service? = Service.OPENROUTER_FREE) =
    @androidx.compose.runtime.Composable { WishContent("An hour by the sea to the castle, quiet", s, service) }

val welcomeShots: Shots = mapOf(
    "welcome-1" to welcome(WelcomeState()),
    "welcome-2" to welcome(WelcomeState(1, likes = setOf(Like.SEA, Like.HISTORIC, Like.VIEW))),
    "welcome-3" to welcome(WelcomeState(2)),
    "welcome-4" to welcome(WelcomeState(3)),
    "welcome-5" to welcome(WelcomeState(4)),
    "welcome-6" to welcome(WelcomeState(5, regions = RegionsState(offered))),
    "welcome-7" to welcome(WelcomeState(6)),
    "welcome-8" to welcome(WelcomeState(7, location = Grant.GRANTED)),
    "welcome-8-denied" to welcome(WelcomeState(7, location = Grant.DENIED, notifications = Grant.DENIED)),
    "home-wish" to { MapBackdrop { HomeContent(HomeUi(Profile.FOOT, wish = true), HomeActions()) } },
    "keys" to { KeyList({ it == Service.OPENROUTER_FREE }, {}, {}) },
    "key-openrouter" to key(Service.OPENROUTER_FREE),
    "key-gemini" to key(Service.GEMINI, check = Check.Failed(AiError.KEY)),
    "key-models" to key(Service.OPENROUTER_FREE, saved = true, check = Check.Ok(listOf("example/model-a:free", "openrouter/free")), model = "openrouter/free"),
    "key-own" to key(Service.OWN, base = "http://192.0.2.1/v1"),
    "key-tomtom" to key(Service.TOMTOM, saved = true),
    "wish" to wish(WishState.Idle),
    "wish-none" to wish(WishState.Idle, service = null),
    "wish-ready" to wish(WishState.Ready(Wish(Profile.FOOT, 60, "Castell", setOf(Like.SEA, Like.QUIET)), Fake.HITS.first())),
    "wish-lost" to wish(WishState.Ready(Wish(null, null, "Atlantis", emptySet()), null)),
    "wish-error" to wish(WishState.Failed(AiError.LIMIT)),
    "describe" to { Column(Modifier.safeDrawingPadding().padding(16.dp)) { DescribeWay(Fake.ROUTES.getValue("scenic")) { "" } } },
    "region-list" to regions(RegionsState(mixed)),
    "region-error" to regions(RegionsState(broken, Catalog.OFFLINE, importError = LoadError.CORRUPT)),
    "region-idle" to regions(RegionsState()),
    "region-newer" to regions(RegionsState(listOf(offered[0].copy(needsApp = true)), Catalog.OK, importError = LoadError.NEWER)),
    "region-asking" to regions(RegionsState(catalog = Catalog.LOADING, importing = true)),
    "region-delete" to regions(RegionsState(mixed), "denia"),
)
