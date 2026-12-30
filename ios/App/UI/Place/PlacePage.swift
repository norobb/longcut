// All about one place, the twin of ui/place/PlacePage.kt. With details from the region (`id`)
// or only from a hit, for example from the web.
import SwiftUI

/// `place` nil = still loading or gone.
private struct PlaceUi {
    var loading = true
    var place: Place? = nil
    var week: [Day] = []
    /// Wall clock at the place.
    var now = 0
    /// Who the hours are from, where not OpenStreetMap.
    var source: String? = nil
}

private struct PlaceKey: Equatable {
    var id: String
    var regions: [String]
}

private struct MediaKey: Equatable {
    var at: LatLon?
    var wanted: Bool
}

private let WHEELCHAIR = ["yes": "places_wheelchair_yes", "limited": "places_wheelchair_limited", "no": "places_wheelchair_no"]

struct PlacePage: View {
    let model: AppModel
    let id: String
    let hit: Hit?

    @State private var ui = PlaceUi()
    @State private var media: Media? = nil
    @State private var mediaFor: MediaKey? = nil
    @State private var naming = false
    @State private var noApp = false
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        ListPage(title: ui.place?.title ?? "") {
            if let p = ui.place {
                content(p)
            } else if ui.loading {
                Waiting().frame(maxWidth: .infinity).padding(32)
            } else {
                Text(text("places_gone")).park(.headline, 600).padding(16)
            }
        }
        .task(id: PlaceKey(id: id, regions: model.metas.map(\.id))) { await load() }
        .task(id: MediaKey(at: ui.place?.at, wanted: model.store.settings.onlinePlaces)) { await loadMedia() }
        .task(id: MediaKey(at: lacking?.at, wanted: model.store.settings.onlineMap)) { await loadHours() }
        .modifier(FavouriteDialog(model: model, hit: ui.place?.hit, open: $naming))
        .alert(text("places_no_app"), isPresented: $noApp) {
            Button(text("close"), role: .cancel) {}
        }
    }

    // MARK: Loading

    private func load() async {
        let now = Int(Date().timeIntervalSince1970)
        if id.isEmpty {
            if let hit { ui = PlaceUi(loading: false, place: hit.asPlace, now: wall(now, model.zone(hit.at))) }
            else { ui = PlaceUi(loading: false) }
            return
        }
        do {
            guard let bare = try await model.place(id) else {
                ui = PlaceUi(loading: false)
                return
            }
            let zone = model.zone(bare.at)
            let local = wall(now, zone)
            var p = try await model.place(id, time: now, tzS: zone.offset(at: now))
            var days: [Day] = []
            if !bare.openingHours.isEmpty {
                days = try await week(local / 86400, zone) { time, tz in try await model.place(id, time: time, tzS: tz) }
            }
            if Task.isCancelled { return }
            if let at = model.location.at, let there = p?.at { p?.distM = meters(at, there) }
            ui = PlaceUi(loading: false, place: p, week: days, now: local)
        } catch {
            ui = PlaceUi(loading: false)
        }
    }

    /// A place whose hours the map lacks.
    private var lacking: Place? {
        guard let p = ui.place, p.openingHours.isEmpty, !p.name.isEmpty,
              !p.hoursIrrelevant || !p.website.isEmpty || id.isEmpty else { return nil }
        return p
    }

    /// Hours from the place's website or TomTom; outside every region from OpenStreetMap too.
    private func loadHours() async {
        guard let bare = lacking else { return }
        let to = Hit(name: bare.name, kind: bare.kind, at: bare.at, id: bare.id.isEmpty ? nil : bare.id, countryCode: hit?.countryCode)
        guard let found = await model.hoursElsewhere(to, website: bare.website) else { return }
        let zone = model.zone(bare.at), now = Int(Date().timeIntervalSince1970), local = wall(now, zone)
        let there = ui.place?.distM
        func at(_ time: Int, _ tzS: Int) async throws -> Place? {
            let s = try await model.status(found, at: bare.at, time: time, tzS: tzS)
            var p = bare
            p.openingHours = found.spec
            p.open = s.open
            p.next = s.next
            p.distM = there
            return p
        }
        guard let here = try? await at(now, zone.offset(at: now)),
              let days = try? await week(local / 86400, zone, at), !Task.isCancelled else { return }
        ui = PlaceUi(loading: false, place: here, week: days, now: local, source: found.source == OSM ? nil : found.source)
    }

    private func loadMedia() async {
        let key = MediaKey(at: ui.place?.at, wanted: model.store.settings.onlinePlaces)
        if key == mediaFor { return }
        guard let p = ui.place, key.wanted else {
            media = nil
            mediaFor = key
            return
        }
        let name = p.title
        media = Media()
        // The kind standing in for a missing name says nothing about a photo.
        let own = name == text(kindLabel(p.kind)) ? "" : name
        async let photos = askPhotos(p.at, own)
        async let reviews = askReviews(p.at, name)
        let pictures = await photos
        if Task.isCancelled { return }
        media?.photos = pictures
        media?.failed = pictures == nil
        let said = await reviews
        if Task.isCancelled { return }
        media?.reviews = said
        media?.failed = media?.failed == true || said == nil
        mediaFor = key
    }

    // MARK: Content

    private var away: Bool {
        guard let at = ui.place?.at else { return false }
        return !model.metas.contains { $0.covers(at) }
    }

    @ViewBuilder private func content(_ p: Place) -> some View {
        head(p)
        if away && !model.store.settings.onlineMap {
            OutsideRegion(model: model, place: p, open: open)
        } else {
            go(p)
        }
        fill(model.store.favourites.first { $0.at == p.at }.map { text("fav_saved", $0.name) } ?? text("fav_save")) { naming = true }
        if let phone = dialable(p.phone) {
            fill(text("places_call", String(p.phone.prefix { $0 != ";" }).trimmingCharacters(in: .whitespaces))) { open("tel:\(phone)") }
        }
        if let site = openable(p.website) {
            fill(text("places_website", URL(string: site)?.host ?? "")) { open(site) }
        }
        if let key = WHEELCHAIR[p.wheelchair] {
            Text(text(key)).park().padding(.horizontal, 4).padding(.vertical, 12)
        }
        if !p.openingHours.isEmpty { hours(p) }
        if let media { PhotoStrip(media: media, open: open) }
        ReviewList(media: media)
        fill(text("place_reviews_google")) {
            let q = p.name.isEmpty ? "\(p.at[0]),\(p.at[1])" : [p.title, p.addr, p.area].filter { !$0.isEmpty }.joined(separator: ", ")
            open("https://www.google.com/maps/search/?api=1&query=" + enc(q))
        }
        if !p.name.isEmpty {
            // More reviews than any free source hands to apps: the sites themselves, opened on a tap.
            PageHeader(title: text("places_elsewhere"))
            ForEach(searches(p.name, p.area, p.at, Locale.current.language.languageCode?.identifier ?? "en"), id: \.self) { found in
                fill(found.site) { open(found.url) }
            }
        }
    }

    private func open(_ address: String) {
        guard let url = URL(string: address) else {
            noApp = true
            return
        }
        openURL(url) { accepted in
            if !accepted { noApp = true }
        }
    }

    private func fill(_ label: String, _ tap: @escaping () -> Void) -> some View {
        PlainButton(action: tap) { Text(label).frame(maxWidth: .infinity) }
            .padding(.bottom, 8)
    }

    @ViewBuilder private func head(_ p: Place) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            let kind = text(kindLabel(p.kind))
            // For other shops only the OSM value says what one gets there.
            let detail: String? = p.kind == "shop" && p.sub.hasPrefix("shop=") ? String(p.sub.dropFirst(5)).replacingOccurrences(of: "_", with: " ") : nil
            // Without a name the kind already stands as the title.
            let line = detail.map { text("places_shop_of", $0) } ?? kind
            if line != p.title && line != text("places_kind_other") { Text(line).park().foregroundStyle(Sign.post.color) }
            if !p.addr.isEmpty { Text(p.addr).park() }
            if !p.area.isEmpty && p.area != p.addr { Text(p.area).park() }
            if let sentence = openSentence(p, today: ui.now / 86400) {
                let known = p.open == .open || p.open == .closed
                Text(sentence)
                    .park(known ? .title2 : .body, known ? 750 : 450)
                    .foregroundStyle(p.open == .open ? Sign.moss.color : p.open == .closed ? Sign.rowan.color : Sign.post.color)
                    .padding(.top, 8)
            }
        }
        .padding(.horizontal, 4)
    }

    private func go(_ p: Place) -> some View {
        Button { model.goTo(hit ?? p.hit) } label: {
            Plate {
                VStack(alignment: .leading, spacing: 0) {
                    Text(text("places_route")).park(.title3, 750)
                    if let m = p.distM { Text(text("places_away", distance(m))).park(.subheadline) }
                }
            }
        }
        .buttonStyle(PlateStyle())
        .padding(.vertical, 12)
        .accessibilityIdentifier("place.go")
    }

    // MARK: Hours

    @ViewBuilder private func hours(_ p: Place) -> some View {
        PageHeader(title: text("places_hours"))
        let read = ui.week.contains { $0.spans != nil }
        if read {
            ForEach(ui.week, id: \.date) { dayRow($0) }
        }
        // What the core does not read surely stands there as it was entered.
        if !read || ui.week.contains(where: { $0.spans == nil }) || p.open == .unknown {
            VStack(alignment: .leading, spacing: 2) {
                Text(text("places_hours_raw")).park(.subheadline).foregroundStyle(Sign.post.color)
                Text(p.openingHours).park()
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
        if let source = ui.source {
            Text(text("places_hours_source", source)).park(.subheadline).foregroundStyle(Sign.post.color).padding(.horizontal, 16).padding(.vertical, 4)
        }
    }

    private func dayRow(_ day: Day) -> some View {
        let today = ui.now / 86400
        let weight = day.date == today ? 750 : 450
        // With large text below each other, else the time breaks apart.
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout(alignment: .top))
        return layout {
            Text(dayTitle(day, today: today)).park(.body, weight).frame(maxWidth: .infinity, alignment: .leading)
            Text(dayHours(day)).park(.body, weight).multilineTextAlignment(.trailing)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
        .accessibilityElement(children: .combine)
    }
}

struct SearchSite: Hashable { let site, url: String }

func searches(_ name: String, _ area: String, _ at: LatLon, _ language: String) -> [SearchSite] {
    let near = area.isEmpty ? "\(at[0]),\(at[1])" : area
    return [
        SearchSite(site: "Tripadvisor", url: "https://www.tripadvisor.com/Search?q=" + enc("\(name) \(area)".trimmingCharacters(in: .whitespaces))),
        SearchSite(site: "Yelp", url: "https://www.yelp.com/search?find_desc=\(enc(name))&find_loc=\(enc(near))"),
        SearchSite(site: "Wikipedia", url: "https://\(language.count == 2 ? language : "en").wikipedia.org/w/index.php?search=" + enc(name)),
    ]
}
