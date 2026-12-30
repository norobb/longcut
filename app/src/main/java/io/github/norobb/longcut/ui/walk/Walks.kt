package io.github.norobb.longcut.ui.walk

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.Walk
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Page
import io.github.norobb.longcut.ui.distance
import io.github.norobb.longcut.ui.minutes
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun WalksPage(m: AppModel) {
    val walks by produceState<List<Walk>?>(null) { value = m.store.walks() }
    WalksContent(walks, onOpen = { m.open(Page.WalkDetail(it)) }, onBack = m::back)
}

/** `walks = null` heißt: wird noch gelesen. */
@Composable
fun WalksContent(walks: List<Walk>?, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    val res = LocalResources.current
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // Kopf und Liste bleiben auch quer und auf dem Tablet in derselben Spalte.
    Surface(Modifier.fillMaxSize()) { Box(contentAlignment = Alignment.TopCenter) { Scaffold(
        Modifier.widthIn(max = 600.dp).nestedScroll(bar.nestedScrollConnection),
        topBar = {
            val total: (@Composable () -> Unit)? = walks?.takeIf { it.isNotEmpty() }?.let { list ->
                { Text(stringResource(R.string.walk_total, pluralStringResource(R.plurals.walk_count, list.size, list.size), res.distance(list.sumOf { it.walkedM }))) }
            }
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.walk_title), Modifier.semantics { heading() }) },
                subtitle = total,
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                scrollBehavior = bar,
            )
        },
    ) { pad ->
        when {
            walks == null -> Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) { LoadingIndicator() }
            walks.isEmpty() -> Empty(Modifier.fillMaxSize().padding(pad), onBack)
            else -> {
                val locale = LocalConfiguration.current.locales[0]
                val months = remember(walks) { walks.groupBy { YearMonth.from(Instant.ofEpochMilli(it.id).atZone(ZoneId.systemDefault())) }.toList() }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 16.dp),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    months.forEach { (month, list) ->
                        item(key = month.toString()) {
                            Text(
                                DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(month).replaceFirstChar { it.titlecase(locale) },
                                Modifier.padding(start = 8.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        itemsIndexed(list, key = { _, w -> w.id }) { i, w -> Row(w, i, list.size, onOpen) }
                    }
                }
            }
        }
    } } }
}

@Composable
private fun Row(w: Walk, index: Int, count: Int, onOpen: (Long) -> Unit) {
    val ctx = LocalContext.current
    val res = LocalResources.current
    SegmentedListItem(
        onClick = { onOpen(w.id) },
        shapes = ListItemDefaults.segmentedShapes(index, count),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = { RouteShape(w.route, Modifier.size(64.dp)) },
        trailingContent = w.liked?.let { liked ->
            { Icon(painterResource(if (liked) R.drawable.ic_like else R.drawable.ic_dislike), stringResource(if (liked) R.string.walk_rated_yes else R.string.walk_rated_no)) }
        },
        supportingContent = {
            Column {
                Text(walkDate(ctx, w.id))
                Text(stringResource(R.string.walk_distance_time, res.distance(w.walkedM), res.minutes(w.durS)))
                if (!w.arrived) Text(stringResource(R.string.walk_ended_early))
            }
        },
    ) { Text(walkName(w), style = MaterialTheme.typography.titleMediumEmphasized) }
}

@Composable
private fun Empty(modifier: Modifier, onBack: () -> Unit) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(R.drawable.ic_route), null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.walk_empty_title), style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
        Text(stringResource(R.string.walk_empty_text), Modifier.widthIn(max = 360.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onBack, Modifier.heightIn(min = 56.dp).fillMaxWidth().widthIn(max = 360.dp)) { Text(stringResource(R.string.walk_to_map)) }
    }
}
