// OnlineTest of the Android app.
import XCTest
@testable import Longcut

private let PHOTON = Data("""
{"features":[
 {"geometry":{"coordinates":[0.1064,38.8426]},"properties":{"name":"Castell de Dénia","osm_value":"castle","type":"house","city":"Dénia","country":"Spain"}},
 {"geometry":{"coordinates":[0.11,38.84]},"properties":{"street":"Carrer Major","housenumber":"3","type":"house","city":"Dénia"}},
 {"geometry":{"coordinates":[999,38.84]},"properties":{"name":"kaputt"}},
 {"geometry":{"coordinates":[0.1,38.8]},"properties":{}},
 7]}
""".utf8)

private func portal(_ number: Int, _ ext: String, lat: Double = 38.84, type: String = "portal") -> String {
    """
    {"type":"\(type)","address":"CALLE DE LA PRUEBA \(number)\(ext), Villa","portalNumber":\(number),"extension":"\(ext)","muni":"Villa","lat":\(lat),"lng":0.1}
    """
}

private func feature(_ name: String, _ city: String? = nil, _ rest: String = "", at: String = "10.0,50.0") -> String {
    let props = ["\"name\":\"\(name)\"", city.map { "\"city\":\"\($0)\"" }, rest.isEmpty ? nil : rest].compactMap { $0 }.joined(separator: ",")
    return "{\"geometry\":{\"coordinates\":[\(at)]},\"properties\":{\(props)}}"
}

private func answer(_ features: String...) -> Data { Data("{\"features\":[\(features.joined(separator: ","))]}".utf8) }

private final class Asked: @unchecked Sendable { var urls: [String] = [] }

final class OnlineTests: XCTestCase {
    func testTheAskedAddressFoundOnlineComesFirst() {
        let at = [53.55, 9.99]
        func web(_ name: String, _ area: String = "Hamburg", _ kind: String = "address") -> OnlineHit {
            OnlineHit(hit: Hit(name: name, area: area, kind: kind, at: at), source: .photon)
        }
        let local = [Hit(name: "Jungfernstieg 7", area: "Neustadt, Hamburg", kind: "address", at: at, missing: "3a")]
        let neighbour = web("Jungfernstieg 3")
        let exact = web("Jungfernstieg 3a")
        let shop = web("Laden", "Jungfernstieg 3a, Hamburg", "place")
        let elsewhere = web("Ballindamm 3a")
        let otherTown = OnlineHit(hit: Hit(name: "Jungfernstieg 3a", area: "Kiel", kind: "address", at: [54.32, 10.14]), source: .photon)
        let q = "Jungfernstieg 3a"

        let ordered = order(q, local, Web(q: q, hits: [neighbour, exact, elsewhere, shop]))
        XCTAssertEqual(ordered.top, [exact, shop])
        XCTAssertEqual(ordered.rest, [neighbour, elsewhere])
        XCTAssertEqual(ordered.local, local)
        // Nothing is presented while the web is asked, and without an exact address all stays as it was.
        XCTAssertEqual(order(q, local, Web(q: q, busy: true)), Ordered(top: [], local: [], rest: []))
        XCTAssertEqual(order(q, local, Web(q: q, hits: [neighbour])), Ordered(top: [], local: local, rest: [neighbour]))
        XCTAssertEqual(order(q, local, nil), Ordered(top: [], local: local, rest: []))
        // A map that has the number needs no rearranging.
        var found = local[0]
        found.missing = nil
        XCTAssertTrue(exactOnline(q, found, [exact]).isEmpty)
        XCTAssertTrue(exactOnline(q, local[0], [otherTown]).isEmpty)
    }

    func testOnlyTheRoughAreaAndKnownLanguagesGoOut() {
        let url = photonUrl("Burg & Meer", [38.84267, 0.10643], "es")
        XCTAssertEqual(url, "https://photon.komoot.io/api?q=Burg+%26+Meer&limit=6&lat=38.8&lon=0.1")
        XCTAssertTrue(photonUrl("x", nil, "de").hasSuffix("&lang=de"))
        XCTAssertTrue(cartoUrl("Calle  Mayor, 3,Villa").hasSuffix("q=Calle+Mayor+3+Villa"))
    }

