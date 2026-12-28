package io.github.norobb.longcut.gallery

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import io.github.norobb.longcut.core.Err
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.CalendarEvent
import io.github.norobb.longcut.map.Me
import io.github.norobb.longcut.ui.home.HomeActions
import io.github.norobb.longcut.ui.home.HomeContent
import io.github.norobb.longcut.ui.home.HomeUi
import io.github.norobb.longcut.ui.home.Notice
import io.github.norobb.longcut.ui.search.Found
import io.github.norobb.longcut.ui.search.SearchActions
import io.github.norobb.longcut.ui.search.SearchContent

@Composable
private fun Home(ui: HomeUi, menu: Boolean = false) =
    MapBackdrop(me = if (ui.found) Me(listOf(38.8420, 0.1036), ui.accuracy.coerceAtLeast(15.0), null) else null) { HomeContent(ui, HomeActions(), menu) }

private val hits = Fake.HITS.take(5).mapIndexed { i, h -> h.copy(distM = 240.0 + i * 610) }

@Composable
private fun Search(q: String = "", found: Found? = null, start: Boolean = false, noRegion: Boolean = false, recents: Boolean = true, events: List<CalendarEvent> = emptyList()) =
    SearchContent(rememberTextFieldState(q), found, if (recents) Fake.HITS.take(3) else emptyList(), start, noRegion, SearchActions(), events = events)

val homeShots: Shots = mapOf(
    "home" to { Home(HomeUi(Profile.FOOT)) },
    "home-menu" to { Home(HomeUi(Profile.BIKE), menu = true) },
    "home-hint" to { Home(HomeUi(Profile.SCOOTER, Notice.LONG_PRESS)) },
    "home-ask" to { Home(HomeUi(Profile.FOOT, Notice.ASK, found = false)) },
    "home-blocked" to { Home(HomeUi(Profile.FOOT, Notice.BLOCKED, found = false)) },
    "home-approximate" to { Home(HomeUi(Profile.FOOT, Notice.APPROXIMATE, found = false)) },
    "home-off" to { Home(HomeUi(Profile.FOOT, Notice.OFF, found = false)) },
    "home-searching" to { Home(HomeUi(Profile.FOOT, Notice.SEARCHING, found = false)) },
    "home-noregion" to { Home(HomeUi(Profile.FOOT, Notice.NO_REGION, hasRegion = false, found = false)) },
    "home-outside" to { Home(HomeUi(Profile.FOOT, Notice.OUTSIDE)) },
    "home-inaccurate" to { Home(HomeUi(Profile.FOOT, Notice.INACCURATE, accuracy = 350.0)) },
    "search" to { Search() },
    "search-events" to {
        Search(events = listOf(
            CalendarEvent("Dentist", "Carrer Major, 12, 03700 Dénia, Alicante, Spain", 1_798_538_400_000, false),
            CalendarEvent("Market", "Plaça del Mercat, Dénia", 1_798_671_600_000, true),
        ))
    },
    "search-start" to { Search(start = true) },
    "search-hits" to { Search("de", Found("de", hits)) },
    "search-loading" to { Search("cast") },
    "search-refining" to { Search("dén", Found("dé", hits)) },
    "search-none" to { Search("xyzq", Found("xyzq")) },
    "search-error" to { Search("de", Found("de", err = Err.INTERNAL)) },
    "search-noregion" to { Search(noRegion = true, recents = false) },
)
