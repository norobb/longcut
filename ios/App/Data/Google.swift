// The optional Google account, the twin of data/Google.kt: signing in, and the next events for the search.
// Without Google's SDK: its page in the system's browser window, a code with PKCE, and the refresh token in the Keychain.
import CryptoKit
import Foundation
import Observation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The OAuth client of type iOS, "123-abc.apps.googleusercontent.com" (docs/BUILD.md, "Google sign-in setup"). Not a secret.
/// Empty: the settings do not offer the sign-in.
let GOOGLE_CLIENT_ID = "1003963066752-ggrgeboq2i8a1f4trvjc8l4bipkrmd0t.apps.googleusercontent.com"

/// All that is kept of the Google account, besides the refresh token in the Keychain.
struct GoogleAccount: Codable, Equatable, Sendable {
    var name: String
    var email: String
    var picture = ""
}

/// An event of the own calendar that has an address. `start` in Unix milliseconds.
struct CalendarEvent: Equatable, Sendable {
    var title: String
    var place: String
    var start: Int
    var allDay: Bool

    /// Only the place, never the title. Calendars write an address in one line, contacts in several.
    var query: String {
        contactQuery(addressLines(place))
    }
}

private let CALENDAR = "https://www.googleapis.com/auth/calendar.events.owned.readonly"
private let SCOPES = "openid https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/userinfo.profile \(CALENDAR)"
private let TOKEN_URL = "https://oauth2.googleapis.com/token"

/// "Carrer Major, 12, 03700 Dénia": the number belongs to the street.
private let HOUSE = #"(?i),\s+(\d{1,4}\s?[a-z]?|s/n)(?=,|$)"#

/// An address of one line as `contactQuery` reads it.
func addressLines(_ address: String) -> String {
    address.replacingOccurrences(of: HOUSE, with: " $1", options: .regularExpression).replacingOccurrences(of: ", ", with: "\n")
}

/// Links, also without a scheme ("meet.jit.si/room", but not "Av.Diagonal/Balmes"), and what calendars write for a video call.
private let ONLINE = #"(?i)://|\bwww\.|\w\.(?-i:[a-z]{2,})/\S|\b(?:zoom\.us|meet\.google\.com|teams\.(?:microsoft|live)\.com|webex\.com|microsoft teams|google meet)\b"#

// MARK: - Answers

func eventsUrl(_ now: Date) -> String {
    let f = ISO8601DateFormatter()
    let from = Date(timeIntervalSince1970: now.timeIntervalSince1970.rounded(.down))
    return "https://www.googleapis.com/calendar/v3/calendars/primary/events?timeMin=\(f.string(from: from))"
        + "&timeMax=\(f.string(from: from.addingTimeInterval(14 * 86_400)))"
        + "&singleEvents=true&orderBy=startTime&maxResults=50&fields=items(summary,location,start)"
}

/// The next five events that lead somewhere.
func parseEvents(_ data: Data, _ zone: TimeZone) -> [CalendarEvent] {
    let all = Json.object(data)?["items"]?.list ?? []
    return Array(all.compactMap { e -> CalendarEvent? in
        let place = (e["location"]?.str ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let time = e["start"]?["dateTime"]?.str
        guard place.range(of: ONLINE, options: .regularExpression) == nil,
              let start = time.map({ ISO8601DateFormatter().date(from: $0) }) ?? midnight(e["start"]?["date"]?.str, zone) else { return nil }
        let event = CalendarEvent(title: clean(e["summary"]?.str), place: place, start: Int(start.timeIntervalSince1970 * 1000), allDay: time == nil)
        return event.query.isEmpty ? nil : event
    }.prefix(5))
}

/// "2026-12-31" begins at midnight here, not in Greenwich.
private func midnight(_ day: String?, _ zone: TimeZone) -> Date? {
    let n = (day ?? "").split(separator: "-").compactMap { Int($0) }
    if n.count != 3 { return nil }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    return calendar.date(from: DateComponents(year: n[0], month: n[1], day: n[2]))
}

/// nil without an e-mail address.
func parseProfile(_ data: Data) -> GoogleAccount? {
    let o = Json.object(data)
    guard let email = o?["email"]?.str, !email.isEmpty else { return nil }
    let name = clean(o?["name"]?.str)
    let picture = o?["picture"]?.str ?? ""
    let ours = picture.hasPrefix("https://") && URL(string: picture)?.host?.hasSuffix(".googleusercontent.com") == true
    return GoogleAccount(name: name.isEmpty ? email : name, email: email, picture: ours ? picture : "")
}

// MARK: - Signing in

private func base64url(_ data: Data) -> String {
    data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
}

/// 256 random bits.
private func secret() -> String { base64url(SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }) }

