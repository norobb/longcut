// The plan page, the twin of ui/route/RoutePlan.kt: start and destination on top, below a sheet with
// the ways and their details, the start button pinned under it. In landscape one panel at the side.
import SwiftUI

struct PlanView: View {
    @Bindable var model: AppModel
    let plan: Plan
    @State private var expanded = false
    /// The wish field is open: the header gets more room.
    @State private var wishing = false
    @State private var sunset: Int? = nil
    /// Local time the destination opens again, if it is surely closed on arrival.
    @State private var closed: String? = nil
    @State private var naming = false
    @State private var sharing = false
    @State private var headerHeight: CGFloat = 0
    @State private var buttonHeight: CGFloat = 0
    @State private var bodyHeight: CGFloat = 0
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.verticalSizeClass) private var vertical
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        GeometryReader { screen in
            Group {
                if vertical == .compact {
                    // The size class, not the measures: the keyboard must not flip the layout.
                    wide(screen.size)
                } else {
                    tall(screen.size)
                }
            }
            .frame(width: screen.size.width, height: screen.size.height, alignment: .top)
        }
        .foregroundStyle(Sign.ink.color)
        .task(id: plan.route?.line.first) {
            sunset = nil
            if plan.roundMin != nil, let at = plan.route?.line.first { sunset = await model.sunset(at) }
        }
        .task(id: arrival) {
            closed = nil
            guard let to = plan.to, let id = to.id, let route = plan.route else { return }
            closed = await model.closedAtArrival(id, route.durS, at: to.at)
        }
        .modifier(FavouriteDialog(model: model, hit: plan.to, open: $naming))
        .sheet(isPresented: $sharing) { shareSheet }
        .onChange(of: plan.status) { _, status in
            if status == .ready { UIAccessibility.post(notification: .announcement, argument: text("route_found", plan.routes.count)) }
        }
    }

    private var profile: Profile { plan.received ?? model.profile }

    @ViewBuilder private var shareSheet: some View {
        if let route = plan.route {
            ShareSheet(core: model.guide.core, route: route, title: plan.to?.name ?? text("kind_round"), profile: profile)
        }
    }

    /// What the note about closing depends on.
    private var arrival: String { "\(plan.to?.id ?? "") \(plan.route?.durS ?? 0)" }

    // MARK: Portrait

    private func tall(_ size: CGSize) -> some View {
        VStack(spacing: 0) {
            top(size.height)
            Spacer(minLength: 8)
            bottomSheet(size.height)
        }
        .onChange(of: headerHeight, initial: true) { fit() }
    }

    private func top(_ height: CGFloat) -> some View {
        FitScroll(most: height * (wishing ? 0.7 : 0.4)) { header }
            .background {
                UnevenRoundedRectangle(bottomLeadingRadius: 20, bottomTrailingRadius: 20)
                    .fill(Sign.ground.color)
                    .ignoresSafeArea(edges: .top)
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }
    }

    /// Room for the body: the sheet takes 55 % of the screen, expanded all below the header.
    private func room(_ height: CGFloat) -> CGFloat {
        let all = height - headerHeight - 8
        let limit = expanded ? all : min(height * 0.55, all)
        return max(80, limit - 48 - buttonHeight)
    }

    private func bottomSheet(_ height: CGFloat) -> some View {
        VStack(spacing: 0) {
            handle
            ScrollView {
                content.onGeometryChange(for: CGFloat.self) { $0.size.height } action: { bodyHeight = $0 }
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .frame(height: min(bodyHeight, room(height)))
            .accessibilityIdentifier("plan.scroll")
            startButton
        }
        .frame(maxWidth: 600)
        .background {
            UnevenRoundedRectangle(topLeadingRadius: 20, topTrailingRadius: 20)
                .fill(Sign.ground.color)
                .ignoresSafeArea(edges: .bottom)
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { panelHeight($0) }
        .animation(still ? nil : .sheet, value: expanded)
    }

    /// The map is fitted to the collapsed sheet; fitting again behind the expanded one would only make it sway.
    private func panelHeight(_ height: CGFloat) {
        if expanded { return }
        model.mapInset = MapInset(top: headerHeight, bottom: height)
    }

    private func fit() {
        if !expanded { model.mapInset = MapInset(top: headerHeight, bottom: model.mapInset.bottom) }
    }

    private var handle: some View {
        Button { expanded.toggle() } label: {
            Capsule()
                .fill(Sign.post.color)
                .frame(width: 40, height: 5)
                .frame(maxWidth: .infinity, minHeight: 48)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(text(expanded ? "route_less" : "route_more"))
        .accessibilityIdentifier("sheet.handle")
        .gesture(DragGesture(minimumDistance: 10).onEnded { drag in expanded = drag.translation.height < 0 })
    }

    // MARK: Landscape

    private func wide(_ size: CGSize) -> some View {
        let width = min(max(size.width * 0.44, 340), 420)
        // With large text a pinned button would take half the room: then it scrolls along.
        let pinned = !typeSize.isAccessibilitySize
        return HStack(spacing: 0) {
            VStack(spacing: 0) {
                ScrollView {
                    VStack(spacing: 0) {
                        header
                        if !pinned { startButton }
                        content
                    }
                }
                .accessibilityIdentifier("plan.scroll")
                if pinned { startButton }
            }
            .frame(width: width)
            .background {
                UnevenRoundedRectangle(bottomTrailingRadius: 20, topTrailingRadius: 20)
                    .fill(Sign.ground.color)
                    .ignoresSafeArea(edges: [.leading, .vertical])
            }
            Spacer(minLength: 0)
        }
        .onAppear { model.mapInset = MapInset(left: width) }
    }

    // MARK: Header

    private var header: some View {
        HStack(alignment: .top, spacing: 4) {
            IconTap(icon: "ic_close", label: "close") { model.closePlan() }
                .accessibilityIdentifier("clear")
            VStack(alignment: .leading, spacing: 0) { ends }
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.leading, 4)
        .padding(.trailing, 16)
        .padding(.vertical, 4)
    }

    @ViewBuilder private var ends: some View {
        if let received = plan.received { receivedEnds(received) } else { chosenEnds }
    }

    /// A received trip has a fixed start and destination: nothing here can be changed.
    private func receivedEnds(_ received: Profile) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(plan.to?.name ?? text("kind_round"))
                .park(typeSize.isAccessibilitySize ? .headline : .title2, 800)
                .accessibilityAddTraits(.isHeader)
            Text(text("trip_shared", text(received.label))).park()
        }
        .padding(.horizontal, 8)
        .padding(.top, 8)
    }

    @ViewBuilder private var chosenEnds: some View {
        let from = plan.from?.name ?? text("route_my_location")
        if plan.roundMin != nil || plan.to == nil {
            Text(text("route_round_title"))
                .park(typeSize.isAccessibilitySize ? .headline : .title2, 800)
                .padding(.horizontal, 8)
                .padding(.top, 8)
                .accessibilityAddTraits(.isHeader)
            place("ic_locate", from, text("route_start", from), strong: false, start: true)
        } else {
            let to = plan.to?.name ?? ""
            place("ic_locate", from, text("route_start", from), strong: false, start: true)
            place("ic_place", to, text("route_dest", to), strong: true, start: false)
        }
        stops
        if plan.to != nil || plan.roundMin != nil || !plan.via.isEmpty {
            WayWishRow(model: model, plan: plan) { wishing = $0 }
                .padding(.leading, 8)
                .padding(.top, 4)
        }
    }

    private func place(_ icon: String, _ name: String, _ spoken: String, strong: Bool, start: Bool) -> some View {
        let large = typeSize.isAccessibilitySize
        let style: UIFont.TextStyle = strong ? (large ? .headline : .title2) : (large ? .subheadline : .body)
        return Button { model.open(.search(start: start)) } label: {
            HStack(spacing: 12) {
                Icon(icon, 20)
                Text(name).park(style, strong ? 750 : 450).lineLimit(2).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
            .frame(minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(spoken)
        .accessibilityHint(text(start ? "route_change_start" : "route_change_dest"))
        .accessibilityIdentifier(start ? "plan.start" : "plan.dest")
    }

    @ViewBuilder private var stops: some View {
        let kept = plan.via.indices.filter { !plan.skipped.contains($0) }.map { plan.via[$0].name }
        let left = plan.via.indices.filter { plan.skipped.contains($0) }.map { plan.via[$0].name }
        // Two lines at most, or large text leaves no map; each stop is also a chip in the sheet.
        if !kept.isEmpty {
            Text(text("route_stops", kept.joined(separator: ", "))).park(.subheadline).lineLimit(2).padding(.horizontal, 8)
        }
        if !left.isEmpty {
            Text(text("route_skipped", left.joined(separator: ", "))).park(.subheadline).foregroundStyle(Sign.rowan.color).padding(.horizontal, 8)
        }
    }

    // MARK: Body

    private var content: some View {
        VStack(alignment: .leading, spacing: 16) {
            if plan.received != nil {
                SharedBody(model: model, plan: plan, showPush: showPush)
            } else if let min = plan.roundMin {
                RoundChoice(min: min) { model.roundFor($0) }
                TripLikes(standing: model.store.settings.likes, trip: plan.likes) { model.likeForTrip($0) }
            }
            if plan.received == nil { asked }
            if plan.status == .ready { reportWay }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.bottom, 12)
    }

    private var reportWay: some View {
        Button {
            guard let route = plan.route else { return }
            model.open(.report(route: "\(profile.rawValue), \(route.kind.rawValue)"))
        } label: {
            Text(text("report_way"))
                .park(.headline, 600)
                .underline()
                .multilineTextAlignment(.leading)
                .frame(minHeight: 48)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("report.way")
    }

    /// Everything a way asked for has; a received one cannot be changed.
    private var asked: some View {
        VStack(alignment: .leading, spacing: 16) {
            if plan.status == .ready && plan.roundMin == nil {
                if let closed { Text(closedText(closed)).park(.headline, 700).foregroundStyle(Sign.rowan.color) }
                RouteChoice(model: model, plan: plan)
            }
            AvoidRow(avoid: model.store.settings.avoid, profile: model.profile) { model.toggleAvoid($0) }
            switch plan.status {
            case .ready:
                if plan.roundMin != nil {
                    RoundBody(model: model, plan: plan, sunset: sunset, showPush: showPush)
                } else {
                    RouteBody(model: model, plan: plan, showPush: showPush)
                    if let to = plan.to { saveButton(to) }
                }
            case .failed: failed
            case .locating, .loading: loading
            }
        }
    }

    private func saveButton(_ to: Hit) -> some View {
        let saved = model.store.favourites.first { $0.at == to.at }
        return Button { naming = true } label: {
            Text(saved.map { text("fav_saved", $0.name) } ?? text("fav_save"))
                .park(.headline, 600)
                .frame(maxWidth: .infinity, minHeight: 48)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    /// To see the highlighted part, the sheet has to get out of the way.
    private func showPush() {
        expanded = false
        model.showPush()
    }

    private var loading: some View {
        let key = plan.status == .locating ? "route_locating" : plan.roundMin != nil ? "route_loading_round" : "route_loading"
        return VStack(spacing: 16) {
            Text(text(key)).park(.title3, 750).multilineTextAlignment(.center)
            // Roads from the net take long enough to show how far it is.
            if plan.status == .loading, let share = plan.progress {
                Bar(progress: share < 0 ? nil : share)
            } else {
                Waiting()
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 20)
        .accessibilityElement(children: .combine)
    }

    private var problem: String {
        guard let err = plan.err else { return "route_no_location" }
        if err == .noRoute && plan.roundMin != nil { return "route_err_round" }
        if err == .outsideRegion && plan.roundMin == nil { return "route_err_two_regions" }
        return err.textKey
    }

    @ViewBuilder private var failed: some View {
        let err = plan.err
        let way = plan.roundMin == nil
        HStack(alignment: .top, spacing: 12) {
            Icon("ic_warning").foregroundStyle(Sign.rowan.color)
            Text(text(problem)).park(.headline, 700)
        }
        .accessibilityElement(children: .combine)
        if err == .outsideRegion && !model.store.settings.onlineMap {
            Text(text("live_hint")).park(.subheadline)
            action("live_map", "ic_map", filled: true) {
                model.update { $0.onlineMap = true }
                model.retry()
            }
        }
        if err == .roads {
            action("home_regions", "ic_download", filled: false) { model.open(.regions) }
        }
        if err == nil || err == .internal || err == .roads {
            action("retry", "ic_refresh", filled: true) { model.retry() }
        }
        if err == nil || err == .noWayStart || (err == .outsideRegion && way) {
            action("route_choose_start", "ic_search", filled: false) { model.open(.search(start: true)) }
        }
        if way, let err, [Err.noWayEnd, .outsideRegion, .noRoute, .tooClose, .tooFar].contains(err) {
            action("route_other_dest", "ic_search", filled: false) { model.open(.search()) }
        }
    }

    private func action(_ label: String, _ icon: String, filled: Bool, _ tap: @escaping () -> Void) -> some View {
        PlainButton(filled: filled, action: tap) {
            Icon(icon, 20)
            Text(text(label))
        }
        .frame(maxWidth: .infinity)
    }

    // MARK: Start

    private var startButton: some View {
        VStack(spacing: 0) {
            if plan.status == .ready && plan.route != nil {
                HStack(spacing: 12) {
                    Button { model.start() } label: {
                        Plate {
                            Icon("ic_play")
                            Text(text(profile.go)).park(.title3, 750).frame(maxWidth: .infinity)
                        }
                    }
                    .buttonStyle(PlateStyle())
                    .accessibilityIdentifier("start")
                    PlainButton(action: { sharing = true }) { Icon("ic_share", 24) }
                        .accessibilityLabel(text("share_link"))
                        .accessibilityIdentifier("share")
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 12)
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { buttonHeight = $0 }
    }
}
