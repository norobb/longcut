// A way to a destination and what the route data says about it, the twin of ui/route/RouteDetails.kt.
import SwiftUI

struct RouteBody: View {
    let model: AppModel
    let plan: Plan
    let showPush: () -> Void

    var body: some View {
        if let route = plan.route {
            ArriveBy(by: plan.arriveBy) { model.arriveBy($0) }
            Warnings(route: route, pushShown: model.pushShown == route, showPush: showPush)
            Details(route: route, round: false)
            if model.modelAccount != nil { DescribeWay(model: model, route: route).id(plan.picked) }
        }
    }
}

/// Scenic, balanced, direct as plates on the post; the chosen one points on.
struct RouteChoice: View {
    let model: AppModel
    let plan: Plan

    var body: some View {
        PostColumn {
            ForEach(Array(plan.routes.enumerated()), id: \.offset) { i, route in
                let on = i == plan.picked
                Button { model.pick(i) } label: {
                    KindPlate(kind: route.kind, on: on) { RouteOption(route: route, all: plan.routes) }
                }
                .buttonStyle(PlateStyle())
                .swingIn(i)
                .accessibilityAddTraits(on ? .isSelected : [])
                .accessibilityIdentifier("route.\(route.kind.rawValue)")
            }
        }
    }
}

/// A received trip: the one route, and whether this phone has a map for it.
struct SharedBody: View {
    let model: AppModel
    let plan: Plan
    let showPush: () -> Void

    private var noMap: Bool {
        plan.route?.line.contains { p in !model.metas.contains { $0.covers(p) } } ?? false
    }

    var body: some View {
        if let route = plan.route {
            RouteChoice(model: model, plan: plan)
            if noMap && !model.store.settings.onlineMap {
                VStack(alignment: .leading, spacing: 8) {
                    Text(text("trip_no_map")).park(.headline, 700)
                    PlainButton(action: { model.open(.regions) }) {
                        Icon("ic_download", 20)
                        Text(text("trip_get_map"))
                    }
                    .accessibilityIdentifier("trip.map")
                }
                .padding(.horizontal, 4)
            }
            Warnings(route: route, pushShown: model.pushShown == route, showPush: showPush)
            Details(route: route, round: route.kind == .round)
        }
    }
}

/// What a plate says about a route.
private struct RouteOption: View {
    let route: Route
    let all: [Route]

    private var arrival: String { clock(Int((Date().timeIntervalSince1970 + route.durS) * 1000)) }

    var body: some View {
        // Side by side, or stacked when the text is large: the name never breaks apart.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 1) { name; way }
                Spacer(minLength: 0)
                VStack(alignment: .trailing, spacing: 0) { time }
            }
            VStack(alignment: .leading, spacing: 1) { name; time; way }
        }
        .multilineTextAlignment(.leading)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var name: some View { Text(text(route.kind.label)).park(.headline, 700) }

    @ViewBuilder private var way: some View {
        Text(distance(route.lenM)).park(.subheadline)
        // Long stretches to push belong on the plate already while choosing.
        if pushM(route) >= 50 { Text(text("route_push_dist", distance(pushM(route)))).park(.subheadline) }
        Text(text("route_at", arrival)).park(.subheadline).accessibilityLabel(text("route_arrive_at", arrival))
    }

    @ViewBuilder private var time: some View {
        Text(minutes(route.durS)).park(.title2, 800).monospacedDigit().lineLimit(1)
        if let extra = extraMinutes(route, all) {
            Text(extra <= 0 ? text("route_same") : text("route_extra", minutes(Double(extra) * 60))).park(.subheadline, 600)
        }
    }
}

private struct ArriveBy: View {
    let by: Int?
    let set: (Int?) -> Void
    @State private var open = false
    @State private var time = Date()

    var body: some View {
        HStack(spacing: 4) {
            PlainButton(action: ask) {
                Icon("ic_clock", 20)
                Text(by.map { text("route_arrive_by", clock($0 * 1000)) } ?? text("route_arrive_set"))
            }
            .accessibilityIdentifier("arrive")
            if by != nil {
                IconTap(icon: "ic_close", label: "route_arrive_clear") { set(nil) }
            }
        }
        .sheet(isPresented: $open) { picker }
    }

    private func ask() {
        time = Date(timeIntervalSince1970: Double(by ?? Int(Date().timeIntervalSince1970) + 3600))
        open = true
    }

    private var picker: some View {
        ScrollView {
            VStack(spacing: 16) {
                Text(text("route_arrive_title")).park(.headline, 700).multilineTextAlignment(.center)
                DatePicker(text("route_arrive_title"), selection: $time, displayedComponents: .hourAndMinute)
                    .datePickerStyle(.wheel)
                    .labelsHidden()
                PlainButton(filled: true, action: apply) { Text(text("route_ok")) }
                PlainButton(action: { open = false }) { Text(text("cancel")) }
            }
            .foregroundStyle(Sign.ink.color)
            .padding(20)
            .frame(maxWidth: .infinity)
        }
        .background(Sign.ground.color.ignoresSafeArea())
        .presentationDetents([.medium, .large])
    }

    private func apply() {
        open = false
        let c = Calendar.current.dateComponents([.hour, .minute], from: time)
        set(nextAt(Int(Date().timeIntervalSince1970), hour: c.hour ?? 0, minute: c.minute ?? 0))
    }
}

struct Warnings: View {
    let route: Route
    let pushShown: Bool
    let showPush: () -> Void

    private var severe: Bool { route.warn.contains { $0 == .danger || $0 == .dark || $0 == .darkEstimated || $0 == .late || $0 == .mountain || $0 == .closed } }

