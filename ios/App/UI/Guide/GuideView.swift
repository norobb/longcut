// Guidance over the map, the twin of ui/guide/GuideOverlay.kt: the turn plate on a post on top, what is left at the bottom.
import SwiftUI
import UIKit

private struct SharedRoute: Identifiable {
    let id = UUID()
    let route: Route
}

/// The real road sign: red ring and black number, or at 255 the black stripes that lift every limit.
/// It keeps its colours at night, like the sign beside the road. The twin of ui/sign/LimitDisc.kt.
private struct LimitDisc: View {
    let kmh: Int

    var body: some View {
        let ink = Color(uiColor: UIColor(hex: Sign.ink.light))
        let sheet = Color(uiColor: UIColor(hex: Sign.sheet.light))
        let rowan = Color(uiColor: UIColor(hex: Sign.rowan.light))
        let digits = "\(shown(kmh))"
        return Canvas { context, canvas in
            let s = canvas.width
            let c = s / 2
            func disc(_ r: CGFloat, _ color: Color) {
                context.fill(Path(ellipseIn: CGRect(x: c - r, y: c - r, width: 2 * r, height: 2 * r)), with: .color(color))
            }
            if kmh == 255 {
                disc(c, ink)
                disc(c * 0.95, sheet)
                var turned = context
                turned.translateBy(x: c, y: c)
                turned.rotate(by: .degrees(-45))
                for i in -2...2 {
                    let y = CGFloat(i) * s * 0.075
                    let half = sqrt(c * c * 0.92 - y * y)
                    var stripe = Path()
                    stripe.move(to: CGPoint(x: -half, y: y))
                    stripe.addLine(to: CGPoint(x: half, y: y))
                    turned.stroke(stripe, with: .color(ink), lineWidth: s * 0.035)
                }
                return
            }
            // The white rim lifts the ring off a dark map.
            disc(c, sheet)
            disc(c * 0.95, rowan)
            disc(c * 0.73, sheet)
            let font = parkFont(.body, 800, size: s * (digits.count > 2 ? 0.36 : 0.5))
            let number = context.resolve(Text(digits).font(Font(font as CTFont)).foregroundStyle(ink))
            // By the height of the digits; the line's box has more room above than below.
            let top = c + font.capHeight / 2 - number.firstBaseline(in: canvas)
            context.draw(number, at: CGPoint(x: c, y: top), anchor: .top)
        }
        .frame(width: 56, height: 56)
        .accessibilityElement()
        .accessibilityLabel(limitWords(kmh))
    }
}

private extension View {
    /// The ground at the bottom of the screen.
    func panel(land: Bool, low: Bool) -> some View {
        foregroundStyle(Sign.ink.color)
            .padding(.horizontal, 20)
            .padding(.vertical, low ? 8 : 16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                UnevenRoundedRectangle(topLeadingRadius: land ? 0 : 20, topTrailingRadius: 20)
                    .fill(Sign.sheet.color)
                    .ignoresSafeArea(edges: .bottom)
            }
    }
}

struct GuideView: View {
    let guide: Guide
    let state: GuideState
    let stops: StopSearch?
    /// What the plate on top and the panel below cover of the map.
    @Binding var inset: MapInset
    @Binding var following: Bool
    let find: (StopSearch) -> Void
    let stopAt: (Place) -> Void
    let end: () -> Void
    @State private var top = CGSize.zero
    @State private var bottom = CGSize.zero
    /// The first tap on "end" only changes the button, so that a pocket ends nothing.
    @State private var armed = false
    @State private var sharing: SharedRoute? = nil
    @State private var searching = false
    @ScaledMetric private var bigIcon: CGFloat = 72
    /// How wide "too fast" may stand beside the sign, as on Android.
    @ScaledMetric(relativeTo: .headline) private var tooFast: CGFloat = 96

    var body: some View {
        GeometryReader { box in
            layout(box.size)
        }
        .onChange(of: state.offer) { if let offer = state.offer { announce(offerSentence(offer)) } }
        .onChange(of: state.alert?.stage) { if let a = state.alert, a.stage != .passed { announce(text("drive_camera")) } }
        .sheet(item: $sharing) { shared in
            ShareSheet(core: guide.core, route: shared.route, title: state.session.to?.name ?? text("kind_round"),
                       profile: state.session.profile)
        }
        .sheet(isPresented: $searching) {
            StopsSheet(profile: state.session.profile) {
                searching = false
                find($0)
            }
        }
        .task(id: armed) {
            if !armed { return }
            // Whoever uses a screen reader needs longer than four seconds.
            try? await Task.sleep(for: .seconds(UIAccessibility.isVoiceOverRunning ? 15 : 4))
            if !Task.isCancelled { armed = false }
        }
    }

