// The twin of nav/GuideService.kt: position → core → `Guide.state`, announcements. One per guidance.
import Foundation

/// Never yet: far enough back for every interval.
private let NEVER = -1_000_000_000

@MainActor final class GuideService {
    private unowned let guide: Guide
    private var closed = false

    private var lastFix = NEVER
    private var lastSave = NEVER
    private var lastReroute = NEVER

    private var regions: [Meta] = []
    /// A route is being computed, also where the display does not say so.
    private var replacing = false
    /// Counts the routes of this guidance: an answer for an older one is dropped.
    private var routeId = 0
    /// The route the loaded cameras belong to.
    private var camerasFor: Int?
    private var cameras: [Camera] = []
    private let alerts = CameraAlerts()
    private var lastTraffic = NEVER
    private var lastArrival = NEVER
    /// What was last known about the destination at arrival: nothing, closing soon, shut; and for which one.
    private var told = 0
    private var toldFor: Hit?
    /// Delay and closures that were already asked about.
    private var baselineS = 0
    private var knownClosed: Set<String> = []

    /// The work under way, so that tests can wait for it.
    private(set) var rerouting: Task<Void, Never>?
    private(set) var loadingCameras: Task<Void, Never>?

    private var core: Core { guide.core }
    private var store: Store { guide.store }
    private var announcer: any Announcing { guide.platform.announcer }
    private var warningsOnly: Bool { store.settings.warningsOnly }

    init(_ guide: Guide) { self.guide = guide }

    func run() {
        lastFix = guide.now()
        restart()
        regions = (try? core.regions()) ?? []
        guard let s = guide.state else { return }
        if !s.session.route.steps.isEmpty { prepareTurn(0) }
        // A way that starts with pushing has no maneuver for it, so say it once when setting off.
        if s.voice && !warningsOnly && s.session.state == nil && s.session.profile != .foot && segAt(s.session.route, 0)?.push == true {
            announcer.say(text("guide_push"), urgent: false)
        }
        guide.platform.begin(s.session.profile, fix: { [weak self] in self?.onFix($0) }, tick: { [weak self] in self?.tick() })
    }

    func close() {
        closed = true
        rerouting?.cancel()
        loadingCameras?.cancel()
        guide.platform.end()
        try? core.navStop()
    }

    /// Once a second.
    func tick() {
        if guide.now() - lastFix > COAST_AFTER_MS { coast() }
        guard let s = guide.state else { return }
        if !s.weakGps && guide.now() - lastFix > NO_GPS_MS {
            guide.state?.weakGps = true
            announce([NavEvent(e: "weak_gps")])
        }
    }

    /// Without GPS a car goes on by estimate, so that the turn behind the tunnel is still announced.
    private func coast() {
        guard var s = guide.state, let before = s.view, let last = s.fix else { return }
        if s.session.profile != .car || s.aside { return }
        guard let view = try? core.navFix(placeless(last, guide.now())) else { return }
        let moves = view.leftM < before.leftM
        let wasWeak = s.weakGps
        s.view = view
        s.coasting = moves
        if moves { s.heading = view.bearing }
        s.weakGps = wasWeak || view.events.contains { $0.e == "weak_gps" }
        guide.state = s
        if view.step != before.step { prepareTurn(view.step) }
        announce(view.events.filter { $0.e != "weak_gps" || !wasWeak })
    }

    private func restart() {
        guard let s = guide.state?.session else { return }
        _ = try? core.navStart(s.route, profile: s.profile, state: s.state)
    }

    func onFix(_ fix: Fix) {
        // The last known position can be hours old.
        if closed || guide.now() - fix.elapsedMs > 30_000 { return }
        lastFix = guide.now()
        guard let view = try? core.navFix(fix) else { return restart() }
        guard let old = guide.state else { return }
        signsMph = MPH.contains(countryAt(regions, view.at))
        let moving = fix.bearing.flatMap { (fix.speed ?? 0) > 0.7 ? $0 : nil }
        var next = old
        next.session.skippedM += jumped(old.session.profile, old.session.state, view.state, speed: fix.speed)
        next.session.state = view.state
        next.view = view
        next.fix = fix
        next.sure = sure(fix, old.sure)
        next.heading = moving ?? (view.offRoute ? old.heading : view.bearing)
        next.coasting = false
        next.weakGps = view.events.contains { $0.e == "weak_gps" } || (old.weakGps && fix.acc > 30)
        guide.state = next
        let warning = watch(next)
        if view.step != old.view?.step { prepareTurn(view.step) }
        if view.step != old.view?.step || lastFix - lastSave >= 10_000 {
            store.save(next.session)
            lastSave = lastFix
        }
        // Weak GPS is only reported on the change, not with every fix.
        // Not having reached a shared route yet is not leaving it.
        let approach = old.approaching || next.approaching
        let events = view.events.filter {
            ($0.e != "weak_gps" || !old.weakGps) && !(approach && ($0.e == "off_route" || $0.e == "back_on_route"))
        }
        announce(events, warning)
        if view.state.arrived || view.events.contains(where: { $0.e == "arrived" }) { return guide.end(arrived: true) }
        reroute(fix)
        traffic()
        arrival()
    }

