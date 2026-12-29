// The search page, the twin of ui/search/SearchPage.kt and SearchContent.kt: recents, saved places and
// categories while nothing is typed, else the hits of the own maps and of the web.
import SwiftUI

/// What one run of the search depends on.
private struct SearchKey: Equatable {
    var q: String
    var attempt: Int
    var online: Bool
}

private struct NearKey: Equatable {
    var category: Category?
    var openNow: Bool
    /// Asked anew from about 100 m of movement, not with every fix.
    var spot: [Int]
    var regions: [String]
    var attempt: Int
}

/// What makes the AI search ask by itself.
private struct AskKey: Equatable {
    var q: String
    var account: AiAccount?
}

private struct NearResult {
    var key: NearKey
    var places: [Place] = []
    var err: Err? = nil
}

/// Destinations in the landscape: they have no details and go through the text search.
private let SIGHTS = ["beach", "viewpoint", "park", "station"]

struct SearchPage: View {
    let model: AppModel
    /// The start point is chosen, else the destination.
    let start: Bool
    /// That saved place is being set.
    let setting: Spot?

    @State private var query = ""
    /// An address from the calendar stays on the device: neither the web nor the AI gets to see it unasked.
    @State private var quiet: String? = nil
    /// A link's name and address, and the address alone, should both together find nothing.
    @State private var instead: (text: String, address: String)? = nil
    @State private var found: Found? = nil
    @State private var web: Web? = nil
    @State private var lookup: (q: String, task: Task<Web, Never>)?
    @State private var attempt = 0
    @State private var done: SearchKey? = nil
    @State private var recents: [Hit] = []
    @State private var near: NearResult? = nil
    @State private var dialog: Spot? = nil
    @State private var renaming: Hit? = nil
    @State private var renameOpen = false
    @State private var entering: Task<Void, Never>? = nil
    @State private var focused = false
    @FocusState private var typing: Bool
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.openURL) private var openURL

    private var blank: Bool { query.trimmingCharacters(in: .whitespaces).isEmpty }
    private var noRegion: Bool { model.metas.isEmpty }
    private var origin: LatLon? { start ? model.location.at : model.searchOrigin }
    private var secret: Bool { quiet == query }
    private var online: Bool { model.store.settings.onlineSearch && !secret && !hasLink(query) }
    private var spots: [Spot: Hit] { model.store.spots.mapValues { $0.named() } }
    private var names: [Spot: String] {
        var all: [Spot: String] = [:]
        for s in Spot.allCases { all[s] = text(s.label) + " " + text(s.words) }
        return all
    }

    var body: some View {
        page
            .task { await focus() }
            .task(id: SearchKey(q: query, attempt: attempt, online: online)) { await run() }
            .task(id: nearKey) { await loadNearby() }
            .task(id: AskKey(q: asked, account: model.modelAccount)) { await askByItself() }
            .onAppear {
                recents = model.store.recents()
                model.google.load()
            }
            .onDisappear {
                entering?.cancel()
                lookup?.task.cancel()
                lookup = nil
            }
            .onChange(of: model.searchText, initial: true) { takeLinkText() }
            .onChange(of: query) { old, new in
                entering?.cancel()
                lookup?.task.cancel()
                lookup = nil
                pasted(old, new)
            }
            .confirmationDialog(dialog.map { text($0.label) } ?? "", isPresented: spotAsked, titleVisibility: .visible, presenting: dialog) { spot in
                spotActions(spot)
            }
            .modifier(FavouriteDialog(model: model, hit: renaming, open: $renameOpen))
    }

    @ViewBuilder private func spotActions(_ spot: Spot) -> some View {
        Button(text("spot_by_search")) {
            query = ""
            model.open(.search(spot: spot))
        }
        Button(text("spot_by_map")) { model.pickOnMap(spot) }
        if model.store.spots[spot] != nil {
            Button(text("delete"), role: .destructive) { model.store.setSpot(spot, nil) }
        }
        Button(text("cancel"), role: .cancel) {}
    }

    private var page: some View {
        VStack(spacing: 8) {
            field
            // Old hits stay while the new request runs.
            if !blank, let found, found.q != query { Bar() }
            ScrollView {
                VStack(alignment: .leading, spacing: 2) { content }
                    .padding(.bottom, 32)
            }
            .scrollDismissesKeyboard(.immediately)
            .accessibilityIdentifier("search.scroll")
        }
        .padding(.horizontal, 16)
        .frame(maxWidth: 600)
        .frame(maxWidth: .infinity)
        .foregroundStyle(Sign.ink.color)
        .background(Sign.ground.color.ignoresSafeArea())
        .navigationBarTitleDisplayMode(.inline)
        // Back closes the category first.
        .navigationBarBackButtonHidden(model.category != nil)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                if model.category != nil { IconTap(icon: "ic_back", label: "back") { model.category = nil } }
            }
        }
    }

    private var spotAsked: Binding<Bool> {
        Binding(get: { dialog != nil }, set: { if !$0 { dialog = nil } })
    }

    private var hint: String {
        text(setting != nil ? "search_hint_spot" : start ? "search_hint_start" : "search_hint")
    }

    private var field: some View {
        HStack {
            TextField(hint, text: $query)
                .park(.title3)
                .focused($typing)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .onSubmit { enter() }
                .accessibilityIdentifier("search")
            if !query.isEmpty {
                IconTap(icon: "ic_close", label: "search_clear") { query = "" }
            }
            SpeechButton(show: query.isEmpty) { query = $0 }
        }
        .padding(.leading, 14)
        .frame(minHeight: 64)
        .background(Sign.sheetHigh.color, in: RoundedRectangle(cornerRadius: 12))
    }

    /// Focus set while the page still slides in is lost.
    private func focus() async {
        if focused { return }
        try? await Task.sleep(for: .milliseconds(300))
        if Task.isCancelled { return }
        focused = true
        if query.isEmpty && model.category == nil { typing = true }
    }

    // MARK: Searching

    private func takeLinkText() {
        if let asked = model.searchText {
            query = asked
            model.searchText = nil
        }
    }

    /// A destination link pasted while the destination is searched is followed at once; typed, it takes enter.
    private func pasted(_ old: String, _ new: String) {
        if !start && setting == nil && new.count - old.count > 1 && isGeo(new) { model.follow(new) }
    }

    private func isGeo(_ q: String) -> Bool { parseGeo(q.trimmingCharacters(in: .whitespacesAndNewlines)) != nil }

    /// The point of a pasted link; empty for a link without one, nil for a text to search for.
    private func linked(_ q: String) -> [Hit]? {
        if let target = mapTarget(q), let at = target.at { return [Hit(name: target.text ?? text("map_point"), kind: "coordinate", at: at)] }
        return hasLink(q) ? [] : nil
    }

    private func search(_ q: String) async -> Found {
        if let hits = linked(q) { return Found(q: q, hits: hits) }
        return await model.search(q, near: origin)
    }

    /// Submitting the field shares any suggestion request already in flight.
    private func suggestions(_ q: String, _ hits: [Hit]) async -> Web {
        if let lookup, lookup.q == q { return await lookup.task.value }
        let task = Task { await askOnline(q, origin, appLanguage, hits) }
        lookup = (q, task)
        let answer = await task.value
        if answer.failed && lookup?.task == task { lookup = nil }
        return answer
    }

    private func run() async {
        let key = SearchKey(q: query, attempt: attempt, online: online)
        if done == key { return }
        // Until this run is through, the shown results may be of another one.
        done = nil
        web = nil
        // A pasted trip link is never sent to a search service: it holds the whole route.
        let link = linkCode(key.q)
        if let link, !link.isEmpty { model.openLink(link) }
        if blank || link != nil {
            found = nil
            done = key
            return
        }
        // Where a short Google link leads only Google knows. Without a connection the words before it have to do.
        if !secret && shortLink(key.q) != nil {
            try? await Task.sleep(for: .milliseconds(300))
            if Task.isCancelled { return }
            let long = try? await longLink(key.q)
            if Task.isCancelled { return }
            if let long, long != key.q {
                query = long
                return
            }
            if long == nil && mapTarget(key.q) == nil {
                found = Found(q: key.q, hits: [])
                web = Web(q: key.q, failed: true)
                done = key
                return
            }
        }
        // A map link without a point: search for what it names.
        if let target = mapTarget(key.q), target.at == nil, let named = target.text {
            if secret { quiet = named } else { instead = addressOnly(named).map { (text: named, address: $0) } }
            query = named
            return
        }
        try? await Task.sleep(for: .milliseconds(150))
        if Task.isCancelled { return }
        let local = await search(key.q)
        if Task.isCancelled { return }
        found = local
        var answered: Web? = nil
        if key.online && wantsOnline(key.q, local.hits) {
            // Asked only for a town of that name, the web has nothing one should wait for.
            if needsOnline(key.q, local.hits) { web = Web(q: key.q, busy: true) }
            // Only once the typing rests does the text go online.
            try? await Task.sleep(for: .milliseconds(180))
            if Task.isCancelled { return }
            let answer = await suggestions(key.q, local.hits)
            if Task.isCancelled { return }
            web = answer
            answered = answer
        }
        if let instead, instead.text == key.q, needsOnline(key.q, local.hits), answered?.failed != true, answered?.hits.isEmpty != false {
            query = instead.address
            return
        }
        done = key
    }

    private func enter() {
        let q = query
        if !start && setting == nil && isGeo(q) {
            model.follow(q)
            return
        }
        if blank || linkCode(q) != nil { return }
        entering?.cancel()
        entering = Task {
            if setting == nil {
                if let s = matchSpots(q, names).first(where: { model.store.spots[$0] != nil }) { return tap(s) }
                if let f = matchFavourites(q, model.store.favourites).first { return favourite(f) }
            }
            // A sentence is never opened blindly: the AI reads it and the list shows what there is.
            if model.modelAccount != nil && typed && isSentence(q) {
                typing = false
                return askAi(again: true)
            }
            var local = found
            if local?.q != q {
                local = await search(q)
                if Task.isCancelled { return }
                found = local
            }
            let hits = local?.hits ?? []
            // If the own map lacks something, enter leads to the hit from the web.
            var remote: [OnlineHit] = []
            if online && wantsOnline(q, hits) {
                if let web, web.q == q, !web.busy, !web.failed {
                    remote = web.hits
                } else if !needsOnline(q, hits) {
                    // The own maps have an answer: a slow web must not hold it back.
                    Task {
                        let answer = await suggestions(q, hits)
                        if query == q { web = answer }
                    }
                    for _ in 0..<20 where web?.q != q {
                        try? await Task.sleep(for: .milliseconds(100))
                        if Task.isCancelled { return }
                    }
                    if let web, web.q == q { remote = web.hits }
                } else {
                    let answer = await suggestions(q, hits)
                    if Task.isCancelled { return }
                    web = answer
                    remote = answer.hits
                }
            }
            if let best = enterTarget(q, hits, remote) { pick(best) }
        }
    }

    // MARK: Choosing

    /// nil = the own position, only offered for the start.
    private func pick(_ hit: Hit?) {
        if let setting {
            if let hit { model.store.setSpot(setting, hit) }
            model.back()
        } else if start {
            if let hit { model.remember(hit) } else if !model.location.allowed { model.locate() }
            model.startFrom(hit)
        } else if let hit {
            model.show(hit)
        }
    }

    private func tap(_ spot: Spot) {
        if let hit = spots[spot] {
            if start { pick(hit) } else { model.goTo(hit) }
        } else {
            edit(spot)
        }
    }

    private func edit(_ spot: Spot) {
        typing = false
        dialog = spot
    }

    private func favourite(_ hit: Hit) {
        if start { pick(hit) } else { model.goTo(hit) }
    }

    // MARK: Content

    @ViewBuilder private var content: some View {
        if blank, let category = model.category {
            if noRegion {
                message("search_no_region", "search_load_region") { model.open(.regions) }
            } else {
                nearbyList(category)
            }
        } else if blank {
            idle
            // Without a region and without the online search the page finds nothing.
            if noRegion && !online { message("search_no_region", "search_load_region") { model.open(.regions) } }
        } else {
            aiBlock
            keyHint
            if setting == nil { spotRows(matchSpots(query, names), matchFavourites(query, model.store.favourites)) }
            results
            if secret, model.store.settings.onlineSearch, !hasLink(query), let found, found.q == query, needsOnline(query, found.hits) {
                message("contact_not_here", "contact_ask_web") { quiet = nil }
            }
        }
    }

    @ViewBuilder private var idle: some View {
        if start {
            Button { pick(nil) } label: {
                Plate {
                    Icon("ic_locate")
                    Text(text("search_my_location")).park(.title3, 750)
                }
            }
            .buttonStyle(PlateStyle())
            .padding(.bottom, 8)
        }
        if setting == nil {
            spotRows(Spot.allCases, model.store.favourites)
            if !start { eventRows }
            if !noRegion && !start { categories }
        }
        if !recents.isEmpty {
            HStack {
                Text(text("search_recents")).park(.headline, 700).frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityAddTraits(.isHeader)
                Button {
                    model.store.clearRecents()
                    recents = []
                } label: {
                    Text(text("search_recents_clear")).park(.subheadline, 600).frame(minHeight: 48)
                }
                .buttonStyle(.plain)
            }
            .padding(.top, 16)
            hitRows(recents.map { $0.named() })
        }
    }

    // MARK: AI

    private var asked: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    /// Links, positions and an address from the calendar are never sent to a service.
    private var typed: Bool { linkCode(asked) == nil && !isGeo(asked) && !hasLink(asked) && !secret }

    /// Offered from two words on, asked by itself for a sentence once typing rests.
    private func askByItself() async {
        model.dropAi(asked)
        if model.modelAccount == nil || !typed || !isSentence(asked) { return }
        try? await Task.sleep(for: .milliseconds(700))
        if !Task.isCancelled { askAi(again: false) }
    }

    private func askAi(again: Bool) { model.searchAi(asked, again: again, around: around) }

    /// On top of the map's hits: the row that asks, the wait, what went wrong, or what the AI understood and the places.
    @ViewBuilder private var aiBlock: some View {
        if model.modelAccount != nil && typed && wordCount(asked) >= 2 {
            let ai = model.aiFound?.q == asked ? model.aiFound : nil
            if ai?.busy == true {
                HStack(spacing: 12) {
                    Waiting()
                    Text(text("ai_waiting")).park(.subheadline, 600)
                }
                .padding(16)
                .accessibilityElement(children: .combine)
            } else if let ai, let hits = ai.hits {
                note(ai.say)
                if hits.isEmpty { note(text("search_ai_none")) }
                hitRows(hits.map(\.hit)) { i in
                    switch hits[i].open {
                    case .open?: text("places_open")
                    case .closed?: text("places_closed")
                    default: nil
                    }
                }
                if found?.hits.isEmpty == false { note(text("search_ai_other")) }
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    if let error = ai?.error {
                        Text(text(error.textKey)).park(.headline, 700).foregroundStyle(Sign.rowan.color).padding(.horizontal, 4)
                    }
                    PlainButton(action: {
                        typing = false
                        askAi(again: true)
                    }) { Text(text("search_ai")).frame(maxWidth: .infinity) }
                    .accessibilityIdentifier("search.ai")
                }
                .padding(.bottom, 8)
            }
        }
    }

    /// Says that whole sentences need a key, until it is closed.
    @ViewBuilder private var keyHint: some View {
        if model.modelAccount == nil && typed && !model.store.settings.aiSearchHintClosed && isSentence(asked) {
            HStack(spacing: 4) {
                Button { model.open(.keys) } label: {
                    Text(text("search_ai_key"))
                        .park(.subheadline, 700)
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                        .padding(.horizontal, 4)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("search.aiKey")
                IconTap(icon: "ic_close", label: "close") { model.update { $0.aiSearchHintClosed = true } }
            }
        }
    }

    @ViewBuilder private var results: some View {
        if let found {
            if let err = found.err, !noRegion {
                message(err.textKey, "retry") {
                    self.found = nil
                    attempt += 1
                }
            } else {
                hitList(found)
            }
        } else {
            Waiting().frame(maxWidth: .infinity).padding(32)
        }
    }

    @ViewBuilder private func hitList(_ found: Found) -> some View {
        let first = found.hits.first
        let w: Web? = web?.q == query ? web : nil
        let shown = order(query, found.hits, w)
        let partial = webFirst(query, found.hits) && !shown.local.isEmpty
        if w?.busy == true && first?.missing != nil { asking }
        hitRows(shown.top.map(\.hit)) { "\(text("search_online")) · \(shown.top[$0].source.title)" }
        if let missing = first?.missing, shown.top.isEmpty, w?.busy != true, let first {
            // For an address the hit is the next best house: say which number it is.
            if first.kind == "address" {
                note(text("search_missing_near", missing.uppercased(), first.name.split(separator: " ").last.map(String.init) ?? ""))
            } else {
                note(text("search_missing", missing.uppercased()))
            }
        }
        // What matches only in part comes after the web, and says so.
        if partial {
            fromWeb(w, first, shown)
            note(text("search_partial"))
            hitRows(shown.local)
        } else {
            hitRows(shown.local)
            fromWeb(w, first, shown)
        }
        if found.hits.isEmpty && found.q == query && w?.failed != true && (w == nil || w?.busy == false && w?.hits.isEmpty == true) {
            if let link = mapLink(query) {
                message("shared_unknown", "links_browser") { if let url = URL(string: link) { openURL(url) } }
            } else if hasLink(query) {
                message("shared_unknown")
            } else if noRegion && !model.store.settings.onlineSearch {
                message("search_no_region", "search_load_region") { model.open(.regions) }
            } else {
                message("search_none")
            }
        }
    }

    @ViewBuilder private func fromWeb(_ w: Web?, _ first: Hit?, _ shown: Ordered) -> some View {
        if let w {
            if w.busy {
                if first?.missing == nil { asking }
            } else if w.failed {
                message("search_online_failed", "retry") { attempt += 1 }
            } else if !shown.rest.isEmpty {
                note(text("search_online"))
                hitRows(shown.rest.map(\.hit)) { shown.rest[$0].source.title }
            }
        }
    }

    private var asking: some View {
        HStack(spacing: 12) {
            Waiting()
            Text(text("search_online_asking")).park(.subheadline, 600)
        }
        .padding(16)
        .accessibilityElement(children: .combine)
    }

    private func note(_ said: String) -> some View {
        Text(said)
            .park(.headline, 700)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 4)
            .padding(.top, 12)
            .padding(.bottom, 4)
    }

    private func message(_ key: String?, _ action: String? = nil, _ tap: @escaping () -> Void = {}) -> some View {
        VStack(spacing: 16) {
            if let key { Text(text(key)).park(.headline, 600).multilineTextAlignment(.center) }
            if let action { PlainButton(filled: true, action: tap) { Text(text(action)) } }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 16)
        .padding(.vertical, 32)
    }

    // MARK: Rows

    private func hitRows(_ hits: [Hit], _ source: ((Int) -> String?)? = nil) -> some View {
        ForEach(Array(hits.enumerated()), id: \.offset) { i, hit in
            Button { pick(hit) } label: { hitRow(hit, source.flatMap { $0(i) }) }
                .buttonStyle(.plain)
                .accessibilityIdentifier("hit")
        }
    }

    private func hitRow(_ hit: Hit, _ source: String?) -> some View {
        let away = hit.distM.map { distance($0) }
        // With large text the distance at the right would take the name's place.
        let below = typeSize.isAccessibilitySize
        let lines = [hit.area.isEmpty ? nil : hit.area, source, below ? away : nil].compactMap { $0 }.joined(separator: "\n")
        return HStack(spacing: 12) {
            Icon(placeIcon(hit.kind))
            VStack(alignment: .leading, spacing: 2) {
                Text(hit.name).park(.headline, 700)
                if !lines.isEmpty { Text(lines).park(.subheadline).foregroundStyle(Sign.post.color) }
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            if let away, !below { Text(away).park(.subheadline, 600) }
        }
        .frame(minHeight: 32)
        .row()
        .contentShape(Rectangle())
    }

    /// Home, work and school, then the places saved under own names.
    @ViewBuilder private func spotRows(_ list: [Spot], _ favourites: [Hit]) -> some View {
        ForEach(list, id: \.self) { spot in
            let set = spots[spot]
            let more: (() -> Void)? = set == nil ? nil : { edit(spot) }
            savedRow(spot.icon, text(spot.label), set?.name ?? text("spot_unset"), tap: { tap(spot) }, more: more)
        }
        ForEach(Array(favourites.enumerated()), id: \.offset) { _, hit in
            savedRow("ic_place", hit.name, hit.area, tap: { favourite(hit) }, more: {
                typing = false
                renaming = hit
                renameOpen = true
            })
        }
    }

    /// What the Google calendar says is next.
    @ViewBuilder private var eventRows: some View {
        let events = model.google.events
        if !events.isEmpty {
            note(text("search_calendar")).accessibilityAddTraits(.isHeader)
            ForEach(Array(events.enumerated()), id: \.offset) { _, e in
                Button {
                    quiet = e.query
                    query = e.query
                } label: {
                    HStack(spacing: 12) {
                        Icon("ic_clock")
                        VStack(alignment: .leading, spacing: 2) {
                            Text(e.title.isEmpty ? e.query : e.title).park(.headline, 700)
                            Text(walkDate(e.start, time: !e.allDay) + "\n" + e.place).park(.subheadline).foregroundStyle(Sign.post.color)
                        }
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .row()
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("event")
            }
        }
    }

    private func savedRow(_ icon: String, _ name: String, _ detail: String, tap: @escaping () -> Void, more: (() -> Void)?) -> some View {
        HStack(spacing: 0) {
            Button(action: tap) {
                HStack(spacing: 12) {
                    Icon(icon)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(name).park(.headline, 700)
                        if !detail.isEmpty { Text(detail).park(.subheadline).foregroundStyle(Sign.post.color) }
                    }
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(minHeight: 48)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if let more {
                Button(action: more) {
                    Icon("ic_more").frame(width: 48, height: 48).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(text("spot_edit", name))
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, 4)
        .padding(.vertical, 8)
        .background(Sign.sheet.color, in: RoundedRectangle(cornerRadius: 12))
    }

    private var categories: some View {
        let columns = Array(repeating: GridItem(.flexible(), spacing: 16, alignment: .leading), count: typeSize.isAccessibilitySize ? 1 : 2)
        return LazyVGrid(columns: columns, alignment: .leading, spacing: 0) {
            ForEach(Category.allCases, id: \.self) { category in
                entry(text(category.label)) {
                    query = ""
                    typing = false
                    model.category = category
                }
                .accessibilityIdentifier("category.\(category.rawValue)")
            }
            ForEach(SIGHTS, id: \.self) { sight in
                entry(text("search_cat_\(sight)")) { query = text("search_cat_\(sight)") }
            }
        }
        .padding(.top, 8)
    }

    private func entry(_ label: String, _ tap: @escaping () -> Void) -> some View {
        Button(action: tap) {
            Text(label)
                .park(.headline, 700)
                .multilineTextAlignment(.leading)
                .padding(.horizontal, 4)
                .padding(.vertical, 10)
                .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    // MARK: Nearby

    /// Without a position: around the middle of the map if a region covers it, else the middle of the region.
    private var around: LatLon? {
        if let at = model.location.at { return at }
        if let at = model.mapCenter, model.metas.contains(where: { $0.covers(at) }) { return at }
        return model.metas.first.map { [($0.bbox[0] + $0.bbox[2]) / 2, ($0.bbox[1] + $0.bbox[3]) / 2] }
    }

    private var nearKey: NearKey {
        NearKey(category: model.category, openNow: model.openNow, spot: (around ?? []).map { Int(($0 * 1000).rounded()) },
                regions: model.metas.map(\.id), attempt: attempt)
    }

    private func loadNearby() async {
        let key = nearKey
        guard let category = model.category, let around else { return }
        do {
            let places = try await model.nearbyPlaces(category, around: around)
            if !Task.isCancelled { near = NearResult(key: key, places: places) }
        } catch {
            if !Task.isCancelled { near = NearResult(key: key, err: (error as? CoreError)?.err ?? .internal) }
        }
    }

    private var step: (key: String, go: () -> Void)? {
        let settings: () -> Void = {
            if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
        }
        switch model.positionAccess {
        case .ask: return ("home_allow", { model.locate() })
        case .approximate: return ("home_allow_precise", { model.locate() })
        case .blocked: return ("home_app_settings", settings)
        case .off: return ("home_turn_on", settings)
        case .searching, .found: return nil
        }
    }

    @ViewBuilder private func nearbyList(_ category: Category) -> some View {
        Text(text(category.label)).park(.title2, 800).padding(.horizontal, 4).accessibilityAddTraits(.isHeader)
        SwitchRow(label: text("places_open_now"), detail: model.openNow ? text("places_open_now_detail") : nil,
                  on: Binding(get: { model.openNow }, set: { model.openNow = $0 }))
            .padding(.horizontal, 4)
        // Without a position the list is about the middle of the map: say so, and offer the way to one.
        if model.location.at == nil {
            VStack(alignment: .leading, spacing: 8) {
                Text(text("places_around_map")).park(.headline, 600)
                if let step { PlainButton(filled: true, action: step.go) { Text(text(step.key)) } }
            }
            .padding(.horizontal, 4)
            .padding(.vertical, 8)
        }
        // A result of another category or filter is not shown as this one's.
        if let near, near.key.category == category, near.key.openNow == model.openNow {
            if let err = near.err {
                note(text(err.textKey))
                PlainButton(action: { attempt += 1 }) { Text(text("retry")) }
            } else if near.places.isEmpty {
                note(text(model.openNow ? "places_none_open" : "places_none"))
            } else {
                PlainButton(action: { model.showOnMap(near.places) }) {
                    Icon("ic_map", 20)
                    Text(text("places_on_map"))
                }
                .accessibilityIdentifier("places.map")
                .frame(maxWidth: .infinity)
                .padding(.bottom, 8)
                ForEach(near.places, id: \.id) { placeRow($0) }
            }
        } else {
            Waiting().frame(maxWidth: .infinity).padding(32)
        }
    }

    private func placeRow(_ p: Place) -> some View {
        let state = p.open == .open ? "places_open" : p.open == .closed ? "places_closed" : "places_unknown"
        let lines = [p.distM.map { distance($0) }, p.hoursIrrelevant ? nil : text(state)].compactMap { $0 }.joined(separator: "\n")
        return Button {
            if start { pick(p.hit) } else { model.open(.place(id: p.id)) }
        } label: {
            HStack(spacing: 12) {
                Icon(placeIcon(p.kind))
                VStack(alignment: .leading, spacing: 2) {
                    Text(p.title).park(.headline, 700)
                    Text(lines).park(.subheadline).foregroundStyle(Sign.post.color)
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .row()
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("place.row")
    }
}
