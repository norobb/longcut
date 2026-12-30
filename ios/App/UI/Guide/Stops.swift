// Places to stop at while guided: what to look for, then what lies on the way. The stops of ui/guide/Steps.kt.
import SwiftUI

/// In words or by kind.
struct StopsSheet: View {
    let profile: Profile
    let find: (StopSearch) -> Void
    @State private var words = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                Text(text("stop_search")).park(.title2, 800).accessibilityAddTraits(.isHeader)
                HStack(spacing: 4) {
                    Icon("ic_search")
                    TextField(text("stop_search"), text: $words)
                        .park()
                        .submitLabel(.search)
                        .onSubmit {
                            let q = words.trimmingCharacters(in: .whitespaces)
                            if !q.isEmpty { find(StopSearch(q: q)) }
                        }
                        .onChange(of: words) { if words.count > 80 { words = String(words.prefix(80)) } }
                        .padding(.leading, 8)
                        .frame(minHeight: 56)
                        .accessibilityIdentifier("stops.words")
                }
                .padding(.horizontal, 14)
                .background(Sign.sheet.color, in: RoundedRectangle(cornerRadius: 12))
                ForEach(stopKinds(profile), id: \.self) { kind in
                    LinkRow(icon: kind.icon, title: text(kind.label)) { find(StopSearch(kind: kind)) }
                        .accessibilityIdentifier("stops.\(kind.rawValue)")
                }
            }
            .foregroundStyle(Sign.ink.color)
            .padding(20)
        }
        .background(Sign.ground.color.ignoresSafeArea())
        .presentationDetents([.medium, .large])
    }
}

/// Below the map that shows the hits too. A row becomes a stop, as its mark does.
struct StopsPanel: View {
    let search: StopSearch
    /// Metres from the start of the route to here.
    let m: Double
    let most: CGFloat
    let onStop: (Place) -> Void
    let close: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(search.kind.map { text($0.label) } ?? search.q)
                    .park(.title2, 800, most: 1.3)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityAddTraits(.isHeader)
                IconTap(icon: "ic_close", label: "close", action: close).accessibilityIdentifier("stops.close")
            }
            if !search.done {
                Waiting().frame(maxWidth: .infinity).padding(24)
            } else if let none {
                Text(none).park(.headline, 600).padding(.bottom, 8)
            } else {
                Text(text("stop_hint")).park(.subheadline).foregroundStyle(Sign.post.color)
                FitScroll(most: most) {
                    VStack(spacing: 0) {
                        ForEach(search.found ?? [], id: \.place.id) { stop in
                            LinkRow(icon: placeIcon(stop.place.kind), title: stop.place.title,
                                    detail: stopLines(stop, m).joined(separator: "\n")) { onStop(stop.place) }
                                .accessibilityIdentifier("stops.hit")
                        }
                    }
                }
            }
        }
        .onChange(of: search.done) { if search.done, let none { AccessibilityNotification.Announcement(none).post() } }
    }

    /// Why there is nothing to list.
    private var none: String? {
        guard let found = search.found else { return text("stop_unsearched") }
        return found.isEmpty ? text("car_none_ahead") : nil
    }
}
