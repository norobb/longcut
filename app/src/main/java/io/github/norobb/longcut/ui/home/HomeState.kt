package io.github.norobb.longcut.ui.home

import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Meta

/** Wie es um den Standort steht. */
enum class Access { ASK, BLOCKED, APPROXIMATE, OFF, SEARCHING, FOUND }

/** Höchstens ein Hinweis gleichzeitig; die Reihenfolge hier ist der Vorrang. */
enum class Notice { NO_REGION, ASK, BLOCKED, APPROXIMATE, OFF, SEARCHING, OUTSIDE, INACCURATE, LONG_PRESS }

fun access(fine: Boolean, coarse: Boolean, blocked: Boolean, enabled: Boolean, hasFix: Boolean): Access = when {
    !fine && coarse -> Access.APPROXIMATE
    !fine -> if (blocked) Access.BLOCKED else Access.ASK
    !enabled -> Access.OFF
    hasFix -> Access.FOUND
    else -> Access.SEARCHING
}

/** Ab dieser Genauigkeit in Metern ist der Punkt auf der Karte nur noch eine Gegend. */
const val INACCURATE_M = 100.0

fun Meta.contains(at: List<Double>) = bbox.size == 4 && at[0] in bbox[0]..bbox[2] && at[1] in bbox[1]..bbox[3]

/** `regions == null`: noch nicht gelesen, also nichts behaupten. */
fun notice(access: Access, here: Fix?, regions: List<Meta>?, dismissed: Set<Notice>, live: Boolean = false): Notice? = listOfNotNull(
    Notice.NO_REGION.takeIf { regions?.isEmpty() == true },
    when (access) {
        Access.ASK -> Notice.ASK
        Access.BLOCKED -> Notice.BLOCKED
        Access.APPROXIMATE -> Notice.APPROXIMATE
        Access.OFF -> Notice.OFF
        Access.SEARCHING -> Notice.SEARCHING
        Access.FOUND -> null
    },
    Notice.OUTSIDE.takeIf { access == Access.FOUND && here != null && !regions.isNullOrEmpty() && regions.none { it.contains(here.at) } },
    Notice.INACCURATE.takeIf { access == Access.FOUND && here != null && here.acc > INACCURATE_M },
    Notice.LONG_PRESS.takeIf { !regions.isNullOrEmpty() },
).firstOrNull { it !in dismissed && (!live || it == Notice.INACCURATE) }
