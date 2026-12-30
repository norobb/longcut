// One way with its route on the map, the twin of ui/walk/WalkDetail.kt.
import SwiftUI

struct WalkPage: View {
    let model: AppModel
    let id: Int
    @State private var walk: Walk? = nil
    @State private var map = MapState()
    @State private var confirm = false
    @State private var sharing = false

    var body: some View {
        GeometryReader { box in
            if let walk {
                if box.size.width >= 600 {
                    HStack(spacing: 0) {
                        routeMap(walk)
                        details(walk).frame(width: min(box.size.width * 0.45, 440))
                    }
                } else {
                    VStack(spacing: 0) {
                        routeMap(walk).frame(height: box.size.height * 0.42)
                        details(walk)
                    }
                }
            } else {
                Waiting().frame(maxWidth: .infinity).padding(32)
            }
        }
        .background(Sign.ground.color.ignoresSafeArea())
        .navigationBarTitleDisplayMode(.inline)
        .task {
            let found = await model.store.walk(id)
            if Task.isCancelled { return }
            walk = found
            if walk == nil { model.back() }
        }
        .sheet(isPresented: $sharing) { shareSheet }
        .alert(text("walk_delete_title"), isPresented: $confirm) {
            Button(text("walk_delete"), role: .destructive) {
                if let walk { model.store.delete(walk) }
                model.back()
            }
            Button(text("cancel"), role: .cancel) {}
        } message: {
            Text(text("walk_delete_text"))
        }
    }

    /// Own ways: start and destination are hidden to begin with.
    @ViewBuilder private var shareSheet: some View {
        if let walk {
            ShareSheet(core: model.guide.core, route: walk.route, title: walk.name, profile: walk.profile, hide: true)
        }
    }

    private func marks(_ walk: Walk) -> [Mark] {
        var marks = routeMarks(walk.route.pois, passed: nil)
        if let last = walk.route.line.last { marks.append(Mark(at: last, icon: "pin", pin: true)) }
        if let first = walk.route.line.first { marks.append(Mark(at: first, icon: "start")) }
        return marks
    }

    private func routeMap(_ walk: Walk) -> some View {
        MapView(state: map, regions: model.mapFiles, routes: [MapRoute(route: walk.route, selected: true)], marks: marks(walk),
                outline: [], places: [], onPlace: { _ in }, onPick: nil, onLongPress: { _ in }, onIdle: { _ in },
                reveal: false, camera: CameraRequest(id: 1, camera: .fit(walk.route.line)), follow: nil, following: false, me: nil,
                vehicle: model.store.settings.vehicle, vehicleColour: model.store.settings.vehicleColour,
                satellite: false, onlineMap: model.store.settings.onlineMap, onMoved: {}, onSpace: {}, inset: MapInset())
            .overlay(alignment: .bottomLeading) {
                Text(map.online ? "OpenFreeMap © OpenMapTiles Data from OpenStreetMap" : text("map_credit"))
                    .park(.caption2)
                    .foregroundStyle(Sign.ink.color)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 2)
                    .background(Sign.sheet.color.opacity(0.8), in: Capsule())
                    .padding(4)
            }
    }

    private func details(_ walk: Walk) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                head(walk)
                numbers(walk)
                why(walk)
                passed(walk)
                VStack(alignment: .leading, spacing: 12) {
                    section("walk_question")
                    Rating(liked: walk.liked) { self.walk = model.rate(walk, liked: $0) }
                }
                PlainButton(filled: true, action: { sharing = true }) {
                    Icon("ic_share")
                    Text(text("share_open")).frame(maxWidth: .infinity)
                }
                .accessibilityIdentifier("walk.share")
                PlainButton(danger: true, action: { confirm = true }) {
                    Icon("ic_delete")
                    Text(text("walk_delete")).frame(maxWidth: .infinity)
                }
                .accessibilityIdentifier("walk.delete")
            }
            .foregroundStyle(Sign.ink.color)
            .padding(24)
            .frame(maxWidth: 600, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
    }

    private func section(_ key: String) -> some View {
        Text(text(key)).park(.title2, 800).accessibilityAddTraits(.isHeader)
    }

    private func head(_ walk: Walk) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(walk.name).park(.title1, 800).accessibilityAddTraits(.isHeader)
            Text(walkDate(walk.id)).park().foregroundStyle(Sign.post.color)
            if !walk.arrived { Text(text("walk_ended_early")).park().foregroundStyle(Sign.post.color) }
        }
    }

    private func numbers(_ walk: Walk) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 32) { values(walk) }
            VStack(alignment: .leading, spacing: 12) { values(walk) }
        }
    }

    @ViewBuilder private func values(_ walk: Walk) -> some View {
        value(distance(walk.walkedM), "walk_distance")
        value(minutes(walk.durS), "walk_time")
        // The climb belongs to the whole route, so only on ways that arrived.
        if walk.arrived { value(height(walk.route.upM), "walk_climb") }
    }

    private func value(_ number: String, _ label: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(number).park(.title1, 800)
            Text(text(label)).park().foregroundStyle(Sign.post.color)
        }
        .lineLimit(1)
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder private func why(_ walk: Walk) -> some View {
        let reasons = walk.route.why.filter { WALK_WHY.contains($0.k) }
        if !reasons.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                section(walk.arrived ? "walk_why" : "walk_why_planned")
                ForEach(Array(reasons.enumerated()), id: \.offset) { _, reason in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(text("walk_why_\(reason.k)")).park(.headline, 700)
                        Text(text("walk_of", distance(reason.m), distance(walk.route.lenM))).park().foregroundStyle(Sign.post.color)
                        Bar(progress: walk.route.lenM > 0 ? reason.m / walk.route.lenM : 0).accessibilityHidden(true)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }

    @ViewBuilder private func passed(_ walk: Walk) -> some View {
        let seen = walk.highlights(8)
        if !seen.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                section("walk_passed")
                ForEach(Array(seen.enumerated()), id: \.offset) { _, poi in PassedRow(poi: poi) }
            }
        }
    }
}
