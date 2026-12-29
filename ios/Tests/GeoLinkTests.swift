// The twin of GeoLinkTest.kt.
import XCTest
@testable import Longcut

private final class Asked: @unchecked Sendable { var urls: [String] = [] }

final class GeoLinkTests: XCTestCase {
    private let denia: LatLon = [38.8404, 0.1057]

    func testPoints() {
        XCTAssertEqual(parseGeo("geo:38.8404,0.1057"), GeoTarget(at: denia))
        XCTAssertEqual(parseGeo("geo:38.8404,0.1057,12;u=35?z=15"), GeoTarget(at: denia))
        XCTAssertEqual(parseGeo("geo:0,0?q=38.8404,0.1057(Castell%20(Nord))"), GeoTarget(at: denia, text: "Castell (Nord)"))
        XCTAssertEqual(parseGeo("geo:0,0?z=3&q=38.8404%2C0.1057"), GeoTarget(at: denia))
        XCTAssertEqual(parseGeo("geo:-33.5,-70"), GeoTarget(at: [-33.5, -70]))
        XCTAssertEqual(parseGeo("google.navigation:q=38.8404,0.1057&mode=w"), GeoTarget(at: denia))
    }

    func testSearches() {
        XCTAssertEqual(parseGeo("geo:0,0?q=Planten+un+Blomen"), GeoTarget(text: "Planten un Blomen"))
        XCTAssertEqual(parseGeo("geo:53.5,9.9?q=Caf%C3%A9%20(Hafen)"), GeoTarget(text: "Café (Hafen)"))
        XCTAssertEqual(parseGeo("google.navigation:q=Carrer+de+la+Mar+3"), GeoTarget(text: "Carrer de la Mar 3"))
        XCTAssertEqual(parseGeo("geo:0,0?q=" + String(repeating: "a", count: 5000))?.text?.count, 200)
    }

    func testMapLinks() {
        let castle: LatLon = [38.8436, 0.1108]
        XCTAssertEqual(linkPoint("https://www.google.com/maps/place/Castell/@38.8,0.1,17z/data=!3d38.8436!4d0.1108"), castle)
        // The middle of a search or a way is not the place.
        XCTAssertNil(linkPoint("https://www.google.com/maps/dir/A/B/@38.8436,0.1108,9z"))
        XCTAssertEqual(mapTarget("https://www.google.com/maps/place/Mercat+Central/@38.8436,0.1108,17z"), GeoTarget(at: castle, text: "Mercat Central"))
        for link in ["https://www.google.com/maps/dir/A/Castell+de+D%C3%A9nia/@38.8436,0.1108,9z/data=!4m2",
                     "https://www.google.com/maps/search/?api=1&query=Castell+de+D%C3%A9nia",
                     "https://maps.google.com?q=Castell+de+D%C3%A9nia&ftid=0x1:0x2",
                     "https://www.google.es/maps/place/Castell+de+D%C3%A9nia/data=!4m2"] {
            XCTAssertEqual(mapTarget(link), GeoTarget(text: "Castell de Dénia"), link)
        }
        XCTAssertEqual(mapTarget("https://maps.apple.com/?ll=38.8436,0.1108&q=Castell")?.at, castle)
        XCTAssertEqual(mapTarget("geo:38.8436,0.1108")?.at, castle)
        // What stands before a short link; where that leads is another question.
        XCTAssertEqual(mapTarget("Castell de Dénia\nCarrer Major 1, 03700 Dénia\nhttps://maps.app.goo.gl/abc123")?.text,
                       "Castell de Dénia, Carrer Major 1, 03700 Dénia")
        for s in ["https://maps.app.goo.gl/abc123", "https://example.org/?q=1", "Castell de Dénia",
                  // Somebody's message is no search text.
                  "Termin am Dienstag https://example.org/abc", "Termin https://docs.google.com/document/d/1", "Termin https://www.google.com/search?q=arzt"] { XCTAssertNil(mapTarget(s), s) }
    }

    /// Resolves `text` against `answers` and tells what was asked.
    private func follow(_ text: String, _ answers: [String: String] = [:]) async throws -> (long: String, asked: [String]) {
        let asked = Asked()
        let long = try await longLink(text) { url in
            asked.urls.append(url)
            return answers[url]
        }
        return (long, asked.urls)
    }

    func testShortLinksLeadToTheirPlace() async throws {
        let castle: LatLon = [38.8436, 0.1108]
        let short = "https://maps.app.goo.gl/aB-3_x"
        let pin = "https://www.google.com/maps/place/Castell/@38.8,0.1,17z/data=!3m1!4b1!4m6!3m5!1s0x1:0x2!8m2!3d38.8436!4d0.1108!16s?entry=ttu"
        let plain = try await follow("\(short)?g_st=ic", [short: pin])
        XCTAssertEqual(plain.long, pin)
        // How it was shared stays here.
        XCTAssertEqual(plain.asked, [short])
        XCTAssertEqual(mapTarget(plain.long)?.at, castle)
        // The words before it are kept, brackets and a full stop are not part of it, and http is never asked.
        let inText = try await follow("Meet: (http://maps.app.goo.gl/aB-3_x?g_st=ic).", [short: pin])
        XCTAssertEqual(inText.long, "Meet: (\(pin)).")
        // What the phone app shares has no point, only a name and address.
        let named = "https://www.google.com/maps/place/Friseur+Nichtda,+Rathausmarkt+1,+20095+Hamburg/data=!4m2!3m1!1s0x1:0x2?utm_source=mstt_1"
        let app = try await follow(short, [short: named])
        XCTAssertEqual(mapTarget(app.long), GeoTarget(text: "Friseur Nichtda, Rathausmarkt 1, 20095 Hamburg"))
        // Google's question about cookies in between is read, not asked.
        let consent = try await follow(short, [short: "https://consent.google.de/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2F@38.8436,0.1108,17z&gl=DE"])
        XCTAssertEqual(mapTarget(consent.long)?.at, castle)
        XCTAssertEqual(consent.asked, [short])
    }

