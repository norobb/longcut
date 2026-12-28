// What the place page adds, the twin of ui/place/PlaceExtras.kt: outside the regions, photos and reviews.
import SwiftUI

/// Photos and reviews; nil = still loading, `failed` = not reachable.
struct Media {
    var photos: [Photo]? = nil
    var reviews: [Review]? = nil
    var failed = false
}

func askPhotos(_ at: LatLon, _ name: String) async -> [Photo]? {
    do {
        guard let data = try await get(commonsUrl(at), max: 2 * 1024 * 1024) else { return [] }
        return try parseCommons(data, name)
    } catch {
        return nil
    }
}

func askReviews(_ at: LatLon, _ name: String) async -> [Review]? {
    do {
        guard let data = try await get(mangroveUrl(at), max: 2 * 1024 * 1024) else { return [] }
        return parseReviews(data, name)
    } catch {
        return nil
    }
}

/// The place lies outside the loaded regions: what the catalogue says about it.
struct OutsideRegion: View {
    let model: AppModel
    let place: Place
    let open: (String) -> Void

    /// The request for this place, unless a region of the catalogue already covers the rounded point.
    private var missing: MapRequest? {
        let request = placeRequest(place.at)
        guard let near = request.at, !model.regions.offers.contains(where: { $0.covers(near) }) else { return nil }
        return request
    }

    var body: some View {
        let store = model.regions
        VStack(alignment: .leading, spacing: 8) {
            Text(text("live_hint")).park(.subheadline).padding(.horizontal, 4)
            PlainButton(filled: true, action: { model.update { $0.onlineMap = true } }) {
                Text(text("live_map")).frame(maxWidth: .infinity)
            }
            Text(text("offline_maps")).park(.headline, 600).padding(.horizontal, 4)
            if store.catalog == .loading {
                Waiting().frame(maxWidth: .infinity).padding(8)
            } else if let offer = store.offers.first(where: { !$0.tooNew && $0.covers(place.at) }) {
                PlainButton(filled: true, action: {
                    store.start(offer.id)
                    model.open(.regions)
                }) {
                    Text(text("place_download", offer.label(), offer.size.formatted(.byteCount(style: .file)))).frame(maxWidth: .infinity)
                }
            } else if store.catalog == .ok {
                Text(text("place_no_region")).park().padding(.horizontal, 4)
                if let request = missing {
                    Text(text("region_request_why")).park(.footnote).foregroundStyle(Sign.post.color).padding(.horizontal, 4)
                    AskButton(model: model, request: request, label: "region_request")
                }
            } else {
                if store.catalog != .idle { Text(text("place_region_unknown")).park().padding(.horizontal, 4) }
                PlainButton(filled: true, action: { store.refresh() }) {
                    Text(text("place_look_region")).frame(maxWidth: .infinity)
                }
            }
            PlainButton(action: { open("https://maps.apple.com/?ll=\(place.at[0]),\(place.at[1])&q=\(enc(place.title))") }) {
                Text(text("place_other_app")).frame(maxWidth: .infinity)
            }
        }
        .padding(.vertical, 8)
    }
}

private func credit(_ p: Photo) -> String { [p.author, p.license].filter { !$0.isEmpty }.joined(separator: ", ") }

/// A photo from the web, loaded without cookies and cache; `fail` is called when there is nothing to show.
struct RemotePhoto: View {
    let url: String
    var fill = true
    let label: String
    var fail: () -> Void = {}
    @State private var image: UIImage? = nil
    @State private var gone = false

    var body: some View {
        ZStack {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: fill ? .fill : .fit)
                    .accessibilityLabel(label)
            } else if gone {
                Text(text("place_media_failed")).park()
            } else {
                Waiting()
            }
        }
        .task(id: url) {
            if image != nil { return }
            let data = (try? await get(url, max: 3 * 1024 * 1024)) ?? nil
            if Task.isCancelled { return }
            if let data, let loaded = UIImage(data: data) {
                image = loaded
            } else {
                gone = true
                fail()
            }
        }
    }
}

