// The templates of the car, the twin of car/CarScreens.kt: home list, search, route choice and guidance.
// Everything goes through `AppModel` and `Guide`, so phone and car show the same.
import CarPlay
import MapKit
import UIKit

/// What a route choice offers at most.
private let MAX_CHOICES = 3
/// A name, the same in every language (`app_name` is not translatable).
private let APP_NAME = "Longcut"

@MainActor final class CarController: NSObject, @preconcurrency CPMapTemplateDelegate, @preconcurrency CPSearchTemplateDelegate {
    private let model: AppModel
    private let ui: CPInterfaceController
    private let map: CarMapController
    private let template = CPMapTemplate()
    private let trips: AppTrips
    private var closed = false

    /// The routes to choose from and where they lead.
    private var choices: [Route] = []
    private var destination: Hit?
    private var planning: Task<Void, Never>?
    private var searching: Task<Void, Never>?
    private var found: [CarRow] = []
    /// What was last found on the way, for the list and the map; it holds for this route only.
    private var onWay: (search: StopSearch, route: Route, stops: [Stop])?
    /// The list last opened for it.
    private var stopList: CPListTemplate?
    private var typed = ""

    private var navigation: CPNavigationSession?
    private var trip: CPTrip?
    /// What the guidance card holds, so that CarPlay is only told about changes.
    private var card: CarGuide?
    private var maneuvers: [CPManeuver] = []
    private var alerts = CarAlerts()
    private var shownAlert: CarAlertKind?
    private var panned = CGPoint.zero

    init(_ model: AppModel, _ ui: CPInterfaceController, _ window: CPWindow, dark: Bool) {
        self.model = model
        self.ui = ui
        map = CarMapController(model: model)
        trips = model.carTrips()
        super.init()
        map.night = dark
        window.rootViewController = map
        template.mapDelegate = self
        template.mapButtons = [
            mapButton("ic_zoom_in") { [weak self] in self?.map.zoom(2) },
            mapButton("ic_zoom_out") { [weak self] in self?.map.zoom(0.5) },
            mapButton("arrow.up.and.down.and.arrow.left.and.right") { [weak self] in self?.template.showPanningInterface(animated: true) },
        ]
        ui.setRootTemplate(template, animated: false, completion: nil)
        buttons()
        // The phone screen may never have been opened.
        model.location.start()
        model.resume()
        watch()
    }

    func style(dark: Bool) { map.night = dark }

    func close() {
        closed = true
        planning?.cancel()
        searching?.cancel()
        map.close()
    }

    private func mapButton(_ icon: String, _ action: @escaping () -> Void) -> CPMapButton {
        let button = CPMapButton { _ in action() }
        button.image = UIImage(named: icon) ?? UIImage(systemName: icon)
        return button
    }

    // MARK: Buttons

    private func buttons(busy: Bool = false) {
        var leading: [CPBarButton] = []
        var trailing: [CPBarButton] = []
        if template.isPanningInterfaceVisible {
            trailing = [CPBarButton(title: text("close")) { [weak self] _ in
                self?.template.dismissPanningInterface(animated: true)
            }]
        } else if navigation != nil {
            if !map.stops.isEmpty {
                leading = [CPBarButton(title: text("close")) { [weak self] _ in self?.lookAtStops(false) }]
                if let icon = UIImage(named: "ic_list") { trailing = [CPBarButton(image: icon) { [weak self] _ in self?.listStops() }] }
            } else {
                leading = [CPBarButton(title: text("guide_end")) { [weak self] _ in self?.model.stopGuide() }]
                if swappable != nil, let words = UIImage(named: "ic_search"), let kinds = UIImage(named: "ic_fuel") {
                    trailing = [CPBarButton(image: words) { [weak self] _ in self?.showSearch() },
                                CPBarButton(image: kinds) { [weak self] _ in self?.showKinds() }]
                }
            }
        } else if busy || !choices.isEmpty {
            leading = [CPBarButton(title: text("cancel")) { [weak self] _ in self?.closePreview() }]
            if busy { trailing = [CPBarButton(title: text("route_loading"), handler: nil)] }
        } else {
            leading = [CPBarButton(title: APP_NAME) { [weak self] _ in self?.showHome() }]
            if let icon = UIImage(named: "ic_search") {
                trailing = [CPBarButton(image: icon) { [weak self] _ in self?.showSearch() }]
            }
        }
        template.leadingNavigationBarButtons = leading
        template.trailingNavigationBarButtons = trailing
    }

