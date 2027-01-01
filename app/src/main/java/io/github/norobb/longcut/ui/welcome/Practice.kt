package io.github.norobb.longcut.ui.welcome

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.CoreError
import io.github.norobb.longcut.core.Kind
import io.github.norobb.longcut.core.RouteReq
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.label
import io.github.norobb.longcut.ui.minutes
import io.github.norobb.longcut.ui.sign.PostColumn
import io.github.norobb.longcut.ui.sign.KindPlate

data class Example(val kind: Kind, val durS: Double, val lenM: Double)

/** Made up and labelled as such; only for practice while there is no region. */
private val INVENTED = listOf(Example(Kind.SCENIC, 41 * 60.0, 2900.0), Example(Kind.BALANCED, 33 * 60.0, 2400.0), Example(Kind.DIRECT, 26 * 60.0, 1900.0))

/** Real ways between two public points in Dénia, if that region is there; otherwise null. */
internal suspend fun examples(m: AppModel): List<Example>? {
    val s = m.settings
    return try {
        m.core.route(RouteReq(listOf(38.8446, 0.1063), listOf(38.8394, 0.1102), s.profile, s.taste, System.currentTimeMillis() / 1000, avoid = s.avoiding(s.profile)))
            .routes.map { Example(it.kind, it.durS, it.lenM) }.ifEmpty { null }
    } catch (_: CoreError) {
        null
    }
}

private val Kind.meaning get() = when (this) {
    Kind.SCENIC -> R.string.welcome_practice_scenic
    Kind.BALANCED -> R.string.welcome_practice_balanced
    else -> R.string.welcome_practice_direct
}

/** Choose once, as later on the map: three signs on the post. */
@Composable
internal fun PracticeStep(s: WelcomeState) {
    var picked by rememberSaveable { mutableStateOf<Kind?>(null) }
    val res = LocalResources.current
    val large = LocalDensity.current.fontScale > 1.3f
    Head(R.string.welcome_practice_title, R.string.welcome_practice_body)
    Text(stringResource(if (s.examples == null) R.string.welcome_practice_invented else R.string.welcome_practice_denia), style = MaterialTheme.typography.titleMedium)
    PostColumn(Modifier.selectableGroup()) {
        (s.examples ?: INVENTED).forEach { e ->
            val on = e.kind == picked
            KindPlate(e.kind, on, { picked = e.kind }) {
                val name = stringResource(e.kind.label)
                val facts = res.minutes(e.durS) + "\n" + res.distance(e.lenM)
                // Below each other with a large font, otherwise the name breaks apart.
                if (large) Column(Modifier.weight(1f)) {
                    Text(name)
                    Text(facts, style = MaterialTheme.typography.titleMedium)
                } else {
                    Text(name, Modifier.weight(1f))
                    Text(facts, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
    Text(
        stringResource(picked?.meaning ?: R.string.welcome_practice_tap),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
    )
}