private struct Shown: Identifiable {
    let id: String
}

struct PhotoStrip: View {
    let media: Media
    let open: (String) -> Void
    @State private var broken: Set<String> = []
    @State private var viewing: Shown? = nil

    var body: some View {
        if media.photos?.isEmpty != true {
            // Without a single photo that names the place, they only show what is around.
            let nearby = media.photos.map { list in !list.contains { $0.match } } ?? false
            PageHeader(title: text(nearby ? "place_photos_nearby" : "place_photos"), inset: 4)
            strip
        }
    }

    @ViewBuilder private var strip: some View {
        if let list = media.photos {
            let shown = list.filter { !broken.contains($0.thumb) }
            if shown.isEmpty {
                Text(text("place_media_failed")).park().padding(.horizontal, 4)
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(alignment: .top, spacing: 12) {
                        ForEach(shown, id: \.thumb) { shot($0) }
                    }
                }
                .fullScreenCover(item: $viewing) { first in
                    PhotoViewer(photos: shown, at: first.id, open: open)
                }
            }
        } else if media.failed {
            Text(text("place_media_failed")).park().padding(.horizontal, 4)
        } else {
            Waiting().frame(maxWidth: .infinity).padding(16)
        }
    }

    private func shot(_ p: Photo) -> some View {
        Button { viewing = Shown(id: p.thumb) } label: {
            VStack(alignment: .leading, spacing: 4) {
                RemotePhoto(url: p.thumb, label: text("place_photo_desc", p.author)) { broken.insert(p.thumb) }
                    .frame(width: 260, height: 180)
                    .background(Sign.sheetHigh.color)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                Text(credit(p)).park(.caption1).foregroundStyle(Sign.post.color).multilineTextAlignment(.leading).padding(.horizontal, 4)
            }
            .frame(width: 260, alignment: .leading)
        }
        .buttonStyle(.plain)
    }
}

/// Photos full screen: swipe, close, who took it, and the way to the source.
private struct PhotoViewer: View {
    let photos: [Photo]
    @State var at: String
    let open: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 8) {
            HStack {
                Spacer()
                IconTap(icon: "ic_close", label: "close") { dismiss() }
            }
            TabView(selection: $at) {
                ForEach(photos, id: \.thumb) { p in
                    RemotePhoto(url: p.thumb, fill: false, label: text("place_photo_desc", p.author))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .tag(p.thumb)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            if let p = photos.first(where: { $0.thumb == at }) {
                Text(credit(p)).park(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
                PlainButton(filled: true, action: {
                    dismiss()
                    open(p.page)
                }) { Text(text("place_photo_source")).frame(maxWidth: .infinity) }
            }
        }
        .padding(12)
        .foregroundStyle(Sign.ink.color)
        // Always the night colours: the stage behind a photo is black.
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
    }
}

struct ReviewList: View {
    let media: Media?

    var body: some View {
        PageHeader(title: text("place_reviews"), inset: 4)
        if let media {
            VStack(alignment: .leading, spacing: 8) { said(media) }
                .padding(.horizontal, 4)
                .padding(.vertical, 4)
        }
    }

    @ViewBuilder private func said(_ media: Media) -> some View {
        if let list = media.reviews {
            if list.isEmpty {
                Text(text("place_reviews_none")).park()
            } else {
                if let mean = stars(list) { Text(rating(mean)).park(.title2, 750) }
                Text(text("place_review_count", list.count)).park()
                ForEach(Array(list.enumerated()), id: \.offset) { _, r in
                    VStack(alignment: .leading, spacing: 0) {
                        if let value = r.rating { Text(rating(Double(value) / 20)).park(.headline, 700) }
                        if !r.text.isEmpty { Text(r.text).park() }
                    }
                }
                Text(text("place_reviews_source")).park(.footnote).foregroundStyle(Sign.post.color)
            }
        } else if media.failed {
            Text(text("place_media_failed")).park()
        } else {
            Waiting()
        }
    }

    private func rating(_ v: Double) -> String { text("place_rating", number(v, digits: 1)) }
}
