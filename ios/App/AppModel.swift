// What the screens show and do: regions, search, the plan, guidance. The twin of ui/AppModel.kt.
import Foundation
import Observation
import UIKit

/// A building tapped on the map: its middle and outline, the outline empty where there is none.
struct Picked: Equatable {
    var at: LatLon
    var ring: [LatLon] = []
}

/// The saved account; the UI tests may bring one that is only held in memory.
private func firstAccount() -> AiAccount? {
    if ProcessInfo.processInfo.environment["LONGCUT_AI"] != nil { return AiAccount(provider: .gemini, key: "test", model: "test") }
    return KeyVault.ai.load()
}

/// The AI search's sources on this phone; a missing region or a silent web just means fewer hits.
private func aiSources(_ core: Core, _ lang: String, _ online: Bool) -> AiSources {
    var photon: (@Sendable (String, LatLon?, String?) async throws -> [Hit])? = nil
    if online {
        photon = { q, near, tag in
            guard let bytes = try? await get(photonUrl(q, near, lang, limit: 10, tag: tag)) else { return [] }
            return parsePhoton(bytes)
        }
    }
    return AiSources(
        search: { r in ((try? await core.search(r)) ?? []).map { $0.named() } },
        places: { r in (try? await core.places(r)) ?? [] },
        place: { id, time, tzS in try? await core.place(PlaceReq(id: id, time: time, tzS: tzS)) },
        title: { $0.title },
        photon: photon
    )
}

/// A search along the route while guided, by kind or by words.
struct StopSearch: Equatable {
    var kind: Category? = nil
    var q = ""
    var done = false
    /// nil once done: not all of the way could be searched.
    var found: [Stop]? = nil
}

/// As many hits as one can still tell apart on the map.
private let MOST_STOPS = 15

@MainActor @Observable
final class AppModel {
    /// One for the phone screen and the car.
    static let shared = AppModel()
    let store = Store()
    let regions = RegionStore.live()
    @ObservationIgnored private let network = Reachability()
    /// The map request on its way, and the last one that did not arrive.
    private(set) var asking: MapRequest?
    private(set) var askFailed: MapRequest?
    let location = Location()
    let google: Google
    private let core: Core

    private(set) var metas: [Meta] = []
    /// Every camera the regions know. Which of them may be shown says `allowedCameras`.
    private var cameras: [Camera] = []
    @ObservationIgnored private var loadingCameras: Task<Void, Never>?
    let updater = Updater()
    /// The trace of the last crash, and whether to still hint at it on the home screen.
    private(set) var crash = lastCrash(URL.applicationSupportDirectory)
    var crashHint = lastCrash(URL.applicationSupportDirectory) != nil
    /// The last report sent from the app; `ok` is nil while it is on its way.
    private(set) var sending: Sending?
    @ObservationIgnored private var host: GuideHost?
    var profile: Profile {
        get { store.settings.profile }
        set {
            update { $0.profile = newValue }
            retry()
        }
    }
    func update(_ change: (inout Settings) -> Void) {
        var s = store.settings
        change(&s)
        store.save(s)
    }
    /// Full pages over the map; empty = the map itself.
    var path: [Page] = []
    var pages: [Page] { [.home] + path }
    func open(_ page: Page) { if pages.last != page { path.append(page) } }
    func back() { if !path.isEmpty { path.removeLast() } }

    /// The category chosen in the search; stays across the place page and the map.
    var category: Category?
    var openNow = false
    /// Hits that lie on the map as marks.
    private(set) var mapPlaces: [Place] = []
    /// The saved place whose building is being chosen on the map.
    private(set) var picking: Spot?
    var picked: Picked?
    /// The middle of the map, for the search without a position.
    @ObservationIgnored var mapCenter: LatLon?
    /// The hints of the home screen that were closed.
    private(set) var dismissed: Set<Notice> = UserDefaults.standard.bool(forKey: "hint") ? [.longPress] : []
    /// The account at the AI service and the TomTom key, from the Keychain.
    private(set) var ai: AiAccount? = firstAccount()
    private(set) var tomtom: String? = KeyVault.tomtom.loadText()
    /// The last AI search; it outlives the page, so coming back to it costs nothing.
    private(set) var aiFound: AiSearch?
    @ObservationIgnored private var aiJob: Task<Void, Never>?

    private(set) var plan: Plan?
    /// A manually chosen start survives the transition into destination search.
    private(set) var draftStart: Hit?
    var searchOrigin: LatLon? { plan?.from?.at ?? draftStart?.at ?? location.at }
    /// The route whose stretches to push are highlighted; another route lets this lapse by itself.
    private(set) var pushShown: Route?
    private var planning: Task<Void, Never>?
    var locationAsk = LocationAsk.none
    /// A received trip that waits for the answer whether it may replace the running guidance.
    var incoming: SharedTrip?
    var linkBroken = false
    /// A search text from a link; the search page takes it.
    var searchText: String?
    @ObservationIgnored private var resuming: Task<Void, Never>?

