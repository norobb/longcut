import MapLibre
import SwiftUI

enum MapMove: Equatable {
    case center(LatLon, zoom: Double)
    case fit([LatLon])
}

/// What the controls cover of the map, inside the safe area.
struct MapInset: Equatable {
    var left: CGFloat = 0
    var top: CGFloat = 0
    var bottom: CGFloat = 0
}

/// What the camera needs while guided; nil = not under way.
struct Follow: Equatable {
    let at: LatLon
    let heading: Double
    let speed: Double?
    /// The way to the next turn worth looking at.
    let turnM: Double?
    let step: Int
    let travel: Travel
    let tilted: Bool
    let headingUp: Bool
    let autoZoom: Bool
}

/// What the map tells the things drawn over it.
@MainActor @Observable
final class MapState {
    var bearing = 0.0
    var tilted = false
    /// A piece of a region is in sight.
    var local = false
    /// Tiles from the net are shown.
    var online = false
    /// Whose aerial pictures are to be seen.
    var imagery: [String] = []
    /// North up and flat again; where the map looks stays.
    @ObservationIgnored var north: () -> Void = {}
}

/// Below this one has pulled out as far as it goes.
private let minZoom = 1.5
/// Caps what stays on the phone of the tiles from the net.
private let cacheBytes = 100 * 1024 * 1024
/// A chosen line of more points does not draw itself in: each step would take longer than it is shown.
private let revealPoints = 5000
/// Only handed over from where it was read to the map.
private struct Read: @unchecked Sendable { let shape: MLNShape? }

/// A new `id` moves the camera, else the user keeps it.
struct CameraRequest: Equatable {
    let id: Int
    let camera: MapMove
}

struct MapView: UIViewRepresentable {
    let state: MapState
    let regions: [MapFiles]
    let routes: [MapRoute]
    let marks: [Mark]
    /// The building being chosen.
    let outline: [LatLon]
    /// Places whose mark can be tapped, and what a tap on one does, by its index.
    let places: [LatLon]
    let onPlace: (Int) -> Void
    /// Set while a place is chosen on the map: every tap then picks.
    let onPick: ((Picked) -> Void)?
    let onLongPress: (LatLon) -> Void
    /// The map has come to rest, with its middle.
    let onIdle: (LatLon) -> Void
    /// The chosen route draws itself in when it is new.
    let reveal: Bool
    let camera: CameraRequest?
    let follow: Follow?
    /// The camera goes along; a move by hand ends it.
    let following: Bool
    let me: Me?
    /// What a driver is drawn as, where `me.vehicle` asks for it.
    let vehicle: Vehicle
    let vehicleColour: VehicleColour
    /// Aerial images below roads and names; they come from the net.
    let satellite: Bool
    /// Tiles from the net where no region lies. Off: the map fetches nothing.
    let onlineMap: Bool
    var traffic: [Traffic] = []
    var cameras: [SpeedCamera] = []
    let onMoved: () -> Void
    /// Pulled further at the limit: behind the map space begins.
    let onSpace: () -> Void
    let inset: MapInset
    @Environment(\.colorScheme) var scheme

    func makeCoordinator() -> Coordinator { Coordinator() }

    private var key: StyleKey {
        StyleKey(dark: scheme == .dark, regions: regions, satellite: satellite, online: onlineMap)
    }