    // MARK: Before guidance

    /// Live planning needs a fix but no installed region.
    private func ready() -> Bool {
        guard let message = carBlock(precise: model.location.precise, region: model.store.settings.onlineMap || !model.metas.isEmpty) else { return true }
        var actions: [CPAlertAction] = []
        if !model.location.precise {
            actions.append(CPAlertAction(title: text("home_allow"), style: .default) { [weak self] _ in
                self?.ui.dismissTemplate(animated: true, completion: nil)
                // The dialog appears on the phone.
                if let self { Task { _ = await self.model.location.askPrecise() } }
            })
        }
        actions.append(close(title: "close"))
        alert(message, actions)
        return false
    }

    private func close(title: String) -> CPAlertAction {
        CPAlertAction(title: text(title), style: .cancel) { [weak self] _ in
            self?.ui.dismissTemplate(animated: true, completion: nil)
        }
    }

    private func alert(_ message: String, _ actions: [CPAlertAction]) {
        let next = CPAlertTemplate(titleVariants: [message], actions: actions)
        if ui.presentedTemplate == nil {
            ui.presentTemplate(next, animated: true, completion: nil)
        } else {
            ui.dismissTemplate(animated: false) { [weak self] _, _ in
                self?.ui.presentTemplate(next, animated: true, completion: nil)
            }
        }
    }

    private func item(_ row: CarRow, tap: @escaping () -> Void) -> CPListItem {
        let item = CPListItem(text: row.title, detailText: row.detail, image: row.icon.flatMap { UIImage(named: $0) })
        item.handler = { _, done in
            tap()
            done()
        }
        return item
    }

    private func showHome() {
        guard ready() else { return }
        let sections = carHome(model.store, limit: CPListTemplate.maximumItemCount).map { section -> CPListSection in
            let items = section.rows.map { row -> CPListItem in
                item(row) { [weak self] in self?.plan(to: row.hit, roundMin: row.roundMin) }
            }
            return CPListSection(items: items, header: section.header, sectionIndexTitle: nil)
        }
        ui.pushTemplate(CPListTemplate(title: APP_NAME, sections: sections), animated: true, completion: nil)
    }

    // MARK: On the way

    /// The guidance to which a stop can be added.
    private var swappable: GuideState? { model.guide.state.flatMap { $0.session.swappable ? $0 : nil } }

    private func showKinds() {
        let rows = stopKinds(.car).map { kind in
            item(CarRow(title: text(kind.label), icon: kind.icon)) { [weak self] in self?.findStops(StopSearch(kind: kind)) }
        }
        ui.pushTemplate(CPListTemplate(title: text("car_ahead"), sections: [CPListSection(items: rows)]), animated: true, completion: nil)
    }

    /// Of a kind or by words: the list comes at once, its rows when they are found.
    private func findStops(_ search: StopSearch) {
        if swappable != nil { look(for: search, into: open(search)) }
    }

    private func open(_ search: StopSearch) -> CPListTemplate {
        let list = CPListTemplate(title: search.kind.map { text($0.label) } ?? search.q, sections: [])
        stopList = list
        ui.pushTemplate(list, animated: true, completion: nil)
        return list
    }

    private func look(for search: StopSearch, into list: CPListTemplate) {
        list.updateSections([CPListSection(items: [CPListItem(text: text("ai_waiting"), detailText: nil)])])
        list.trailingNavigationBarButtons = []
        onWay = nil
        searching?.cancel()
        searching = Task {
            while let s = swappable {
                let stops = await trips.along(s, search.kind, search.q, CPListTemplate.maximumItemCount)
                if Task.isCancelled { return }
                // Another route meanwhile: its metres are other ones.
                if swappable?.session.route != s.session.route { continue }
                onWay = (search, s.session.route, stops ?? [])
                return fill(list, none: stops == nil ? "stop_unsearched" : "car_none_ahead")
            }
        }
    }