    func testHouseNumbersWithSuffix() {
        XCTAssertEqual(houseNumber("Calle Mayor 10d"), HouseNumber(number: 10, suffix: "D"))
        XCTAssertEqual(houseNumber("Calle Mayor 10 A, Villa"), HouseNumber(number: 10, suffix: "A"))
        XCTAssertEqual(houseNumber("Calle 9 de Octubre 3"), HouseNumber(number: 3, suffix: ""))
        XCTAssertNil(houseNumber("Calle Mayor"))
        XCTAssertNil(houseNumber("B12345"))
    }

    func testPhotonHitsAreCheckedAndNamed() {
        let hits = parsePhoton(PHOTON)
        XCTAssertEqual(hits.map(\.name), ["Castell de Dénia", "Carrer Major 3"])
        XCTAssertEqual(hits.map(\.kind), ["castle", "address"])
        XCTAssertEqual(hits.first?.area, "Dénia, Spain")
        for junk in ["", "<html>", "[]", #"{"features":"x"}"#] { XCTAssertTrue(parsePhoton(Data(junk.utf8)).isEmpty, junk) }
    }

    func testCartoKeepsOnlyTheAskedNumber() {
        let bytes = Data("[\(portal(10, "A")),\(portal(10, "", lat: 38.85)),\(portal(41, "D")),\(portal(10, "D", type: "callejero"))]".utf8)
        XCTAssertEqual(parseCarto(bytes, HouseNumber(number: 10, suffix: "A"), nil).map { $0.name.replacingOccurrences(of: "10a", with: "10A") },
                       ["Calle de la Prueba 10A"])
        // There is no suffix D: 10 and 10 A remain to choose from, 41 D does not.
        XCTAssertEqual(parseCarto(bytes, HouseNumber(number: 10, suffix: "D"), nil).count, 2)
        XCTAssertTrue(parseCarto(bytes, HouseNumber(number: 11, suffix: ""), nil).isEmpty)
        XCTAssertTrue(parseCarto(Data("{}".utf8), HouseNumber(number: 10, suffix: ""), nil).isEmpty)
    }

    func testCartoOnlyForNumbersInSpain() async throws {
        let asked = Asked()
        let fetch: Fetch = { url in
            asked.urls.append(url)
            return url.contains("cartociudad") ? Data("[\(portal(3, ""))]".utf8) : PHOTON
        }
        let here = [38.84, 0.1]
        // Only the municipality goes along: the district before it led the service to another end of the street.
        let local = [Hit(name: "Calle Mayor", area: "Raval, Villa", kind: "street", at: here, missing: "3")]
        let hits = try await online("Calle Mayor 3", here, "de", local, fetch: fetch)
        XCTAssertEqual(hits.first?.source, .carto)
        XCTAssertTrue(asked.urls.last?.hasSuffix("Calle+Mayor+3+Villa") == true)
        asked.urls = []
        _ = try await online("Burg", here, "de", fetch: fetch)
        _ = try await online("Hauptstraße 3", [53.55, 9.99], "de") { url in
            asked.urls.append(url)
            return Data(#"{"features":[]}"#.utf8)
        }
        XCTAssertFalse(asked.urls.contains { $0.contains("cartociudad") })
    }

    func testExactAddressBeatsNamedBusinessesAndKeepsCountry() async throws {
        let data = Data("""
        {"features":[
         {"geometry":{"coordinates":[13.41,52.52]},"properties":{"name":"Alexanderplatz","street":"Dircksenstraße","housenumber":"2","city":"Berlin"}},
         {"geometry":{"coordinates":[13.42,52.52]},"properties":{"street":"Alexanderplatz","housenumber":"1","name":"Shop","countrycode":"DE","city":"Berlin"}}
        ]}
        """.utf8)
        let q = "Alexanderplatz 1 Berlin"
        let hits = try await online(q, nil, "de") { _ in data }
        XCTAssertEqual(hits.first?.hit.name, "Alexanderplatz 1")
        XCTAssertEqual(enterTarget(q, [], hits)?.countryCode, "DE")
        XCTAssertNil(enterTarget(q, [], Array(hits.dropFirst())))
    }

    func testStreetSectionsAppearOnce() async throws {
        let street = #"{"geometry":{"coordinates":[0.1,38.8]},"properties":{"name":"Calle Mayor","type":"street","city":"Villa"}}"#
        let answer = Data(#"{"features":[\#(street),\#(street.replacingOccurrences(of: "38.8", with: "38.9"))]}"#.utf8)
        let hits = try await online("Calle Mayor", nil, "de") { _ in answer }
        XCTAssertEqual(hits.count, 1)
    }

    func testNoAnswerAtAllIsAnError() async throws {
        do {
            _ = try await online("x y z", nil, "de") { _ in throw HttpError() }
            XCTFail("no error")
        } catch {}
        let hits = try await online("Burg", nil, "de") { _ in nil }
        XCTAssertTrue(hits.isEmpty)
    }

    func testOnlineOnlyWhenTheMapsFallShort() {
        func hit(_ name: String, _ kind: String = "place", _ missing: String? = nil) -> Hit {
            Hit(name: name, area: "Dénia", kind: kind, at: [0, 0], missing: missing)
        }
        XCTAssertTrue(needsOnline("x", []))
        XCTAssertTrue(needsOnline("Calle Mayor 10d", [hit("Calle Mayor", "street", "10D")]))
        XCTAssertFalse(needsOnline("castell denia", [hit("Castell de Dénia", "castle")]))
        XCTAssertFalse(needsOnline("calle campo 3", [hit("Carrer Campo 3", "address")]))
        XCTAssertFalse(needsOnline("Strand", [hit("Platja A", "beach"), hit("Platja B", "beach")]))
        XCTAssertFalse(needsOnline("38.8426, 0.1064", [hit("38.8426, 0.1064", "coordinate")]))
        // Fuzzy hits that have nothing to do with the input.
        XCTAssertTrue(needsOnline("Brandenburger Tor", [hit("Torre del Consell", "peak"), hit("Carrer Campo Torres", "street")]))
        // The core says that a word found nothing: ask, whatever the hit looks like.
        var partial = hit("Rathaus")
        partial.partial = true
        XCTAssertTrue(needsOnline("Hamburg Rathaus", [partial]))
        // Short brands are whole words, and a number stands in the name.
        XCTAssertTrue(needsOnline("dm Dénia", [hit("Dmitri-Schule", "school"), hit("Dmitri-Halle", "school")]))
        XCTAssertFalse(needsOnline("dm Dénia", [hit("dm-drogerie markt", "shop")]))
        XCTAssertFalse(needsOnline("Bar", [hit("Zum Anker", "bar"), hit("Kneipe", "bar")]))
        XCTAssertTrue(needsOnline("Straße des 17. Juni 135", [hit("Brücke des 18. Juni", "bridge")]))
        XCTAssertFalse(needsOnline("Moenckebergstrasse 7", [hit("Mönckebergstraße 7", "address")]))
    }

    func testAKindInFrontOfTheNameStaysLocal() {
        let soho = [Hit(name: "Soho", area: "Dénia", kind: "bar", at: [38.8, 0.1]), Hit(name: "Simo Barber Shop", area: "Barri Faroleta, Dénia", kind: "shop", at: [38.8, 0.1])]
        XCTAssertFalse(needsOnline("bar soho", soho))
        XCTAssertEqual(enterTarget("bar soho", soho, [])?.name, "Soho")
        XCTAssertEqual(ranked("bar soho", soho, nil).map(\.0.name), ["Soho", "Simo Barber Shop"])
    }

    func testASmallTownFarAwayDoesNotReplaceWhatIsHere() async throws {
        let local = [Hit(name: "Salon du Bloc", area: "Hamburg", kind: "sports", at: [53.6, 9.9]), Hit(name: "Svenos Salon", area: "Hamburg", kind: "shop", at: [53.6, 9.9])]
        func ask(_ towns: String...) async throws -> [OnlineHit] {
            let data = Data("{\"features\":[\(towns.joined(separator: ","))]}".utf8)
            return try await online("Salon", [53.55, 9.99], "de", local) { _ in data }
        }
        func town(_ name: String, _ value: String, _ at: String) -> String { feature(name, nil, #""type":"city","osm_value":"\#(value)""#, at: at) }
        let far = try await ask(town("Salon", "town", "76.0,30.0"), town("Salon-de-Provence", "town", "5.1,43.6"))
        XCTAssertEqual(enterTarget("Salon", local, far)?.name, "Salon du Bloc")
        // Still on offer, below the own hits.
        XCTAssertEqual(ranked("Salon", local, Web(q: "Salon", hits: far)).map(\.0.name), ["Salon du Bloc", "Svenos Salon", "Salon", "Salon-de-Provence"])
        // Near enough, or a city.
        let near = try await ask(town("Salon", "town", "9.7,50.5"))
        XCTAssertEqual(enterTarget("Salon", local, near)?.name, "Salon")
        let city = try await ask(town("Salon", "city", "76.0,30.0"))
        XCTAssertEqual(enterTarget("Salon", local, city)?.name, "Salon")
    }

    func testAServiceThatFailsIsNotAskedAgain() async throws {
        let asked = Asked()
        _ = try? await online("Calle Mayor 3, 03111 Vila", [38.84, 0.1], "es") { asked.urls.append($0); throw HttpError() }
        XCTAssertEqual(asked.urls.map { URL(string: $0)?.host }, ["photon.komoot.io", "www.cartociudad.es"])
    }

    func testTownsOutsideTheMapsAreFound() async throws {
        let local = [Hit(name: "Kieler Straße", area: "Hamburg", kind: "street", at: [53.6, 9.9])]
        XCTAssertFalse(needsOnline("Kiel", local))
        XCTAssertTrue(asksTown("Kiel", local))
        XCTAssertFalse(asksTown("Kiel 24103", local))
        XCTAssertFalse(asksTown("Kiel", [Hit(name: "Kiel", kind: "place", at: [54.3, 10.1])]))
        func town(_ value: String) -> String { #""type":"city","osm_value":"\#(value)","countrycode":"DE""# }
        let asked = Asked()
        let own = [Hit(name: "Halle B", area: "Hamburg", kind: "street", at: [53.6, 9.9])]
        let towns = answer(feature("Halle", nil, town("village")), feature("Halle an der Ems", nil, town("town"), at: "8.4,52.0"),
                           feature("Halle (Saale)", nil, town("city"), at: "12.0,51.5"), feature("Hallenberg", nil, town("town"), at: "8.6,51.1"))
        let hits = try await online("Halle", nil, "de", own) { url in
            asked.urls.append(url)
            return towns
        }
        XCTAssertEqual(asked.urls.count, 1)
        XCTAssertTrue(asked.urls[0].contains("&layer=city"))
        XCTAssertEqual(hits.map(\.hit.name), ["Halle (Saale)", "Halle an der Ems"])
        XCTAssertEqual(enterTarget("Halle", own, hits)?.name, "Halle (Saale)")
        // The beaches around, not a town called so.
        let beaches = ["A", "B"].map { Hit(name: "Platja \($0)", kind: "beach", at: [38.8, 0.1]) }
        let strand = [OnlineHit(hit: Hit(name: "Strand", area: "Norge", kind: "place", at: [59.0, 6.0]), source: .photon, town: true)]
        XCTAssertEqual(enterTarget("Strand", beaches, strand)?.name, "Platja A")
        XCTAssertEqual(order("Strand", beaches, Web(q: "Strand", hits: strand)), Ordered(top: [], local: beaches, rest: strand))
        // The maps have an answer: no net is no error then.
        let offline = try await online("Kiel", nil, "de", local) { _ in throw HttpError() }
        XCTAssertTrue(offline.isEmpty)
    }

    func testWhatPhotonMissesIsAskedOnceMore() async throws {
        func ask(_ q: String, _ first: String, then: String) async throws -> ([String], [OnlineHit]) {
            let asked = Asked()
            let hits = try await online(q, nil, "de") { url in
                if url.contains("layer=") { return answer() }
                asked.urls.append(url)
                return answer(asked.urls.count == 1 ? first : then)
            }
            return (asked.urls, hits)
        }
        let station = try await ask("Fulda Hbf", feature("Hohes Brauhaus", "Fulda"),
                                    then: feature("Fulda", "Fulda", #""street":"Am Bahnhof","osm_value":"station""#))
        XCTAssertEqual(station.0.last?.contains("q=Fulda+Bahnhof&"), true)
        XCTAssertEqual(station.0.last?.contains("osm_tag=railway%3Astation"), true)
        XCTAssertEqual(enterTarget("Fulda Hbf", [], station.1)?.name, "Fulda")
        let firm = try await ask("Muster & Cie. KG Gütersloh", feature("Muster", "München"), then: feature("Muster", "Gütersloh", at: "8.3,51.9"))
        XCTAssertEqual(firm.0.last?.contains("q=Muster+G%C3%BCtersloh&"), true)
        let market = try await ask("Media Markt Fulda", feature("MediaMarkt", "Backnang"), then: feature("MediaMarkt", "Fulda", at: "9.6,50.5"))
        XCTAssertEqual(market.0.last?.contains("q=MediaMarkt+Fulda&"), true)
        // Found at once, or nothing to rewrite: one question.
        let found = try await ask("Hbf Fulda", feature("Fulda Hauptbahnhof", "Fulda"), then: "")
        XCTAssertEqual(found.0.count, 1)
        let plain = try await ask("Burg Fulda", feature("Burg", "Kassel"), then: "")
        XCTAssertEqual(plain.0.count, 1)
    }

    func testShopsAreFoundByNameAndAddress() async throws {
        let shop = answer(feature("Edeka", "Fulda", #""street":"Musterstraße","housenumber":"3","locality":"Westend""#))
        let q = "Edeka, Musterstraße 3, 36037 Fulda"
        let hits = try await online(q, nil, "de") { _ in shop }
        XCTAssertEqual(hits.map(\.hit.name), ["Musterstraße 3"])
        XCTAssertEqual(hits.first?.hit.area, "Edeka, Fulda")
        XCTAssertEqual(enterTarget(q, [], hits), hits.first?.hit)
        let west = try await online("Musterstrasse 3 Westend", nil, "de") { _ in shop }
        XCTAssertEqual(west.first?.hit.area, "Westend, Fulda")
    }

    func testFullSpanishAddresses() async throws {
        func house(_ muni: String, _ code: String, _ street: String = "EXEMPLE") -> String {
            #"{"type":"portal","address":"PARTIDA \#(street) 72, Barri (\#(muni))","portalNumber":72,"muni":"\#(muni)","province":"Alacant/Alicante","postalCode":"\#(code)","lat":38.8,"lng":0.1}"#
        }
        let asked = Asked()
        func ask(_ q: String, _ found: String, _ on: @escaping @Sendable (String) -> Bool) async throws -> [OnlineHit] {
            asked.urls = []
            return try await online(q, nil, "en") { url in
                if !url.contains("cartociudad") {
                    return answer(feature("", "Vila", #""street":"Carrer Altre","housenumber":"72","countrycode":"ES","postcode":"03111""#))
                }
                asked.urls.append(url.components(separatedBy: "&q=")[1])
                return Data("[\(on(url) ? found : "")]".utf8)
            }
        }
        // The postcode filters; neither it nor province or country stand in the text.
        let q = "Partida Exemple, 72, 03111, Alicante, Spain"
        let hits = try await ask(q, house("Vila", "03111")) { $0.contains("filter") }
        XCTAssertEqual(asked.urls, ["Partida+Exemple+72&cod_postal_filter=03111"])
        XCTAssertEqual(enterTarget(q, [], hits)?.name, "Partida Exemple 72")
        XCTAssertEqual(hits.first?.hit.area, "Alacant/Alicante, Vila")
        // Then the town, then the street alone.
        let full = "Partida Exemple 72, 03111 Vila, Alicante, Spain"
        let far = try await ask(full, house("Altra", "03555")) { $0.hasSuffix("Exemple+72") }
        XCTAssertEqual(asked.urls, ["Partida+Exemple+72&cod_postal_filter=03111", "Partida+Exemple+72+Vila", "Partida+Exemple+72"])
        XCTAssertNil(enterTarget(full, [], far))
        // The street itself before one that has a word more.
        let two = try await ask(q, house("Vila", "03111", "MIQUEL EXEMPLE") + "," + house("Vila", "03111")) { _ in true }
        XCTAssertEqual(enterTarget(q, [], two)?.name, "Partida Exemple 72")
        // The same number somewhere else, by its postcode, is offered but never opened.
        let other = try await ask(q, house("Altra", "03555")) { $0.hasSuffix("Exemple+72") }
        XCTAssertEqual(other.filter { $0.source == .carto }.map(\.elsewhere), [true])
        XCTAssertNil(enterTarget(q, [], other))
    }

    func testEnterNeverJumpsBlindly() {
        func web(_ name: String, _ area: String = "", _ kind: String = "place") -> OnlineHit {
            OnlineHit(hit: Hit(name: name, area: area, kind: kind, at: [50, 9]), source: .photon)
        }
        XCTAssertNil(enterTarget("Mirador del Bosc Est, 03111 Vila, Alicante, Spain", [], [web("Mirador Alt", "Vila"), web("el Bosc", "Vila")]))
        XCTAssertEqual(enterTarget("Munich", [], [web("München")])?.name, "München")
        // Not every number is one of a house.
        let terminal = web("Terminal 2", "Flughafen München")
        XCTAssertEqual(enterTarget("Flughafen München Terminal 2", [], [web("Terminalstraße 2", "Flughafen München", "address"), terminal]), terminal.hit)
        // The map has that street here: the same one in another town is not meant.
        let here = Hit(name: "Musterweg", area: "Hamburg", kind: "street", at: [53.5, 10], missing: "9")
        XCTAssertNil(enterTarget("Musterweg 9", [here], [web("Musterweg 9", "Kiel", "address")]))
        // A brand of two letters goes before what only begins alike, on the phone and in the car.
        let lookalike = [Hit(name: "Dmitri-Schule", area: "Fulda", kind: "school", at: [50.5, 9.7])]
        let dm = web("dm", "Fulda")
        XCTAssertEqual(enterTarget("dm Fulda", lookalike, [dm]), dm.hit)
        XCTAssertNil(enterTarget("dm Fulda", lookalike, []))
        XCTAssertEqual(ranked("dm Fulda", lookalike, Web(q: "dm Fulda", hits: [dm])).map(\.0.name), ["dm", "Dmitri-Schule"])
    }

    func testEnterNeedsEveryWordOfTheQuery() {
        XCTAssertTrue(covers("Madrid Prado", Hit(name: "Museo Nacional del Prado", area: "Madrid, Spain", kind: "museum", at: [0, 0])))
        func hit(_ name: String, _ area: String, _ kind: String = "place", _ country: String? = nil) -> Hit {
            Hit(name: name, area: area, kind: kind, at: [0, 0], countryCode: country)
        }
        let right: [(String, Hit)] = [
            ("Musterstrasse 12 Karlsruhe", hit("Musterstraße 12", "Karlsruhe", "address")),
            ("Koenigsallee 6 Duesseldorf", hit("Königsallee 6", "Düsseldorf", "address")),
            ("Mc Donalds Fulda", hit("McDonald’s", "Fulda")),
            ("A.T.U Fulda", hit("ATU", "Fulda")),
            ("C&A Fulda", hit("C&A", "Fulda")),
            ("Beispiel & Co. KG Fulda", hit("Beispiel GmbH", "Fulda")),
            ("Fulda Hbf", hit("Fulda", "Am Bahnhof 3, Fulda", "station")),
            ("Plaza Mayor 3, Villa, Spain", hit("Plaza Mayor 3", "Villa, España", "address", "ES")),
        ]
        for (q, h) in right { XCTAssertTrue(covers(q, h), q) }
        let wrong: [(String, Hit)] = [
            ("Obi Fulda", hit("Obinger Weg", "Fulda", "street")),
            ("Hamburg Hbf", hit("Hamburg Dammtor", "Hamburg", "station")),
            ("Muster KG Fulda", hit("Beispiel KG", "Carl-Muster-Straße, Fulda")),
            ("Plaza Mayor 3, Villa, Portugal", hit("Plaza Mayor 3", "Villa, España", "address", "ES")),
        ]
        for (q, h) in wrong { XCTAssertFalse(covers(q, h), q) }
        XCTAssertFalse(covers("Hamburg Rathaus", Hit(name: "Rathaus", area: "Dénia", kind: "place", at: [0, 0])))
    }
}
