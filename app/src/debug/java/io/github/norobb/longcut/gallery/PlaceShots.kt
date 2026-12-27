package io.github.norobb.longcut.gallery

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import io.github.norobb.longcut.core.Fake
import io.github.norobb.longcut.core.Open
import io.github.norobb.longcut.core.Place
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.ui.Plan
import io.github.norobb.longcut.ui.PlanStatus
import io.github.norobb.longcut.ui.place.Category
import io.github.norobb.longcut.ui.place.Day
import io.github.norobb.longcut.ui.place.Nearby
import io.github.norobb.longcut.ui.place.NearbyResult
import io.github.norobb.longcut.ui.place.PlaceContent
import io.github.norobb.longcut.ui.place.PlaceUi
import io.github.norobb.longcut.ui.place.PlacesBar
import io.github.norobb.longcut.ui.place.closedText
import io.github.norobb.longcut.ui.place.placeMark
import io.github.norobb.longcut.ui.route.PlanActions
import io.github.norobb.longcut.ui.route.PlanContent
import io.github.norobb.longcut.ui.search.SearchActions
import io.github.norobb.longcut.ui.search.SearchContent
import java.time.LocalDateTime

private val now = LocalDateTime.of(2026, 12, 28, 11, 30)
private val week = (0L until 7).map { Day(now.toLocalDate().plusDays(it), when (it) { 4L -> null; 6L -> emptyList(); else -> listOf(480 to 840) }) }
private val places = Fake.PLACES.mapIndexed { i, p -> p.copy(distM = 120.0 + i * 340) }
private val open = places[0]
private val unsure = places[2]

@Composable
private fun Detail(p: Place, week: List<Day>) = PlaceContent(PlaceUi(false, p, week, now))

@Composable
private fun Kinds(n: Nearby?) = SearchContent(rememberTextFieldState(), null, Fake.HITS.take(2), false, false, SearchActions(), n)

private val SPOT = Fake.HITS[0]

val placeShots: Shots = mapOf(
    "place-kinds" to { Kinds(null) },
    "place-list" to { Kinds(Nearby(Category.FOOD, false, true, NearbyResult(places))) },
    "place-list-empty" to { Kinds(Nearby(Category.WATER, true, true, NearbyResult())) },
    "place-detail" to { Detail(open, week) },
    "place-unsure" to { Detail(unsure, week.map { it.copy(spans = null) }) },
    "place-closed" to { Detail(places[1].copy(open = Open.CLOSED), week) },
    "place-bare" to { Detail(places[3], emptyList()) },
    "place-map" to { MapBackdrop(marks = places.map(::placeMark)) { PlacesBar(places.size, Category.RESTAURANT, elsewhere = true, list = {}, close = {}) } },
    "point" to { MapBackdrop(marks = listOf(io.github.norobb.longcut.map.Mark(SPOT.at, "pin", pin = true))) { io.github.norobb.longcut.ui.spots.PointContent(SPOT, 420.0, false, null, io.github.norobb.longcut.ui.spots.PointActions()) } },
    "point-parked" to { MapBackdrop(marks = listOf(io.github.norobb.longcut.map.Mark(SPOT.at, "parked"))) { io.github.norobb.longcut.ui.spots.PointContent(SPOT, 420.0, false, io.github.norobb.longcut.data.Parked(SPOT.at, 1_766_660_000_000, SPOT.area), io.github.norobb.longcut.ui.spots.PointActions()) } },
    "saved" to { io.github.norobb.longcut.ui.spots.SavedContent(Fake.HITS.take(3), null, {}, {}, {}, {}, {}) },
    "place-arrival" to {
        PlanContent(
            Plan(to = Fake.HITS[4], status = PlanStatus.READY, routes = listOf(Fake.ROUTES.getValue("scenic"))), null, PlanActions(), Profile.FOOT,
            startExpanded = true, closed = closedText("2026-12-29T08:00"),
        )
    },
)