    /// Once a minute: a jam or a break may make one arrive after the destination has closed.
    private func arrival() {
        guard let s = guide.state, let to = s.session.to, let view = s.view else { return }
        let now = guide.now()
        if now - lastArrival < 60_000 && to == toldFor { return }
        if to != toldFor {
            told = 0
            guide.state?.closing = nil
        }
        lastArrival = now
        toldFor = to
        let left = view.leftS + Double(ahead(s.traffic, s.session.route.line, view.state.m).delayS)
        let core = core, regions = regions, online = store.settings.onlineMap
        Task {
            guard let hours = await hoursOf(core, to, regions, online: online, tomtom: KeyVault.tomtom.loadText() ?? ""), !closed, to == toldFor else { return }
            let at = Int(Date().timeIntervalSince1970 + left)
            let zone = zoneFor(regions.first { $0.covers(to.at) }?.country ?? "", to.at[1], .current)
            let found = await closingAt(core, hours, to.at, arrival: at, zone: zone)
            if closed || to != toldFor { return }
            let level = found.map { $0.shut ? 2 : 1 } ?? 0
            let worse = level > told
            told = level
            // The note stays as long as it holds.
            let words = found.map { c in
                c.shut ? text("places_closed_arrival")
                    : text("places_closes_soon", localTime(c.next).map { shortTime($0 % 86400) } ?? "")
            }
            guide.state?.closing = words
            guard worse, let words else { return }
            announcer.buzz(.alert)
            if guide.state?.voice == true { announcer.say(words, urgent: false) }
        }
    }

    private func reroute(_ fix: Fix) {
        guard let s = guide.state else { return }
        let now = guide.now()
        if !mayReroute(s.session.route.kind, offRoute: s.view?.offRoute == true, running: replacing, now: now, last: lastReroute,
                       shared: s.session.shared) { return }
        // On a shared route but not yet recognised: walking along it does that, leading to the start would not.
        if s.approaching && (nearest(s.session.route.line, fix.at)?.off ?? 0) < ON_ROUTE_M { return }
        lastReroute = now
        // Without a new route or back on the old one: everything stays, the screen leads back.
        replace(fix, back: s.session.shared) { $0.view?.offRoute == true }
    }

    private func taste(_ s: Session) -> [Float] {
        var settings = store.settings
        settings.likes.formUnion(s.likes)
        return settings.taste
    }

    /// The stops still ahead.
    private func openVias(_ s: Session) -> [LatLon] { remainingVias(s.route.line, s.via, s.state?.m ?? 0) }

    private func fresh(_ s: GuideState, _ fix: Fix, _ kind: Kind? = nil) async -> Route? {
        guard let to = s.session.route.line.last else { return nil }
        let request = RouteReq(
            from: fix.at, to: to, profile: s.session.profile, taste: taste(s.session), time: guide.wall() / 1000,
            only: kind ?? s.session.route.kind, heading: fix.bearing, live: liveFor(s.traffic), via: openVias(s.session),
            avoid: store.settings.avoiding(s.session.profile)
        )
        return (try? await core.route(request, online: store.settings.onlineMap, country: s.session.to?.countryCode ?? ""))?.routes.first
    }

    /// Another way to the destination; shortens a scenic one that got far longer.
    private func other(_ s: GuideState, _ fix: Fix) async -> Route? {
        let found = await fresh(s, fix)
        // Whoever takes a wrong turn once shall not suddenly be twice as long under way.
        guard let found, found.kind == .scenic, tooLong(found.durS, s.view?.leftS) else { return found }
        guard var shorter = await fresh(s, fix, .balanced), shorter.durS < found.durS else { return found }
        shorter.kind = .scenic
        return shorter
    }