    private(set) var camera: CameraRequest?
    private var moves = 0
    @ObservationIgnored private(set) var guide: Guide!
    @ObservationIgnored private let activity = GuideActivity()
    /// Traffic and closures along the way; asked only while the user wants live traffic.
    @ObservationIgnored let live = LiveRepository.standard(apiKey: { KeyVault.tomtom.loadText() ?? "" })
    /// The camera goes along while guided; a move of the map by hand ends it.
    var following = true {
        didSet { if following && stopSearch != nil { closeStops() } }
    }
    /// While it is set, the map shows its hits instead of following; whoever follows again closes it.
    private(set) var stopSearch: StopSearch?
    @ObservationIgnored private var findingStops: Task<Void, Never>?
    /// What the controls cover: the plan keeps the route and the credit of the map clear of it.
    var mapInset = MapInset()

    var mapFiles: [MapFiles] { regions.installed.compactMap(\.files) }

    var mapRoutes: [MapRoute] {
        if let g = guide.state { return [MapRoute(route: g.session.route, selected: true, from: drawnFrom(g.view?.state.m ?? 0, g.session.route.lenM))] }
        if let walk = guide.finished { return [MapRoute(route: walk.route, selected: true)] }
        guard let plan else { return [] }
        return plan.routes.enumerated().map { i, r in MapRoute(route: r, selected: i == plan.picked, push: r == pushShown) }
    }

    /// The places on the map, only while nothing else is going on.
    var browsingPlaces: [Place] { guide.state == nil && plan == nil && picking == nil ? mapPlaces : [] }

    /// What was found along the route.
    var stopHits: [Stop] { stopSearch?.found ?? [] }

    var mapMarks: [Mark] {
        let g = guide.state
        let shown = g?.session.route ?? guide.finished?.route ?? plan?.route
        let to = g != nil ? g?.session.to : plan?.to
        var marks = routeMarks(shown?.pois ?? [], passed: g?.view?.state.m)
        if g == nil, guide.finished == nil, let at = plan?.from?.at ?? draftStart?.at {
            marks.append(Mark(at: at, icon: "start"))
        }
        if let at = to?.at ?? picked?.at { marks.append(Mark(at: at, icon: "pin", pin: true)) }
        marks += browsingPlaces.map(placeMark)
        marks += (g != nil ? [] : plan?.via ?? []).map { Mark(at: $0.at, icon: "poi-attraction", name: $0.name) }
        marks += (g?.session.via ?? []).map { Mark(at: $0, icon: "stop") } + stopHits.map(stopMark)
        return marks
    }

    /// The own position: while guided the point on the route, off it the receiver's.
    var me: Me? {
        if let g = guide.state, let view = g.view {
            return Me(at: g.aside ? g.fix?.at ?? view.at : view.at, acc: g.fix?.acc ?? 0, bearing: g.heading,
                      vehicle: g.session.profile == .car)
        }
        guard location.allowed, let fix = location.last, let at = location.at else { return nil }
        return Me(at: at, acc: max(fix.horizontalAccuracy, 0), bearing: fix.course >= 0 ? fix.course : nil)
    }

    var follow: Follow? {
        guard let g = guide.state, let view = g.view else { return nil }
        let turn = g.step?.turn
        let plain = g.aside || turn == nil || turn == .straight || turn == .depart
        let set = store.settings
        return Follow(at: g.aside ? g.fix?.at ?? view.at : view.at, heading: g.heading, speed: g.fix?.speed,
                      turnM: plain ? nil : view.stepDistM, step: view.step, travel: Travel.of(g.session.profile),
                      tilted: set.mapTilt, headingUp: set.headingUp, autoZoom: set.autoZoom)
    }

    var mapTrafficLines: [Traffic] { mapTraffic(guide.state?.traffic ?? []) }
    /// On the phone only for drivers, with or without a route.
    var mapCameras: [SpeedCamera] { (guide.state?.session.profile ?? profile) == .car ? camerasHere : [] }
    /// The cameras a driver may see from here.
    var camerasHere: [SpeedCamera] {
        guard let at = guide.state?.view?.at ?? location.at else { return [] }
        return allowedCameras(cameras, metas, at, store.settings.warnsAt).map { SpeedCamera(at: $0.at) }
    }

    init() {
        forgetKeysOfAnEarlierInstall()
        // After RegionStore has tidied up.
        core = Core(root: RegionStore.root)
        google = Google(store: store)
        let host = GuideHost(location: location, store: store)
        self.host = host
        guide = Guide(core: core, store: store, platform: host, live: live)
        guide.onState = { [activity] in activity.show($0) }
        regions.onChange = { [weak self] in self?.reload() }
        regions.hold = { [weak self] in
            guard let self else { return true }
            return !self.store.settings.autoRegions || !self.network.unmetered || self.guide.state != nil
        }
        reload()
    }

    private func move(_ to: MapMove) {
        moves += 1
        camera = CameraRequest(id: moves, camera: to)
    }

