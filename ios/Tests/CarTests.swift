// car/CarTest.kt as far as it is not about androidx.car: what the car lists, plans, starts and shows.
import XCTest
@testable import Longcut

private let HERE = [38.84, 0.10]
private let PLACE = Hit(name: "Castell de Dénia", area: "Dénia", kind: "historic", at: [38.8436, 0.1108])

private func way(_ kind: Kind, _ min: Int, _ steps: [Step] = [Step(i: 0, m: 0, turn: .left, name: "Carrer de la Mar")]) -> Route {
    Route(kind: kind, durS: Double(min) * 60, lenM: Double(min) * 80, upM: 0, downM: 0, beauty: 50,
          line: [HERE, PLACE.at], segs: [], steps: steps)
}

@MainActor private final class Trips: CarTrips {
    var at: LatLon? = HERE
    var fail: Err?
    func here() async -> LatLon? { at }
    func search(_ q: String) async throws -> [Hit] { [PLACE].filter { $0.name.contains(q) } }
    func online(_ q: String, _ local: [Hit]) async -> Web { Web(q: q) }
    func routes(from: LatLon, to: Hit?, roundMin: Int?) async throws -> [Route] {
        if let fail { throw CoreError(err: fail) }
        guard to != nil else { return [way(.round, roundMin ?? 0)] }
        return [way(.direct, 10), way(.scenic, 18), way(.balanced, 13)]
    }
}

private final class Phone: GuidePlatform, Announcing {
    var canLocate = true
    var announcer: any Announcing { self }
    func begin(_ profile: Profile, fix: @escaping @MainActor (Fix) -> Void, tick: @escaping @MainActor () -> Void) {}
    func end() {}
    func say(_ text: String, urgent: Bool) {}
    func prepare(_ text: String) {}
    func tryOut(_ text: String) {}
    func hush() {}
    func buzz(_ b: Buzz) {}
}