    var body: some View {
        if !route.warn.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                ForEach(route.warn, id: \.self) { warn in
                    if warn == .push && pushM(route) > 0 {
                        Button(action: showPush) { line(warn, link: true) }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("push.show")
                    } else {
                        line(warn, link: false).accessibilityElement(children: .combine)
                    }
                }
            }
            .padding(.horizontal, 4)
        }
    }

    private func words(_ warn: Warn) -> String {
        if warn == .push && pushM(route) >= 50 { return text("route_warn_push_dist", distance(pushM(route))) }
        return text("route_warn_\(warn.rawValue)")
    }

    private func line(_ warn: Warn, link: Bool) -> some View {
        HStack(alignment: .top, spacing: 16) {
            Icon("ic_warning", 20).foregroundStyle(severe ? Sign.rowan.color : Sign.ink.color)
            VStack(alignment: .leading, spacing: 4) {
                Text(words(warn)).park(severe ? .headline : .body, severe ? 700 : 450)
                if link {
                    Text(text(pushShown ? "route_push_all" : "route_push_show")).park(.headline, 700).foregroundStyle(Sign.water.color)
                }
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
    }
}

private func whyIcon(_ k: String) -> String? {
    switch k {
    case "sea": "ic_sea"
    case "promenade": "ic_beach"
    case "water": "ic_waves"
    case "forest": "ic_forest"
    case "green": "ic_green"
    case "historic": "ic_historic"
    case "view": "ic_view"
    case "quiet": "ic_quiet"
    case "shade": "ic_shade"
    case "lit", "lit_estimated": "ic_lit"
    default: nil
    }
}

private struct DetailRow: Identifiable {
    let id: Int
    let icon: String
    let title: String
    var sub: String? = nil
}

/// Reasons, scenery along the way, highlights and climb of the chosen route.
struct Details: View {
    let route: Route
    let round: Bool

    private var why: [DetailRow] {
        route.why.enumerated().compactMap { i, w in
            whyIcon(w.k).map { DetailRow(id: i, icon: $0, title: text("route_why_\(w.k)", distance(w.m))) }
        }
    }

    private var highlights: [DetailRow] {
        route.pois.enumerated().filter { !$0.element.name.trimmingCharacters(in: .whitespaces).isEmpty }.map { i, p in
            DetailRow(id: i, icon: placeIcon(p.kind), title: p.name, sub: text("route_after", distance(p.m)))
        }
    }

    var body: some View {
        if !why.isEmpty { section("route_why") { rows(why) } }
        section("route_course") { Course(route: route, round: round) }
        if !highlights.isEmpty { section("route_highlights") { rows(highlights) } }
        HStack(spacing: 16) {
            Icon("ic_elevation")
            Text(text("route_climb", height(route.upM), height(route.downM))).park()
        }
        .padding(.horizontal, 4)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("climb")
    }

    private func section<C: View>(_ title: String, @ViewBuilder _ content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(text(title)).park(.headline, 700).padding(.horizontal, 4).accessibilityAddTraits(.isHeader)
            content()
        }
    }

    private func rows(_ all: [DetailRow]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(all) { row in
                HStack(spacing: 16) {
                    Icon(row.icon)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(row.title).park()
                        if let sub = row.sub { Text(sub).park(.subheadline).foregroundStyle(Sign.post.color) }
                    }
                    Spacer(minLength: 0)
                }
                .frame(minHeight: 48)
                .padding(.horizontal, 4)
                .padding(.vertical, 4)
                .accessibilityElement(children: .combine)
            }
        }
    }
}

private func barHeight(_ beauty: Int) -> CGFloat { 0.2 + 0.8 * min(max(CGFloat(beauty - 25) / 60, 0), 1) }

/// The profile of the scenery from start to end: the higher and yellower, the more beautiful.
private struct Course: View {
    let route: Route
    let round: Bool

    private var spoken: String {
        let s = beautyShares(route.segs)
        return text("route_course_desc", distance(s.great), distance(s.nice), distance(s.plain))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            bars
            HStack {
                Text(text("route_from_start")).park(.caption1, 600)
                Spacer()
                Text(text(round ? "route_back" : "route_end")).park(.caption1, 600)
            }
            // In a row, or one below the other when the text is large.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 20) { legend }
                VStack(alignment: .leading, spacing: 4) { legend }
            }
            .padding(.top, 4)
        }
        .padding(.horizontal, 4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
        .accessibilityIdentifier("course")
    }

    private var bars: some View {
        Canvas { context, size in
            let total = route.segs.reduce(0) { $0 + $1.lenM }
            if total <= 0 { return }
            var done = 0.0
            for s in route.segs {
                let x = CGFloat(done / total) * size.width
                let w = CGFloat(s.lenM / total) * size.width
                let h = barHeight(s.beauty) * size.height
                context.fill(Path(CGRect(x: x, y: size.height - h, width: w + 0.5, height: h)), with: .color(beautyTone(s.beauty).color))
                done += s.lenM
            }
        }
        .frame(height: 56)
    }

    @ViewBuilder private var legend: some View {
        entry(30, "route_plain")
        entry(52, "route_nice")
        entry(85, "route_great")
    }

    private func entry(_ beauty: Int, _ label: String) -> some View {
        HStack(spacing: 8) {
            RoundedRectangle(cornerRadius: 2)
                .fill(beautyTone(beauty).color)
                .frame(width: 20, height: barHeight(beauty) * 18)
                .frame(height: 18, alignment: .bottom)
            Text(text(label)).park(.subheadline)
        }
    }
}
