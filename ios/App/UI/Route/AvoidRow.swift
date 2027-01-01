// The roads to stay off, the twin of ui/route/AvoidRow.kt. While something is avoided the button
// names it, so that no odd way comes as a surprise.
import SwiftUI

struct AvoidRow: View {
    let avoid: Set<Avoid>
    let profile: Profile
    let toggle: (Avoid) -> Void
    @State private var open = false

    private var offered: [Avoid] { Avoid.allCases.filter { $0.fits(profile) } }
    private var names: String { offered.filter { avoid.contains($0) }.map { text("avoid_\($0.rawValue)") }.joined(separator: ", ") }

    var body: some View {
        PlainButton(action: { open = true }) {
            Text(names.isEmpty ? text("route_avoid") : text("route_avoiding", names))
        }
        .accessibilityIdentifier("avoid")
        .sheet(isPresented: $open) { switches }
    }

    private var switches: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 4) {
                Text(text("route_avoid")).park(.title2, 800).accessibilityAddTraits(.isHeader)
                ForEach(offered, id: \.self) { a in
                    SwitchRow(label: text("avoid_\(a.rawValue)"), on: Binding(get: { avoid.contains(a) }, set: { _ in toggle(a) }))
                }
                PlainButton(action: { open = false }) { Text(text("close")) }
            }
            .foregroundStyle(Sign.ink.color)
            .padding(20)
        }
        .background(Sign.ground.color.ignoresSafeArea())
        .presentationDetents([.medium, .large])
    }
}
