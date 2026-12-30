// The map underneath, the controls of the current mode above it, and full pages on top: ui/Root.kt.
import SwiftUI

/// What the controls over the map are for.
private enum Mode { case browse, plan, guide, arrived }

struct RootView: View {
    @Bindable var model: AppModel
    @Environment(\.openURL) var openURL
    @Environment(\.scenePhase) var scenePhase
    @State private var map = MapState()
    /// A link or region file that waits for the end of the welcome.
    @State private var held: URL? = nil

    private var welcomed: Bool { model.store.settings.welcomed }

    private var mode: Mode {
        model.guide.state != nil ? .guide : model.guide.finished != nil ? .arrived : model.plan != nil ? .plan : .browse
    }

    var body: some View {
        NavigationStack(path: $model.path) {
            root
                .toolbar(.hidden, for: .navigationBar)
                .navigationDestination(for: Page.self) { page($0) }
        }
        .modifier(UpdateAlert(updater: model.updater, free: welcomed && mode == .browse))
        .task {
            model.location.start()
            model.home()
        }
        // Also the first time: guidance that the end of the app interrupted goes on.
        .onChange(of: scenePhase, initial: true) {
            if scenePhase == .active {
                model.resume()
                if welcomed { update() }
            }
        }
        .onChange(of: welcomed) {
            if !welcomed { return }
            update()
            if let url = held {
                held = nil
                open(url)
            }
        }
        // A `.longcut` file opened from the Files app, a trip link or a destination.
        .onOpenURL { open($0) }
        // The web page of a trip link; iOS hands it over only to an app of a paid account.
        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
            if let url = activity.webpageURL { open(url) }
        }
        // Arrived: the map is free again.
        .onChange(of: model.guide.state == nil) { model.home() }
        .onChange(of: model.guide.state?.session.route) { model.searchStops() }
        // The first fix.
        .onChange(of: model.location.last != nil) { model.home() }
        .alert(text("guide_needs_location"), isPresented: asking) {
            Button(text("home_app_settings")) {
                model.locationAsk = .none
                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
            }
            Button(text("cancel"), role: .cancel) { model.locationAsk = .none }
        }
        .alert(text("link_broken"), isPresented: $model.linkBroken) {
            Button(text("close"), role: .cancel) {}
        }
        .alert(text("link_replace"), isPresented: replacing, presenting: model.incoming) { trip in
            Button(text("link_replace_yes")) {
                model.guide.stop()
                model.show(trip)
            }
            Button(text("cancel"), role: .cancel) {}
        }
    }

    private func open(_ url: URL) {
        if !welcomed {
            held = url
        } else if url.isFileURL && url.pathExtension.lowercased() == "longcut" {
            model.open(.regions)
            importRegionFile(model, url)
        } else {
            model.follow(url.absoluteString)
        }
    }

    /// New versions of the app and of the maps; not during the welcome, as on Android.
    private func update() {
        model.updateRegions()
        model.checkUpdate(manual: false)
    }

    private var replacing: Binding<Bool> {
        Binding(get: { model.incoming != nil }, set: { if !$0 { model.incoming = nil } })
    }

    private var asking: Binding<Bool> {
        Binding(get: { model.locationAsk == .denied }, set: { if !$0 { model.locationAsk = .none } })
    }

    @ViewBuilder private var root: some View {
        if welcomed { home } else { WelcomePage(model: model) }
    }

    private var home: some View {
        GeometryReader { screen in
            ZStack {
                MapView(state: map, regions: model.mapFiles, routes: model.mapRoutes, marks: model.mapMarks,
                        outline: model.picked?.ring ?? [], places: tappable,
                        onPlace: { openPlace($0) }, onPick: picker, onLongPress: { model.longPress($0) },
                        onIdle: { model.mapCenter = $0 },
                        reveal: model.plan?.status == .ready, camera: model.camera,
                        follow: model.follow, following: model.following, me: model.me,
                        vehicle: model.store.settings.vehicle, vehicleColour: model.store.settings.vehicleColour,
                        satellite: model.store.settings.satellite, onlineMap: model.store.settings.onlineMap,
                        traffic: model.mapTrafficLines, cameras: model.mapCameras,
                        onMoved: { model.following = false },
                        // The way to space.
                        onSpace: { if mode == .browse && model.path.isEmpty { model.open(.space) } },
                        inset: model.mapInset)
                    .ignoresSafeArea()
                MapNotes(inset: model.mapInset, state: map)
                compass
                controls(height: screen.size.height)
            }
        }
    }

    @ViewBuilder private func controls(height: CGFloat) -> some View {
        switch mode {
        case .browse:
            if let spot = model.picking {
                PickOverlay(model: model, spot: spot)
            } else if !model.mapPlaces.isEmpty {
                PlacesBar(model: model)
            } else {
                HomeView(model: model, height: height)
            }
        case .plan:
            if let plan = model.plan { PlanView(model: model, plan: plan) }
        case .guide:
            if let state = model.guide.state {
                GuideView(guide: model.guide, state: state, stops: model.stopSearch, inset: $model.mapInset, following: $model.following,
                          find: { model.findStops($0) }, stopAt: { model.stopAt($0) }) { model.stopGuide() }
            }
        case .arrived:
            if let walk = model.guide.finished { ArriveView(model: model, walk: walk) }
        }
    }

    /// Only while the map is turned or tilted, and not during guidance, which turns it on purpose.
    @ViewBuilder private var compass: some View {
        if mode != .guide && mode != .arrived && (map.bearing != 0 || map.tilted) {
            MapButton(icon: "ic_north", label: "map_north", turn: -map.bearing) { map.north() }
                .padding(.top, model.mapInset.top + 8)
                .padding(.trailing, 12)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
        }
    }

    /// While guided what was found on the way, else the places looked at.
    private var tappable: [LatLon] { model.stopHits.isEmpty ? model.browsingPlaces.map(\.at) : model.stopHits.map(\.place.at) }

    private func openPlace(_ i: Int) {
        let hits = model.stopHits
        if hits.indices.contains(i) { return model.stopAt(hits[i].place) }
        let places = model.browsingPlaces
        if model.path.isEmpty && places.indices.contains(i) { model.open(.place(id: places[i].id)) }
    }

    /// Taps choose a building only while picking.
    private var picker: ((Picked) -> Void)? {
        if mode != .browse || model.picking == nil { return nil }
        return { model.picked = $0 }
    }

    /// The one place where a full page is added.
    @ViewBuilder private func page(_ page: Page) -> some View {
        switch page {
        case .walks: WalksPage(model: model)
        case .walkDetail(let id): WalkPage(model: model, id: id)
        case .regions: RegionsPage(model: model)
        case .search(let start, let spot): SearchPage(model: model, start: start, setting: spot).id(start)
        case .place(let id, let hit): PlacePage(model: model, id: id, hit: hit)
        case .keys: KeysPage(model: model)
        case .keyService(let service): KeyPage(model: model, service: service)
        case .wish: WishPage(model: model)
        case .settings: SettingsPage(model: model)
        case .drive: DrivePage(model: model)
        case .report(let route): ReportPage(model: model, route: route)
        case .sources: SourcesPage(model: model)
        case .source(let name): SourcePage(name: name)
        case .egg: EggPage(model: model)
        case .space: SpacePage(model: model, at: model.mapCenter ?? [0, 0])
        case .home: EmptyView()
        }
    }
}