    /// The own position, without one the first region.
    func home() {
        guard plan == nil, guide.state == nil, picking == nil, mapPlaces.isEmpty else { return }
        if let at = draftStart?.at ?? location.at {
            move(.center(at, zoom: 15))
        } else if let b = metas.first?.bbox {
            move(.center([(b[0] + b[2]) / 2, (b[1] + b[3]) / 2], zoom: 11))
        }
    }

    /// The step that gets the position, or the way to it.
    func locate() {
        if let at = location.at, location.precise {
            move(.center(at, zoom: 15))
        } else if location.status == .denied || location.status == .restricted {
            // Only the settings can change that now.
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        } else {
            Task { _ = await location.askPrecise() }
        }
    }

    /// New map data, by itself: only while it costs nothing and nobody is being guided.
    func updateRegions() {
        Task {
            await network.ready()
            let stamp = URL.applicationSupportDirectory.appending(path: "regions.checked")
            regions.autoUpdate(stamp: stamp)
        }
    }

    /// Maps that may not be asked again yet.
    var openAsked: [MapRequest] { openRequests(store.asked, now: unixMs(), offers: regions.offers) }

    /// One at a time, and it goes on when the page is left.
    func askForMap(_ r: MapRequest) {
        guard asking == nil else { return }
        asking = r
        askFailed = nil
        Task {
            if await postMapRequest(r) {
                var kept = r
                kept.time = unixMs()
                store.keepAsked(kept)
            } else {
                askFailed = r
            }
            asking = nil
        }
    }

    /// From a page back to the map, at `at`.
    func toMap(_ at: LatLon) {
        closePlan()
        closePlaces()
        path = []
        move(.center(at, zoom: 12))
        if !store.settings.welcomed {
            behindWelcome = []
            update { $0.welcomed = true }
        }
    }

    // MARK: Welcome

    /// The pages open when the welcome was asked for again.
    @ObservationIgnored private var behindWelcome: [Page] = []

    func replayWelcome() {
        behindWelcome = path
        path = []
        update { $0.welcomed = false }
    }

    func endWelcome() {
        update { $0.welcomed = true }
        path = behindWelcome
        behindWelcome = []
    }

    /// Real ways between two public points in Dénia, if that region is there; else nil.
    func examples() async -> [Example]? {
        let s = store.settings
        let request = RouteReq(from: [38.8446, 0.1063], to: [38.8394, 0.1102], profile: s.profile, taste: s.taste,
                               time: Int(Date().timeIntervalSince1970), avoid: s.avoiding(s.profile))
        guard let answer = try? await core.route(request), !answer.routes.isEmpty else { return nil }
        return answer.routes.map { Example(kind: $0.kind, durS: $0.durS, lenM: $0.lenM) }
    }

    private func reload() {
        // Quick: the core only maps the files.
        metas = (try? core.reload()) ?? []
        // Ids only hold until the next map package.
        mapPlaces = []
        loadCameras()
        home()
    }

    private func loadCameras() {
        let core = core, metas = metas
        loadingCameras?.cancel()
        loadingCameras = Task {
            var found: [Camera] = []
            for m in metas { found += (try? await core.cameras(CameraReq(bbox: m.bbox))) ?? [] }
            if Task.isCancelled { return }
            var seen = Set<LatLon>()
            cameras = found.filter { seen.insert($0.at).inserted }
        }
    }

    // MARK: Places

    /// Time zone at `at`; without a fitting region the zone of the device.
    func zone(_ at: LatLon) -> TimeZone { zoneFor(metas.first { $0.covers(at) }?.country ?? "", at[1], .current) }

    /// Places with details keep their own page. Plain addresses can route immediately.
    func placeWorthy(_ h: Hit) -> Bool {
        h.id != nil || !["address", "street", "point", "coordinate"].contains(h.kind) || (!store.settings.onlineMap && !metas.contains { $0.covers(h.at) })
    }

    func show(_ h: Hit) {
        let choosingDestination = draftStart != nil || plan != nil
        if !placeWorthy(h) || (store.settings.onlineMap && choosingDestination) { return goTo(h) }
        remember(h)
        open(.place(id: h.id ?? "", hit: h))
    }

    /// Ids only hold until the next map package, so the recents keep none.
    func remember(_ hit: Hit) {
        var kept = hit
        kept.id = nil
        store.remember(kept)
    }

    /// The places of a category as marks, fitted together with the own position.
    func showOnMap(_ places: [Place]) {
        mapPlaces = places
        path = []
        let points = places.map(\.at) + (location.at.map { [$0] } ?? [])
        if points.count > 1 { move(.fit(points)) }
    }

    func closePlaces() {
        mapPlaces = []
        category = nil
    }

    /// The building of a saved place is chosen on the map.
    func pickOnMap(_ spot: Spot) {
        closePlan()
        mapPlaces = []
        path = []
        picked = nil
        picking = spot
        // Near enough that buildings are drawn.
        if let at = store.spots[spot]?.at ?? location.at ?? mapCenter { move(.center(at, zoom: 17)) }
    }

