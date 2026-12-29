// "How do you want to go?": a wish in words for the planned way, and what of it now counts.
// The twin of ui/route/WayWish.kt.
import SwiftUI

struct WayWishRow: View {
    let model: AppModel
    let plan: Plan
    let opened: (Bool) -> Void
    @State private var open = false
    @State private var words = ""
    @State private var busy = false
    @State private var said: String? = nil
    @State private var job: Task<Void, Never>? = nil
    @FocusState private var typing: Bool

    private var ask: String { model.profile == .foot ? "way_wish_ask" : "way_wish_ask_ride" }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if open { field } else {
                PlainButton(action: { show(true) }) {
                    Icon("ic_route", 20)
                    Text(text(ask)).frame(maxWidth: .infinity, alignment: .leading)
                }
                    .accessibilityIdentifier("wish")
            }
            wished
        }
    }

    private func show(_ on: Bool) {
        open = on
        opened(on)
    }

    private var blank: Bool { words.trimmingCharacters(in: .whitespaces).isEmpty }

    private func send() {
        if blank || busy { return }
        busy = true
        said = nil
        let asked = words
        job = Task {
            let answer = await model.wishWay(asked)
            busy = false
            if Task.isCancelled { return }
            said = answer
            if answer == nil {
                words = ""
                show(false)
            }
        }
    }

    private var field: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(text(ask)).park(.headline, 700)
            HStack(spacing: 4) {
                TextField(text("way_wish_example"), text: $words)
                    .park()
                    .focused($typing)
                    .submitLabel(.send)
                    .onSubmit { send() }
                    .padding(.horizontal, 14)
                    .frame(minHeight: 56)
                    .background(Sign.sheet.color, in: RoundedRectangle(cornerRadius: 12))
                    .accessibilityLabel(text(ask))
                    .onChange(of: words) {
                        if words.count > 500 { words = String(words.prefix(500)) }
                        said = nil
                    }
                    .onAppear { typing = true }
                SpeechButton { words = $0 }
            }
            // What went wrong stands above the buttons: below them it would end up under the keyboard.
            if let said {
                Text(text(said)).park(.subheadline, 700)
            } else if let account = model.modelAccount, let service = Service.allCases.first(where: { $0.holds(account) }) {
                Text(text("way_wish_sends", text(service.title))).park(.footnote).foregroundStyle(Sign.post.color)
            }
            if busy {
                AiWaiting { job?.cancel(); busy = false }
            } else {
                HStack(spacing: 8) {
                    PlainButton(action: send) { Text(text("ai_wish_send")) }.disabled(blank)
                    PlainButton(action: { said = nil; show(false) }) { Text(text("cancel")) }
                }
            }
        }
    }

    /// What was wished for this way, each to be taken back on its own, and what of it cannot be had.
    @ViewBuilder private var wished: some View {
        // A round trip already shows its likes as switches.
        let likes = plan.roundMin == nil ? Like.allCases.filter { plan.likes.contains($0) } : []
        // Without a destination the last stop is the whole way.
        let stops = plan.to != nil || plan.via.count > 1 ? plan.via : []
        if !likes.isEmpty || !stops.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(likes, id: \.self) { like in chip(text(like.label)) { model.likeForTrip(like) } }
                    ForEach(Array(stops.enumerated()), id: \.offset) { i, stop in chip(stop.name) { model.dropVia(i) } }
                }
            }
        }
        if plan.status == .ready && plan.likes.contains(.sea) && !plan.routes.contains(where: { $0.why.contains { $0.k == "sea" } }) {
            Text(text("way_wish_no_sea")).park(.subheadline, 700)
        }
    }

    private func chip(_ name: String, _ remove: @escaping () -> Void) -> some View {
        PlainButton(action: remove) {
            Text(name).lineLimit(1)
            Icon("ic_close", 18)
        }
        .accessibilityLabel(text("ai_wish_remove_stop", name))
    }
}