    /// A shared route is never swapped for another way: the shortest way leads back to it and the rest stays as it was sent.
    /// Returns the joined route and the metres of the way back. nil without a region here; the arrow still points the way.
    private func leadBack(_ s: GuideState, _ fix: Fix, from: Double? = nil) async -> (Route, Double)? {
        let session = s.session
        let from = from ?? rejoin(session.route.line, fix.at, passed: session.state?.m ?? 0, lead: session.lead)
        do {
            // The core cuts routes for links; the same cut gives the rest with its turns and limits.
            var rest = session.route
            if from > 0 {
                let code = try await core.share(ShareReq(route: session.route, profile: session.profile, fromM: from))
                rest = try await core.openShare(code).route
            }
            guard let start = rest.line.first else { return nil }
            let request = RouteReq(
                from: fix.at, to: start, profile: session.profile, taste: taste(session), time: guide.wall() / 1000,
                only: .direct, heading: fix.bearing, live: liveFor(s.traffic), avoid: store.settings.avoiding(session.profile)
            )
            guard let there = try await core.route(request, online: store.settings.onlineMap, country: s.session.to?.countryCode ?? "").routes.first else { return nil }
            return (spliced(there, rest), there.lenM)
        } catch {
            return nil
        }
    }

    /// A wrong turn on a long way with no region here: back to it a bit further on, not the whole of it anew.
    private func rejoined(_ s: GuideState, _ fix: Fix) async -> (Route, Double)? {
        let line = s.session.route.line
        guard s.view?.offRoute == true, let end = line.last,
              !regions.contains(where: { $0.covers(fix.at) && $0.covers(end) }),
              let to = wayBackOn(line, fix.at, passed: s.session.state?.m ?? 0, vias: openVias(s.session))
        else { return nil }
        // No lead: a way of one's own is shared whole.
        return await leadBack(s, fix, from: to).map { ($0.0, 0) }
    }

    /// Computes anew from the position and swaps the route if `still` holds then. `back` = lead back to the shared route.
    private func replace(_ fix: Fix, back: Bool = false, _ still: @escaping (GuideState) -> Bool) {
        guard let s = guide.state else { return }
        // On the route the old way holds until the new one is there. Leading back often has nothing to offer (no map): then the
        // arrow stays instead of a "calculating" that leads nowhere.
        guide.state?.rerouting = !back && s.view?.offRoute == true
        guide.state?.offer = nil
        replacing = true
        let asked = routeId
        rerouting = Task {
            var found: (Route, Double)? = nil
            if back {
                found = await leadBack(s, fix)
            } else if let near = await rejoined(s, fix) {
                found = near
            } else if let route = await other(s, fix) {
                found = (route, 0)
            }
            await RoadPlanner.shared.release()
            replacing = false
            // Ended meanwhile.
            if closed { return }
            guard var cur = guide.state else { return }
            guard let (route, lead) = found, routeId == asked, still(cur) else {
                guide.state?.rerouting = false
                return
            }
            let walked = head(cur.session.route, cur.session.state?.m ?? 0)
            var session = cur.session
            session.route = route
            session.state = carried(cur.session.state)
            session.done = joined(cur.session.done, walked)
            session.via = openVias(cur.session)
            session.lead = lead
            guard let view = try? core.navStart(route, profile: session.profile, state: session.state) else {
                restart()
                guide.state?.rerouting = false
                return
            }
            routeId += 1
            baselineS = ahead(cur.traffic, route.line, 0).delayS
            cur.session = session
            cur.view = view
            cur.rerouting = false
            cur.heading = view.bearing
            cur.cameras = []
            cur.alert = nil
            cur.offer = nil
            guide.state = cur
            store.save(session)
            if cur.voice && !warningsOnly { announcer.say(text(back ? "guide_to_shared" : "guide_new_route"), urgent: false) }
            announcer.buzz(.tick)
        }
    }

    func answer(_ take: Bool) {
        guard let s = guide.state, s.offer != nil else { return }
        if take, let fix = s.fix {
            replace(fix) { _ in true }
        } else {
            guide.state?.offer = nil
        }
    }