    func endPick() {
        picking = nil
        picked = nil
    }

    /// The address at a point, to show before it is saved.
    func address(_ at: LatLon) async -> Hit? { (try? await core.reverse(at))?.named() }

    func savePick() async {
        guard let spot = picking, let at = picked?.at else { return }
        let near = await address(at)
        // Cancelled meanwhile.
        guard picking == spot else { return }
        store.setSpot(spot, Hit(name: near?.name ?? text("map_point"), area: near?.area ?? "", kind: "point", at: at))
        endPick()
    }

    /// A long press: the destination, or while picking the point itself.
    func longPress(_ at: LatLon) {
        if guide.state != nil || guide.finished != nil { return }
        if picking != nil {
            picked = Picked(at: at)
            return
        }
        goTo(at)
    }

    func nearbyPlaces(_ cat: Category, around: LatLon) async throws -> [Place] {
        try await nearby(core, cat, around, openOnly: openNow, now: Int(Date().timeIntervalSince1970), zone: zone(around))
    }

    /// Hours the map lacks for a place, see `hoursOf`.
    func hoursElsewhere(_ to: Hit, website: String) async -> Hours? {
        await hoursOf(core, to, metas, online: store.settings.onlineMap, tomtom: tomtom ?? "", website: website)
    }

    func status(_ hours: Hours, at: LatLon, time: Int, tzS: Int) async throws -> Status {
        try await core.hours(HoursReq(spec: hours.spec, time: time, tzS: tzS, country: hours.country, at: at))
    }

    /// Is the destination shut, or about to be, when one gets there after `durS`?
    func closingAtArrival(_ to: Hit, _ durS: Double) async -> Closing? {
        guard let hours = await hoursOf(core, to, metas, online: store.settings.onlineMap, tomtom: tomtom ?? "") else { return nil }
        return await closingAt(core, hours, to.at, arrival: Int(Date().timeIntervalSince1970) + Int(durS), zone: zone(to.at))
    }

    func place(_ id: String, time: Int? = nil, tzS: Int = 0) async throws -> Place? {
        try await core.place(PlaceReq(id: id, time: time, tzS: tzS))
    }

    func search(_ q: String, near: LatLon?) async -> Found {
        do {
            return Found(q: q, hits: try await core.search(SearchReq(q: q, near: near)).map { $0.named() })
        } catch {
            return Found(q: q, err: (error as? CoreError)?.err ?? .internal)
        }
    }

    // MARK: Settings

    func checkUpdate(manual: Bool) {
        // The UI tests must not ask GitHub, nor have an alert in their way.
        let env = ProcessInfo.processInfo.environment
        if !manual && (env["LONGCUT_CATALOG"] != nil || env["LONGCUT_RESET"] != nil) { return }
        updater.check(manual: manual, auto: store.settings.autoUpdate, guiding: guide.state != nil)
    }

    /// The sample sentence in the chosen voice.
    func tryVoice() { host?.announcer.tryOut(text("drive_voice_sample")) }

    /// MetricKit delivered a crash of an earlier run.
    func crashFound() {
        crash = lastCrash(URL.applicationSupportDirectory)
        crashHint = crash != nil
    }

    /// Dismissed or sent: not to be offered again after this run.
    func crashHandled() {
        forgetCrash(URL.applicationSupportDirectory)
        crashHint = false
    }

    struct Sending: Equatable {
        let kind: ReportKind
        let body: String
        var ok: Bool? = nil
    }

    /// One at a time, and it goes on when the page is left.
    func sendReport(_ kind: ReportKind, _ body: String, withCrash: Bool) {
        if let sending, sending.ok == nil { return }
        sending = Sending(kind: kind, body: body)
        Task {
            let ok = await postReport(kind, body)
            sending = Sending(kind: kind, body: body, ok: ok)
            if ok && withCrash { crashHandled() }
        }
    }

    // MARK: Position

    /// How things stand with the position.
    var positionAccess: Access {
        // Qualified: @Observable gives every class an `access` of its own.
        Longcut.access(fine: location.precise, coarse: location.allowed, blocked: location.status == .denied || location.status == .restricted,
               enabled: true, hasFix: location.last != nil)
    }

    func dismiss(_ n: Notice) {
        dismissed.insert(n)
        if n == .longPress { UserDefaults.standard.set(true, forKey: "hint") }
    }

    // MARK: Plan

    func goTo(_ hit: Hit) {
        remember(hit)
        closePlaces()
        endPick()
        path = []
        compute(Plan(to: hit, from: plan?.from ?? draftStart))
    }

