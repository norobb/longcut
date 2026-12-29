package io.github.norobb.longcut.data

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import io.github.norobb.longcut.R
import io.github.norobb.longcut.core.AppJson
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** All that is kept of the Google account. The access token is not: Play services hands one out when it is needed. */
@Serializable
data class GoogleAccount(val name: String = "", val email: String, val picture: String = "")

/** An event of the own calendar that has an address. [start] in Unix milliseconds. */
data class CalendarEvent(val title: String, val place: String, val start: Long, val allDay: Boolean) {
    /** Only the place, never the title. Calendars write an address in one line, contacts in several. */
    val query get() = contactQuery(addressLines(place))
}

private const val CALENDAR = "https://www.googleapis.com/auth/calendar.events.owned.readonly"
private const val FRESH_MS = 5 * 60_000L

/** "Carrer Major, 12, 03700 Dénia": the number belongs to the street. */
private val HOUSE = Regex(""",\s+(\d{1,4}\s?[a-z]?|s/n)(?=,|$)""", RegexOption.IGNORE_CASE)

/** An address of one line as [contactQuery] reads it. */
internal fun addressLines(address: String) = address.replace(HOUSE, " $1").replace(", ", "\n")

/** Links, also without a scheme ("meet.jit.si/room", but not "Av.Diagonal/Balmes"), and what calendars write for a video call. */
private val ONLINE = Regex("""://|\bwww\.|\w\.(?-i:[a-z]{2,})/\S|\b(?:zoom\.us|meet\.google\.com|teams\.(?:microsoft|live)\.com|webex\.com|microsoft teams|google meet)\b""", RegexOption.IGNORE_CASE)

@Serializable
private class Events(val items: List<Item> = emptyList()) {
    @Serializable
    class Item(val summary: String = "", val location: String = "", val start: Start = Start())
    @Serializable
    class Start(val date: String? = null, val dateTime: String? = null)
}

fun eventsUrl(now: Instant): String {
    val from = now.truncatedTo(ChronoUnit.SECONDS)
    return "https://www.googleapis.com/calendar/v3/calendars/primary/events?timeMin=$from&timeMax=${from.plus(14, ChronoUnit.DAYS)}" +
        "&singleEvents=true&orderBy=startTime&maxResults=50&fields=items(summary,location,start)"
}

/** The next five events that lead somewhere. */
fun parseEvents(bytes: ByteArray, zone: ZoneId): List<CalendarEvent> =
    AppJson.decodeFromString(Events.serializer(), bytes.decodeToString()).items.mapNotNull { e ->
        val place = e.location.trim()
        val start = e.start.dateTime?.let { OffsetDateTime.parse(it).toInstant() } ?: e.start.date?.let { LocalDate.parse(it).atStartOfDay(zone).toInstant() }
        if (start == null || ONLINE.containsMatchIn(place)) return@mapNotNull null
        CalendarEvent(clean(e.summary), place, start.toEpochMilli(), e.start.dateTime == null).takeIf { it.query.isNotBlank() }
    }.take(5)

fun parseProfile(bytes: ByteArray): GoogleAccount {
    val a = AppJson.decodeFromString(GoogleAccount.serializer(), bytes.decodeToString())
    require(a.email.isNotBlank())
    val picture = a.picture.takeIf { it.startsWith("https://") && runCatching { java.net.URI(it).host }.getOrNull()?.endsWith(".googleusercontent.com") == true }
    return GoogleAccount(clean(a.name).ifEmpty { a.email }, a.email, picture.orEmpty())
}

/** The optional Google account: signing in through Play services, and the next events for the search. Main thread only. */
class Google(private val ctx: Context, private val store: Store, private val scope: CoroutineScope) {
    private val client by lazy { Identity.getAuthorizationClient(ctx) }
    private val scopes = listOf(
        "openid", "https://www.googleapis.com/auth/userinfo.email", "https://www.googleapis.com/auth/userinfo.profile", CALENDAR,
    ).map(::Scope)
    private var job: Job? = null
    private var loadedAt: Long? = null

    var busy by mutableStateOf(false)
        private set
    /** Why signing in did not work, as a string resource. */
    var error by mutableStateOf<Int?>(null)
        private set
    /** Signed in, but Google does not let us read the calendar. */
    var noCalendar by mutableStateOf(false)
        private set
    /** In memory only. */
    var events by mutableStateOf(emptyList<CalendarEvent>())
        private set

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(scopes).apply {
        store.google()?.let { setAccount(it.system()) } ?: setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
    }.build()

    /** Signs in or, if that is done, asks for the calendar again. [show] opens Google's window, whose answer goes to [answer]. */
    fun signIn(show: (PendingIntent) -> Unit) = attempt {
        val r = client.authorize(request()).await()
        r.pendingIntent?.let(show) ?: keep(r)
    }

    /** Null = the window was closed. */
    fun answer(data: Intent?) { if (data != null) attempt { keep(client.getAuthorizationResultFromIntent(data)) } }

    private fun attempt(work: suspend () -> Unit) {
        if (busy) return
        job?.cancel()
        busy = true
        error = null
        job = scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = reason(e)
            } finally {
                busy = false
            }
        }
    }

    private suspend fun keep(r: AuthorizationResult) {
        store.keepGoogle(parseProfile(fetch("https://www.googleapis.com/oauth2/v3/userinfo", r.accessToken!!)))
        noCalendar = CALENDAR !in r.grantedScopes
        loadedAt = null
    }

    private fun reason(e: Exception): Int? {
        val code = (e as? ApiException)?.statusCode
        return when {
            // Play services also reports a missing OAuth client under a general code, with this number in the text.
            code == CommonStatusCodes.DEVELOPER_ERROR || "[28444]" in e.message.orEmpty() -> R.string.google_not_set_up
            code == CommonStatusCodes.CANCELED -> null
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) != ConnectionResult.SUCCESS -> R.string.google_no_play
            else -> R.string.google_failed
        }
    }

    /** Asks for the events unless they are fresh. If anything goes wrong, there are none. */
    fun load() {
        if (store.google() == null || job?.isActive == true || loadedAt?.let { SystemClock.elapsedRealtime() - it < FRESH_MS } == true) return
        job = scope.launch {
            events = try {
                val r = client.authorize(request()).await()
                noCalendar = r.hasResolution() || CALENDAR !in r.grantedScopes
                if (noCalendar) emptyList() else parseEvents(fetch(eventsUrl(Instant.now()), r.accessToken!!), ZoneId.systemDefault())
                    .also { loadedAt = SystemClock.elapsedRealtime() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    /** Whatever is still on its way is dropped. Offline the grant stays at Google until it is removed there. */
    fun signOut() {
        val account = store.google() ?: return
        job?.cancel()
        client.revokeAccess(RevokeAccessRequest.builder().setAccount(account.system()).setScopes(scopes).build())
        store.keepGoogle(null)
        events = emptyList()
        noCalendar = false
        error = null
        loadedAt = null
    }

    private fun GoogleAccount.system() = Account(email, "com.google")

    private suspend fun fetch(url: String, token: String): ByteArray = withContext(Dispatchers.IO) {
        try {
            get(url) {
                // The token is for this address only.
                it.instanceFollowRedirects = false
                it.setRequestProperty("Authorization", "Bearer $token")
            } ?: throw IOException("HTTP 404")
        } catch (e: IOException) {
            // Taken back at Google: Play services would keep handing out the same token until it expires.
            if (e.message == "HTTP 401") client.clearToken(ClearTokenRequest.builder().setToken(token).build())
            throw e
        }
    }
}