    func makeUIView(context: Context) -> SignMapView {
        let coordinator = context.coordinator
        coordinator.state = state
        // Before the style, so that the first tile from the net already falls into the capped cache.
        coordinator.prepare(key)
        // A style from the start: without one MapLibre fetches its demo style from the network.
        let map = SignMapView(frame: .zero, styleJSON: coordinator.json(key))
        map.delegate = context.coordinator
        map.logoView.isHidden = true
        // MapNotes names the sources, and the compass is ours.
        map.attributionButton.isHidden = true
        map.compassView.compassVisibility = .hidden
        // Every move passes its own padding, safe area included.
        map.automaticallyAdjustsContentInset = false
        map.minimumZoomLevel = minZoom
        map.setCenter(CLLocationCoordinate2D(latitude: 30, longitude: 0), zoomLevel: minZoom, animated: false)
        map.accessibilityLabel = text("map_label")
        state.north = { [weak coordinator, weak map] in
            if let coordinator, let map { coordinator.north(map) }
        }
        let tap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tapped(_:)))
        // Only once the map's own taps have passed, so that a double tap still zooms.
        for other in map.gestureRecognizers ?? [] where other is UITapGestureRecognizer { tap.require(toFail: other) }
        map.addGestureRecognizer(tap)
        map.addGestureRecognizer(UILongPressGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.pressed(_:))))
        let pinch = UIPinchGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.pinched(_:)))
        pinch.delegate = context.coordinator
        pinch.cancelsTouchesInView = false
        map.addGestureRecognizer(pinch)
        return map
    }

    func updateUIView(_ map: SignMapView, context: Context) {
        let coordinator = context.coordinator
        coordinator.state = state
        coordinator.onMoved = onMoved
        coordinator.onSpace = onSpace
        if coordinator.style != key {
            coordinator.prepare(key)
            map.styleJSON = coordinator.json(key)
        }
        if coordinator.marks != marks {
            coordinator.marks = marks
            coordinator.drawMarks(map)
        }
        coordinator.places = places
        coordinator.onPlace = onPlace
        coordinator.onPick = onPick
        coordinator.onLongPress = onLongPress
        coordinator.onIdle = onIdle
        if coordinator.outline != outline {
            coordinator.outline = outline
            coordinator.drawOutline(map)
        }
        if coordinator.traffic != traffic {
            coordinator.traffic = traffic
            coordinator.drawTraffic(map)
        }
        if coordinator.cameras != cameras {
            coordinator.cameras = cameras
            coordinator.drawCameras(map)
        }
        if coordinator.vehicle != vehicle || coordinator.colour != vehicleColour {
            coordinator.vehicle = vehicle
            coordinator.colour = vehicleColour
            coordinator.drawVehicle(map)
        }
        coordinator.show(routes, reveal: reveal, on: map)
        coordinator.show(me, on: map)

        coordinator.guide(follow != nil, on: map)
        // While guided, what was found on the way is looked at as a whole until the camera follows again.
        let whole = if case .fit = camera?.camera { !following } else { false }
        if let follow, !whole {
            map.refit = nil
            // Only once the controls are measured, else the position lands in the wrong place.
            if following && (inset.bottom > 0 || inset.left > 0) {
                map.whenSized { coordinator.follow(follow, inset: inset, on: map) }
            } else {
                coordinator.followed = nil
            }
        } else if let camera {
            coordinator.followed = nil
            // A route is fitted again when the panel has grown around it, but not under the hand of whoever looks elsewhere.
            let refit = if case .fit = camera.camera { inset != coordinator.inset && !coordinator.byHand } else { false }
            if camera.id != coordinator.moved || refit {
                coordinator.moved = camera.id
                coordinator.byHand = false
                coordinator.inset = inset
                if case .fit = camera.camera {
                    map.refit = { apply(camera.camera, to: $0) }
                } else {
                    map.refit = nil
                    map.whenSized { apply(camera.camera, to: map) }
                }
            }
        } else {
            map.refit = nil
        }
    }

    private func apply(_ camera: MapMove, to map: MLNMapView) {
        switch camera {
        case .center(let at, let zoom):
            move(map, to: CLLocationCoordinate2D(latitude: at[0], longitude: at[1]), zoom: zoom, pitch: map.camera.pitch,
                 heading: map.direction, padding: margins(map, inset))
        case .fit(let points):
            // The destination flag stands on its point: it needs its own height above the way.
            var above = map.safeAreaInsets.top + inset.top + 56
            var below = map.safeAreaInsets.bottom + inset.bottom + 28
            // With large text the controls can cover nearly everything: keep a strip to fit into.
            let most = map.bounds.height * 0.8
            if above + below > most {
                let k = most / (above + below)
                above *= k
                below *= k
            }
            let left = min(map.safeAreaInsets.left + inset.left + 32, map.bounds.width * 0.65)
            let padding = UIEdgeInsets(top: above, left: left, bottom: below, right: map.safeAreaInsets.right + 32)
            showAll(points, padding: padding, on: map)
        }
    }

    struct StyleKey: Equatable {
        let dark: Bool
        let regions: [MapFiles]
        let satellite: Bool
        let online: Bool
    }

    @MainActor final class Coordinator: NSObject, @preconcurrency MLNMapViewDelegate, UIGestureRecognizerDelegate {
        var style: StyleKey?
        var state: MapState?
        var onMoved: () -> Void = {}
        var onSpace: () -> Void = {}
        var traffic: [Traffic] = []
        var cameras: [SpeedCamera] = []
        var vehicle = Vehicle.arrow
        var colour = VehicleColour.blue
        /// The regions' rectangles.
        private var boxes: [[Double]] = []
        private var guiding = false
        private var netShown = false
        private var solidShown = false
        private var logic = FollowLogic()
        /// What the camera last followed.
        var followed: (follow: Follow, inset: MapInset)?
        /// How far out one has pulled at the limit, as a factor.
        private var out: CGFloat = 1
        private var me: Me?
        private var shownMe: Me?
        /// The angle the picture of the vehicle was last drawn from.
        private var seen: Int?
        private var from: Me?
        private var since: CFTimeInterval = 0
        private var link: CADisplayLink?
        var routes: [MapRoute] = []
        var marks: [Mark] = []
        var outline: [LatLon] = []
        var places: [LatLon] = []
        var onPlace: (Int) -> Void = { _ in }
        var onPick: ((Picked) -> Void)?
        var onLongPress: (LatLon) -> Void = { _ in }
        var onIdle: (LatLon) -> Void = { _ in }
        var moved = -1
        /// Moved by hand since the last request.
        var byHand = false
        var inset = MapInset()
        var following = false
        /// The line that has drawn itself in, or is doing so, and how far it got.
        private var line: [LatLon] = []
        private var upTo = Double.greatestFiniteMagnitude
        private var drawing: Task<Void, Never>?
        /// What is still to be written, by source, and the sources being written.
        private var waiting: [String: @Sendable () -> Data] = [:]
        private var writing: Set<String> = []

        func show(_ new: [MapRoute], reveal: Bool, on map: MLNMapView) {
            if new == routes { return }
            // Endpoints may have changed while search covered the map.
            if routes.isEmpty && !new.isEmpty { drawMarks(map) }
            routes = new
            let chosen = new.first { $0.selected }?.route.line ?? []
            if !reveal || chosen != line {
                drawing?.cancel()
                drawing = nil
                upTo = .greatestFiniteMagnitude
            }
            if reveal, chosen != line, (2...revealPoints).contains(chosen.count), !UIAccessibility.isReduceMotionEnabled {
                let length = running(chosen).last ?? 0
                upTo = 0
                drawing = Task { [weak self, weak map] in
                    // The camera fits immediately. Start drawing with the first result.
                    let frames = 8
                    for step in 1...frames {
                        if Task.isCancelled { return }
                        guard let self, let map else { return }
                        let rest = 1 - Double(step) / Double(frames)
                        self.upTo = step == frames ? .greatestFiniteMagnitude : length * (1 - rest * rest * rest)
                        self.draw(map)
                        try? await Task.sleep(for: .milliseconds(30))
                    }
                }
            }
            line = reveal ? chosen : []
            draw(map)
        }

        func prepare(_ key: StyleKey) {
            if key.online { MLNOfflineStorage.shared.setMaximumAmbientCacheSize(UInt(cacheBytes)) { _ in } }
            style = key
            boxes = key.regions.compactMap { tileBounds($0.map) }
        }

        func json(_ key: StyleKey) -> String {
            MapStyle.json(dark: key.dark, regions: key.regions, online: key.online, boxes: boxes, satellite: key.satellite)
        }

        /// The building solids stand only while guided on a tilted map.
        func guide(_ on: Bool, on map: MLNMapView) {
            if on == guiding { return }
            guiding = on
            if !on {
                logic = FollowLogic()
                followed = nil
                move(map, to: map.centerCoordinate, zoom: map.zoomLevel, pitch: 0, heading: 0, padding: .zero)
            }
            solid(map)
        }

        /// The position sits low, to see far ahead; north up it stays in the middle.
        func follow(_ f: Follow, inset: MapInset, fixedZoom: Double? = nil, on map: MLNMapView) {
            if let followed, followed.follow == f, followed.inset == inset { return }
            followed = (f, inset)
            var around = margins(map, inset)
            if f.headingUp { around.top += max(0, map.bounds.height - around.top - around.bottom) * 0.4 }
            let ahead = max(0, (map.bounds.height - around.top - around.bottom) / 2)
            let shot = logic.next(travel: f.travel, speed: f.speed, heading: f.heading, turnM: f.turnM, step: f.step,
                                  aheadPt: Double(ahead), lat: f.at[0], tilted: f.tilted, headingUp: f.headingUp, autoZoom: f.autoZoom)
            // Reduced motion: the camera jumps instead of swinging.
            move(map, to: CLLocationCoordinate2D(latitude: f.at[0], longitude: f.at[1]), zoom: fixedZoom ?? (shot.zooms ? shot.zoom : map.zoomLevel),
                 pitch: CGFloat(shot.tilt), heading: shot.bearing, padding: around,
                 seconds: UIAccessibility.isReduceMotionEnabled ? 0 : 0.9)
        }

        func north(_ map: MLNMapView) {
            move(map, to: map.centerCoordinate, zoom: map.zoomLevel, pitch: 0, heading: 0, padding: .zero,
                 seconds: UIAccessibility.isReduceMotionEnabled ? 0 : 0.3)
        }

        /// Draws the vehicle anew when the angle it is looked at from changes, in steps of three degrees.
        private func turnVehicle(_ map: MLNMapView) {
            let relative = ((shownMe?.bearing ?? map.direction) - map.direction + 720).truncatingRemainder(dividingBy: 360)
            let yaw = Int((relative / 3).rounded()) % 120
            let tilt = Int((Double(map.camera.pitch) / 3).rounded())
            let view = tilt * 120 + yaw
            if view == seen { return }
            guard let loaded = map.style else { return }
            seen = view
            loaded.setImage(vehicleImage(vehicle, colour, dark: style?.dark ?? false, yaw: Double(yaw * 3), tilt: Double(tilt * 3)),
                            forName: vehicleImageName)
        }

        /// The mark glides from fix to fix; frames are only drawn while it does.
        func show(_ new: Me?, on map: MLNMapView) {
            if new == me { return }
            me = new
            link?.invalidate()
            link = nil
            if let old = shownMe, let new, new.bearing != nil, !UIAccessibility.isReduceMotionEnabled,
               (1.0..<200).contains(meters(old.at, new.at)) {
                from = old
                since = CACurrentMediaTime()
                mapView = map
                let next = CADisplayLink(target: self, selector: #selector(frame(_:)))
                next.preferredFramesPerSecond = 30
                next.add(to: .main, forMode: .common)
                link = next
            } else {
                shownMe = new
                turnVehicle(map)
                set(meJson(new), meSource, map)
            }
        }

        private weak var mapView: MLNMapView?

        @objc private func frame(_ sender: CADisplayLink) {
            guard let from, let me, let mapView else {
                sender.invalidate()
                return
            }
            // As long as the camera takes.
            let t = min(1, (CACurrentMediaTime() - since) / 0.9)
            shownMe = from.toward(me, t)
            turnVehicle(mapView)
            set(meJson(shownMe), meSource, mapView)
            if t >= 1 {
                sender.invalidate()
                link = nil
            }
        }

        private func show(_ on: Bool, _ map: MLNMapView, where which: (String) -> Bool) {
            for layer in map.style?.layers ?? [] where which(layer.identifier) { layer.isVisible = on }
        }

        private func solid(_ map: MLNMapView) {
            let on = guiding && map.camera.pitch >= 20
            if on == solidShown { return }
            solidShown = on
            let net = netShown
            show(on, map) { $0.hasPrefix(solidLayer) && (net || !$0.hasSuffix(onlineEnding)) }
        }

        /// Shows net tiles and credits by what is in sight.
        private func look(_ map: MLNMapView) {
            guard let style else { return }
            let b = map.visibleCoordinateBounds
            let view = [b.sw.latitude, b.sw.longitude, b.ne.latitude, b.ne.longitude]
            let local = touches(view, boxes)
            let imagery = style.satellite ? imageryCredits(view, map.zoomLevel) : []
            let wanted = style.online && needsOnline(view, boxes)
            tell { state in
                if state.local != local { state.local = local }
                if state.imagery != imagery { state.imagery = imagery }
                if state.online != wanted { state.online = wanted }
            }
            if wanted == netShown { return }
            netShown = wanted
            show(wanted, map) { $0.hasSuffix(onlineEnding) && !$0.hasPrefix(solidLayer) }
            if solidShown { show(wanted, map) { $0 == solidLayer + onlineEnding } }
        }

        /// Later, because moves also happen while SwiftUI updates the view.
        private func tell(_ change: @escaping @MainActor (MapState) -> Void) {
            let state = state
            Task { @MainActor in
                if let state { change(state) }
            }
        }

        private func turned(_ map: MLNMapView) {
            let direction = map.direction
            let bearing = direction < 0.5 || direction > 359.5 ? 0 : direction
            let tilted = map.camera.pitch > 0.5
            tell { state in
                if state.bearing != bearing { state.bearing = bearing }
                if state.tilted != tilted { state.tilted = tilted }
            }
            solid(map)
        }

        @objc func pinched(_ gesture: UIPinchGestureRecognizer) {
            guard let map = gesture.view as? MLNMapView else { return }
            if gesture.state == .began { out = 1 }
            let factor = gesture.scale
            gesture.scale = 1
            if gesture.state != .changed || map.zoomLevel > minZoom + 0.05 { return }
            out = min(1, out * factor)
            if out < 0.7 {
                out = 1
                onSpace()
            }
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

        private func set(_ data: Data, _ id: String, _ map: MLNMapView) {
            guard let source = map.style?.source(withIdentifier: id) as? MLNShapeSource else { return }
            source.shape = try? MLNShape(data: data, encoding: String.Encoding.utf8.rawValue)
        }

        /// The same away from the main thread, for what can be long. Of several that wait only the newest is written.
        private func write(_ id: String, _ map: MLNMapView, _ json: @escaping @Sendable () -> Data) {
            waiting[id] = json
            if !writing.insert(id).inserted { return }
            Task { [weak self, weak map] in
                while let next = self?.waiting.removeValue(forKey: id) {
                    let read = await offMain { Read(shape: try? MLNShape(data: next(), encoding: String.Encoding.utf8.rawValue)) }
                    // Another style than when it was asked for: that one has everything drawn anew right after.
                    (map?.style?.source(withIdentifier: id) as? MLNShapeSource)?.shape = read.shape
                }
                self?.writing.remove(id)
            }
        }

        func draw(_ map: MLNMapView) {
            var shown = routes
            for i in shown.indices where shown[i].selected { shown[i].to = min(shown[i].to, upTo) }
            write(routeSource, map) { [shown] in routesJson(shown) }
        }

        func drawMarks(_ map: MLNMapView) { set(marksJson(marks), placeSource, map) }
        func drawOutline(_ map: MLNMapView) { set(polygonJson(outline), pickSource, map) }
        func drawTraffic(_ map: MLNMapView) { write(trafficSource, map) { [traffic] in trafficJson(traffic) } }
        func drawCameras(_ map: MLNMapView) { write(cameraSource, map) { [cameras] in camerasJson(cameras) } }
        func drawVehicle(_ map: MLNMapView) {
            seen = nil
            turnVehicle(map)
        }

        @objc func tapped(_ gesture: UITapGestureRecognizer) {
            guard let map = gesture.view as? MLNMapView else { return }
            let point = gesture.location(in: map)
            if let onPick {
                let at = map.convert(point, toCoordinateFrom: map)
                if let ring = building(map, point, [at.latitude, at.longitude]) {
                    onPick(Picked(at: centroid(ring), ring: ring))
                } else {
                    // No building hit: the tapped point counts.
                    onPick(Picked(at: [at.latitude, at.longitude]))
                }
                return
            }
            // The mark nearest to the finger, at most 32 points away.
            let near = places.enumerated().map { i, p -> (Int, CGFloat) in
                let on = map.convert(CLLocationCoordinate2D(latitude: p[0], longitude: p[1]), toPointTo: map)
                return (i, hypot(on.x - point.x, on.y - point.y))
            }
            if let hit = near.filter({ $0.1 <= 32 }).min(by: { $0.1 < $1.1 }) { onPlace(hit.0) }
        }

        @objc func pressed(_ gesture: UILongPressGestureRecognizer) {
            guard gesture.state == .began, let map = gesture.view as? MLNMapView else { return }
            let at = map.convert(gesture.location(in: map), toCoordinateFrom: map)
            onLongPress([at.latitude, at.longitude])
        }

        /// Outline of the building under the finger, from the drawn tiles.
        private func building(_ map: MLNMapView, _ point: CGPoint, _ here: LatLon) -> [LatLon]? {
            let layers = Set((map.style?.layers ?? []).map(\.identifier).filter { $0.hasPrefix("building@") })
            if layers.isEmpty { return nil }
            var polygons: [MLNPolygon] = []
            for feature in map.visibleFeatures(at: point, styleLayerIdentifiers: layers) {
                if let one = feature as? MLNPolygonFeature { polygons.append(one) }
                if let many = feature as? MLNMultiPolygonFeature { polygons += many.polygons }
            }
            let rings = polygons.map { p in
                (0..<Int(p.pointCount)).map { i -> LatLon in [p.coordinates[i].latitude, p.coordinates[i].longitude] }
            }
            return rings.first { inside($0, here) }
        }

        func mapView(_ mapView: MLNMapView, regionWillChangeWith reason: MLNCameraChangeReason, animated: Bool) {
            let hand: MLNCameraChangeReason = [.gesturePan, .gesturePinch, .gestureRotate, .gestureZoomIn, .gestureZoomOut,
                                               .gestureOneFingerZoom, .gestureTilt]
            if !reason.isDisjoint(with: hand) {
                followed = nil
                byHand = true
                onMoved()
            }
        }

        func mapView(_ mapView: MLNMapView, regionIsChangingWith reason: MLNCameraChangeReason) {
            turned(mapView)
            turnVehicle(mapView)
        }

        func mapView(_ mapView: MLNMapView, regionDidChangeWith reason: MLNCameraChangeReason, animated: Bool) {
            turned(mapView)
            turnVehicle(mapView)
            look(mapView)
            onIdle([mapView.centerCoordinate.latitude, mapView.centerCoordinate.longitude])
        }

        /// Images once per style; a new style also starts with its net and solid layers hidden.
        func mapView(_ mapView: MLNMapView, didFinishLoading style: MLNStyle) {
            for (name, image) in mapImages(dark: self.style?.dark ?? false) { style.setImage(image, forName: name) }
            drawVehicle(mapView)
            draw(mapView)
            drawMarks(mapView)
            drawOutline(mapView)
            drawTraffic(mapView)
            drawCameras(mapView)
            set(meJson(shownMe), meSource, mapView)
            netShown = false
            solidShown = false
            solid(mapView)
            look(mapView)
        }
    }
}

/// The margins of a camera move: the safe area and what the controls cover, with a strip left to look at.
@MainActor private func margins(_ map: MLNMapView, _ inset: MapInset) -> UIEdgeInsets {
    let safe = map.safeAreaInsets
    var top = safe.top + inset.top, bottom = safe.bottom + inset.bottom
    let most = map.bounds.height * 0.8
    if top + bottom > most, top + bottom > 0 {
        let k = most / (top + bottom)
        top *= k
        bottom *= k
    }
    return UIEdgeInsets(top: top, left: min(safe.left + inset.left, map.bounds.width * 0.6), bottom: bottom, right: safe.right)
}

/// All of `points` in what `padding` leaves of the map, north up.
@MainActor func showAll(_ points: [LatLon], padding: UIEdgeInsets, on map: MLNMapView) {
    guard let fit = routeCamera(points, bounds: map.bounds, visible: map.bounds.inset(by: padding)) else { return }
    move(map, to: CLLocationCoordinate2D(latitude: fit.center[0], longitude: fit.center[1]),
         zoom: fit.zoom, pitch: 0, heading: 0, padding: .zero)
}

/// A camera by zoom level, as on Android; MapLibre iOS thinks in altitude.
@MainActor private func move(_ map: MLNMapView, to: CLLocationCoordinate2D, zoom: Double, pitch: CGFloat, heading: CLLocationDirection,
                  padding: UIEdgeInsets, seconds: TimeInterval = 0) {
    let altitude = MLNAltitudeForZoomLevel(zoom, pitch, to.latitude, map.bounds.size)
    let camera = MLNMapCamera(lookingAtCenter: to, altitude: altitude, pitch: pitch, heading: heading)
    map.setCamera(camera, withDuration: seconds, animationTimingFunction: CAMediaTimingFunction(name: .linear),
                  edgePadding: padding, completionHandler: nil)
}

/// The pictures of the marks: the destination as a small fingerpost and a diamond per kind of place.
func mapImages(dark: Bool) -> [(String, UIImage)] {
    let ink = UIColor(hex: Sign.ink.hex(dark)), sheet = UIColor(hex: Sign.sheet.hex(dark))
    let blaze = UIColor(hex: Sign.blaze.hex(dark)), onBlaze = UIColor(hex: Sign.onBlaze.hex(dark))
    func polygon(_ points: [(CGFloat, CGFloat)]) -> UIBezierPath {
        let path = UIBezierPath()
        for (i, p) in points.enumerated() {
            if i == 0 { path.move(to: CGPoint(x: p.0, y: p.1)) } else { path.addLine(to: CGPoint(x: p.0, y: p.1)) }
        }
        path.close()
        path.lineJoinStyle = .round
        return path
    }
    func paint(_ path: UIBezierPath, fill: UIColor, stroke: UIColor, width: CGFloat) {
        fill.setFill()
        path.fill()
        stroke.setStroke()
        path.lineWidth = width
        path.stroke()
    }
    let rowan = UIColor(hex: Sign.rowan.hex(dark)), water = UIColor(hex: Sign.water.hex(dark))
    func picture(_ w: CGFloat, _ h: CGFloat, _ draw: (CGContext) -> Void) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: w, height: h)).image { draw($0.cgContext) }
    }
    func rounded(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ r: CGFloat) -> UIBezierPath {
        UIBezierPath(roundedRect: CGRect(x: x, y: y, width: w, height: h), cornerRadius: r)
    }
    func square(_ face: UIColor, _ edge: UIColor, _ cg: CGContext) {
        let path = rounded(4, 4, 24, 24, 5)
        shadowed(cg, blur: 1, alpha: 0.25) {
            face.setFill()
            path.fill()
        }
        paint(path, fill: face, stroke: edge, width: 1.8)
    }
    var images: [(String, UIImage)] = []
    for kind in POI_KINDS {
        // Passed, the diamond lights up yellow.
        for passed in [false, true] {
            let image = picture(36, 36) { cg in
                let face = passed ? blaze : sheet
                let mark = polygon([(18, 3), (33, 18), (18, 33), (3, 18)])
                shadowed(cg, blur: 1, alpha: 0.25) { paint(mark, fill: face, stroke: face, width: 3) }
                paint(mark, fill: face, stroke: ink, width: 1.8)
                UIImage(named: placeIcon(kind))?.withTintColor(passed ? onBlaze : ink, renderingMode: .alwaysOriginal)
                    .draw(in: CGRect(x: 9.5, y: 9.5, width: 17, height: 17))
            }
            images.append(("poi-\(kind)" + (passed ? "-done" : ""), image))
        }
    }
    images.append(("me", meDot(direction: false, body: water, dark: dark)))
    images.append(("me-dir", meDot(direction: true, body: water, dark: dark)))
    images.append(("start", picture(22, 22) { _ in paint(rounded(4, 4, 14, 14, 3), fill: sheet, stroke: ink, width: 3) }))
    images.append(("stop", picture(32, 32) { cg in
        square(blaze, ink, cg)
        onBlaze.setFill()
        polygon([(16, 10), (22, 16), (16, 22), (10, 16)]).fill()
    }))
    images.append(("traffic-JAM", picture(32, 32) { cg in
        // Three cars behind each other.
        square(sheet, rowan, cg)
        ink.setFill()
        for y in [CGFloat(9), 14.5, 20] { rounded(10, y, 12, 3.5, 1).fill() }
    }))
    images.append(("traffic-ROADWORKS", picture(32, 32) { cg in
        let sign = polygon([(16, 4), (29, 27), (3, 27)])
        shadowed(cg, blur: 1, alpha: 0.25) {
            blaze.setFill()
            sign.fill()
        }
        paint(sign, fill: blaze, stroke: onBlaze, width: 2)
        let man = UIBezierPath()
        man.move(to: CGPoint(x: 10, y: 23))
        man.addLine(to: CGPoint(x: 20, y: 14))
        man.move(to: CGPoint(x: 17, y: 23))
        man.addLine(to: CGPoint(x: 22, y: 23))
        man.lineWidth = 2.5
        man.lineCapStyle = .round
        onBlaze.setStroke()
        man.stroke()
    }))
    images.append(("traffic-CLOSED", picture(32, 32) { cg in
        square(rowan, sheet, cg)
        sheet.setFill()
        rounded(9, 13.5, 14, 5, 1).fill()
    }))
    // A camera on a post that stands exactly on the spot.
    images.append(("camera", picture(34, 40) { cg in
        ink.setFill()
        UIRectFill(CGRect(x: 15.5, y: 24, width: 3, height: 16))
        let body = rounded(3, 6, 28, 21, 4)
        shadowed(cg, blur: 1, alpha: 0.25) { body.fill() }
        paint(body, fill: ink, stroke: sheet, width: 1.5)
        let lens = UIBezierPath(rect: CGRect(x: 8, y: 12, width: 18, height: 10))
        lens.lineWidth = 2
        sheet.setStroke()
        lens.stroke()
        sheet.setFill()
        UIRectFill(CGRect(x: 10, y: 9.5, width: 5, height: 2.5))
        polygon([(17, 13.5), (20.5, 17), (17, 20.5), (13.5, 17)]).fill()
    }))
    // The post stands exactly on the destination (bottom middle of the picture).
    let pin = UIGraphicsImageRenderer(size: CGSize(width: 64, height: 54)).image { _ in
        ink.setFill()
        UIBezierPath(roundedRect: CGRect(x: 29.5, y: 4, width: 5, height: 50), cornerRadius: 1.5).fill()
        paint(polygon([(14, 10), (48, 10), (57, 21), (48, 32), (14, 32)]), fill: blaze, stroke: blaze, width: 4)
        onBlaze.setFill()
        polygon([(31, 14), (38, 21), (31, 28), (24, 21)]).fill()
    }
    images.append(("pin", pin))
    images += SHOP_ICONS.map { kind -> (String, UIImage) in
        let image = picture(32, 32) { cg in
            square(sheet, ink, cg)
            shopGlyph(kind, ink: ink)
        }
        return ("shop-\(kind)", image)
    }
    return images
}