    func roundTrip(_ min: Int, likes: Set<Like> = []) {
        compute(Plan(from: draftStart, roundMin: min, likes: likes))
    }
    private func change(_ make: (Plan) -> Plan) { if let plan, plan.received == nil { compute(make(plan)) } }
    func otherRounds() { change { $0.otherRound() } }
    func roundFor(_ min: Int) { change { $0.round(for: min) } }
    func likeForTrip(_ like: Like) { change { $0.toggling(like) } }
    func dropVia(_ i: Int) { change { $0.dropping(via: i) } }
    func startFrom(_ hit: Hit?) {
        if plan != nil {
            path = []
            change { $0.starting(from: hit) }
            return
        }
        draftStart = hit
        category = nil
        if let at = hit?.at {
            move(.center(at, zoom: 15))
            if store.settings.onlineMap && !metas.contains(where: { $0.covers(at) }) {
                Task { await RoadPlanner.shared.warm(at) }
            }
        } else {
            home()
        }
        path = [.search()]
    }
    func arriveBy(_ unix: Int?) { change { $0.arriving(by: unix) } }
    func retry() { change { $0 } }

    func toggleAvoid(_ a: Avoid) {
        update { $0.avoid.formSymmetricDifference([a]) }
        retry()
    }

    func pick(_ i: Int) {
        guard var p = plan, p.routes.indices.contains(i), i != p.picked else { return }
        p.picked = i
        plan = p
        pushShown = nil
        // Round trips lie elsewhere, ways to a destination share the view.
        if p.roundMin != nil { showPlan() }
    }

    /// Highlight the stretches to push on the map, or the whole way again.
    func showPush() {
        pushShown = pushShown == plan?.route ? nil : plan?.route
        showPlan()
    }

    func closePlan() {
        planning?.cancel()
        plan = nil
        pushShown = nil
        Task { await RoadPlanner.shared.release() }
        // The map stays where it is; a fitted route would be fitted again as the controls change.
        camera = nil
    }

    func showPlan() {
        guard let plan, let route = plan.route else { return }
        let push = pushShown == route ? pushLines(route).flatMap { $0 } : []
        var points: [LatLon]
        if push.isEmpty {
            points = plan.roundMin != nil ? route.line : plan.routes.flatMap(\.line)
            if let to = plan.to?.at { points.append(to) }
            if let from = plan.from?.at { points.append(from) }
        } else {
            // A short stretch alone would zoom to the paving stones: keep about 100 m around it.
            points = push.flatMap { [[$0[0] - 0.001, $0[1] - 0.001], [$0[0] + 0.001, $0[1] + 0.001]] }
        }
        move(.fit(points))
    }

    /// Only the latest request counts.
    private func compute(_ p: Plan) {
        planning?.cancel()
        draftStart = nil
        var fresh = p
        fresh.status = .locating
        fresh.routes = []
        fresh.picked = 0
        fresh.err = nil
        fresh.skipped = []
        plan = fresh
        pushShown = nil
        let core = core
        planning = Task {
            let from: LatLon?
            if let start = p.from?.at { from = start } else { from = await location.position() }
            if Task.isCancelled { return }
            var done = fresh
            done.status = .failed
            guard let from else {
                plan = done
                return
            }
            plan?.status = .loading
            let now = Int(Date().timeIntervalSince1970)
            let settings = store.settings
            do {
                let (shares, feed) = AsyncStream.makeStream(of: Double.self)
                let bar = Task {
                    // A second attempt must not take the bar back.
                    var top = 0.0
                    for await share in shares {
                        top = max(top, share)
                        plan?.progress = share < 0 ? share : top
                    }
                }
                defer { bar.cancel() }
                let progress: @Sendable (Double) -> Void = { feed.yield($0) }
                let answer: Routes
                if p.roundMin != nil {
                    answer = try await core.round(p.roundRequest(from: from, settings: settings, now: now), online: settings.onlineMap,
                                                  country: p.roadCountry, progress: progress)
                } else {
                    answer = try await core.route(p.routeRequest(from: from, settings: settings, now: now), online: settings.onlineMap,
                                                  country: p.roadCountry, progress: progress)
                }
                if Task.isCancelled { return }
                if answer.routes.isEmpty {
                    done.err = .noRoute
                } else {
                    done.status = .ready
                    done.routes = answer.routes
                    done.skipped = answer.skippedVia
                }
            } catch {
                if Task.isCancelled { return }
                done.err = (error as? CoreError)?.err ?? .internal
            }
            plan = done
            showPlan()
            await avoidJams(done, from: from, settings: settings, now: now)
        }
    }

    /// Once more with the traffic along the ways found; the first suggestion stays if that brings nothing.
    private func avoidJams(_ p: Plan, from: LatLon, settings: Settings, now: Int) async {
        let core = core
        let better = try? await withTraffic(live, settings, settings.profile, p.routes) { jams in
            if p.roundMin != nil {
                var request = p.roundRequest(from: from, settings: settings, now: now)
                request.live = jams
                return try await core.round(request, online: settings.onlineMap, country: p.roadCountry).routes
            }
            var request = p.routeRequest(from: from, settings: settings, now: now)
            request.live = jams
            return try await core.route(request, online: settings.onlineMap, country: p.roadCountry).routes
        }
        guard let better, !Task.isCancelled, var shown = plan else { return }
        shown.routes = better
        shown.picked = min(shown.picked, better.count - 1)
        plan = shown
    }

