package io.github.norobb.longcut.ui.welcome

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.norobb.longcut.R
import io.github.norobb.longcut.data.AiAccount
import io.github.norobb.longcut.data.AiError
import io.github.norobb.longcut.data.AiException
import io.github.norobb.longcut.data.AiProvider
import io.github.norobb.longcut.data.OPENROUTER
import io.github.norobb.longcut.data.check
import io.github.norobb.longcut.data.checkTomtom
import io.github.norobb.longcut.data.fastModel
import io.github.norobb.longcut.data.validBase
import io.github.norobb.longcut.ui.AppModel
import io.github.norobb.longcut.ui.Sign
import io.github.norobb.longcut.ui.settings.ListPage
import io.github.norobb.longcut.ui.sign.PlainButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The order is that of the list: first what works without payment. */
enum class Service(
    @param:StringRes val title: Int,
    @param:StringRes val cost: Int,
    @param:ArrayRes val steps: Int,
    @param:StringRes val sends: Int,
    /** Official page where the key can be had; none for your own server. */
    val page: String?,
    /** Null for TomTom. */
    val provider: AiProvider?,
    val base: String = provider?.base.orEmpty(),
) {
    OPENROUTER_FREE(R.string.ai_openrouter, R.string.ai_openrouter_cost, R.array.ai_openrouter_steps, R.string.ai_openrouter_sends, "https://openrouter.ai/keys", AiProvider.COMPATIBLE, OPENROUTER),
    GEMINI(R.string.ai_gemini, R.string.ai_gemini_cost, R.array.ai_gemini_steps, R.string.ai_sends, "https://aistudio.google.com/apikey", AiProvider.GEMINI),
    OPENAI(R.string.ai_openai, R.string.ai_openai_cost, R.array.ai_openai_steps, R.string.ai_sends, "https://platform.openai.com/api-keys", AiProvider.OPENAI),
    ANTHROPIC(R.string.ai_anthropic, R.string.ai_anthropic_cost, R.array.ai_anthropic_steps, R.string.ai_sends, "https://platform.claude.com/keys/api-keys", AiProvider.ANTHROPIC),
    OWN(R.string.ai_own, R.string.ai_own_cost, R.array.ai_own_steps, R.string.ai_sends, null, AiProvider.COMPATIBLE),
    TOMTOM(R.string.ai_tomtom, R.string.ai_tomtom_cost, R.array.ai_tomtom_steps, R.string.ai_tomtom_sends, "https://my.tomtom.com/keys", null),
    ;

    fun holds(a: AiAccount?) = a != null && a.provider == provider && (this == OWN && a.base != OPENROUTER || a.base == base)
}

@get:StringRes
val AiError.text get() = when (this) {
    AiError.ADDRESS -> R.string.ai_err_address
    AiError.NET -> R.string.ai_err_net
    AiError.BUSY -> R.string.ai_err_busy
    AiError.KEY -> R.string.ai_err_key
    AiError.LIMIT -> R.string.ai_err_limit
    AiError.MODEL -> R.string.ai_err_model
    AiError.REFUSED -> R.string.ai_err_refused
    AiError.CUT -> R.string.ai_err_cut
    AiError.ANSWER -> R.string.ai_err_answer
}

/** State of the check: null = not yet, `Ok` with the models to choose from. */
sealed interface Check {
    data object Running : Check
    data class Ok(val models: List<String> = emptyList()) : Check
    data class Failed(val error: AiError) : Check
}

/** List of the services and one page per service. */
@Composable
fun KeysPage(m: AppModel, onBack: () -> Unit) {
    var open by rememberSaveable { mutableStateOf<Service?>(null) }
    val service = open
    if (service == null) {
        BackHandler(onBack = onBack)
        KeyList({ if (it == Service.TOMTOM) m.tomtom != null else it.holds(m.ai) }, { open = it }, onBack)
        return
    }
    val back = { open = null }
    BackHandler(onBack = back)
    SecureWindow()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Only `remember` on purpose: a key does not belong in the saved state.
    val key = remember(service) { TextFieldState() }
    val base = remember(service) { TextFieldState(m.ai?.takeIf { service == Service.OWN && service.holds(it) }?.base.orEmpty()) }
    var result by remember(service) { mutableStateOf<Check?>(null) }
    var model by remember(service) { mutableStateOf(m.ai?.takeIf(service::holds)?.model.orEmpty()) }
    // A changed input is unchecked again and must not be saved.
    LaunchedEffect(key, base) { snapshotFlow { key.text.toString() to base.text.toString() }.drop(1).collect { result = null } }
    val saved = if (service == Service.TOMTOM) m.tomtom != null else service.holds(m.ai)

    fun account(): AiAccount {
        val typed = key.text.toString().trim()
        val address = if (service == Service.OWN) base.text.toString().trim() else service.base
        // An empty field means the stored key, but only for the stored address.
        val used = typed.ifEmpty { m.ai?.takeIf { service.holds(it) && it.base == address }?.key.orEmpty() }
        return AiAccount(service.provider!!, used, model, address)
    }

    KeyContent(
        service, key, base.takeIf { service == Service.OWN }, saved, result, model,
        otherSaved = service != Service.TOMTOM && !saved && m.ai != null,
        onOpen = {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, service.page!!.toUri()))
            } catch (_: ActivityNotFoundException) {
            }
        },
        onPaste = { paste(ctx, key); result = null },
        onCheck = {
            result = Check.Running
            val a = if (service == Service.TOMTOM) null else account()
            val tomtom = key.text.toString().trim().ifEmpty { m.tomtom.orEmpty() }
            scope.launch {
                result = try {
                    val models = withContext(Dispatchers.IO) { if (a == null) emptyList<String>().also { checkTomtom(tomtom) } else check(a) }
                    if (model !in models) model = models.singleOrNull() ?: service.provider?.let { fastModel(it, models) }.orEmpty()
                    Check.Ok(models)
                } catch (e: AiException) {
                    Check.Failed(e.error)
                }
            }
        },
        onModel = { model = it },
        onSave = {
            if (service == Service.TOMTOM) m.saveTomtom(key.text.toString().trim()) else m.saveAi(account())
            key.clearText()
        },
        onDelete = {
            if (service == Service.TOMTOM) m.saveTomtom(null) else m.saveAi(null)
            key.clearText(); result = null; model = ""
        },
        onBack = back,
    )
}