@MainActor final class CarTests: XCTestCase {
    // All async: the Linux XCTest cannot list synchronous tests of a @MainActor class.
    private func temp() -> URL { URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory) }
    private func store() -> Store { Store(dir: temp()) }

    private func view(offRoute: Bool = false) -> NavView {
        NavView(at: HERE, bearing: 0, offRoute: offRoute, step: 0, stepDistM: 40, leftM: 1500, leftS: 600)
    }

    private func state(_ route: Route = way(.direct, 10)) -> GuideState {
        GuideState(session: Session(route: route, profile: .car, to: PLACE, started: 1), view: view())
    }

    func testStartShowsRecentsAndRoundTrips() async {
        #if os(Linux)
        testLanguage = "en"
        #endif
        let store = store()
        store.remember(PLACE)
        let rows = carHome(store, limit: 12).flatMap(\.rows)
        XCTAssertEqual(rows.map(\.title), [PLACE.name, text("home_minutes", 30), text("home_minutes", 60), text("home_minutes", 90)])
        XCTAssertEqual(rows.compactMap(\.roundMin), [30, 60, 90])
    }

    func testTheCarShowsFewRowsAndKeepsSavedPlacesAndRounds() async {
        let store = store()
        store.setSpot(.home, PLACE)
        store.remember(PLACE)
        let rows = carHome(store, limit: 4).flatMap(\.rows)
        XCTAssertEqual(rows.count, 4)
        XCTAssertEqual(rows.first?.title, text("spot_home"))
        XCTAssertEqual(rows.first?.detail, PLACE.name)
    }

    func testWithoutLocationPermissionOrRegionTheCarSaysSo() async {
        XCTAssertEqual(carBlock(precise: false, region: true), "\(text("home_ask")) \(text("car_phone_safe"))")
        XCTAssertEqual(carBlock(precise: true, region: false), "\(text("home_no_region")) \(text("car_phone_safe"))")
        XCTAssertNil(carBlock(precise: true, region: true))
    }

    func testRouteChoiceShowsTheThreeWaysWithExtraTime() async throws {
        #if os(Linux)
        testLanguage = "en"
        #endif
        let routes = try await carRoutes(Trips(), to: PLACE, roundMin: nil).get()
        XCTAssertEqual(routes.map(\.kind), [.scenic, .balanced, .direct])
        let choices = carChoices(routes, to: PLACE)
        XCTAssertEqual(choices.map(\.title), [text("kind_scenic"), text("kind_balanced"), text("kind_direct")])
        XCTAssertEqual(choices.map(\.extra), [text("route_extra", minutes(480)), text("route_extra", minutes(180)), nil])
    }

    func testRouteErrorsAreToldAndCanBeRetried() async {
        let trips = Trips()
        trips.fail = .outsideRegion
        var answer = await carRoutes(trips, to: PLACE, roundMin: nil)
        XCTAssertEqual(answer, .failure(CarFail(key: "err_outside")))
        trips.fail = nil
        trips.at = nil
        answer = await carRoutes(trips, to: nil, roundMin: 30)
        XCTAssertEqual(answer, .failure(CarFail(key: "route_no_location")))
        trips.at = HERE
        answer = await carRoutes(trips, to: nil, roundMin: 30)
        XCTAssertEqual(try? answer.get().map(\.kind), [.round])
    }

    func testPickingAWayStartsTheOneSharedGuidanceByCar() async {
        let phone = Phone()
        let guide = Guide(core: Core(root: temp()), store: store(), platform: phone)
        XCTAssert(carStart(guide, way(.scenic, 18), to: PLACE))
        XCTAssertEqual(guide.state?.session.route.kind, .scenic)
        XCTAssertEqual(guide.state?.session.profile, .car)
        XCTAssert(carStart(guide, way(.direct, 10), to: PLACE))
        XCTAssertEqual(guide.state?.session.route.kind, .direct)
        phone.canLocate = false
        XCTAssertFalse(carStart(guide, way(.direct, 10), to: PLACE))
    }

    func testASecondTurnCloseBehindIsShownToo() async {
        func next(_ gap: Double) -> CarStep? {
            let steps = [Step(i: 0, m: 0, turn: .left, name: "A"), Step(i: 1, m: gap, turn: .right, name: "B"),
                         Step(i: 1, m: 5000, turn: .arrive)]
            guard case .turns(_, _, _, let then) = carGuide(state(way(.direct, 10, steps))) else {
                XCTFail("no turns")
                return nil
            }
            return then
        }
        XCTAssertEqual(next(20)?.icon, "ic_t_right")
        XCTAssertNil(next(2000))
    }

    func testInATunnelTheTurnStaysWithoutAnyPositionItDoesNot() async {
        var s = state()
        s.weakGps = true
        s.coasting = true
        guard case .turns = carGuide(s) else { return XCTFail("no turns") }
        s.coasting = false
        XCTAssertEqual(carGuide(s), .message(text("guide_weak_gps"), detail: nil, locating: true))
    }

    func testOffRouteSaysSoAndANewRouteIsLoading() async {
        var s = state()
        s.view = view(offRoute: true)
        XCTAssertEqual(carGuide(s), .message(text("guide_off_route"), detail: nil, locating: false))
        s.rerouting = true
        XCTAssertEqual(carGuide(s), .loading)
        s = state()
        s.rerouting = true
        XCTAssertEqual(carGuide(s), .loading)
        s.view = nil
        XCTAssertEqual(carGuide(s), .loading)
    }

    func testCameraAndDetourAreShownOnceAndTakenBack() async {
        let s = state(way(.round, 30))
        let camera = CameraPoint(id: "a", routeM: 500, limitKmh: 50, kind: .fixed, direction: .both)
        var far = s
        far.alert = CameraAlert(camera: camera, distanceM: 300, stage: .early, speeding: false, playTone: false)
        var near = far
        near.alert?.distanceM = 100
        near.alert?.stage = .near
        var offer = s
        offer.offer = Offer(savedS: 300, closed: false)
        var alerts = CarAlerts()
        var changes: [CarAlertChange] = []
        for next in [far, near, offer, s] { changes += alerts.follow(next) }
        XCTAssertEqual(changes, [
            .show(.camera, title: text("drive_camera"), subtitle: "\(shown(50)) \(text(speedUnit))"),
            .show(.offer, title: offerSentence(Offer(savedS: 300, closed: false)), subtitle: nil),
            .dismiss(.camera),
            .dismiss(.offer),
        ])
    }

    func testAStopThatFailedIsSaidOnceAndGoesAway() async {
        var s = state()
        var alerts = CarAlerts()
        XCTAssertEqual(alerts.follow(s), [])
        s.failed = true
        XCTAssertEqual(alerts.follow(s), [.show(.failed, title: text("err_internal"), subtitle: nil)])
        XCTAssertEqual(alerts.follow(s), [])
        XCTAssertEqual(alerts.follow(nil), [.dismiss(.failed)])
    }

    func testPlacesOnTheWaySayWhatTheyCost() async {
        let place = Place(id: "a", name: "Shell", kind: "fuel", area: "Dénia", at: PLACE.at)
        let rows = carStops([Stop(place: place, m: 5000, offM: 40, extraS: 240)], 2000)
        XCTAssertEqual(rows.map(\.title), ["Shell"])
        XCTAssertEqual(rows[0].detail, "\(text("stop_in", distance(3000))), \(text("route_extra", minutes(240))), Dénia")
        // Every kind has a picture of its own or the plain mark.
        XCTAssertEqual(stopKinds(.car).map(\.icon), ["ic_fuel", "ic_charging", "ic_parking", "ic_restaurant", "ic_toilets"])
    }

    func testDistancesFollowTheUnits() async {
        XCTAssertEqual(carDistance(44, nil), Measurement(value: 40, unit: UnitLength.meters))
        XCTAssertEqual(carDistance(1500, nil), Measurement(value: 1.5, unit: UnitLength.kilometers))
        XCTAssertEqual(carDistance(40, (0.3048, true)).unit, UnitLength.feet)
        XCTAssertEqual(carDistance(MILE, (0.3048, true)), Measurement(value: 1, unit: UnitLength.miles))
    }

    func testSearchOffersSavedPlacesTheirWordsAndWebHits() async {
        let store = store()
        let web = Hit(name: "Carrer del Web 1", area: "Dénia", kind: "address", at: [38.84, 0.11])
        store.setSpot(.home, PLACE)
        XCTAssertEqual(carFound("", store, hits: [], web: Web(q: ""), limit: 12).map(\.title), [PLACE.name])
        let found = carFound(text("spot_home"), store, hits: [PLACE], web: Web(q: "", hits: [OnlineHit(hit: web, source: .photon)]), limit: 12)
        XCTAssertEqual(found.map(\.title), [PLACE.name, web.name])
        XCTAssertEqual(found.last?.detail, "Dénia, Photon")
    }

    func testFavouritesAreFoundByName() async {
        let store = store()
        let other = [38.83, 0.12]
        store.setFavourite(PLACE.at, Hit(name: "Oma", at: PLACE.at))
        store.setFavourite(other, Hit(name: "Tennis", at: other))
        XCTAssertEqual(carFound("enni", store, hits: [], web: Web(q: "enni"), limit: 12).first?.title, "Tennis")
    }

    func testWidgetLinks() async {
        for min in ROUND_MINUTES { XCTAssertEqual(roundLinkMinutes(roundURL(min).absoluteString), min) }
        for bad in ["longcut://round/45", "longcut://round/", "longcut://round/30/x", "longcut://go/#30", "geo:30,60"] {
            XCTAssertNil(roundLinkMinutes(bad), bad)
        }
        XCTAssertNil(linkCode("longcut://round/30"))
        XCTAssertNil(parseGeo("longcut://round/30"))
    }

    func testPrivacyManifestIsAValidPlist() async throws {
        #if os(Linux)
        let url = URL(fileURLWithPath: "/r/ios/App/Resources/PrivacyInfo.xcprivacy")
        #else
        // Also that the app really carries it.
        let url = try XCTUnwrap(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
        #endif
        let any = try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil)
        let plist = try XCTUnwrap(any as? [String: Any])
        XCTAssertEqual(plist["NSPrivacyTracking"] as? Bool, false)
        XCTAssertEqual((plist["NSPrivacyAccessedAPITypes"] as? [[String: Any]])?.count, 4)
        for type in try XCTUnwrap(plist["NSPrivacyCollectedDataTypes"] as? [[String: Any]]) {
            XCTAssertEqual(type["NSPrivacyCollectedDataTypeLinked"] as? Bool, false)
            XCTAssertEqual(type["NSPrivacyCollectedDataTypeTracking"] as? Bool, false)
        }
    }
}