    func sunset(_ at: LatLon) async -> Int? {
        (try? await core.sun(at, time: Int(Date().timeIntervalSince1970)))?.sunset
    }

    // MARK: Wish

    /// A wish in words about the planned way. Returns the string key of what to say, nil when it counts.
    /// Only call it with the task still wanted: a cancelled one changes nothing.
    func wishWay(_ words: String) async -> String? {
        guard let asked = plan else { return nil }
        var stops: [Hit] = []
        var ask: (() async throws -> Wish)? = nil
        if let account = modelAccount {
            ask = { [self] in
                let answer = try await wayAI(account, words, asked)
                stops = answer.stops
                return answer.wish
            }
        }
        do {
            let wish = try await understandWay(words, appLanguage, ask)
            // Another way has been planned meanwhile: the answer is not about it.
            guard !Task.isCancelled, let now = plan, now.to == asked.to, now.from == asked.from else { return nil }
            guard let wish else { return "way_wish_simple" }
            if wish.likes.isEmpty && stops.isEmpty && wish.profile == nil && wish.minutes == nil { return "way_wish_nothing" }
            if let profile = wish.profile, now.received == nil { update { $0.profile = profile } }
            compute(now.wished(likes: wish.likes, via: stops, minutes: wish.minutes, now: Int(Date().timeIntervalSince1970)))
            return nil
        } catch {
            return (error as? AiException)?.error.textKey ?? "way_wish_nothing"
        }
    }

    // MARK: AI

    /// The account, once a model is chosen.
    var modelAccount: AiAccount? {
        guard let ai, !ai.model.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        return ai
    }

    /// nil deletes. False: this build cannot use the Keychain, nothing is saved.
    @discardableResult func saveAi(_ account: AiAccount?) -> Bool {
        let done = account.map { KeyVault.ai.save($0) } ?? KeyVault.ai.delete()
        if !done { return false }
        ai = account
        aiJob?.cancel()
        aiFound = nil
        return true
    }

    @discardableResult func saveTomtom(_ key: String?) -> Bool {
        let done = key.map { KeyVault.tomtom.saveText($0) } ?? KeyVault.tomtom.delete()
        if done { tomtom = key }
        return done
    }

    /// The AI search, one at a time. The same text keeps its answer; `again` asks a failed one once more.
    func searchAi(_ q: String, again: Bool, around middle: LatLon?) {
        guard let account = modelAccount else { return }
        if let found = aiFound, found.q == q, found.busy || found.error == nil || !again { return }
        aiJob?.cancel()
        aiFound = AiSearch(q: q, busy: true)
        aiJob = Task {
            let answer = await aiSearch(account, q, middle)
            if let answer, !Task.isCancelled { aiFound = answer }
        }
    }

    /// Another text in the field: a waiting request is no longer wanted.
    func dropAi(_ q: String) {
        guard let found = aiFound, found.busy, found.q != q else { return }
        aiJob?.cancel()
        aiFound = nil
    }

    /// nil when cancelled.
    private func aiSearch(_ account: AiAccount, _ q: String, _ middle: LatLon?) async -> AiSearch? {
        let from = location.at
        let core = core
        let lang = appLanguage
        let metas = metas
        do {
            // Only the town goes out, never the street or the position.
            var town = ""
            if let from, let area = (try? await core.reverse(from))?.area {
                town = (area.components(separatedBy: ",").last ?? "").trimmingCharacters(in: .whitespaces)
            }
            let understood = try await understand(account, q, metas.map(\.name), town, lang)
            let now = Int(Date().timeIntervalSince1970)
            let zone: @Sendable (LatLon) -> Int = { at in
                zoneFor(metas.first { $0.covers(at) }?.country ?? "", at[1], .current).offset(at: now)
            }
            let hits = try await lookUp(understood, from, middle, now, zone, aiSources(core, lang, store.settings.onlineSearch))
            return AiSearch(q: q, say: understood.say, hits: hits)
        } catch {
            guard let failed = error as? AiException else { return nil }
            return AiSearch(q: q, error: failed.error)
        }
    }

    /// The wish page: the service reads the wish, the map finds the destination and the stops.
    func planWish(_ account: AiAccount, _ words: String) async throws -> WishReady {
        let here = searchOrigin
        let core = core
        var near: [Place] = []
        if let here {
            let now = Int(Date().timeIntervalSince1970)
            near = try await around(here, now, zone(here).offset(at: now)) { try await core.places($0) }
        }
        let w = try await wish(account, words, places: near.map { Nearby(name: $0.title, kind: $0.kind) })
        var place: Hit? = nil
        if let d = w.destination {
            let local = ((try? await core.search(SearchReq(q: d, near: here, limit: 3))) ?? []).map { $0.named() }
            let web = store.settings.onlineSearch && wantsOnline(d, local) ? await askOnline(d, here, appLanguage, local).hits : []
            place = enterTarget(d, local, web) ?? local.first { !$0.partial }
        }
        try Task.checkCancellation()
        var stops: [Int: Hit] = [:]
        for n in w.via where near.indices.contains(n - 1) { stops[n] = near[n - 1].hit }
        return WishReady(wish: w, place: place, stops: stops)
    }