    private func announce(_ words: String) {
        AccessibilityNotification.Announcement(words).post()
    }

    @ViewBuilder private func layout(_ size: CGSize) -> some View {
        let land = size.width > size.height
        // A phone held sideways has little height: everything one size smaller.
        let low = size.height < 500
        if land {
            ZStack {
                column(land: true, low: low, height: size.height)
                    .frame(width: min(size.width * 0.48, 400))
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                // No room is left on the left: warning and offer stand top right, the rest bottom right.
                FitScroll(most: max(80, size.height - 140)) {
                    VStack(spacing: 8) { warnings }
                }
                .frame(width: 320)
                .padding(8)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                // Above the map attribution.
                extras
                    .frame(width: 320)
                    .padding(.bottom, 24)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            }
            .onChange(of: covered(land: true), initial: true) { apply(land: true) }
        } else {
            column(land: false, low: low, height: size.height)
                .frame(maxWidth: .infinity)
                .onChange(of: covered(land: false), initial: true) { apply(land: false) }
        }
    }

    private func covered(land: Bool) -> MapInset {
        if land { return MapInset(left: max(top.width, bottom.width), top: 0, bottom: 0) }
        return MapInset(left: 0, top: top.height, bottom: bottom.height)
    }

    private func apply(land: Bool) {
        if top != .zero && bottom != .zero { inset = covered(land: land) }
    }

    private func column(land: Bool, low: Bool, height: CGFloat) -> some View {
        VStack(spacing: 0) {
            FitScroll(most: max(120, height - bottom.height - 8)) { signpost(land: land, low: low) }
                .frame(maxWidth: 600)
                .onGeometryChange(for: CGSize.self) { $0.size } action: { top = $0 }
            Spacer(minLength: 0)
            VStack(spacing: 0) {
                if !land { extras }
                if let stops {
                    StopsPanel(search: stops, m: state.view?.state.m ?? 0, most: height * (land ? 0.6 : 0.4), onStop: stopAt) { following = true }
                        .panel(land: land, low: low)
                } else {
                    controls(land: land, low: low)
                }
            }
            .frame(maxWidth: 600)
            .onGeometryChange(for: CGSize.self) { $0.size } action: { bottom = $0 }
        }
    }

    // MARK: Signpost

