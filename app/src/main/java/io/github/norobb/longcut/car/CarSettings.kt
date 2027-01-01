package io.github.norobb.longcut.car

import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.Avoid
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.VoiceMode
import io.github.norobb.longcut.data.Volume
import io.github.norobb.longcut.nav.Guide
import io.github.norobb.longcut.ui.route.label

/** The settings one needs while driving, in groups short enough for a car. Everything else stays on the phone. */
class CarSettingsScreen(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template = carContext.mapList(carContext.getString(R.string.home_settings), Action.BACK) {
        fun open(@StringRes title: Int, icon: Int, page: () -> Screen) =
            row(carContext.getString(title)) { screenManager.push(page()) }.setImage(carContext.icon(icon)).setBrowsable(true).build()
        setSingleList(
            ItemList.Builder()
                .addItem(open(R.string.drive_voice, R.drawable.ic_voice) { CarVoiceScreen(carContext) })
                .addItem(open(R.string.drive_guide_map, R.drawable.ic_map) { CarTogglesScreen(carContext, R.string.drive_guide_map, MAP) })
                .addItem(open(R.string.route_avoid, R.drawable.ic_route) { CarTogglesScreen(carContext, R.string.route_avoid, AVOID) })
                .addItem(open(R.string.car_traffic, R.drawable.ic_warning) { CarTogglesScreen(carContext, R.string.car_traffic, TRAFFIC) })
                .build(),
        )
    }
}

/** One switch: how it is read and what turning it does. */
internal class Switch(@param:StringRes val title: Int, val on: (Settings) -> Boolean, val set: (Settings, Boolean) -> Settings)

internal val MAP = listOf(
    Switch(R.string.drive_heading, { it.headingUp }) { s, on -> s.copy(headingUp = on) },
    Switch(R.string.drive_tilt, { it.mapTilt }) { s, on -> s.copy(mapTilt = on) },
    Switch(R.string.drive_zoom, { it.autoZoom }) { s, on -> s.copy(autoZoom = on) },
)
internal val AVOID = Avoid.entries.filter { it.fits(Profile.CAR) }.map { a -> Switch(a.label, { a in it.avoid }) { s, on -> s.copy(avoid = if (on) s.avoid + a else s.avoid - a) } }
internal val TRAFFIC = listOf(
    Switch(R.string.drive_traffic, { it.liveTraffic }) { s, on -> s.copy(liveTraffic = on) },
    Switch(R.string.park_auto, { it.autoPark }) { s, on -> s.copy(autoPark = on) },
)

internal class CarTogglesScreen(ctx: CarContext, @param:StringRes private val title: Int, private val switches: List<Switch>) : Screen(ctx) {
    override fun onGetTemplate(): Template = carContext.mapList(carContext.getString(title), Action.BACK) {
        val store = carContext.app.store
        setSingleList(ItemList.Builder().apply {
            switches.take(carContext.listLimit).forEach { w ->
                addItem(
                    Row.Builder().setTitle(carContext.getString(w.title))
                        .setToggle(Toggle.Builder { on -> store.save(w.set(store.settings(), on)); invalidate() }.setChecked(w.on(store.settings())).build()).build(),
                )
            }
        }.build())
    }
}

/** What is spoken and how loud; the choice in force carries a tick. */
class CarVoiceScreen(ctx: CarContext) : Screen(ctx) {
    private fun choice(@StringRes title: Int, on: Boolean, set: (Settings) -> Settings) = row(carContext.getString(title)) {
        val store = carContext.app.store
        store.save(set(store.settings()))
        Guide.voice(store.settings().voice)
        invalidate()
    }.apply { if (on) setImage(carContext.icon(R.drawable.ic_check)) }.build()

    override fun onGetTemplate(): Template = carContext.mapList(carContext.getString(R.string.drive_voice), Action.BACK) {
        val s = carContext.app.store.settings()
        val modes = listOf(R.string.drive_voice_all, R.string.drive_voice_warnings, R.string.drive_voice_off)
        val volumes = listOf(R.string.drive_volume_soft, R.string.drive_volume_normal, R.string.drive_volume_loud)
        setSingleList(ItemList.Builder().apply {
            VoiceMode.entries.forEach { m -> addItem(choice(modes[m.ordinal], s.voiceMode == m) { it.withVoice(m) }) }
            Volume.entries.forEach { v -> addItem(choice(volumes[v.ordinal], s.volume == v) { it.copy(volume = v) }) }
        }.build())
    }
}
