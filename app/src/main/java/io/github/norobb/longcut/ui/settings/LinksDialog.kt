package io.github.norobb.longcut.ui.settings

import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.norobb.longcut.R

/** Whether the system hands Google's short links to this app. Null before Android 12, which asks at the first link instead. */
fun opensLinks(ctx: Context): Boolean? {
    if (Build.VERSION.SDK_INT < 31) return null
    val state = ctx.getSystemService(DomainVerificationManager::class.java)?.getDomainVerificationUserState(ctx.packageName) ?: return null
    return state.isLinkHandlingAllowed && state.hostToStateMap["maps.app.goo.gl"] == DomainVerificationUserState.DOMAIN_STATE_SELECTED
}

/** Two steps, since the system lets nobody take a link that its verified owner still opens. */
@Composable
fun LinksDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.links_title)) },
        text = { Text(stringResource(R.string.links_how), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton({ linkSettings(ctx, "com.google.android.apps.maps") }) { Text("1. Google Maps") }
                TextButton({ linkSettings(ctx, ctx.packageName) }) { Text("2. Longcut") }
            }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.close)) } },
    )
}

/** The page for an app's links; where a maker left it out, the app's own page, which leads there. */
private fun linkSettings(ctx: Context, app: String) {
    listOf(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .firstOrNull { runCatching { ctx.startActivity(Intent(it, Uri.fromParts("package", app, null))) }.isSuccess }
}
