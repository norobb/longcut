// GoogleTest of the Android app, and what only the iPhone does by itself: the sign-in without Google's SDK.
import XCTest
@testable import Longcut

/// Stands for Google: answers by address, and keeps what it was asked.
private final class Server: @unchecked Sendable {
    var asked: [URLRequest] = []
    var answers: [String: AiReply] = [:]
    var before: @Sendable (String) async -> Void = { _ in }

    @Sendable func answer(_ r: URLRequest) async throws -> AiReply {
        asked.append(r)
        let path = r.url?.path ?? ""
        await before(path)
        return answers[path] ?? AiReply(status: 500)
    }

    func body(_ path: String) -> String { asked.last { $0.url?.path == path }.flatMap { $0.httpBody }.map { String(decoding: $0, as: UTF8.self) } ?? "" }
}

private let TOKEN = "/token", EVENTS = "/calendar/v3/calendars/primary/events", PROFILE = "/oauth2/v3/userinfo", REVOKE = "/revoke"
private let CALENDAR = "https://www.googleapis.com/auth/calendar.events.owned.readonly"

final class GoogleTests: XCTestCase {
    private let zone = TimeZone(identifier: "Europe/Madrid")!
    private func item(_ place: String, start: String = #"{"dateTime":"2026-12-29T10:00:00+01:00","timeZone":"Europe/Madrid"}"#) -> String {
        #"{"summary":"Dentist","location":"\#(place)","start":\#(start)}"#
    }
    private func parse(_ items: String...) -> [CalendarEvent] { parseEvents(Data(#"{"items":[\#(items.joined(separator: ","))]}"#.utf8), zone) }
    private func ms(_ iso: String) -> Int { Int(ISO8601DateFormatter().date(from: iso)!.timeIntervalSince1970 * 1000) }

    func testEventsKeepTimeAndPlace() {
        let place = "Carrer Major, 12, 03700 Dénia, Alicante, Spain"
        XCTAssertEqual(parse(item(place)), [CalendarEvent(title: "Dentist", place: place, start: ms("2026-12-29T09:00:00Z"), allDay: false)])
        // A whole day begins at midnight here, not in Greenwich.
        let day = parse(item("Dénia", start: #"{"date":"2026-12-31"}"#))
        XCTAssertEqual(day.first?.start, ms("2026-12-30T23:00:00Z"))
        XCTAssertEqual(day.first?.allDay, true)
    }

    func testOnlyEventsThatLeadSomewhere() {
        for place in ["", "  ", "https://example.org/a", "www.example.org", "Room 4; https://us02web.zoom.us/j/1", "zoom.us/j/1",
                      "meet.google.com/abc", "Microsoft Teams Meeting", "Google Meet", "meet.jit.si/room", "discord.gg/abc"] {
            XCTAssertEqual(parse(item(place)), [], place)
        }
        XCTAssertEqual(parse(#"{"summary":"No place","start":{"date":"2026-12-31"}}"#, #"{"location":"No start"}"#), [])
        for place in ["Zoomstraat 3, Utrecht", "Av.Diagonal/Balmes, Barcelona"] { XCTAssertEqual(parse(item(place)).map(\.place), [place]) }
        XCTAssertEqual(parseEvents(Data(#"{"items":[\#((0..<8).map { item("Street \($0)") }.joined(separator: ","))]}"#.utf8), zone).count, 5)
        XCTAssertEqual(parseEvents(Data("{}".utf8), zone), [])
    }

    func testTheSearchGetsStreetAndTown() {
        func query(_ place: String) -> String { CalendarEvent(title: "Secret", place: place, start: 0, allDay: false).query }
        XCTAssertEqual(query("Café Paris, Rathausstraße 4, 20095 Hamburg, Deutschland"), "Café Paris, Rathausstraße 4, Hamburg")
        XCTAssertEqual(query("Carrer Major, 12, 03700 Dénia, Alicante, Spain"), "Carrer Major 12, Dénia, Alicante")
        XCTAssertEqual(query("Restaurante El Faro, Carrer Major, 12, 03700 Dénia, Alicante, Spain"), "Restaurante El Faro, Carrer Major 12, Dénia")
        XCTAssertEqual(query("Hotel, Via Roma, 5, 20121 Milano MI, Italy"), "Hotel, Via Roma 5, Milano MI")
        XCTAssertEqual(query("Casa, Carrer de Balmes, 10, Eixample, 08007 Barcelona, Spain"), "Casa, Carrer de Balmes 10, Eixample, Barcelona")
        XCTAssertEqual(query("Googleplex, 1600 Amphitheatre Pkwy, Mountain View, CA 94043, USA"), "Googleplex, 1600 Amphitheatre Pkwy, Mountain View")
        XCTAssertEqual(query("Carrer Major, 1234, Dénia, Spain"), "Carrer Major 1234, Dénia")
        XCTAssertEqual(query("38.84012, 0.10567"), "38.84012, 0.10567")
        XCTAssertEqual(query("Rathausmarkt 1"), "Rathausmarkt 1")
        // As in PlacesFileTest of the Android app.
        XCTAssertEqual(contactQuery("Rathausmarkt 1, 20095 Hamburg"), "Rathausmarkt 1, 20095 Hamburg")
        XCTAssertEqual(contactQuery("Dam 1\n1012 JS Amsterdam\nNetherlands"), "Dam 1, Amsterdam")
        XCTAssertEqual(contactQuery("\n "), "")
    }

    func testTwoWeeksFromNow() {
        let url = eventsUrl(ISO8601DateFormatter().date(from: "2026-12-28T10:00:00Z")!.addingTimeInterval(0.6))
        XCTAssertTrue(url.contains("timeMin=2026-12-28T10:00:00Z&timeMax=2027-01-11T10:00:00Z&"), url)
        XCTAssertNotNil(URL(string: url))
    }

    func testProfile() {
        func parse(_ json: String) -> GoogleAccount? { parseProfile(Data(json.utf8)) }
        let picture = "https://lh3.googleusercontent.com/a/x=s96-c"
        XCTAssertEqual(parse(#"{"sub":"1","name":"Ada","email":"ada@example.org","picture":"\#(picture)"}"#),
                       GoogleAccount(name: "Ada", email: "ada@example.org", picture: picture))
        XCTAssertEqual(parse(#"{"email":"ada@example.org","picture":"https://googleusercontent.com.evil.test/x"}"#),
                       GoogleAccount(name: "ada@example.org", email: "ada@example.org"))
        XCTAssertNil(parse(#"{"name":"Ada"}"#))
    }

    func testTheAddressOfTheSignInPage() throws {
        // The pair of RFC 7636, appendix B.
        let verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        XCTAssertEqual(challenge(verifier), "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
        let url = signInUrl("123-abc.apps.googleusercontent.com", verifier: verifier, state: "s", email: nil)
        XCTAssertFalse(url.contains(verifier))
        XCTAssertTrue(url.contains("redirect_uri=com.googleusercontent.apps.123-abc%3A%2Foauth2redirect&"), url)
        XCTAssertTrue(url.contains("code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256&state=s"), url)
        XCTAssertNotNil(URL(string: url))
        let again = signInUrl("1.apps.googleusercontent.com", verifier: verifier, state: "s", email: "a+b@example.org")
        XCTAssertTrue(again.hasSuffix("&prompt=consent&login_hint=a%2Bb%40example.org"), again)
    }

    func testOnlyTheAnswerToTheOwnQuestionCounts() throws {
        func code(_ query: String) throws -> String? { try signInCode(URL(string: "com.googleusercontent.apps.1:/oauth2redirect?\(query)")!, state: "s") }
        XCTAssertEqual(try code("state=s&code=4%2Fabc&scope=openid"), "4/abc")
        XCTAssertNil(try code("state=s&error=access_denied"))
        for bad in ["code=4", "state=other&code=4", "state=s", "state=s&code=", "state=s&error=server_error"] {
            XCTAssertThrowsError(try code(bad), bad)
        }
    }

    // MARK: The account

    /// An own entry of the Keychain; a build without the right to use it cannot run these tests.
    @MainActor private func signedIn(_ server: Server) throws -> (google: Google, store: Store, vault: KeyVault) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let vault = KeyVault(name: "google-test")
        addTeardownBlock {
            vault.delete()
            try? FileManager.default.removeItem(at: dir)
        }
        try XCTSkipUnless(vault.saveText("refresh/1"), "no Keychain")
        let store = Store(dir: dir)
        store.keepGoogle(GoogleAccount(name: "Ada", email: "ada@example.org"))
        XCTAssertEqual(Store(dir: dir).google?.name, "Ada")
        server.answers = [
            TOKEN: AiReply(status: 200, body: Data(#"{"access_token":"access","expires_in":3599,"scope":"openid \#(CALENDAR)"}"#.utf8)),
            EVENTS: AiReply(status: 200, body: Data(#"{"items":[\#(item("Dénia"))]}"#.utf8)),
        ]
        return (Google(store: store, vault: vault, via: server.answer), store, vault)
    }

    @MainActor private func until(_ done: () -> Bool) async throws {
        for _ in 0..<500 where !done() { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(done())
    }

    @MainActor func testEventsAreAskedOnceAndTheTokensStayOutOfTheAddress() async throws {
        let server = Server()
        let (google, _, _) = try signedIn(server)
        google.load()
        try await until { !google.events.isEmpty }
        google.load()
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(server.asked.map { $0.url?.path }, [TOKEN, EVENTS])
        XCTAssertTrue(server.body(TOKEN).contains("grant_type=refresh_token&refresh_token=refresh%2F1"))
        XCTAssertEqual(server.asked.last?.value(forHTTPHeaderField: "Authorization"), "Bearer access")
        XCTAssertFalse(server.asked.contains { $0.url?.absoluteString.contains("access") == true || $0.url?.absoluteString.contains("refresh") == true })
    }

    @MainActor func testWithoutTheCalendarTheAccountStays() async throws {
        let server = Server()
        let (google, store, _) = try signedIn(server)
        server.answers[TOKEN]?.body = Data(#"{"access_token":"access","expires_in":3599,"scope":"openid"}"#.utf8)
        google.load()
        try await until { google.noCalendar }
        XCTAssertNotNil(store.google)
        XCTAssertEqual(server.asked.count, 1)
    }

    @MainActor func testAGrantTakenBackAtGoogleSignsOutHereToo() async throws {
        let server = Server()
        let (google, store, vault) = try signedIn(server)
        // Without a connection one stays signed in.
        server.answers[TOKEN] = AiReply(status: 503)
        google.load()
        try await until { !server.asked.isEmpty }
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertNotNil(store.google)
        server.answers[TOKEN] = AiReply(status: 400, body: Data(#"{"error":"invalid_grant"}"#.utf8))
        google.load()
        try await until { store.google == nil }
        XCTAssertNil(vault.loadText())
    }

    @MainActor func testWhatArrivesAfterSigningOutIsDropped() async throws {
        let server = Server()
        let (google, store, vault) = try signedIn(server)
        server.before = { path in
            // Not cancellable, as an answer that is already there.
            if path == EVENTS { await Task.detached { try? await Task.sleep(for: .milliseconds(100)) }.value }
        }
        google.load()
        try await until { server.asked.count == 2 }
        google.signOut()
        XCTAssertNil(store.google)
        XCTAssertNil(vault.loadText())
        try await until { server.asked.count == 3 }
        XCTAssertEqual(server.body(REVOKE), "token=refresh%2F1")
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertEqual(google.events, [])
        XCTAssertNil(store.google)
    }

    @MainActor func testSigningInKeepsTheProfileAndTheRefreshToken() async throws {
        let server = Server()
        let (google, store, vault) = try signedIn(server)
        store.keepGoogle(nil)
        vault.delete()
        server.answers[TOKEN]?.body = Data(#"{"access_token":"access","expires_in":3599,"refresh_token":"new","scope":"openid \#(CALENDAR)"}"#.utf8)
        server.answers[PROFILE] = AiReply(status: 200, body: Data(#"{"name":"Ada","email":"ada@example.org"}"#.utf8))
        // The window was closed.
        google.signIn { _ in nil }
        try await until { !google.busy }
        XCTAssertNil(store.google)
        XCTAssertNil(google.error)
        google.signIn { url in
            let state = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "state" }?.value
            return URL(string: "x:/oauth2redirect?code=4&state=\(state ?? "")")
        }
        try await until { !google.busy }
        XCTAssertEqual(store.google?.email, "ada@example.org")
        XCTAssertEqual(vault.loadText(), "new")
        XCTAssertFalse(google.noCalendar)
        XCTAssertTrue(server.body(TOKEN).contains("grant_type=authorization_code&code=4&code_verifier="))
        google.signOut()
        google.signIn { _ in URL(string: "x:/oauth2redirect?code=4&state=other") }
        try await until { !google.busy }
        XCTAssertEqual(google.error, "google_failed")
        XCTAssertNil(store.google)
    }
}