    /// The understood wish is taken.
    func confirmWish(_ ready: WishReady) {
        let w = ready.wish
        let via = w.via.compactMap { ready.stops[$0] }
        if let profile = w.profile { update { $0.profile = profile } }
        if let place = ready.place {
            goTo(place, minutes: w.minutes, likes: w.likes, via: via)
        } else if w.goal == .round {
            path = []
            if via.isEmpty, let minutes = w.minutes { roundTrip(minutes, likes: w.likes) } else { tour(via, minutes: w.minutes, likes: w.likes) }
        }
    }

    /// A confirmed wish: destination, optionally with duration, stops and likes for this planning only.
    func goTo(_ hit: Hit, minutes: Int?, likes: Set<Like>, via: [Hit] = []) {
        remember(hit)
        path = []
        compute(Plan(to: hit, from: draftStart, arriveBy: arrival(minutes), likes: likes, via: via))
    }

    /// A wish without a destination: over the stops back to the start.
    func tour(_ via: [Hit], minutes: Int?, likes: Set<Like>) {
        compute(Plan(from: draftStart, arriveBy: arrival(minutes), likes: likes, via: via))
    }

    private func arrival(_ minutes: Int?) -> Int? { minutes.map { Int(Date().timeIntervalSince1970) + $0 * 60 } }

    /// The way wish for the service, with the places along the way to choose stops from.
    private func wayAI(_ account: AiAccount, _ words: String, _ plan: Plan) async throws -> (wish: Wish, stops: [Hit]) {
        let core = core
        let from = plan.from?.at ?? plan.route?.line.first ?? location.at
        // Along the direct way where there is one, else along the straight line.
        var line: [LatLon] = []
        if let from, let to = plan.to?.at, meters(from, to) >= 1 {
            let direct = plan.routes.last?.line ?? []
            // Every place found is held against it, and the figures are rough anyway.
            line = direct.count > 1 ? thinned(direct, 1000) : [from, to]
        }
        var places: [Place] = []
        if let first = line.first {
            let now = Int(Date().timeIntervalSince1970)
            places = try await alongWay(line, now, zone(first).offset(at: now)) { try await core.places($0) }
        }
        let sent = places.map { p -> Nearby in
            let at = along(line, p.at)
            return Nearby(name: p.title, kind: p.kind, where_: "\(Int((at.share * 10).rounded()) * 10)% along, \(Int((at.offM / 100).rounded()) * 100) m off")
        }
        let answer = try await wish(account, words, places: sent, way: true)
        let chosen = answer.via.compactMap { places.indices.contains($0 - 1) ? places[$0 - 1].hit : nil }
        return (answer, line.isEmpty ? [] : fitVia(line, chosen))
    }

    /// A few sentences about a route, only on a tap.
    func describeWay(_ route: Route) async throws -> String {
        guard let account = modelAccount else { throw AiException(.model) }
        return try await describe(account, route, profile, appLanguage)
    }

    // MARK: Guidance

    /// Guidance needs the precise position; asks for it first.
    func start() {
        guard let plan, let route = plan.route else { return }
        guard location.precise else {
            if locationAsk == .waiting { return }
            locationAsk = .waiting
            Task {
                if await location.askPrecise() {
                    locationAsk = .none
                    start()
                } else {
                    locationAsk = .denied
                }
            }
            return
        }
        let via = plan.via.enumerated().filter { !plan.skipped.contains($0.offset) }.map(\.element.at)
        guide.start(Session(route: route, profile: plan.received ?? profile, to: plan.to, started: unixMs(), via: via,
                            shared: plan.received != nil, likes: plan.likes))
        guard guide.state != nil else { return }
        guided()
        move(.center(location.at ?? route.line[0], zoom: 17))
    }

    /// The car's route choice starts the same guidance; false if it did not start.
    func startFromCar(_ route: Route, to: Hit?) -> Bool {
        if !carStart(guide, route, to: to) { return false }
        guided()
        return true
    }

    /// What the car screens ask before guidance.
    func carTrips() -> AppTrips {
        let location = location
        return AppTrips(core: core, store: store, live: live, position: { await location.position() }, last: { location.at })
    }

    // MARK: Stops on the way

    func findStops(_ search: StopSearch) {
        following = false
        stopSearch = search
        searchStops()
    }