/// PKCE, S256: only who holds the verifier can use the code.
func challenge(_ verifier: String) -> String { base64url(Data(SHA256.hash(data: Data(verifier.utf8)))) }

/// The client ID reversed: the scheme Google leads back to. The browser window catches it, so Info.plist need not know it.
func googleScheme(_ id: String = GOOGLE_CLIENT_ID) -> String { id.split(separator: ".").reversed().joined(separator: ".") }

private func form(_ fields: KeyValuePairs<String, String>) -> String { fields.map { "\($0.key)=\(enc($0.value))" }.joined(separator: "&") }

/// With `email` it asks that account once more, for the calendar.
func signInUrl(_ id: String, verifier: String, state: String, email: String?) -> String {
    "https://accounts.google.com/o/oauth2/v2/auth?" + form([
        "client_id": id, "redirect_uri": googleScheme(id) + ":/oauth2redirect", "response_type": "code", "scope": SCOPES,
        "code_challenge": challenge(verifier), "code_challenge_method": "S256", "state": state,
    ]) + (email.map { "&" + form(["prompt": "consent", "login_hint": $0]) } ?? "&prompt=select_account")
}

/// The code in the address Google led back to; nil when access was refused there.
func signInCode(_ back: URL, state: String) throws -> String? {
    let items = URLComponents(url: back, resolvingAgainstBaseURL: false)?.queryItems ?? []
    func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
    // Not the answer to our question.
    guard value("state") == state else { throw HttpError() }
    if value("error") == "access_denied" { return nil }
    guard let code = value("code"), !code.isEmpty else { throw HttpError() }
    return code
}

private func request(_ url: String) throws -> URLRequest {
    guard let address = URL(string: url) else { throw HttpError() }
    var r = URLRequest(url: address)
    r.timeoutInterval = 12
    r.setValue(AGENT, forHTTPHeaderField: "User-Agent")
    // The system would send the languages of the device.
    r.setValue("*", forHTTPHeaderField: "Accept-Language")
    return r
}

private func post(_ url: String, _ fields: KeyValuePairs<String, String>) throws -> URLRequest {
    var r = try request(url)
    r.httpMethod = "POST"
    r.httpBody = Data(form(fields).utf8)
    r.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
    return r
}

@MainActor @Observable
final class Google {
    @ObservationIgnored private let store: Store
    @ObservationIgnored private let vault: KeyVault
    @ObservationIgnored private let via: AiTransport
    /// What is on its way; whoever cancels it also replaces it.
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var access: (token: String, until: ContinuousClock.Instant)?
    @ObservationIgnored private var loadedAt: ContinuousClock.Instant?

    private(set) var busy = false
    /// Why signing in did not work, a string key.
    private(set) var error: String?
    /// Signed in, but Google does not let us read the calendar.
    private(set) var noCalendar = false
    /// In memory only.
    private(set) var events: [CalendarEvent] = []

    init(store: Store, vault: KeyVault = .google, via: @escaping AiTransport = aiSend) {
        self.store = store
        self.vault = vault
        self.via = via
    }

    /// Signs in or, if that is done, asks for the calendar again. `open` shows Google's page and returns the address it
    /// led back to; nil = the window was closed.
    func signIn(_ open: @escaping @MainActor (URL) async throws -> URL?) {
        if busy { return }
        job?.cancel()
        busy = true
        error = nil
        job = Task {
            do {
                try await signedIn(open)
            } catch {
                access = nil
                if !Task.isCancelled { self.error = "google_failed" }
            }
            busy = false
            if !Task.isCancelled { job = nil }
        }
    }

