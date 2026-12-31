// The first start, the twin of ui/welcome/Welcome.kt: shown until `settings.welcomed`.
import SwiftUI

struct WelcomePage: View {
    let model: AppModel
    @State private var step = 0
    @State private var examples: [Example]? = nil
    @State private var forward = true
    @Environment(\.accessibilityReduceMotion) private var still
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.verticalSizeClass) private var height

    private var settings: Settings { model.store.settings }
    private var noTaste: Bool { settings.taste.allSatisfy { $0 == 0 } }
    private var hasKey: Bool { model.ai != nil || model.tomtom != nil }

    var body: some View {
        GeometryReader { screen in
            let wide = screen.size.width >= 600 && screen.size.width > screen.size.height
            HStack(spacing: 0) {
                if wide { WayArt(walked: Double(step + 1) / Double(WELCOME_STEPS)).padding(16) }
                column(art: !wide).frame(maxWidth: wide ? .infinity : 600)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .foregroundStyle(Sign.ink.color)
        .background(Sign.ground.color.ignoresSafeArea())
        .task(id: model.metas.map(\.id) + [settings.profile.rawValue]) { examples = await model.examples() }
    }

    private func column(art: Bool) -> some View {
        VStack(spacing: 0) {
            header
            ScrollView {
                VStack(alignment: .leading, spacing: 16) { page(art: art) }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 24)
                    .padding(.vertical, 8)
            }
            // A new page starts at its top.
            .id(step)
            .transition(still ? .opacity : .move(edge: forward ? .trailing : .leading).combined(with: .opacity))
            next
        }
    }

    // MARK: Header

    private var header: some View {
        HStack(spacing: 8) {
            if step > 0 {
                IconTap(icon: "ic_back", label: "back") { go(step - 1) }
            } else {
                Color.clear.frame(width: 12, height: 12)
            }
            marks
            if step < WELCOME_STEPS - 1 {
                Button { model.endWelcome() } label: {
                    Text(text("welcome_skip_all")).park(.headline, 600).frame(minWidth: 48, minHeight: 48)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("welcome.skip")
            }
        }
        .padding(.horizontal, 12)
        .frame(minHeight: 64)
    }

    /// Waymarks: the walked ones are filled, the open ones only outlined.
    private var marks: some View {
        HStack(spacing: 4) {
            ForEach(0..<WELCOME_STEPS, id: \.self) { i in
                RoundedRectangle(cornerRadius: 2)
                    .fill(i <= step ? Sign.blaze.color : Color.clear)
                    .overlay(RoundedRectangle(cornerRadius: 2).strokeBorder(Sign.post.color, lineWidth: 1))
                    .frame(height: 8)
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(text("welcome_step", step + 1, WELCOME_STEPS))
    }

    private var next: some View {
        Button {
            if step == WELCOME_STEPS - 1 { model.endWelcome() } else { go(step + 1) }
        } label: {
            Plate {
                Text(text(welcomeNext(step, noTaste: noTaste, noRegion: model.metas.isEmpty && !settings.onlineMap, hasKey: hasKey)))
                    .park(.headline, 700)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
            }
        }
        .buttonStyle(PlateStyle())
        .accessibilityIdentifier("welcome.next")
        .padding(.horizontal, 24)
        .padding(.vertical, 12)
    }

    private func go(_ to: Int) {
        forward = to > step
        withAnimation(still ? nil : .sheet) { step = to }
    }

    // MARK: Steps

    @ViewBuilder private func page(art: Bool) -> some View {
        switch step {
        case 0: profileStep(art: art)
        case 1: likesStep
        case 2: PracticeStep(examples: examples)
        case 3: wishStep
        case 4: moreStep
        case 5: regionStep
        case 6: keyStep
        default: locationStep(art: art)
        }
    }

    @ViewBuilder private func profileStep(art: Bool) -> some View {
        // At large text the picture makes room for the choice.
        if art { WayArt(walked: 1).aspectRatio(typeSize.isAccessibilitySize ? 2.2 : 1.25, contentMode: .fit) }
        WelcomeHead(title: "welcome_profile_title", words: "welcome_profile_body")
        VStack(spacing: 2) {
            ForEach(Profile.allCases, id: \.self) { profileRow($0) }
        }
    }

    private func profileRow(_ p: Profile) -> some View {
        let on = p == settings.profile
        return Button { model.profile = p } label: {
            HStack(spacing: 16) {
                Icon(p.icon)
                Text(text(p.label)).park(.title3, 700).multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                Icon("ic_check").opacity(on ? 1 : 0)
            }
            .frame(minHeight: 48)
            .row()
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    @ViewBuilder private var likesStep: some View {
        WelcomeHead(title: "welcome_likes_title", words: "welcome_likes_body")
        TastePairs { weights in model.update { $0.pictures = weights } }
        VStack(spacing: 0) {
            ForEach(Like.allCases, id: \.self) { like in
                SwitchRow(label: text(like.label), on: Binding(get: { settings.likes.contains(like) }, set: { _ in
                    model.update { $0.likes.formSymmetricDifference([like]) }
                }))
            }
        }
        tasteBars
    }

    /// The weights the core reckons with, as they stand.
    private var tasteBars: some View {
        let taste = settings.taste
        let set = taste.indices.filter { taste[$0] > 0 }
        return VStack(alignment: .leading, spacing: 8) {
            Text(text(set.isEmpty ? "welcome_taste_none" : "welcome_taste_title")).park(.headline, 700)
            ForEach(set, id: \.self) { f in tasteBar(f, taste[f]) }
        }
    }

    private func tasteBar(_ feat: Int, _ weight: Float) -> some View {
        let name = text(featKeys[feat] ?? "")
        return VStack(alignment: .leading, spacing: 2) {
            Text(name).park(.subheadline)
            GeometryReader { box in
                ZStack(alignment: .leading) {
                    Sign.sheetHigh.color
                    Sign.blaze.color.frame(width: box.size.width * CGFloat(weight))
                }
            }
            .frame(height: 8)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(text("welcome_taste_spoken", name, Int((weight * 100).rounded())))
    }

    /// The wish about a way, shown where it sits later: right below the destination.
    @ViewBuilder private var wishStep: some View {
        let ask = settings.profile == .foot ? "way_wish_ask" : "way_wish_ask_ride"
        WelcomeHead(title: ask, words: "welcome_wish_body")
        VStack(alignment: .leading, spacing: 12) {
            feature("ic_place", "welcome_wish_dest")
            feature("ic_route", ask)
                .padding(12)
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(Sign.post.color, lineWidth: 2))
        }
        .padding(16)
        .background(Sign.sheet.color, in: RoundedRectangle(cornerRadius: 20))
        Text(text("welcome_wish_examples")).park()
        Text(text("way_wish_simple")).park(.subheadline).foregroundStyle(Sign.post.color)
    }

    @ViewBuilder private var moreStep: some View {
        WelcomeHead(title: "welcome_more_title", words: "welcome_more_body")
        feature("ic_loop", "welcome_more_round")
        feature("ic_place", "welcome_more_point")
        feature("ic_home", "welcome_more_places")
        feature("ic_voice", "welcome_more_guide")
        feature("ic_share", "welcome_more_share")
        feature("ic_warning", "welcome_more_avoid")
    }

    private func feature(_ icon: String, _ words: String) -> some View {
        HStack(alignment: .top, spacing: 16) {
            Icon(icon)
            Text(text(words)).park().frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder private var regionStep: some View {
        WelcomeHead(title: "welcome_region_title", words: "welcome_region_body")
        feature("ic_download", "welcome_region_offline")
        feature("ic_route", "welcome_region_routes")
        feature("ic_voice", "welcome_region_voice")
        feature("ic_clock", "welcome_region_wait")
        feature("ic_search", "welcome_region_find")
        feature("ic_lock", "welcome_region_private")
        RegionList(model: model)
        Text(text("welcome_region_fallback")).park()
        ToggleRow(title: text("live_map"), detail: text("live_hint"), on: settings.onlineMap) { v in model.update { $0.onlineMap = v } }
    }

    @ViewBuilder private var keyStep: some View {
        WelcomeHead(title: "welcome_keys_title", words: "welcome_keys_body")
        Text(text("welcome_keys_without")).park()
        PlainButton(action: { model.open(.keys) }) {
            Text(text(hasKey ? "welcome_keys_change" : "welcome_keys_open")).frame(maxWidth: .infinity)
        }
    }

    // MARK: Location

    @ViewBuilder private func locationStep(art: Bool) -> some View {
        if art && height != .compact { WayArt(walked: 1).aspectRatio(1.8, contentMode: .fit) }
        WelcomeHead(title: "welcome_permission_title", words: "welcome_permission_body")
        let status = model.location.status
        let asked = status != .notDetermined
        let allowed = model.location.allowed
        HStack(alignment: .top, spacing: 16) {
            Icon("ic_locate")
            VStack(alignment: .leading, spacing: 4) {
                Text(text("welcome_location")).park(.headline, 700)
                Text(text(asked && !allowed ? "welcome_location_denied" : "welcome_location_why"))
                    .park(.subheadline).foregroundStyle(Sign.post.color)
                if allowed {
                    HStack(spacing: 8) {
                        Icon("ic_check")
                        Text(text("welcome_granted")).park(.headline, 700)
                    }
                    .frame(minHeight: 48)
                    if model.location.reduced { Text(text("welcome_location_reduced")).park(.subheadline) }
                } else if !asked {
                    PlainButton(action: { model.location.ask() }) { Text(text("welcome_location_allow")) }
                        .accessibilityIdentifier("welcome.location")
                }
            }
        }
    }
}

struct WelcomeHead: View {
    /// String keys.
    let title: String
    let words: String
    @Environment(\.verticalSizeClass) private var height

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            // Across, height is scarce.
            Text(text(title)).park(height == .compact ? .title2 : .largeTitle, 800).accessibilityAddTraits(.isHeader)
            Text(text(words)).park().foregroundStyle(Sign.post.color)
        }
        .fixedSize(horizontal: false, vertical: true)
    }
}