    private func signpost(land: Bool, low: Bool) -> some View {
        VStack(spacing: 8) {
            plate(turnSign(state), low: low)
            if state.view?.offRoute == true && !state.approaching {
                note { Text(text("guide_way_back")).park(.headline, 600) }
            }
            if let about = turnNote(state) { turnDetails(about, low: low) }
            if state.weakGps {
                note { strip("ic_gps", text("guide_weak_gps")) }
            }
            if let closing = state.closing {
                note { strip("ic_clock", closing) }
            }
            if state.failed {
                note { strip("ic_warning", text("err_internal")) }
            }
            if !land { warnings }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
    }

    private func plate(_ sign: TurnSign, low: Bool) -> some View {
        let fill: Tone = sign.look == .blaze ? Sign.blaze : sign.look == .now ? Sign.ink : Sign.rowan
        let ink: Tone = sign.look == .blaze ? Sign.onBlaze : Sign.ground
        let style: UIFont.TextStyle = sign.icon == nil ? .title2 : .largeTitle
        let size = low ? min(bigIcon, 48) : min(bigIcon, 96)
        return Plate(point: sign.point, fill: fill, ink: ink) {
            if let icon = sign.icon {
                Icon(icon, size).rotationEffect(.degrees(sign.angle))
            }
            VStack(alignment: .leading, spacing: 0) {
                // A long way to the start in large type must shrink, not break.
                Text(sign.big)
                    .park(style, 800, most: low ? 1.1 : 1.3)
                    .monospacedDigit()
                    .lineLimit(sign.icon == nil ? nil : 1)
                    .minimumScaleFactor(sign.icon == nil ? 1 : 0.4)
                if !sign.action.isEmpty {
                    Text(sign.action)
                        .park(low ? .headline : .title2, 600, most: low ? 1.1 : 1.3)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
        .accessibilityIdentifier("turnPlate")
    }

    /// Plain ground below the plate.
    private func note<C: View>(border: Color? = nil, @ViewBuilder _ content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 6) { content() }
            .foregroundStyle(Sign.ink.color)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Sign.sheet.color, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(border ?? Color.clear, lineWidth: 3))
    }

    private func turnDetails(_ about: TurnNote, low: Bool) -> some View {
        note {
            if let street = about.street {
                Text(street).park(low ? .headline : .title2, 700, most: 1.5)
            }
            if let destination = about.destination {
                Text(destination).park(.headline, 600, most: 1.5)
            }
            if let next = about.then { then(next) }
            if let here = about.here { strip("ic_warning", here) }
        }
    }

    private func then(_ next: Step) -> some View {
        HStack(spacing: 8) {
            Text(text("guide_then")).park(.headline, 600, most: 1.5)
            Icon(next.icon, 32)
            Text(turnText(next)).park(.headline, 600, most: 1.5)
        }
        .accessibilityElement(children: .combine)
    }

    private func strip(_ icon: String, _ words: String) -> some View {
        HStack(spacing: 12) {
            Icon(icon, 28)
            Text(words).park(.headline, 600)
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: Warnings

    /// What must not wait: a camera ahead and a suggested other way.
    @ViewBuilder private var warnings: some View {
        if let alert = state.alert, alert.stage != .passed { cameraSign(alert) }
        if let offer = state.offer { offerSign(offer) }
    }

    private func cameraSign(_ a: CameraAlert) -> some View {
        let limit: String? = a.camera.limitKmh > 0 ? "\(text("drive_limit")) \(shown(a.camera.limitKmh))" : nil
        let line = [distance(a.distanceM), limit].compactMap { $0 }.joined(separator: ", ")
        return note(border: Sign.rowan.color) {
            Text(text("drive_camera")).park(.title2, 800)
            Text(line).park(.title3, 700)
            if a.speeding { Text(text("drive_too_fast")).park(.title3, 700).foregroundStyle(Sign.rowan.color) }
        }
        .accessibilityElement(children: .combine)
    }

    private func offerSign(_ offer: Offer) -> some View {
        note {
            Text(offerSentence(offer)).park(.headline, 600)
            Button { guide.answer(true) } label: {
                Plate { Text(text("drive_take")).park(.headline, 700) }
            }
            .buttonStyle(PlateStyle())
            PlainButton(action: { guide.answer(false) }) {
                Text(text("drive_keep")).frame(maxWidth: .infinity)
            }
        }
    }

    // MARK: Above the controls

    private var extras: some View {
        HStack(alignment: .bottom, spacing: 12) {
            if let sign = speedSign(state) { speed(sign).layoutPriority(sign.disc == nil ? 0 : 1) }
            VStack(alignment: .trailing, spacing: 12) {
                if stops == nil && state.session.swappable {
                    MapButton(icon: "ic_search", label: "stop_search") { searching = true }
                        .accessibilityIdentifier("stops")
                }
                if !following {
                    // Beside speed and limit the words may not fit; then the icon alone, before a word breaks apart.
                    ViewThatFits(in: .horizontal) {
                        centreButton(words: true)
                        centreButton(words: false)
                    }
                }
                if let ahead = poiAhead(state) { highlight(ahead.poi, ahead.inM) }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .padding(12)
    }

    private func centreButton(words: Bool) -> some View {
        PlainButton(filled: true, action: { following = true }) {
            Icon("ic_locate")
            if words { Text(text("guide_center")) }
        }
        .accessibilityLabel(text("guide_center"))
        .accessibilityIdentifier("center")
    }

    private func highlight(_ poi: RoutePoi, _ inM: Double) -> some View {
        HStack(spacing: 12) {
            Icon(placeIcon(poi.kind), 32)
            VStack(alignment: .leading, spacing: 0) {
                Text(poi.name).park(.headline, 600)
                if inM >= 15 { Text(text("guide_poi_in", distance(inM))).park(.body) }
            }
        }
        .foregroundStyle(Sign.ink.color)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(Sign.sheet.color, in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
    }

    /// Too fast also stands there as words, not only as a colour.
    private func speed(_ sign: SpeedSign) -> some View {
        HStack(alignment: .bottom, spacing: 8) {
            VStack(alignment: .leading, spacing: 0) {
                Text("\(sign.speed)").park(.largeTitle, 800, most: 1.3).monospacedDigit().fixedSize()
                Text(text(speedUnit)).park(.subheadline, 700, most: 1.3).fixedSize()
                if let limit = sign.limit { Text(limit).park(.headline, 600, most: 1.3) }
                if sign.over { Text(text("drive_too_fast")).park(.headline, 700, most: 1.3).frame(maxWidth: wrapped(sign), alignment: .leading) }
            }
            .foregroundStyle(sign.over ? Sign.ground.color : Sign.ink.color)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .background(sign.over ? Sign.rowan.color : Sign.sheet.color, in: RoundedRectangle(cornerRadius: 12))
            if let disc = sign.disc { LimitDisc(kmh: disc) }
        }
        .accessibilityElement(children: .combine)
    }

    /// Beside the sign long words wrap rather than crush the rest. Short ones get no frame: it would only widen them.
    private func wrapped(_ sign: SpeedSign) -> CGFloat? {
        let wide = (text("drive_too_fast") as NSString).size(withAttributes: [.font: parkFont(.headline, 700)]).width > 96
        return sign.disc != nil && wide ? min(tooFast, 96 * 1.3) : nil
    }

    // MARK: Controls

    /// Near the thumb: how far still, sound, end.
    private func controls(land: Bool, low: Bool) -> some View {
        VStack(alignment: .leading, spacing: low ? 4 : 16) {
            if let view = state.view {
                // Side by side, or stacked when the text is large.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 16) { numbers(view, low: low) }
                    VStack(alignment: .leading, spacing: 4) { numbers(view, low: low) }
                }
            }
            HStack(spacing: 12) {
                voiceButton
                // While "end now" waits for its second tap it needs the room.
                if !armed { shareButton }
                Spacer(minLength: 0)
                endButton
            }
        }
        .panel(land: land, low: low)
    }

    @ViewBuilder private func numbers(_ view: NavView, low: Bool) -> some View {
        let arrival = clock(Int((Date().timeIntervalSince1970 + view.leftS) * 1000))
        value(minutes(view.leftS), "guide_left_time", low: low)
        Spacer(minLength: 0)
        value(arrival, "guide_arrival", low: low)
        Spacer(minLength: 0)
        value(distance(view.leftM), "guide_left_dist", low: low)
    }

    private func value(_ number: String, _ label: String, low: Bool) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(number).park(low ? .title3 : .title2, 800, most: low ? 1.1 : 1.4).monospacedDigit()
            Text(text(label)).park(.subheadline, 450, most: 1.4).foregroundStyle(Sign.post.color)
        }
        .lineLimit(1)
        .accessibilityElement(children: .combine)
    }

    /// Tap: on or off, keeping what was chosen. Held: all, warnings only or off.
    private var voiceButton: some View {
        PlainButton(action: { guide.voice(!state.voice) }) {
            Icon(state.voice ? "ic_voice" : "ic_mute", 28)
        }
        .accessibilityLabel(text(state.voice ? "guide_voice_off" : "guide_voice_on"))
        .accessibilityIdentifier("voice")
        .contextMenu {
            ForEach(VoiceMode.allCases, id: \.self) { mode in
                Button(text("drive_voice_\(mode.rawValue)")) { guide.voiceMode(mode) }
            }
        }
    }

    private var shareButton: some View {
        PlainButton(action: { Task { await share() } }) { Icon("ic_share", 28) }
            .accessibilityLabel(text("share_link"))
            .accessibilityIdentifier("share")
    }

    /// The way there is this phone's own: what gets passed on is the shared route after it.
    private func share() async {
        let session = state.session
        if session.lead <= 0 {
            sharing = SharedRoute(route: session.route)
            return
        }
        // A metre more, so the turn into the shared route stays behind.
        guard let code = try? await guide.core.share(ShareReq(route: session.route, profile: session.profile, fromM: session.lead + 1)),
              let trip = try? await guide.core.openShare(code) else { return }
        sharing = SharedRoute(route: trip.route)
    }

    private var endButton: some View {
        PlainButton(danger: true, filled: armed, action: { if armed { end() } else { armed = true } }) {
            Icon("ic_close", 24)
            Text(text(armed ? "guide_end_confirm" : "guide_end"))
                .frame(minWidth: 80)
        }
        .accessibilityIdentifier("end")
    }
}
