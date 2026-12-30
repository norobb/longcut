// All ways so far, by month: the twin of ui/walk/Walks.kt.
import SwiftUI

struct WalksPage: View {
    let model: AppModel
    /// nil while they are read.
    @State private var walks: [Walk]? = nil

    var body: some View {
        ListPage(title: text("walk_title")) {
            if let walks {
                if walks.isEmpty { empty } else { list(walks) }
            } else {
                Waiting().frame(maxWidth: .infinity).padding(32)
            }
        }
        .task { walks = await model.store.walks() }
    }

    @ViewBuilder private func list(_ walks: [Walk]) -> some View {
        let total = walks.reduce(0) { $0 + $1.walkedM }
        Text(text("walk_total", text("walk_count", walks.count), distance(total)))
            .park(.headline, 600)
            .foregroundStyle(Sign.post.color)
            .padding(.horizontal, 16)
        ForEach(months(walks), id: \.month) { group in
            PageHeader(title: group.month)
            ForEach(group.walks, id: \.id) { row($0) }
        }
    }

    private func row(_ walk: Walk) -> some View {
        Button { model.open(.walkDetail(id: walk.id)) } label: {
            HStack(spacing: 16) {
                RouteShape(route: walk.route).frame(width: 64, height: 64)
                VStack(alignment: .leading, spacing: 2) {
                    Text(walk.name).park(.headline, 700)
                    Text(walkDate(walk.id)).park(.subheadline)
                    Text(text("walk_distance_time", distance(walk.walkedM), minutes(walk.durS))).park(.subheadline)
                    if !walk.arrived { Text(text("walk_ended_early")).park(.subheadline) }
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                if let liked = walk.liked {
                    Icon(liked ? "ic_like" : "ic_dislike")
                        .accessibilityHidden(false)
                        .accessibilityLabel(text(liked ? "walk_rated_yes" : "walk_rated_no"))
                }
            }
            .row()
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("walk.row")
    }

    private var empty: some View {
        VStack(spacing: 16) {
            Icon("ic_route", 96)
            Text(text("walk_empty_title")).park(.title2, 800).multilineTextAlignment(.center)
            Text(text("walk_empty_text")).park().foregroundStyle(Sign.post.color).multilineTextAlignment(.center)
            PlainButton(filled: true, action: { model.back() }) {
                Text(text("walk_to_map")).frame(maxWidth: .infinity)
            }
        }
        .padding(32)
        .frame(maxWidth: .infinity)
    }
}
