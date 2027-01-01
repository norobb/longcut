// The twin of nav/Guide.kt: what the running guidance shows, its start, its end and the way back into it.
import Foundation
import Observation

/// What the running guidance shows. `view` is nil until the first position.
struct GuideState: Equatable {
    var session: Session
    var view: NavView? = nil
    var voice = true
    /// A new route is being computed.
    var rerouting = false
    var weakGps = false
    /// No GPS, but the core goes on with the last speed (car, tunnel): turns still count.
    var coasting = false
    /// The last position, unsmoothed: beside the route it counts, not the point on the line.
    var fix: Fix? = nil
    /// The last one exact enough to say where the car stands, see `sure(_:_:)`.
    var sure: Fix? = nil
    /// Where one looks, for the camera and the way-back arrow, in degrees.
    var heading = 0.0
    /// Only in the car and with live data on.
    var traffic: [LiveEvent] = []
    /// Seconds of traffic ahead as last counted; `nil` without live data.
    var jamS: Int? = nil
    /// Part of `jamS` that is the jam one is in or just before.
    var hereS = 0
    /// Cameras along the route; empty where the warning is off.
    var cameras: [Camera] = []
    var alert: CameraAlert? = nil
    var offer: Offer? = nil
    /// The destination shuts before one gets there, or soon after.
    var closing: String? = nil
    /// For a few seconds: no way over the stop just asked for.
    var failed = false

    /// A shared route that has not been reached yet: guidance only shows the way to its start.
    var approaching: Bool {
        guard let view else { return false }
        return session.shared && session.done == nil && view.state.saidStage == 0 && !view.state.arrived
    }

    /// Straight-line metres from the last position to the start of the route.
    var toStart: Double {
        guard let fix, let first = session.route.line.first else { return 0 }
        return meters(fix.at, first)
    }

    /// Not on the route: the position is the measured one, not a point on the line.
    var aside: Bool { approaching || view?.offRoute == true }

    /// The next turn.
    var step: Step? {
        let i = view?.step ?? 0
        return session.route.steps.indices.contains(i) ? session.route.steps[i] : nil
    }

    /// The speed limit here; only cars have them.
    var limit: Speed? { view.flatMap { limitAt(session.route, $0.state.m) } }
    var kmh: Int { Int(((fix?.speed ?? 0) * 3.6).rounded()) }
    /// Faster than the sign says, as the speed plate of ui/guide shows it.
    var speeding: Bool { limit.limitKmh > 0 && kmh > limit.limitKmh + 1 }
}

/// A suggestion for another way; it is only taken on approval.
struct Offer: Equatable {
    var savedS: Int
    var closed: Bool
}

/// What guidance says and shakes, see Announcer.swift.
@MainActor protocol Announcing: AnyObject {
    func say(_ text: String, urgent: Bool)
    /// Computes the next line ahead, so that the natural voice is ready in time.
    func prepare(_ text: String)
    /// Says it right away, but waits for the natural voice where there is one.
    func tryOut(_ text: String)
    /// Muting works at once.
    func hush()
    func buzz(_ b: Buzz)
}

/// What guidance needs of the phone, see GuideHost.swift.
@MainActor protocol GuidePlatform: AnyObject {
    /// The precise position is allowed.
    var canLocate: Bool { get }
    var announcer: any Announcing { get }
    /// Positions go to `fix`, and `tick` comes every second, also with the screen off.
    func begin(_ profile: Profile, fix: @escaping @MainActor (Fix) -> Void, tick: @escaping @MainActor () -> Void)
    func end()
}