/// The sign on the square of a shop, the same lines as on Android.
private func shopGlyph(_ kind: String, ink: UIColor) {
    let path = UIBezierPath()
    func open(_ points: [(CGFloat, CGFloat)]) {
        for (i, p) in points.enumerated() {
            if i == 0 { path.move(to: CGPoint(x: p.0, y: p.1)) } else { path.addLine(to: CGPoint(x: p.0, y: p.1)) }
        }
    }
    func closed(_ points: [(CGFloat, CGFloat)]) {
        open(points)
        path.close()
    }
    var filled = false
    switch kind {
    case "supermarket":
        closed([(9, 14), (23, 14), (21, 23), (11, 23)])
        open([(12, 14), (15, 9)])
        open([(20, 14), (17, 9)])
    case "bakery":
        path.append(UIBezierPath(roundedRect: CGRect(x: 8, y: 12, width: 16, height: 10), cornerRadius: 5))
        open([(14, 12), (12, 17)])
        open([(20, 12), (18, 17)])
    case "pharmacy":
        filled = true
        closed([(13, 9), (19, 9), (19, 13), (23, 13), (23, 19), (19, 19), (19, 23), (13, 23), (13, 19), (9, 19), (9, 13), (13, 13)])
    case "fuel":
        closed([(10, 9), (18, 9), (18, 23), (10, 23)])
        open([(10, 14), (18, 14)])
        open([(18, 17), (22, 19), (22, 11)])
    case "charging":
        filled = true
        closed([(18, 7), (10, 18), (15, 18), (14, 25), (22, 14), (17, 14)])
    default:
        closed([(10, 13), (22, 13), (22, 23), (10, 23)])
        open([(13, 13), (13, 9), (19, 9), (19, 13)])
    }
    path.lineWidth = 2
    path.lineCapStyle = .round
    path.lineJoinStyle = .round
    if filled {
        ink.setFill()
        path.fill()
    } else {
        ink.setStroke()
        path.stroke()
    }
}

/// Camera moves wait until the view has a size.
final class SignMapView: MLNMapView {
    private var pending: (() -> Void)?
    // SwiftUI can deliver the new insets before UIKit has resized the map.
    // Refit on layout and on rotation, leaving ordinary pans and zooms alone.
    private var fittedSize: CGSize = .zero
    var refit: ((SignMapView) -> Void)? {
        didSet {
            if refit != nil {
                fittedSize = .zero
                setNeedsLayout()
            }
        }
    }

    func whenSized(_ action: @escaping () -> Void) {
        if bounds.width > 0 { action() } else { pending = action }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.width > 0, let action = pending {
            pending = nil
            action()
        }
        if let refit, bounds.width > 0, bounds.height > 0, bounds.size != fittedSize {
            fittedSize = bounds.size
            refit(self)
        }
    }
}