    // shortcut: distances and detours in an open list are those of its opening; renew them once people leave it open.
    private func fill(_ list: CPListTemplate, none: String) {
        guard let onWay else { return }
        let rows = zip(onWay.stops, carStops(onWay.stops, model.guide.state?.view?.state.m ?? 0)).map { stop, row in
            item(row) { [weak self] in
                self?.model.guide.stopAt(stop.place.at)
                self?.lookAtStops(false)
            }
        }
        list.updateSections([CPListSection(items: rows.isEmpty ? [CPListItem(text: text(none), detailText: nil)] : rows)])
        if !rows.isEmpty, let icon = UIImage(named: "ic_map") {
            list.trailingNavigationBarButtons = [CPBarButton(image: icon) { [weak self] _ in self?.lookAtStops(true) }]
        }
    }

    private func listStops() {
        guard let onWay else { return }
        fill(open(onWay.search), none: "car_none_ahead")
    }

    /// Back to the map: with what was found on it, or to the road.
    private func lookAtStops(_ on: Bool) {
        map.stops = on ? onWay?.stops ?? [] : []
        if ui.topTemplate != template { ui.popToRootTemplate(animated: true, completion: nil) }
        buttons()
    }

    private func showSearch() {
        guard ready() else { return }
        let search = CPSearchTemplate()
        search.delegate = self
        ui.pushTemplate(search, animated: true, completion: nil)
    }

    func searchTemplate(_ searchTemplate: CPSearchTemplate, updatedSearchText searchText: String,
                        completionHandler: @escaping ([CPListItem]) -> Void) {
        searching?.cancel()
        typed = searchText.trimmingCharacters(in: .whitespaces)
        if swappable != nil {
            // One row that looks along the way; nothing is searched, or sent, with every letter.
            return completionHandler(typed.isEmpty ? [] : [CPListItem(text: text("stop_search"), detailText: typed, image: UIImage(named: "ic_route"))])
        }
        searching = Task {
            var hits: [Hit] = []
            var web = Web(q: searchText)
            var failed = "search_none"
            if !searchText.trimmingCharacters(in: .whitespaces).isEmpty {
                try? await Task.sleep(for: .milliseconds(250))
                if Task.isCancelled { return completionHandler([]) }
                do {
                    hits = try await trips.search(searchText)
                } catch {
                    failed = ((error as? CoreError)?.err ?? .internal).textKey
                }
                web = await trips.online(searchText, hits)
                if web.failed { failed = "search_online_failed" }
            }
            if Task.isCancelled { return completionHandler([]) }
            found = carFound(searchText, model.store, hits: hits, web: web, limit: CPListTemplate.maximumItemCount - (web.failed ? 1 : 0))
            var items = found.enumerated().map { i, row -> CPListItem in
                let item = CPListItem(text: row.title, detailText: row.detail)
                item.userInfo = i
                return item
            }
            // Without the web the list may lack the very place: say so too.
            if (items.isEmpty || web.failed) && !searchText.trimmingCharacters(in: .whitespaces).isEmpty {
                items.append(CPListItem(text: text(failed), detailText: nil))
            }
            completionHandler(items)
        }
    }

    func searchTemplate(_ searchTemplate: CPSearchTemplate, selectedResult item: CPListItem,
                        completionHandler: @escaping () -> Void) {
        completionHandler()
        if swappable != nil { return findStops(StopSearch(q: typed)) }
        guard let i = item.userInfo as? Int, found.indices.contains(i), let hit = found[i].hit else { return }
        model.remember(hit)
        plan(to: hit, roundMin: nil)
    }

    func searchTemplateSearchButtonPressed(_ searchTemplate: CPSearchTemplate) {
        if swappable != nil, !typed.isEmpty { findStops(StopSearch(q: typed)) }
    }

    private func plan(to: Hit?, roundMin: Int?) {
        planning?.cancel()
        ui.popToRootTemplate(animated: true, completion: nil)
        hideChoices()
        buttons(busy: true)
        planning = Task {
            let answer = await carRoutes(trips, to: to, roundMin: roundMin)
            if Task.isCancelled { return }
            switch answer {
            case .success(let routes):
                show(Array(routes.prefix(MAX_CHOICES)), to)
            case .failure(let failed):
                buttons()
                // Outside the regions trying again helps only with roads from the web. The phone offers the same.
                let live = failed.key == "err_outside" && !model.store.settings.onlineMap
                let again = CPAlertAction(title: text(live ? "live_map" : "retry"), style: .default) { [weak self] _ in
                    if live { self?.model.update { $0.onlineMap = true } }
                    self?.ui.dismissTemplate(animated: true, completion: nil)
                    self?.plan(to: to, roundMin: roundMin)
                }
                alert(text(failed.key), [again, close(title: "close")])
            }
        }
    }

