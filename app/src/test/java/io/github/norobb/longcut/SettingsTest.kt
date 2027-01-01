package io.github.norobb.longcut

import io.github.norobb.longcut.core.AppJson
import io.github.norobb.longcut.core.Avoid
import io.github.norobb.longcut.core.Feat
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.data.Settings
import io.github.norobb.longcut.data.Vehicle
import io.github.norobb.longcut.data.VehicleColour
import io.github.norobb.longcut.data.VoiceMode
import io.github.norobb.longcut.ui.settings.learnedFeats
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    @Test fun learnedShowsOnlyClearTastesStrongestFirst() {
        val l = MutableList(Feat.COUNT) { 0f }
        l[Feat.VIEW] = 0.2f; l[Feat.SEA] = 0.5f; l[Feat.GREEN] = 0.09f; l[Feat.UGLY] = -0.1f; l[Feat.LIVELY] = -0.4f
        assertEquals(listOf(Feat.SEA, Feat.VIEW) to listOf(Feat.LIVELY, Feat.UGLY), learnedFeats(l))
        assertEquals(emptyList<Int>() to emptyList<Int>(), learnedFeats(List(Feat.COUNT) { 0.05f }))
    }

    @Test fun aStoredMuteStaysAndComesBackAsChosen() {
        // A file from before the three voice modes.
        val old = AppJson.decodeFromString(Settings.serializer(), """{"voice":false}""")
        assertEquals(VoiceMode.OFF, old.voiceMode)
        assertEquals(Vehicle.ARROW to VehicleColour.BLUE, old.vehicle to old.vehicleColour)
        assertEquals(listOf(true, true, true), listOf(old.mapTilt, old.headingUp, old.autoZoom))
        val warnings = old.withVoice(VoiceMode.WARNINGS)
        assertEquals(VoiceMode.OFF, warnings.copy(voice = false).voiceMode)
        assertEquals(VoiceMode.WARNINGS, warnings.withVoice(VoiceMode.OFF).copy(voice = true).voiceMode)
        assertEquals(VoiceMode.ALL, warnings.withVoice(VoiceMode.ALL).voiceMode)
    }

    @Test fun tollAndMotorwayOnlyBindCarsAndGoOutInTheCoresWords() {
        val s = Settings(avoid = setOf(Avoid.FERRY, Avoid.TOLL, Avoid.UNPAVED, Avoid.MOTORWAY, Avoid.STAIRS))
        assertEquals(listOf(Avoid.FERRY, Avoid.UNPAVED, Avoid.STAIRS), s.avoiding(Profile.FOOT))
        assertEquals(Avoid.entries - Avoid.STAIRS, s.avoiding(Profile.CAR))
        val req = RouteReq(listOf(0.0, 0.0), listOf(0.0, 0.0), Profile.CAR, emptyList(), 0, avoid = s.avoiding(Profile.CAR))
        assertTrue(AppJson.encodeToString(RouteReq.serializer(), req).contains(""""avoid":["toll","motorway","ferry","unpaved"]"""))
        assertTrue(AppJson.encodeToString(RouteReq.serializer(), req.copy(tzS = 3600)).contains(""""tz_s":3600"""))
    }

    /** The app ships a copy of the license; it must not go stale. */
    @Test fun bundledLicenseMatchesRepository() {
        assertEquals(File("../LICENSE").readText(), File("src/main/assets/licenses/AGPL-3.0.txt").readText())
    }
}
