import SwiftUI
import WhispCore

/// Friends and unread whisps. Tapping someone with a new whisp opens it;
/// tapping anyone else starts a reply on the camera.
struct FriendsScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @State private var query = ""

  var body: some View {
    NavigationStack {
      content
        .navigationTitle("Friends")
        .toolbar {
          ToolbarItem(placement: .topBarLeading) {
            Button {
              router.showingProfile = true
            } label: {
              Avatar(name: model.account?.name ?? "", imageURL: model.account?.imageUrl.flatMap(URL.init(string:)), size: 32)
            }
            .accessibilityLabel("Profile")
          }
          .sharedBackgroundVisibility(.hidden)
          ToolbarItem(placement: .topBarTrailing) {
            Button("Camera", systemImage: "camera") { router.tab = .camera }
          }
        }
    }
  }

  @ViewBuilder
  private var content: some View {
    let rows = FriendRows(friends: model.friends.value ?? [], inbox: model.inbox, query: query)
    switch model.friends {
    case .loading where model.inbox.isEmpty:
      placeholderList
    case .failed(let problem) where model.inbox.isEmpty:
      ContentUnavailableView {
        Label(problem.title, systemImage: problem.systemImage)
      } description: {
        Text(problem.message)
      } actions: {
        Button("Try Again") { Task { await model.refresh() } }
          .buttonStyle(.glass)
      }
      .refreshable { await model.refresh() }
    default:
      list(rows)
    }
  }

  private func list(_ rows: FriendRows) -> some View {
    List {
      if let problem = model.inboxProblem {
        Section {
          Label {
            VStack(alignment: .leading, spacing: 2) {
              Text(problem.title).font(.subheadline.weight(.semibold))
              Text(problem.message).font(.footnote).foregroundStyle(.secondary)
            }
          } icon: {
            Image(systemName: problem.systemImage).foregroundStyle(.secondary)
          }
        }
      }
      if !rows.unread.isEmpty {
        Section("New whisps") {
          ForEach(rows.unread) { row in
            FriendRowView(row: row) { model.open(row) }
          }
        }
      }
      if !rows.others.isEmpty {
        Section("Friends") {
          ForEach(rows.others) { row in
            FriendRowView(row: row) { model.reply(to: row) }
          }
        }
      }
    }
    .listStyle(.insetGrouped)
    .searchable(text: $query, prompt: "Search friends")
    .refreshable { await model.refresh() }
    .overlay {
      if rows.isEmpty {
        if query.isEmpty {
          ContentUnavailableView(
            "No friends yet", systemImage: "person.2",
            description: Text("Friends you add on whisp show up here."))
        } else {
          ContentUnavailableView.search(text: query)
        }
      }
    }
  }

  private var placeholderList: some View {
    List {
      Section("Friends") {
        ForEach(FriendRow.placeholders) { row in
          FriendRowView(row: row) {}
        }
      }
    }
    .listStyle(.insetGrouped)
    .redacted(reason: .placeholder)
    .disabled(true)
    .accessibilityLabel("Loading friends")
  }
}

struct FriendRowView: View {
  let row: FriendRow
  let action: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    Button(action: action) {
      Group {
        if dynamicTypeSize.isAccessibilitySize {
          // Stack vertically so long names and subtitles get the full width.
          VStack(alignment: .leading, spacing: 6) {
            Avatar(name: row.name, imageURL: row.imageURL, size: 48, showsUnreadRing: !row.unread.isEmpty)
            Text(row.name).font(.body.weight(.semibold))
            subtitle
            if row.streak > 0 { StreakBadge(days: row.streak).font(.subheadline.weight(.semibold)) }
          }
        } else {
          HStack(spacing: 14) {
            Avatar(name: row.name, imageURL: row.imageURL, size: 48, showsUnreadRing: !row.unread.isEmpty)
            VStack(alignment: .leading, spacing: 3) {
              Text(row.name).font(.body.weight(.semibold))
              subtitle.lineLimit(1)
            }
            Spacer(minLength: 8)
            if row.streak > 0 { StreakBadge(days: row.streak).font(.subheadline.weight(.semibold)) }
          }
        }
      }
      .foregroundStyle(.primary)
      .padding(.vertical, 4)
      .frame(maxWidth: .infinity, alignment: .leading)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(accessibilityText)
    .accessibilityAddTraits(.isButton)
    .accessibilityHint(row.unread.isEmpty ? "Takes a photo for \(row.name)" : "Opens the whisp. It can be viewed once.")
  }

  private var accessibilityText: String {
    var parts = [row.name]
    if let latest = row.latestUnread {
      parts.append(row.unread.count == 1 ? "New whisp" : "\(row.unread.count) new whisps")
      parts.append(latest.formatted(.relative(presentation: .named)))
    }
    if row.streak > 0 { parts.append("\(row.streak) day streak") }
    return parts.joined(separator: ", ")
  }

  /// One `Text`, so it wraps as a sentence at large sizes.
  private var subtitle: Text {
    if let latest = row.latestUnread {
      let status = Text(row.unread.count == 1 ? "New whisp" : "\(row.unread.count) new whisps")
        .fontWeight(.semibold)
        .foregroundStyle(Theme.ember)
      let time = Text(latest, format: .relative(presentation: .numeric, unitsStyle: .narrow))
      let dot = Text(Image(systemName: "circle.fill")).font(.system(size: 8)).foregroundStyle(Theme.ember)
      return Text("\(dot) \(status) · \(time)")
        .font(.subheadline)
        .foregroundStyle(.secondary)
    }
    return Text("Tap to send a whisp")
      .font(.subheadline)
      .foregroundStyle(.secondary)
  }
}

/// Flame and day count.
struct StreakBadge: View {
  let days: UInt32

  var body: some View {
    HStack(spacing: 2) {
      Image(systemName: "flame.fill")
      Text("\(days)").monospacedDigit()
    }
    .foregroundStyle(.orange)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("\(days) day streak")
  }
}

extension FriendRow {
  /// Shapes for the loading skeleton.
  static let placeholders: [FriendRow] = ["Placeholder Name", "Name", "Longer Placeholder", "Someone", "Placeholder"]
    .enumerated()
    .map { index, name in
      FriendRow(id: "placeholder-\(index)", name: name, imageURL: nil, streak: 0, unread: [], isFriend: true)
    }
}

#if DEBUG
  #Preview("Friends") {
    FriendsScreen().previewEnvironment(.signedIn)
  }

  #Preview("Friends, loading") {
    FriendsScreen().previewEnvironment(.loadingFriends)
  }

  #Preview("Friends, not available") {
    FriendsScreen().previewEnvironment(.notImplemented)
  }
#endif