    private func mapTrip(_ route: Route, _ name: String, _ choices: [CPRouteChoice]) -> CPTrip {
        func point(_ at: LatLon) -> MKMapItem {
            MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D(latitude: at[0], longitude: at[1])))
        }
        let origin = point(route.line.first ?? [0, 0])
        let end = point(route.line.last ?? [0, 0])
        end.name = name
        return CPTrip(origin: origin, destination: end, routeChoices: choices)
    }

    private func estimates(_ meters: Double, _ seconds: Double) -> CPTravelEstimates {
        CPTravelEstimates(distanceRemaining: carDistance(meters), timeRemaining: max(seconds, 0))
    }

    private func show(_ routes: [Route], _ to: Hit?) {
        guard let first = routes.first else { return }
        choices = routes
        destination = to
        let offered = carChoices(routes, to: to).enumerated().map { i, c -> CPRouteChoice in
            let choice = CPRouteChoice(summaryVariants: [c.title], additionalInformationVariants: [c.detail],
                                       selectionSummaryVariants: [c.extra ?? c.detail])
            choice.userInfo = i
            return choice
        }
        let next = mapTrip(first, to?.name ?? text("route_round_title"), offered)
        trip = next
        map.preview = routes
        let words = CPTripPreviewTextConfiguration(startButtonTitle: text("route_go_car"), additionalRoutesButtonTitle: nil,
                                                   overviewButtonTitle: nil)
        template.showTripPreviews([next], textConfiguration: words)
        template.updateEstimates(estimates(first.lenM, first.durS), for: next)
        buttons()
    }

    private func hideChoices() {
        if choices.isEmpty { return }
        choices = []
        map.preview = []
        template.hideTripPreviews()
    }

    private func closePreview() {
        planning?.cancel()
        hideChoices()
        buttons()
    }

    func mapTemplate(_ mapTemplate: CPMapTemplate, selectedPreviewFor trip: CPTrip, using routeChoice: CPRouteChoice) {
        guard let i = routeChoice.userInfo as? Int, choices.indices.contains(i) else { return }
        var others = choices
        let chosen = others.remove(at: i)
        map.preview = [chosen] + others
        mapTemplate.updateEstimates(estimates(chosen.lenM, chosen.durS), for: trip)
    }

    func mapTemplate(_ mapTemplate: CPMapTemplate, startedTrip trip: CPTrip, using routeChoice: CPRouteChoice) {
        guard let i = routeChoice.userInfo as? Int, choices.indices.contains(i) else { return }
        let route = choices[i]
        let to = destination
        hideChoices()
        if !model.startFromCar(route, to: to) {
            buttons()
            alert(text("route_no_location"), [close(title: "close")])
        }
    }

    // MARK: Guidance

    private func watch() {
        if closed { return }
        withObservationTracking {
            follow(model.guide.state)
        } onChange: { [weak self] in
            Task { @MainActor in self?.watch() }
        }
    }

    private func follow(_ state: GuideState?) {
        for change in alerts.follow(state) { notice(change) }
        guard let state else {
            if navigation != nil { end() }
            return
        }
        if navigation == nil { begin(state) }
        if let onWay, onWay.route != state.session.route {
            self.onWay = nil
            if let stopList, ui.topTemplate == stopList {
                // The open list, and the map it leads to, are for the route as it is now.
                map.stops = []
                buttons()
                look(for: onWay.search, into: stopList)
            } else if !map.stops.isEmpty {
                lookAtStops(false)
            }
        }
        update(state)
    }

    /// Started here or on the phone.
    private func begin(_ s: GuideState) {
        planning?.cancel()
        hideChoices()
        if ui.presentedTemplate != nil { ui.dismissTemplate(animated: false, completion: nil) }
        ui.popToRootTemplate(animated: false, completion: nil)
        let next = mapTrip(s.session.route, carDestination(s.session.to), [])
        trip = next
        navigation = template.startNavigationSession(for: next)
        card = nil
        buttons()
    }

    private func update(_ s: GuideState) {
        guard let navigation, let trip else { return }
        if let view = s.view { template.updateEstimates(estimates(view.leftM, view.leftS), for: trip) }
        let next = carGuide(s)
        let before = card
        card = next
        switch next {
        case .loading:
            if before != next { navigation.pauseTrip(for: s.rerouting ? .rerouting : .loading, description: nil) }
        case .message(let words, let detail, let locating):
            if before != next {
                navigation.pauseTrip(for: locating ? .locating : .proceedToRoute,
                                     description: detail.map { "\(words) · \($0)" } ?? words)
            }
        case .turns(let step, let current, let distM, let then):
            // The same maneuvers stay while only the distance changes.
            var same = false
            if case .turns(let oldStep, let oldCurrent, _, let oldThen) = before {
                same = oldStep == step && oldCurrent == current && oldThen == then
            }
            if !same {
                maneuvers = [maneuver(current, distM)] + (then.map { [maneuver($0, nil)] } ?? [])
                navigation.upcomingManeuvers = maneuvers
            }
            guard let view = s.view, let first = maneuvers.first else { return }
            let pace = view.leftM > 0 ? view.leftS / view.leftM : 0
            navigation.updateEstimates(estimates(distM, distM * pace), for: first)
        }
    }

    private func maneuver(_ step: CarStep, _ distM: Double?) -> CPManeuver {
        let m = CPManeuver()
        m.instructionVariants = [step.text]
        m.symbolImage = UIImage(named: step.icon)
        if let distM { m.initialTravelEstimates = estimates(distM, 0) }
        return m
    }

    private func end() {
        let arrived = model.guide.finished?.arrived == true
        if arrived { navigation?.finishTrip() } else { navigation?.cancelTrip() }
        navigation = nil
        trip = nil
        card = nil
        maneuvers = []
        onWay = nil
        // Search and list were about this way.
        lookAtStops(false)
        if arrived { alert(text("guide_say_arrived"), [close(title: "close")]) }
    }

    /// Another app took over the car's guidance.
    func mapTemplateDidCancelNavigation(_ mapTemplate: CPMapTemplate) {
        navigation = nil
        model.stopGuide()
        onWay = nil
        lookAtStops(false)
    }

    private func notice(_ change: CarAlertChange) {
        switch change {
        case .dismiss(let kind):
            if shownAlert == kind {
                shownAlert = nil
                template.dismissNavigationAlert(animated: true) { _ in }
            }
        case .show(let kind, let title, let subtitle):
            let offer = kind == .offer
            let primary = CPAlertAction(title: text(offer ? "drive_take" : "close"), style: offer ? .default : .cancel) { [weak self] _ in
                if offer { self?.model.guide.answer(true) }
            }
            var secondary: CPAlertAction? = nil
            if offer {
                secondary = CPAlertAction(title: text("drive_keep"), style: .cancel) { [weak self] _ in self?.model.guide.answer(false) }
            }
            let next = CPNavigationAlert(titleVariants: [title], subtitleVariants: subtitle.map { [$0] } ?? [],
                                         image: UIImage(named: "ic_warning"), primaryAction: primary,
                                         secondaryAction: secondary, duration: offer ? 30 : 8)
            shownAlert = kind
            if template.currentNavigationAlert == nil {
                template.present(navigationAlert: next, animated: true)
            } else {
                template.dismissNavigationAlert(animated: false) { [weak self] _ in
                    self?.template.present(navigationAlert: next, animated: true)
                }
            }
        }
    }

    // MARK: Panning

    func mapTemplateDidShowPanningInterface(_ mapTemplate: CPMapTemplate) { buttons() }

    func mapTemplateDidDismissPanningInterface(_ mapTemplate: CPMapTemplate) { buttons() }

    /// For cars with a knob: looking to the left moves the map to the right.
    func mapTemplate(_ mapTemplate: CPMapTemplate, panWith direction: CPMapTemplate.PanDirection) {
        var dx: CGFloat = 0, dy: CGFloat = 0
        if direction.contains(.left) { dx = 100 }
        if direction.contains(.right) { dx = -100 }
        if direction.contains(.up) { dy = 100 }
        if direction.contains(.down) { dy = -100 }
        map.pan(dx, dy)
    }

    func mapTemplateDidBeginPanGesture(_ mapTemplate: CPMapTemplate) { panned = .zero }

    func mapTemplate(_ mapTemplate: CPMapTemplate, didUpdatePanGestureWithTranslation translation: CGPoint, velocity: CGPoint) {
        map.pan(translation.x - panned.x, translation.y - panned.y)
        panned = translation
    }
}
