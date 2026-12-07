import SwiftUI
import WhispCore

/// The search tab (`Tab(role: .search)`): friends and groups by name. A
/// friend opens their new whisps or starts one for them, as on Friends; a
/// group opens on the Friends tab.
struct SearchScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.horizontalSizeClass) private var sizeClass
  @State private var query = ""
  @State private var width: CGFloat = 0

  var body: some View {
    NavigationStack {
      results
        .navigationTitle("Search")
        .searchable(text: $query, prompt: "Friends and groups")
        .searchToolbarBehavior(.minimize)
    }
  }

  private var results: some View {
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    let rows = FriendRows(friends: model.friends.value ?? [], inbox: model.inbox, query: trimmed).rows
      .sorted { $0.friend.name.localizedStandardCompare($1.friend.name) == .orderedAscending }
    let groups = model.groups.filter { trimmed.isEmpty || $0.name.localizedStandardContains(trimmed) }
    return List {
      if !groups.isEmpty {
        Section(trimmed.isEmpty ? "Groups" : "Matching groups") {
          ForEach(groups, id: \.id) { group in
            GroupRowView(group: group, members: group.memberAvatars.map(model.person(for:))) {
              router.friendsPath = [.group(group.id)]
              router.tab = .friends
            }
          }
        }
      }
      if !rows.isEmpty {
        Section(trimmed.isEmpty ? "Friends" : "Matching friends") {
          ForEach(rows) { row in
            FriendRowView(friend: row.friend, sourcePrefix: "search") {
              model.select(row.friend, source: "search-\(row.id)")
            }
          }
        }
      }
    }
    .listStyle(.insetGrouped)
    .contentMargins(.horizontal, FriendsScreen.sideMargin(width), for: .scrollContent)
    .onGeometryChange(for: CGFloat.self, of: \.size.width) { width = $0 }
    .overlay {
      if rows.isEmpty, groups.isEmpty {
        if trimmed.isEmpty {
          EmptyState(
            systemImage: "magnifyingglass", title: "Find a friend or group",
            message: "Search by name to send a whisp or open what they sent.")
        } else {
          ContentUnavailableView.search(text: trimmed)
        }
      }
    }
  }
}

#if DEBUG
  #Preview {
    SearchScreen().previewEnvironment(.signedIn)
  }
#endif
