// The settings, the twin of ui/settings/SettingsPage.kt. Android Auto and the channel of builds have no place on iOS.
import AuthenticationServices
import SwiftUI
import UIKit

let featKeys: [Int: String] = [
    Feat.sea: "settings_feat_sea", Feat.water: "settings_feat_water", Feat.green: "settings_feat_green",
    Feat.forest: "settings_feat_forest", Feat.historic: "settings_feat_historic", Feat.view: "settings_feat_view",
    Feat.quiet: "settings_feat_quiet", Feat.treeShade: "settings_feat_tree_shade", Feat.canyon: "settings_feat_canyon",
    Feat.lively: "settings_feat_lively", Feat.remote: "settings_feat_remote", Feat.ugly: "settings_feat_ugly",
]

private func names(_ feats: [Int]) -> String { feats.compactMap { featKeys[$0] }.map { text($0) }.joined(separator: ", ") }

struct SettingsPage: View {
    let model: AppModel
    @State private var confirm = false
    @State private var taps = 0
    /// The picture of the Google account that could not be loaded.
    @State private var noPicture: String? = nil
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.openURL) private var openURL
    @Environment(\.webAuthenticationSession) private var signInPage

    private var settings: Settings { model.store.settings }

    var body: some View {
        ListPage(title: text("settings_title")) {
            taste
            shown
            internet
            guidance
            if !GOOGLE_CLIENT_ID.isEmpty { google }
            learned
            app
            privacy
            updates
            about
        }
        .alert(text("settings_reset_title"), isPresented: $confirm) {
            Button(text("settings_reset_confirm"), role: .destructive) { reset() }
            Button(text("cancel"), role: .cancel) {}
        } message: {
            Text(text("settings_reset_text"))
        }
    }

    // MARK: Taste

    @ViewBuilder private var taste: some View {
        PageHeader(title: text("settings_profile"))
        let large = typeSize.isAccessibilitySize
        let options = Profile.allCases.map { Option(value: $0, label: text($0.label), icon: $0.icon) }
        BoardPicker(options: options, selected: settings.profile, stacked: !large, column: large) { model.profile = $0 }
        PageHeader(title: text("settings_likes"))
        // The same likes as at the first start.
        ForEach(Like.allCases, id: \.self) { like in
            ToggleRow(title: text(like.label), on: settings.likes.contains(like)) { _ in
                model.update { $0.likes.formSymmetricDifference([like]) }
            }
        }
    }

    // MARK: Units and appearance

    @ViewBuilder private var shown: some View {
        PageHeader(title: text("settings_units"))
        BoardPicker(options: unitOptions, selected: settings.units, column: true) { u in model.update { $0.units = u } }
        PageHeader(title: text("settings_appearance"))
        BoardPicker(options: looks, selected: settings.appearance, column: typeSize.isAccessibilitySize) { a in
            model.update { $0.appearance = a }
        }
    }

    private var unitOptions: [Option<Units>] {
        let keys = ["settings_units_auto", "settings_units_km", "settings_units_ft", "settings_units_yd"]
        return zip(Units.allCases, keys).map { Option(value: $0, label: text($1)) }
    }

    private var looks: [Option<Appearance>] {
        Appearance.allCases.map { Option(value: $0, label: text("appearance_\($0.rawValue)")) }
    }

    // MARK: Internet

    @ViewBuilder private var internet: some View {
        PageHeader(title: text("settings_internet"))
        toggle("live_map", "live_hint", \.onlineMap)
        toggle("settings_online", "settings_online_hint", \.onlineSearch)
        toggle("settings_places", "settings_places_hint", \.onlinePlaces)
        toggle("settings_auto_update", "settings_auto_update_hint", \.autoUpdate)
        toggle("settings_auto_regions", "settings_auto_regions_hint", \.autoRegions)
    }

    private func toggle(_ title: String, _ hint: String, _ key: WritableKeyPath<Settings, Bool>) -> some View {
        ToggleRow(title: text(title), detail: text(hint), on: settings[keyPath: key]) { v in
            model.update { $0[keyPath: key] = v }
        }
    }

    // MARK: Guidance and what was learnt

    @ViewBuilder private var guidance: some View {
        PageHeader(title: text("settings_guidance"))
        LinkRow(icon: "ic_car", title: text("drive_title"), detail: text("drive_what")) { model.open(.drive) }
            .accessibilityIdentifier("settings.drive")
    }

    // MARK: Google account

    @ViewBuilder private var google: some View {
        let g = model.google
        PageHeader(title: text("google_title")).onAppear { g.load() }
        if let account = model.store.google {
            HStack(spacing: 16) {
                if account.picture.isEmpty || noPicture == account.picture {
                    Icon("ic_contact")
                } else {
                    RemotePhoto(url: account.picture, label: "") { noPicture = account.picture }
                        // Another account brings another picture; the view would keep the one it has.
                        .id(account.picture)
                        .frame(width: 40, height: 40)
                        .clipShape(Circle())
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(account.name).park(.headline, 700)
                    Text(account.email).park(.subheadline).foregroundStyle(Sign.post.color)
                }
            }
            .row()
            .accessibilityElement(children: .combine)
            if g.noCalendar { ask("ic_warning", "google_no_calendar", "google_calendar_ask") }
            LinkRow(icon: "ic_close", title: text("google_sign_out")) { g.signOut() }
        } else {
            ask("ic_contact", "google_sign_in", "google_what")
        }
    }

    private func ask(_ icon: String, _ title: String, _ detail: String) -> some View {
        let g = model.google
        return LinkRow(icon: icon, title: text(title), detail: text(g.error ?? detail)) {
            g.signIn { url in
                do {
                    return try await signInPage.authenticate(using: url, callbackURLScheme: googleScheme())
                } catch ASWebAuthenticationSessionError.canceledLogin {
                    return nil
                }
            }
        }
        .disabled(g.busy)
        .opacity(g.busy ? 0.45 : 1)
        .onChange(of: g.error) { if let error = g.error { AccessibilityNotification.Announcement(text(error)).post() } }
    }

    @ViewBuilder private var learned: some View {
        let found = learnedFeats(zip(settings.learned, settings.pictures).map { $0 + $1 / 2 })
        let any = !found.more.isEmpty || !found.less.isEmpty
        PageHeader(title: text("settings_learned"))
        VStack(alignment: .leading, spacing: 4) {
            if !any { Text(text("settings_learned_nothing")).park(.headline, 700) }
            if !found.more.isEmpty { Text(text("settings_learned_more", names(found.more))).park(.headline, 700) }
            if !found.less.isEmpty { Text(text("settings_learned_less", names(found.less))).park(.headline, 700) }
            Text(text(any ? "settings_learned_how" : "settings_learned_nothing_hint")).park(.subheadline).foregroundStyle(Sign.post.color)
        }
        .row()
        if any {
            LinkRow(icon: "ic_refresh", title: text("settings_reset")) { confirm = true }
        }
    }

    private func reset() {
        let none = [Float](repeating: 0, count: Feat.count)
        model.update {
            $0.learned = none
            $0.pictures = none
        }
    }

    // MARK: App

    /// The language iOS runs the app in, named in itself.
    private var language: String {
        let locale = Locale(identifier: appLanguage)
        let name = locale.localizedString(forLanguageCode: appLanguage) ?? appLanguage
        return name.prefix(1).uppercased(with: locale) + name.dropFirst()
    }

    @ViewBuilder private var app: some View {
        PageHeader(title: text("settings_app"))
        let regions = model.metas.isEmpty ? text("settings_regions_none") : model.metas.map(\.name).joined(separator: ", ")
        LinkRow(icon: "ic_map", title: text("settings_regions"), detail: regions) { model.open(.regions) }
        // iOS offers the choice per app on the app's own page, once the phone knows a second language.
        LinkRow(icon: "ic_language", title: text("settings_language"), detail: language, trail: "ic_open") {
            if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
        }
        LinkRow(icon: "ic_lock", title: text("ai_title")) { model.open(.keys) }
        LinkRow(icon: "ic_refresh", title: text("welcome_replay")) { model.replayWelcome() }
    }

    @ViewBuilder private var privacy: some View {
        PageHeader(title: text("settings_privacy"))
        HStack(alignment: .top, spacing: 16) {
            Icon("ic_lock")
            Text(text("settings_privacy_text")).park()
        }
        .row()
    }

    // MARK: Updates

    private var updateSays: String? {
        switch model.updater.state {
        case .idle: nil
        case .checking: text("update_checking")
        case .current: text("update_current")
        case .available(let release): text("update_available", release.version)
        case .failed: text("update_err_net")
        }
    }

    @ViewBuilder private var updates: some View {
        PageHeader(title: text("update_section"))
        LinkRow(icon: "ic_download", title: text("update_check"), detail: updateSays) { model.checkUpdate(manual: true) }
            .accessibilityIdentifier("settings.update")
    }

    // MARK: About

    @ViewBuilder private var about: some View {
        PageHeader(title: text("settings_about"))
        LinkRow(icon: "ic_info", title: text("settings_sources")) { model.open(.sources) }
            .accessibilityIdentifier("settings.sources")
        LinkRow(icon: "ic_warning", title: text("report_title")) { model.open(.report()) }
            .accessibilityIdentifier("settings.report")
        // Seven taps open the signpost to the stars.
        LinkRow(icon: "ic_route", title: text("settings_version"), detail: SHOWN_VERSION) {
            taps += 1
            if taps >= 7 {
                taps = 0
                model.open(.egg)
            }
        }
        .accessibilityIdentifier("settings.version")
    }
}
