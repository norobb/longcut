// The car map, the twin of car/MapLibrePane.kt and CarMapSurface.kt: the phone's map view and camera in a CarPlay window.
import MapLibre
import UIKit

/// So long the map stays where it was moved by hand.
private let HELD_S = 10.0

@MainActor final class CarMapController: UIViewController {
    private let model: AppModel
    /// The dashboard shows no preview.
    private let dashboard: Bool
    private let coordinator = MapView.Coordinator()
    private var map: SignMapView?
    private let credit = UILabel()
    private var heldUntil = Date.distantPast
    private var closed = false
    /// The car's day or night; nil = as the window says.
    var night: Bool? { didSet { draw() } }
    /// Routes shown while the driver chooses, the chosen one first.
    var preview: [Route] = [] {
        didSet {
            heldUntil = .distantPast
            draw()
        }
    }

    /// Places found on the way: shown as a whole instead of the road.
    var stops: [Stop] = [] {
        didSet {
            heldUntil = .distantPast
            coordinator.followed = nil
            draw()
        }
    }

    private var dark: Bool { night ?? (traitCollection.userInterfaceStyle == .dark) }

    init(model: AppModel, dashboard: Bool = false) {
        self.model = model
        self.dashboard = dashboard
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { fatalError("not from a storyboard") }

    override func viewDidLoad() {
        super.viewDidLoad()
        let key = styleKey
        coordinator.prepare(key)
        let map = SignMapView(frame: view.bounds, styleJSON: coordinator.json(key))
        map.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        map.delegate = coordinator
        map.logoView.isHidden = true
        map.attributionButton.isHidden = true
        map.compassView.compassVisibility = .hidden
        map.automaticallyAdjustsContentInset = false
        view.addSubview(map)
        self.map = map

        credit.numberOfLines = 2
        credit.font = .preferredFont(forTextStyle: .caption2)
        credit.textColor = .label
        credit.backgroundColor = .systemBackground.withAlphaComponent(0.7)
        credit.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(credit)
        NSLayoutConstraint.activate([
            credit.trailingAnchor.constraint(lessThanOrEqualTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -4),
            credit.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 4),
            credit.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -4),
        ])
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (self: CarMapController, _: UITraitCollection) in self.draw() }
        watch()
    }

    override func viewSafeAreaInsetsDidChange() {
        super.viewSafeAreaInsetsDidChange()
        coordinator.followed = nil
        draw()
    }

    func close() { closed = true }

    /// Draws again whenever something it read has changed.
    private func watch() {
        if closed { return }
        withObservationTracking {
            draw()
        } onChange: { [weak self] in
            Task { @MainActor in self?.watch() }
        }
    }

    private var styleKey: MapView.StyleKey {
        MapView.StyleKey(dark: dark, regions: model.mapFiles, satellite: false, online: model.store.settings.onlineMap)
    }

    private func draw() {
        guard let map, !closed else { return }
        let key = styleKey
        credit.text = key.online ? "OpenFreeMap © OpenMapTiles Data from OpenStreetMap" : text("map_credit")
        if coordinator.style != key {
            coordinator.prepare(key)
            map.styleJSON = coordinator.json(key)
        }
        let settings = model.store.settings
        if coordinator.vehicle != settings.vehicle || coordinator.colour != settings.vehicleColour {
            coordinator.vehicle = settings.vehicle
            coordinator.colour = settings.vehicleColour
            coordinator.drawVehicle(map)
        }
        let guiding = model.guide.state
        let routes: [MapRoute]
        let marks: [Mark]
        if let guiding {
            let route = guiding.session.route
            routes = [MapRoute(route: route, selected: true, from: drawnFrom(guiding.view?.state.m ?? 0, route.lenM))]
            marks = routeMarks(route.pois, passed: guiding.view?.state.m) + route.line.suffix(1).map { Mark(at: $0, icon: "pin", pin: true) }
                + guiding.session.via.map { Mark(at: $0, icon: "stop") } + stops.map(stopMark)
        } else {
            routes = preview.enumerated().map { MapRoute(route: $0.element, selected: $0.offset == 0) }
            marks = (preview.first?.line.suffix(1) ?? []).map { Mark(at: $0, icon: "pin", pin: true) }
        }
        coordinator.show(routes, reveal: false, on: map)
        if coordinator.marks != marks {
            coordinator.marks = marks
            coordinator.drawMarks(map)
        }
        let traffic = model.mapTrafficLines, cameras = model.camerasHere
        if coordinator.traffic != traffic {
            coordinator.traffic = traffic
            coordinator.drawTraffic(map)
        }
        if coordinator.cameras != cameras {
            coordinator.cameras = cameras
            coordinator.drawCameras(map)
        }
        coordinator.show(model.me, on: map)
        coordinator.guide(guiding != nil, on: map)
        // Read here so that the map also follows while nothing is being driven.
        let follow = model.follow
        let here = model.location.at
        if Date() < heldUntil { return }
        map.whenSized { [weak self, weak map] in
            guard let self, let map else { return }
            if let follow, self.stops.isEmpty {
                // In the car the zoom is fixed, as on Android.
                self.coordinator.follow(follow, inset: MapInset(), fixedZoom: follow.autoZoom ? 16 : nil, on: map)
            } else if guiding == nil || !self.stops.isEmpty {
                self.overview(map, here)
            }
        }
    }

    /// North up: all places found or previewed routes, else the own position.
    private func overview(_ map: MLNMapView, _ here: LatLon?) {
        let points = dashboard ? [] : stops.isEmpty ? preview.flatMap(\.line) : stops.map(\.place.at) + (here.map { [$0] } ?? [])
        if points.count > 1 {
            let safe = map.safeAreaInsets
            showAll(points, padding: UIEdgeInsets(top: safe.top + 24, left: safe.left + 24, bottom: safe.bottom + 24, right: safe.right + 24), on: map)
        } else if let here {
            map.setCenter(CLLocationCoordinate2D(latitude: here[0], longitude: here[1]), zoomLevel: 15, animated: false)
        }
    }

    private func byHand(_ move: (MLNMapView) -> Void) {
        guard let map else { return }
        heldUntil = Date().addingTimeInterval(HELD_S)
        coordinator.followed = nil
        move(map)
    }

    func zoom(_ factor: Double) { byHand { $0.setZoomLevel($0.zoomLevel + log2(factor), animated: false) } }

    /// The map goes with the finger by this many points.
    func pan(_ dx: CGFloat, _ dy: CGFloat) {
        byHand { map in
            let middle = CGPoint(x: map.bounds.midX - dx, y: map.bounds.midY - dy)
            map.setCenter(map.convert(middle, toCoordinateFrom: map), animated: false)
        }
    }
}