    /// Cameras at the current position. Returns the announcement when one is due.
    private func watch(_ s: GuideState) -> (String, Bool)? {
        guard s.session.profile == .car, let view = s.view else { return nil }
        let route = s.session.route
        if camerasFor != routeId {
            camerasFor = routeId
            alerts.reset()
            cameras = []
            let core = core, asked = routeId
            // The warnings start with the next fix after they are there.
            loadingCameras = Task {
                let found = (try? await core.cameras(CameraReq(route: Line(line: route.line)))) ?? []
                if asked == routeId { cameras = found }
            }
        }
        let on = store.settings.warnsAt(countryAt(regions, view.at))
        let fix = s.fix
        let kmh = (fix?.speed ?? 0) * 3.6
        var alert: CameraAlert? = nil
        if on, !s.aside, let fix {
            alert = alerts.next(cameraPoints(cameras), positionM: view.state.m, speedKmh: kmh,
                                limitKmh: limitAt(route, view.state.m).limitKmh, timeS: Double(fix.elapsedMs) / 1000)
        }
        guide.state?.cameras = on ? cameras : []
        guide.state?.alert = alert
        guard let alert, alert.playTone, alert.stage != .passed else { return nil }
        announcer.buzz(.alert)
        let near = alert.stage == .near
        if !near { announcer.prepare(cameraSentence(near: true, 0, 0, speeding: alert.speeding)) }
        return (cameraSentence(near: near, alert.distanceM, alert.camera.limitKmh, speeding: alert.speeding), near)
    }

    /// Every three minutes, paced by the position: a timer would stand still with the screen off.
    private func traffic() {
        guard let s = guide.state else { return }
        guard s.session.profile == .car, store.settings.liveTraffic, let live = guide.live else {
            if !s.traffic.isEmpty || s.offer != nil {
                guide.state?.traffic = []
                guide.state?.offer = nil
            }
            return
        }
        guard let view = s.view else { return }
        let now = guide.now()
        if s.aside || replacing || now - lastTraffic < TRAFFIC_MS { return }
        lastTraffic = now
        guard let box = boxAhead(s.session.route.line, view.state.m) else { return }
        live.motorways = roads(s.session.route, view.step)
        Task {
            await live.refresh(box)
            if !closed { await consider(live) }
        }
    }

    private func consider(_ live: any LiveFeed) async {
        guard var with = guide.state, let view = with.view, let fix = with.fix else { return }
        let events = live.events
        let s = with
        with.traffic = events
        guide.state = with
        let here = ahead(events, s.session.route.line, view.state.m)
        baselineS = min(baselineS, here.delayS)
        if s.offer != nil && !here.closed && here.delayS < 120 { guide.state?.offer = nil }
        // A round trip has no destination one could reach another way.
        if s.session.route.kind == .round || !worthAsking(here, baselineS: baselineS, knownClosed: knownClosed, leftS: view.leftS) { return }
        let asked = routeId
        guard let other = await fresh(with, fix),
              let saved = gain(here, leftS: view.leftS, ahead(events, other.line, 0), otherS: other.durS) else { return }
        guard !closed, let cur = guide.state, routeId == asked, !replacing, cur.view?.offRoute == false else { return }
        baselineS = here.delayS
        knownClosed.formUnion(here.closedIds)
        let offer = Offer(savedS: saved, closed: here.closed)
        guide.state?.offer = offer
        if cur.voice && (!warningsOnly || offer.closed) { announcer.say(offerSentence(offer), urgent: false) }
        announcer.buzz(.alert)
    }

    /// The "now" announcement of a turn is known ahead; the advance notice names a distance and is not.
    private func prepareTurn(_ step: Int) {
        guard let s = guide.state, s.voice, !warningsOnly else { return }
        if let line = spoken(NavEvent(e: "turn", step: step, stage: 2, distM: 0), s.session.route, s.session.profile, speed: s.fix?.speed) {
            announcer.prepare(line)
        }
    }

    private func announce(_ events: [NavEvent], _ warning: (String, Bool)? = nil) {
        guard let s = guide.state else { return }
        let list = ordered(events)
        // One pattern per position, else the second cuts off the first.
        let pattern = list.lazy.compactMap { e -> Buzz? in
            switch e.e {
            case "turn":
                guard let k = e.step, s.session.route.steps.indices.contains(k) else { return nil }
                return buzz(s.session.route.steps[k].turn)
            case "poi", "back_on_route": return .tick
            case "off_route", "weak_gps": return .alert
            case "arrived": return .arrive
            default: return nil
            }
        }.first
        if let pattern { announcer.buzz(pattern) }
        if !s.voice { return }
        // One sentence per position: the voice keeps only one waiting line.
        var said = list.filter { !warningsOnly || $0.warns }.compactMap { spoken($0, s.session.route, s.session.profile, speed: s.fix?.speed) }
        if let warning { said.append(warning.0) }
        if said.isEmpty { return }
        let urgent = warning?.1 == true || list.contains { ($0.e == "turn" && ($0.stage ?? 0) >= 2) || $0.e == "off_route" }
        announcer.say(said.joined(separator: " "), urgent: urgent)
    }
}