@MainActor @Observable
final class Guide {
    var state: GuideState? {
        didSet { onState?(state) }
    }
    /// Hears every change, for the Live Activity.
    @ObservationIgnored var onState: ((GuideState?) -> Void)?
    /// The way just ended, until arrival and feedback are closed. Already saved in the store.
    var finished: Walk?
    /// Start of the guidance ended while it was not running: whoever still holds its session does not go on with it.
    @ObservationIgnored private var ended: Int?
    @ObservationIgnored private(set) var service: GuideService?
    @ObservationIgnored let core: Core
    @ObservationIgnored let store: Store
    @ObservationIgnored let platform: any GuidePlatform
    /// Traffic and closures; stage 7.
    @ObservationIgnored let live: (any LiveFeed)?
    /// Monotonic milliseconds, the clock of `Fix.elapsedMs`.
    @ObservationIgnored let now: () -> Int
    /// Unix milliseconds.
    @ObservationIgnored let wall: () -> Int

    init(core: Core, store: Store, platform: any GuidePlatform, live: (any LiveFeed)? = nil,
         now: @escaping () -> Int = uptimeMs, wall: @escaping () -> Int = unixMs) {
        self.core = core
        self.store = store
        self.platform = platform
        self.live = live
        self.now = now
        self.wall = wall
    }

    /// Only from the foreground, iOS grants background positions no other way.
    func start(_ session: Session) {
        if !platform.canLocate { return }
        service?.close()
        finished = nil
        state = GuideState(session: session, voice: store.settings.voice)
        store.save(session)
        service = GuideService(self)
        service?.run()
    }

    /// When the app comes up: go on with an interrupted guidance or close a stale one.
    func resume(_ session: Session) {
        if state != nil || session.started == ended { return }
        // Arrived but still there: the look back could not be saved last time.
        let arrived = session.state?.arrived == true
        if !arrived && !expired(session, wall()) { return start(session) }
        _ = record(session, arrived: arrived, end: lastActive(session))
    }

    func stop() { end(arrived: false) }

    /// The car lets go of the phone. Near the destination that is the arrival, elsewhere guidance goes on on the phone.
    func carGone() {
        if let state, parkedAt(state, now()) { end(arrived: true) }
    }

    /// Ends a guidance that was interrupted and is not running: "end" on a Live Activity left behind.
    func endInterrupted() async {
        guard let s = await store.session() else { return }
        ended = s.started
        if let state {
            // It went on while its session was being read: it ends all the same, a new one does not.
            if state.session.started == s.started { stop() }
            return
        }
        finished = record(s, arrived: s.state?.arrived == true, end: lastActive(s))
    }

    /// The answer to `GuideState.offer`.
    func answer(_ take: Bool) { service?.answer(take) }

    /// Another stop on the way, see `GuideService.stopAt`.
    func stopAt(_ at: LatLon) { service?.stopAt(at) }

    /// The mute button; kept for the next time.
    func voice(_ on: Bool) {
        state?.voice = on
        if !on { platform.announcer.hush() }
        var s = store.settings
        s.voice = on
        store.save(s)
    }

    /// All, warnings only or off.
    func voiceMode(_ mode: VoiceMode) {
        store.save(store.settings.withVoice(mode))
        state?.voice = mode != .off
        if mode != .all { platform.announcer.hush() }
    }

    func end(arrived: Bool) {
        guard let s = state else { return }
        if let walk = record(s.session, arrived: arrived, end: wall()) { finished = walk }
        state = nil
        service?.close()
        service = nil
    }

    private func record(_ s: Session, arrived: Bool, end: Int) -> Walk? {
        var walk: Walk? = nil
        if s.walkedM > 100 {
            walk = Walk(id: s.started, end: end, profile: s.profile, to: s.to?.name ?? "", route: joined(s.done, s.route),
                        walkedM: s.walkedM, arrived: arrived, passedM: passed(s), shared: s.shared)
        }
        if let walk { store.finish(walk) } else { store.save(nil as Session?) }
        return walk
    }
}

private let launched = ContinuousClock.now
func uptimeMs() -> Int { Int(launched.duration(to: .now) / .milliseconds(1)) }
func unixMs() -> Int { Int(Date().timeIntervalSince1970 * 1000) }