    /// For the route as it is now; without one the search ends.
    func searchStops() {
        guard let search = stopSearch else { return }
        guard let state = guide.state else { return closeStops() }
        findingStops?.cancel()
        // Metres count along the old route.
        stopSearch?.done = false
        stopSearch?.found = nil
        let core = core, settings = store.settings
        findingStops = Task {
            let found = await along(core, settings, state, cats: search.kind?.cats ?? [], q: search.q, MOST_STOPS)
            if Task.isCancelled { return }
            stopSearch?.done = true
            stopSearch?.found = found
            let points = stopHits.map(\.place.at)
            if !points.isEmpty { move(.fit(points + (guide.state?.view.map { [$0.at] } ?? []))) }
        }
    }

    func stopAt(_ place: Place) {
        guide.stopAt(place.at)
        following = true
    }

    private func closeStops() {
        findingStops?.cancel()
        stopSearch = nil
        if case .fit = camera?.camera { camera = nil }
    }

    private func guided() {
        following = true
        closePlan()
        mapInset = MapInset()
    }

    /// When the app comes up: go on with an interrupted guidance.
    func resume() { Task { await goOn() } }

    /// One at a time; a link waits for it.
    private func goOn() async {
        if let resuming { return await resuming.value }
        let task = Task {
            guard guide.state == nil, let session = await store.session() else { return }
            // The precise position granted for one use is gone after the app was killed.
            if !expired(session, unixMs()) && location.allowed && !location.precise { _ = await location.askPrecise() }
            let was = guide.state != nil
            guide.resume(session)
            if !was && guide.state != nil { guided() }
        }
        resuming = task
        await task.value
        resuming = nil
    }

    // MARK: Links

    /// A trip or destination link from outside or pasted into the search; false if `s` is none.
    @discardableResult func follow(_ s: String) -> Bool {
        if let min = roundLinkMinutes(s) {
            path = []
            // An interrupted guidance goes on first, so that it does not close the new plan.
            Task {
                await goOn()
                roundTrip(min)
            }
            return true
        }
        if let code = linkCode(s) {
            path = []
            openLink(code)
            return true
        }
        guard let target = parseGeo(s.trimmingCharacters(in: .whitespacesAndNewlines)) else { return false }
        // Here too: going on with guidance closes the plan.
        Task {
            await goOn()
            // In one turn with what follows: a search page that stays open keeps the text handed to it.
            path = []
            if let at = target.at {
                if let name = target.text { goTo(Hit(name: name, kind: "point", at: at)) } else { goTo(at) }
            } else {
                searchText = target.text
                open(.search())
            }
        }
        return true
    }

    func openLink(_ code: String) {
        Task {
            // An interrupted guidance goes on first, so that it is asked about and not silently replaced.
            await goOn()
            guard let trip = try? await core.openShare(code) else {
                linkBroken = true
                return
            }
            if guide.state != nil { incoming = trip } else { show(trip) }
        }
    }

    /// The received trip on the plan page, in place of whatever was there.
    func show(_ trip: SharedTrip) {
        planning?.cancel()
        draftStart = nil
        guide.finished = nil
        endPick()
        closePlaces()
        path = []
        let blank = trip.title.trimmingCharacters(in: .whitespaces).isEmpty
        let name = blank ? text("share_generic_name") : trip.title
        // A round trip without a name stays one: it has no destination.
        let to = blank && trip.route.kind == .round ? nil : trip.route.line.last.map { Hit(name: name, kind: "point", at: $0) }
        plan = Plan(to: to, status: .ready, routes: [trip.route], received: trip.profile)
        pushShown = nil
        showPlan()
    }

    /// The destination at a point: named after what is there, else only the point.
    func goTo(_ at: LatLon) {
        Task {
            var hit = await address(at) ?? Hit(name: text("map_point"), kind: "point", at: at)
            hit.at = at
            goTo(hit)
        }
    }

    func stopGuide() {
        guide.stop()
        home()
    }

    /// A button of the Live Activity.
    func guideAction(_ action: GuideAction) async {
        switch action {
        case .end:
            if guide.state != nil { return stopGuide() }
            await guide.endInterrupted()
            home()
        case .voice:
            if let state = guide.state { guide.voice(!state.voice) }
        case .take:
            guide.answer(true)
        }
    }

    /// Saves the answer and learns from it; a changed answer replaces the old one.
    @discardableResult
    func rate(_ walk: Walk, liked: Bool) -> Walk {
        if walk.liked == liked { return walk }
        var next = walk
        next.liked = liked
        store.save(next)
        update { $0.learned = learn(forget($0.learned, walk), next) }
        return next
    }
}

/// The Keychain outlives a deleted app, the Android file does not: a new install starts without keys.
/// Settings on the disk mean an install from before this mark, whose keys stay.
private func forgetKeysOfAnEarlierInstall() {
    let mark = "installed"
    if UserDefaults.standard.bool(forKey: mark) { return }
    if !FileManager.default.fileExists(atPath: URL.applicationSupportDirectory.appending(path: "settings.json").path) {
        KeyVault.ai.delete()
        KeyVault.tomtom.delete()
        KeyVault.google.delete()
    }
    UserDefaults.standard.set(true, forKey: mark)
}