    func testOnlyGooglesShortLinksAreAsked() async throws {
        let short = "https://maps.app.goo.gl/abc"
        for to in ["https://evil.example/maps", "https://maps.google.com@evil.example/", "https://www.google.com.evil.example/maps", "/maps", "https://www.google.com/search?q=1",
                   "https://maps.app.goo.gl.evil.example/abc", "https://consent.google.com/m?continue=https%3A%2F%2Fevil.example%2Fmaps"] {
            let r = try await follow(short, [short: to])
            XCTAssertEqual(r.long, short, to)
            XCTAssertEqual(r.asked, [short], to)
        }
        for s in ["https://maps.app.goo.gl/", "https://maps.app.goo.gl@evil.example/abc", "https://goo.gl/abc", "https://evil.example/?u=\(short)", "https://www.google.com/maps/place/A", "Castell"] {
            let r = try await follow(s)
            XCTAssertEqual(r.long, s)
            XCTAssertEqual(r.asked, [], s)
        }
        // From one short link to the next, but not for ever.
        let other = "https://goo.gl/maps/def"
        let round = try await follow(short, [short: "\(other)?x=1", other: "http://maps.app.goo.gl/abc"])
        XCTAssertEqual(round.long, short)
        XCTAssertEqual(round.asked, [short, other, short])
    }

    func testWaysAndViewsNameTheirPoint() {
        let castle: LatLon = [38.8436, 0.1108]
        let pins = "data=!4m14!4m13!1m5!1m1!1s0x1:0x2!2m2!1d-0.37!2d39.46!1m5!1m1!1s0x3:0x4!2m2!1d0.1108!2d38.8436!3e0"
        XCTAssertEqual(mapTarget("https://www.google.com/maps/dir/Val%C3%A8ncia/Castell+de+D%C3%A9nia/@39,0.1,9z/\(pins)"), GeoTarget(at: castle, text: "Castell de Dénia"))
        // One pair more than stops: which one is the destination is not said.
        XCTAssertEqual(mapTarget("https://www.google.com/maps/dir/Castell/@39,0.1,9z/\(pins)"), GeoTarget(text: "Castell"))
        XCTAssertEqual(mapTarget("https://www.google.com/maps/dir/39.46,-0.37/38.8436,+0.1108/")?.at, castle)
        XCTAssertEqual(linkPoint("https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=38.8436%2C0.1108"), castle)
        XCTAssertEqual(linkPoint("https://www.google.com/maps/@?api=1&map_action=map&center=38.8436,0.1108&zoom=12"), castle)
        // The middle of the view in which something is searched.
        XCTAssertEqual(mapTarget("https://maps.apple.com/search?query=coffee&center=38.8436,0.1108"), GeoTarget(text: "coffee"))
        // The map link counts, not the first link.
        XCTAssertEqual(mapTarget("https://example.org/a and https://maps.google.co.uk/maps?q=38.8436,0.1108")?.at, castle)
        XCTAssertNil(mapTarget("https://maps.google.com/?cid=123"))
        XCTAssertEqual(mapLink("see https://maps.google.com/?cid=123."), "https://maps.google.com/?cid=123")
    }

    func testTheAddressAloneIsFoundMoreOften() {
        XCTAssertEqual(addressOnly("La Bastide des Terres, 70 Chemin de Chabrier, 26270 Mirmande, France"), "70 Chemin de Chabrier, Mirmande")
        XCTAssertEqual(addressOnly("Friseur Nichtda, Rathausmarkt 1, 20095 Hamburg"), "Rathausmarkt 1, Hamburg")
        XCTAssertEqual(addressOnly("Bar Pep, Carrer Major, 12, 03700 Dénia, Alicante"), "Carrer Major 12, Dénia")
        XCTAssertEqual(addressOnly("Castell, Carrer Sant Francesc, s/n, 03700 Dénia"), "Carrer Sant Francesc s/n, Dénia")
        for s in ["56 Circular Rd, Molly Malone's, Singapore", "Rathausmarkt 1, 20095 Hamburg", "Castell de Dénia", ""] { XCTAssertNil(addressOnly(s), s) }
    }

    func testNonsense() {
        for s in ["", "geo:", "geo:0,0", "geo:abc", "geo:38.8", "geo:91,0", "geo:0,181", "geo:NaN,NaN",
                  "geo:0,0?q=", "geo:0,0?q=99,200", "geo:0,0?q=%zz", "google.navigation:", "https://example.org/?q=1,2"] {
            XCTAssertNil(parseGeo(s), s)
        }
    }
}
