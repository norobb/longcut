// Sharing as a link or GPX file, the twin of ui/walk/ShareSheet.kt.
import SwiftUI
import UIKit

struct ShareSheet: View {
    let core: Core
    let route: Route
    let title: String
    let profile: Profile
    @State private var hideStart: Bool
    @State private var hideEnd: Bool
    @State private var failed = false
    @State private var sending: Sending? = nil
    /// nil while it is worked out: a long way takes too long for every redraw.
    @State private var shown: Shown? = nil

    /// `hide` = start and destination are hidden to begin with (own ways).
    init(core: Core, route: Route, title: String, profile: Profile, hide: Bool = false) {
        self.core = core
        self.route = route
        self.title = title
        self.profile = profile
        _hideStart = State(initialValue: hide)
        _hideEnd = State(initialValue: hide)
    }

    private var possible: Bool { shown?.possible ?? true }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text(text("share_title")).park(.title2, 800).accessibilityAddTraits(.isHeader)
                preview
                toggles
                Text(text(possible ? "share_hide_note" : "share_too_short")).park().foregroundStyle(Sign.post.color)
                if failed { Text(text("share_link_failed")).park().foregroundStyle(Sign.rowan.color) }
                buttons
            }
            .foregroundStyle(Sign.ink.color)
            .padding(24)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .background(Sign.ground.color.ignoresSafeArea())
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .sheet(item: $sending, onDismiss: removeFiles) { ActivityView(items: $0.items) }
        .onDisappear(perform: removeFiles)
        .task(id: [hideStart, hideEnd]) {
            let line = route.line, hideStart = hideStart, hideEnd = hideEnd
            let next = await offMain { Shown(line, hideStart, hideEnd) }
            if !Task.isCancelled { shown = next }
        }
    }

    private var preview: some View {
        TrimPreview(full: shown?.full ?? [], shared: shown?.shared ?? [])
            .frame(height: 160)
            .accessibilityElement()
            .accessibilityLabel(text(shown?.whole == true ? "share_preview_full" : "share_preview_cut"))
    }

    @ViewBuilder private var toggles: some View {
        if isLoop(route.line) {
            row("share_hide_both", Binding(get: { possible && (hideStart || hideEnd) }, set: { hideStart = $0; hideEnd = $0 }))
        } else {
            row("share_hide_start", Binding(get: { possible && hideStart }, set: { hideStart = $0 }))
            row("share_hide_end", Binding(get: { possible && hideEnd }, set: { hideEnd = $0 }))
        }
    }

    private func row(_ key: String, _ on: Binding<Bool>) -> some View {
        SwitchRow(label: text(key), on: on).disabled(!possible).opacity(possible ? 1 : 0.45)
    }

    private var buttons: some View {
        VStack(spacing: 12) {
            Button { Task { await link() } } label: {
                Plate {
                    Icon("ic_share")
                    Text(text("share_link")).park(.title3, 750).frame(maxWidth: .infinity)
                }
            }
            .buttonStyle(PlateStyle())
            .accessibilityIdentifier("share.link")
            PlainButton(action: { Task { await file() } }) { Text(text("share_gpx")).frame(maxWidth: .infinity) }
                .accessibilityIdentifier("share.gpx")
        }
    }

    private func link() async {
        let route = route, profile = profile, title = title, hideStart = hideStart, hideEnd = hideEnd
        let request = await offMain { linkRequest(route, profile, title, hideStart, hideEnd) }
        do {
            let url = tripLink(try await core.share(request))
            let name = request.title.trimmingCharacters(in: .whitespaces).isEmpty ? text("share_generic_name") : request.title
            sending = Sending(items: ["\(name)\n\(url)"])
            failed = false
        } catch {
            failed = true
        }
    }

    private var folder: URL { URL.temporaryDirectory.appending(path: "share", directoryHint: .isDirectory) }

    private func file() async {
        let route = route, hideStart = hideStart, hideEnd = hideEnd, folder = folder
        // The destination's name would give the hidden destination away.
        let name = hideEnd && possible ? text("share_generic_name") : title
        let url = folder.appending(path: "longcut.gpx")
        let done = await offMain {
            let content = gpx(name, trim(route.line, hideStart, hideEnd), visiblePois(route, hideStart, hideEnd))
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                try Data(content.utf8).write(to: url, options: .atomic)
                return true
            } catch {
                return false
            }
        }
        sending = done ? Sending(items: [url]) : nil
    }

    private func removeFiles() {
        // Not while the system still shows the share menu over this sheet.
        if sending == nil { try? FileManager.default.removeItem(at: folder) }
    }
}

/// What the preview shows of a line.
private struct Shown: Sendable {
    let possible: Bool
    /// Nothing is cut off.
    let whole: Bool
    let full: [LatLon]
    let shared: [LatLon]

    init(_ line: [LatLon], _ hideStart: Bool, _ hideEnd: Bool) {
        let left = trim(line, hideStart, hideEnd)
        possible = canTrim(line)
        whole = left == line
        full = thinned(line, 1000)
        shared = thinned(left, 1000)
    }
}

private struct Sending: Identifiable {
    let id = UUID()
    let items: [Any]
}

/// The system's share menu.
struct ActivityView: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
