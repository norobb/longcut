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
    /// Counts what was asked for: only the latest may still change the route.
    private var asking = 0
    /// The stops asked for while their route is being computed; whoever adds another meanwhile keeps them.
    private var wished: [LatLon]?
    /// Counts the routes of this guidance: an answer for an older one is dropped.
    private var routeId = 0
    /// Routes the core is still reading. Until it has them all, fixes wait, of which only the newest counts.
    private var opening = 0
    private var held: Fix?
    /// The route the loaded cameras belong to.
    private var camerasFor: Int?
    private var cameras: [Camera] = []
    private let alerts = CameraAlerts()
    private var lastTraffic = NEVER
    /// Not before this another plan on a long way with no region here, see `worthPlanning`.
    private var costlyAfter = NEVER
    private var lastCount = NEVER
    private var lastArrival = NEVER
    /// What was last known about the destination at arrival: nothing, closing soon, shut; and for which one.
    private var told = 0
    private var toldFor: Hit?
    /// Delay and closures that were already asked about.
    private var baselineS = 0
    private var knownClosed: Set<String> = []

    /// The work under way, so that tests can wait for it.
    private(set) var starting: Task<Void, Never>?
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
        core.navStop()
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
        guard opening == 0, var s = guide.state, let before = s.view, let last = s.fix else { return }
        if s.session.profile != .car || s.aside { return }
        guard let view = try? core.navFix(placeless(last, guide.now())) else { return }
        let moves = view.leftM < before.leftM
        let wasWeak = s.weakGps
        s.view = view.withJam(s.jamS, s.hereS)
        s.coasting = moves
        if moves { s.heading = view.bearing }
        s.weakGps = wasWeak || view.events.contains { $0.e == "weak_gps" }
        guide.state = s
        if view.step != before.step { prepareTurn(view.step) }
        announce(view.events.filter { $0.e != "weak_gps" || !wasWeak })
        count()
    }

    private func restart() {
        guard let s = guide.state?.session else { return }
        let core = core
        opening += 1
        starting = Task {
            // After the end the core would keep the route.
            if !closed { _ = try? await core.navStart(s.route, profile: s.profile, state: s.state) }
            opened()
        }
    }

    /// The core has read a route: on with the newest fix that came meanwhile.
    private func opened() {
        opening -= 1
        guard opening == 0, !closed, let fix = held else { return }
        held = nil
        onFix(fix)
    }

    func onFix(_ fix: Fix) {
        // The last known position can be hours old.
        if closed || guide.now() - fix.elapsedMs > 30_000 { return }
        lastFix = guide.now()
        if opening > 0 {
            held = fix
            return
        }
        guard let view = try? core.navFix(fix) else { return restart() }
        guard let old = guide.state else { return }
        signsMph = MPH.contains(countryAt(regions, view.at))
        let moving = fix.bearing.flatMap { (fix.speed ?? 0) > 0.7 ? $0 : nil }
        var next = old
        next.session.skippedM += jumped(old.session.profile, old.session.state, view.state, speed: fix.speed)
        next.session.state = view.state
        next.view = view.withJam(old.jamS, old.hereS)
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
        count()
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
        let core = core, regions = regions, online = store.settings.onlineMap
        Task {
            guard let hours = await hoursOf(core, to, regions, online: online, tomtom: KeyVault.tomtom.loadText() ?? ""), !closed, to == toldFor else { return }
            let at = Int(Date().timeIntervalSince1970 + view.leftS)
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

    private func fresh(_ s: GuideState, _ fix: Fix, _ kind: Kind? = nil, via: [LatLon]? = nil) async -> Route? {
        guard let to = s.session.route.line.last else { return nil }
        var stops = via ?? []
        if via == nil { stops = await offMain { openVias(s.session) } }
        let request = RouteReq(
            from: fix.at, to: to, profile: s.session.profile, taste: taste(s.session), time: guide.wall() / 1000,
            only: kind ?? s.session.route.kind, heading: fix.bearing, live: liveFor(s.traffic), via: stops,
            avoid: store.settings.avoiding(s.session.profile)
        )
        let answer = try? await core.route(request, online: store.settings.onlineMap, country: s.session.to?.countryCode ?? "")
        // The core leaves out a stop no way leads to: that is not the route asked for.
        return via != nil && answer?.skippedVia.isEmpty == false ? nil : answer?.routes.first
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
            // The old way up to where it is joined again may bend far off the straight line.
            let along = await offMain { cut(session.route.line, running(session.route.line), session.state?.m ?? 0, from) }
            guard let there = try await core.route(request, online: store.settings.onlineMap, country: s.session.to?.countryCode ?? "",
                                                   along: along).routes.first else { return nil }
            return (await offMain { [rest] in spliced(there, rest) }, there.lenM)
        } catch {
            return nil
        }
    }

    /// One downloaded region holds the way between both.
    private func local(_ a: LatLon, _ b: LatLon) -> Bool { regions.contains { $0.covers(a) && $0.covers(b) } }

    /// A wrong turn on a long way with no region here: back to it a bit further on, not the whole of it anew.
    private func rejoined(_ s: GuideState, _ fix: Fix) async -> (Route, Double)? {
        let line = s.session.route.line
        guard s.view?.offRoute == true, let end = line.last, !local(fix.at, end) else { return nil }
        let to = await offMain { wayBackOn(line, fix.at, passed: s.session.state?.m ?? 0, vias: openVias(s.session)) }
        guard let to else { return nil }
        // No lead: a way of one's own is shared whole.
        return await leadBack(s, fix, from: to).map { ($0.0, 0) }
    }

    /// Computes anew from the position and swaps the route if `still` holds then. `back` = lead back to the shared route.
    /// `via`: the stops asked for; without them those still ahead stay.
    private func replace(_ fix: Fix, back: Bool = false, via: [LatLon]? = nil, _ still: @escaping (GuideState) -> Bool) {
        guard let s = guide.state else { return }
        // On the route the old way holds until the new one is there. Leading back often has nothing to offer (no map): then the
        // arrow stays instead of a "calculating" that leads nowhere.
        guide.state?.rerouting = !back && s.view?.offRoute == true
        guide.state?.offer = nil
        guide.state?.failed = false
        replacing = true
        wished = via
        asking += 1
        let asked = routeId, turn = asking
        rerouting = Task {
            var found: (Route, Double)? = nil
            if back {
                found = await leadBack(s, fix)
            } else if let via {
                // Whoever asked for this very stop gets it, however long it takes: the old way still holds.
                found = await fresh(s, fix, via: via).map { ($0, 0) }
            } else if let near = await rejoined(s, fix) {
                found = near
            } else if let route = await other(s, fix) {
                found = (route, 0)
            }
            await RoadPlanner.shared.release()
            // Asked for something else meanwhile, or ended.
            if turn != asking || closed { return }
            guard let old = guide.state, let (route, lead) = found, routeId == asked, still(old) else {
                replacing = false
                wished = nil
                guide.state?.rerouting = false
                // Whoever asked for a stop would otherwise believe it is on the route.
                if via != nil { failed() }
                return
            }
            // The core changes to the new route before the display does: no fix in between.
            opening += 1
            defer { opened() }
            let (session, there) = await offMain { Self.next(old, route, lead: lead, via: via) }
            if closed { return }
            let view = try? await core.navStart(route, profile: session.profile, state: session.state)
            if closed { return }
            // Once more: the core goes back to the route that is shown.
            if turn != asking { return restart() }
            replacing = false
            wished = nil
            guard let view, var cur = guide.state else {
                restart()
                guide.state?.rerouting = false
                return
            }
            routeId += 1
            baselineS = there.delayS
            cur.session = session
            if cur.jamS != nil { cur.jamS = there.delayS }
            cur.hereS = there.hereS
            cur.view = view.withJam(cur.jamS, cur.hereS)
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

    /// The guidance `s` carried over to `route`, and the delay on it.
    nonisolated private static func next(_ s: GuideState, _ route: Route, lead: Double, via: [LatLon]?) -> (Session, Ahead) {
        var session = s.session
        session.route = route
        session.state = carried(s.session.state)
        session.done = joined(s.session.done, head(s.session.route, s.session.state?.m ?? 0))
        session.via = via ?? openVias(s.session)
        session.lead = lead
        return (session, ahead(s.traffic, route.line, 0))
    }

    /// Says so for a few seconds.
    private func failed() {
        guard let s = guide.state else { return }
        guide.state?.failed = true
        if s.voice && !warningsOnly { announcer.say(text("err_internal"), urgent: false) }
        Task {
            try? await Task.sleep(for: .seconds(6))
            if !closed { guide.state?.failed = false }
        }
    }

    /// Leads over `at` on the way; the stops still ahead stay.
    func stopAt(_ at: LatLon) {
        guard let s = guide.state, s.session.swappable, let fix = s.fix else { return }
        let via = withStop(s.session.route.line, wished ?? openVias(s.session), at, s.session.state?.m ?? 0)
        replace(fix, via: via) { _ in true }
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
        let allowed = allowedCameras(cameras, regions, view.at, store.settings.warnsAt)
        let fix = s.fix
        let kmh = (fix?.speed ?? 0) * 3.6
        var alert: CameraAlert? = nil
        if !allowed.isEmpty, !s.aside, let fix {
            alert = alerts.next(cameraPoints(allowed), positionM: view.state.m, speedKmh: kmh,
                                limitKmh: limitAt(route, view.state.m).limitKmh, timeS: Double(fix.elapsedMs) / 1000)
        }
        guide.state?.cameras = allowed
        guide.state?.alert = alert
        guard let alert, alert.playTone, alert.stage != .passed else { return nil }
        announcer.buzz(.alert)
        let near = alert.stage == .near
        if !near { announcer.prepare(cameraSentence(near: true, 0, 0, speeding: alert.speeding)) }
        return (cameraSentence(near: near, alert.distanceM, alert.camera.limitKmh, speeding: alert.speeding), near)
    }

    /// Between two checks one drives on: what has been passed must not stay in the time left.
    private func count() {
        guard let s = guide.state, let view = s.view, s.jamS != nil else { return }
        if guide.now() - lastCount < COUNT_MS { return }
        lastCount = guide.now()
        let (route, events, asked) = (s.session.route, s.traffic, routeId)
        Task {
            let here = await offMain { ahead(events, route.line, view.state.m) }
            guard !closed, routeId == asked, guide.state?.jamS != nil, let shown = guide.state?.view else { return }
            guide.state?.jamS = here.delayS
            guide.state?.hereS = here.hereS
            guide.state?.view = shown.withJam(here.delayS, here.hereS)
        }
    }

    /// Every three minutes, paced by the position: a timer would stand still with the screen off.
    private func traffic() {
        guard let s = guide.state else { return }
        guard s.session.profile == .car, store.settings.liveTraffic, let live = guide.live else {
            if s.jamS != nil || !s.traffic.isEmpty || s.offer != nil {
                guide.state?.traffic = []
                guide.state?.jamS = nil
                guide.state?.view = s.view?.withJam(nil)
                guide.state?.offer = nil
            }
            return
        }
        guard let view = s.view else { return }
        let now = guide.now()
        if s.aside || replacing || now - lastTraffic < TRAFFIC_MS { return }
        lastTraffic = now
        let route = s.session.route
        Task {
            let (box, motorways) = await offMain { (boxAhead(route.line, view.state.m), roads(route, view.step)) }
            guard let box, !closed else { return }
            live.motorways = motorways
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
        // Nothing came and nothing is known from before: that is not a free road.
        if events.isEmpty && live.failed { return }
        let asked = routeId
        let here = await offMain { ahead(events, s.session.route.line, view.state.m) }
        if closed || routeId != asked { return }
        baselineS = min(baselineS, here.delayS)
        guide.state?.jamS = here.delayS
        guide.state?.hereS = here.hereS
        // Read first: writing the view while reading it traps on an observed property.
        if let shown = guide.state?.view { guide.state?.view = shown.withJam(here.delayS, here.hereS) }
        // The old way's time left, with the traffic as just counted.
        let leftS = view.withJam(here.delayS, here.hereS).leftS
        if guide.state?.offer != nil && !here.closed && here.delayS < 120 { guide.state?.offer = nil }
        // A round trip has no destination one could reach another way, and a shared route is not swapped for one.
        guard s.session.swappable, let end = s.session.route.line.last else { return }
        let sudden = worthAsking(here, baselineS: baselineS, knownClosed: knownClosed, leftS: leftS)
        // Roads from the net for all of a long way are hundreds of megabytes: not every few minutes, also not after a failure.
        let costly = view.leftM >= LONG_M && !local(fix.at, end)
        let now = guide.now()
        if !worthPlanning(sudden: sudden, here, baselineS: baselineS, costly: costly, rested: now >= costlyAfter) { return }
        if costly { costlyAfter = now + COSTLY_REST_MS }
        let other = await fresh(with, fix)
        await RoadPlanner.shared.release()
        guard let other else { return }
        let there = await offMain { ahead(events, other.line, 0) }
        guard let saved = gain(here, leftS: leftS, there, otherS: other.durS) else {
            // Turned down on its merits: there is no need to ask about the same again. An offer is marked where it is made.
            if costly && routeId == asked {
                baselineS = here.delayS
                knownClosed.formUnion(here.closedIds)
            }
            return
        }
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
