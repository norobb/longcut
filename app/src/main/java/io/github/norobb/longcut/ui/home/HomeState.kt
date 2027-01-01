package io.github.norobb.longcut.ui.home

import io.github.norobb.longcut.core.Fix
import io.github.norobb.longcut.core.Meta

/** How things stand with the location. */
enum class Access { ASK, BLOCKED, APPROXIMATE, OFF, SEARCHING, FOUND }

/** At most one notice at a time; the order here is the priority. */
enum class Notice { NO_REGION, ASK, BLOCKED, APPROXIMATE, OFF, SEARCHING, OUTSIDE, INACCURATE, LONG_PRESS }

fun access(fine: Boolean, coarse: Boolean, blocked: Boolean, enabled: Boolean, hasFix: Boolean): Access = when {
    !fine && coarse -> Access.APPROXIMATE
    !fine -> if (blocked) Access.BLOCKED else Access.ASK
    !enabled -> Access.OFF
    hasFix -> Access.FOUND
    else -> Access.SEARCHING
}

/** From this accuracy in metres on, the point on the map is only an area. */
const val INACCURATE_M = 100.0

fun Meta.contains(at: List<Double>) = bbox.size == 4 && at[0] in bbox[0]..bbox[2] && at[1] in bbox[1]..bbox[3]

/** `regions == null`: not yet read, so claim nothing. */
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