    private func signedIn(_ open: @MainActor (URL) async throws -> URL?) async throws {
        let verifier = secret(), state = secret()
        guard let url = URL(string: signInUrl(GOOGLE_CLIENT_ID, verifier: verifier, state: state, email: store.google?.email)) else { throw HttpError() }
        guard let back = try await open(url), let code = try signInCode(back, state: state) else { return }
        let answer = try await tokens(["client_id": GOOGLE_CLIENT_ID, "grant_type": "authorization_code", "code": code,
                                       "code_verifier": verifier, "redirect_uri": googleScheme() + ":/oauth2redirect"])
        guard let refresh = answer["refresh_token"]?.str else { throw HttpError() }
        let token = try keep(answer)
        guard let account = parseProfile(try await fetch("https://www.googleapis.com/oauth2/v3/userinfo", token)) else { throw HttpError() }
        // Another account was chosen: the grant of the first one is no longer needed.
        if let old = store.google, old.email != account.email {
            if let refresh = vault.loadText() { revoke(refresh) }
            events = []
        }
        guard vault.saveText(refresh) else {
            revoke(refresh)
            forget()
            error = "ai_save_failed"
            return
        }
        store.keepGoogle(account)
        loadedAt = nil
    }

    /// Asks for the events unless they are fresh. If anything goes wrong, there are none.
    func load() {
        if store.google == nil || job != nil { return }
        if let loadedAt, loadedAt.duration(to: .now) < .seconds(300) { return }
        job = Task {
            var found: [CalendarEvent] = []
            var fresh: ContinuousClock.Instant?
            if let token = try? await accessToken(), !noCalendar, let data = try? await fetch(eventsUrl(Date()), token) {
                found = parseEvents(data, .current)
                fresh = .now
            }
            // Signed out meanwhile.
            if Task.isCancelled { return }
            events = found
            loadedAt = fresh
            job = nil
        }
    }

    /// Whatever is still on its way is dropped. Offline the grant stays at Google until it is removed there.
    func signOut() {
        if let refresh = vault.loadText() { revoke(refresh) }
        forget()
    }

    private func revoke(_ token: String) {
        Task { [via] in _ = try? await via(try post("https://oauth2.googleapis.com/revoke", ["token": token])) }
    }

    private func forget() {
        job?.cancel()
        job = nil
        vault.delete()
        store.keepGoogle(nil)
        access = nil
        loadedAt = nil
        events = []
        noCalendar = false
        error = nil
    }

    /// An access token, which only lives in memory. Without a grant any more this phone is signed out.
    private func accessToken() async throws -> String {
        if let access, access.until > .now { return access.token }
        guard let refresh = vault.loadText() else {
            forget()
            throw HttpError()
        }
        let answer = try await tokens(["client_id": GOOGLE_CLIENT_ID, "grant_type": "refresh_token", "refresh_token": refresh])
        if answer["error"]?.str == "invalid_grant" { forget() }
        return try keep(answer)
    }

    /// Google's answer, also the one that says no.
    private func tokens(_ fields: KeyValuePairs<String, String>) async throws -> [String: Json] {
        let reply = try await via(try post(TOKEN_URL, fields))
        try Task.checkCancellation()
        guard [200, 400].contains(reply.status), let answer = Json.object(reply.body) else { throw HttpError() }
        return answer
    }

    private func keep(_ answer: [String: Json]) throws -> String {
        guard let token = answer["access_token"]?.str, let seconds = answer["expires_in"]?.int else { throw HttpError() }
        access = (token, .now + .seconds(seconds - 60))
        noCalendar = !(answer["scope"]?.str ?? "").split(separator: " ").contains { $0 == CALENDAR }
        return token
    }

    private func fetch(_ url: String, _ token: String) async throws -> Data {
        var r = try request(url)
        r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let reply = try await via(r)
        try Task.checkCancellation()
        // Taken back at Google: the refresh token tells.
        if reply.status == 401 { access = nil }
        guard reply.status == 200 else { throw HttpError() }
        return reply.body
    }
}