/** No screenshots and no thumbnail while the input is open. */
@Composable
private fun SecureWindow() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** Pastes and empties the clipboard, so that no other app finds the key there. */
private fun paste(ctx: Context, into: TextFieldState) {
    val clip = ctx.getSystemService(ClipboardManager::class.java)
    val text = clip.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
    if (text.isEmpty()) return
    into.setTextAndPlaceCursorAtEnd(text)
    if (android.os.Build.VERSION.SDK_INT >= 28) clip.clearPrimaryClip() else clip.setPrimaryClip(ClipData.newPlainText("", ""))
}

@Composable
fun KeyList(has: (Service) -> Boolean, onOpen: (Service) -> Unit, onBack: () -> Unit) {
    ListPage(stringResource(R.string.ai_title), onBack) {
        item { Text(stringResource(R.string.ai_intro), Modifier.padding(horizontal = 4.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge) }
        Service.entries.forEach { s ->
            item {
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(s) }.heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 10.dp),
                    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(s.title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(s.cost), style = MaterialTheme.typography.bodyMedium, color = Sign.post)
                        if (has(s)) Text(stringResource(R.string.ai_saved), style = MaterialTheme.typography.labelLarge, color = Sign.moss)
                    }
                    Icon(painterResource(R.drawable.ic_back), null, Modifier.mirrored())
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun KeyContent(
    service: Service,
    key: TextFieldState,
    /** Only for your own server. */
    base: TextFieldState?,
    saved: Boolean,
    check: Check?,
    model: String,
    otherSaved: Boolean = false,
    onOpen: () -> Unit = {},
    onPaste: () -> Unit = {},
    onCheck: () -> Unit = {},
    onModel: (String) -> Unit = {},
    onSave: () -> Unit = {},
    onDelete: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    ListPage(stringResource(service.title), onBack) {
        item {
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(stringResource(service.cost), style = MaterialTheme.typography.bodyLarge)
                stringArrayResource(service.steps).forEachIndexed { i, step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("${i + 1}.", style = MaterialTheme.typography.titleMedium)
                        Text(step, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (service.page != null) PlainButton(onOpen, Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_open), null)
                    Text(stringResource(R.string.ai_open_page))
                }
                if (base != null) {
                    OutlinedTextField(
                        base, Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.ai_address)) },
                        isError = base.text.isNotBlank() && !validBase(base.text.toString().trim()),
                        supportingText = { Text(stringResource(R.string.ai_address_hint)) },
                    )
                }
                SecureTextField(
                    key, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(if (saved) R.string.ai_key_saved else R.string.ai_key)) },
                )
                PlainButton(onPaste, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ai_paste)) }
                val usable = (saved || key.text.isNotBlank() || base != null) && (base == null || validBase(base.text.toString().trim()))
                PlainButton(onCheck, Modifier.fillMaxWidth(), enabled = usable && check != Check.Running) { Text(stringResource(R.string.ai_check)) }
                when (check) {
                    null -> Unit
                    Check.Running -> Status(stringResource(R.string.ai_checking))
                    is Check.Failed -> Status(stringResource(check.error.text), error = true)
                    is Check.Ok -> {
                        Status(stringResource(if (service == Service.TOMTOM) R.string.ai_ok else R.string.ai_ok_pick))
                        if (service != Service.TOMTOM && check.models.isEmpty()) Status(stringResource(R.string.ai_no_models), error = true)
                    }
                }
                if (service != Service.TOMTOM && model.isNotEmpty() && check !is Check.Ok) Text(stringResource(R.string.ai_model, model), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (check is Check.Ok && service != Service.TOMTOM) {
            check.models.forEach { id ->
                item(key = id) {
                    val on = id == model
                    Row(
                        Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton) { onModel(id) }.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        Text(id, Modifier.weight(1f), style = if (on) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
                        if (on) Icon(painterResource(R.drawable.ic_check), null)
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 4.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (otherSaved) Text(stringResource(R.string.ai_replaces), style = MaterialTheme.typography.bodyMedium)
                // Saving only after a successful check, for AI services with a chosen model.
                val ready = check is Check.Ok && (service == Service.TOMTOM && key.text.isNotBlank() || service != Service.TOMTOM && model.isNotEmpty())
                PlainButton(onSave, Modifier.fillMaxWidth(), enabled = ready, filled = true) { Text(stringResource(R.string.ai_save)) }
                if (saved) PlainButton(onDelete, Modifier.fillMaxWidth(), danger = true) { Text(stringResource(R.string.ai_delete)) }
                Text(stringResource(service.sends), style = MaterialTheme.typography.bodyMedium, color = Sign.post)
            }
        }
    }
}

@Composable
private fun Status(text: String, error: Boolean = false) {
    Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp)) {
        if (error) Icon(painterResource(R.drawable.ic_warning), null, tint = Sign.rowan)
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

private fun Modifier.mirrored() = graphicsLayer { scaleX = -1f }
