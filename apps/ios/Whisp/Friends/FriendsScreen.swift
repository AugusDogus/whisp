import SwiftUI
import WhispCore

/// Groups, friends, and their latest activity. Tapping someone with new
/// whisps opens them; tapping anyone else starts a reply on the camera.
/// Long-press for the profile, removing, reporting, and blocking.
struct FriendsScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @State private var query = ""
  @State private var removing: Friend?
  @State private var leaving: GroupSummary?
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?
  @State private var problem: Problem?

  var body: some View {
    @Bindable var router = router
    NavigationStack(path: $router.friendsPath) {
      content
        .navigationTitle("Friends")
        .toolbar { toolbar }
        .navigationDestination(for: FriendsRoute.self) { route in
          switch route {
          case .group(let id): GroupScreen(groupId: id)
          case .groupSettings(let id): GroupSettingsScreen(groupId: id)
          case .addMembers(let id): AddMembersScreen(groupId: id)
          }
        }
    }
    .sheet(item: $router.friendsSheet) { sheet in
      switch sheet {
      case .addFriends: AddFriendsSheet()
      case .createGroup: CreateGroupSheet()
      case .profile(let person): FriendProfileSheet(person: person)
      }
    }
    .confirmationDialog(
      removing.map { "Remove \($0.name)?" } ?? "", isPresented: isPresented($removing), titleVisibility: .visible,
      presenting: removing
    ) { friend in
      Button("Remove Friend", role: .destructive) {
        perform { try await model.removeFriend(friend.id) }
      }
    } message: { friend in
      Text("\(friend.name) will be removed from your friends. You can add them again later.")
    }
    .confirmationDialog(
      leaving.map { "Leave \($0.name)?" } ?? "", isPresented: isPresented($leaving), titleVisibility: .visible,
      presenting: leaving
    ) { group in
      Button("Leave Group", role: .destructive) {
        perform { try await leave(group) }
      }
    } message: { _ in
      Text("You'll stop getting this group's whisps. If you're the last member, the group is deleted.")
    }
    .safetyActions(reporting: $reporting, blocking: $blocking)
    .problemAlert($problem)
  }

  @ToolbarContentBuilder
  private var toolbar: some ToolbarContent {
    ToolbarItem(placement: .topBarTrailing) {
      Button("New Group", systemImage: "person.3") { router.friendsSheet = .createGroup }
    }
    ToolbarItem(placement: .topBarTrailing) {
      Button("Add Friends", systemImage: "person.badge.plus") { router.friendsSheet = .addFriends }
        .badge(model.requests.count)
        .accessibilityValue(model.requests.isEmpty ? "" : "\(model.requests.count) requests")
    }
  }

  @ViewBuilder
  private var content: some View {
    switch model.friends {
    case .loading where model.inbox.isEmpty && model.groups.isEmpty:
      placeholderList
    case .failed(let problem) where model.inbox.isEmpty && model.groups.isEmpty:
      ContentUnavailableView {
        Label(problem.title, systemImage: problem.systemImage)
      } description: {
        Text(problem.message)
      } actions: {
        Button("Try Again") { Task { await model.refresh() } }
          .buttonStyle(.glass)
      }
      .refreshablePlaceholder()
      .refreshable { await model.refresh() }
    default:
      list(FriendRows(friends: model.friends.value ?? [], inbox: model.inbox, query: query))
    }
  }

  private func list(_ rows: FriendRows) -> some View {
    let groups = model.groups.filter { query.isEmpty || $0.name.localizedStandardContains(query) }
    return List {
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
      ForEach(model.signedInNotices, id: \.self) { notice in
        Section {
          HStack(alignment: .top) {
            Label {
              VStack(alignment: .leading, spacing: 2) {
                Text(notice.title).font(.subheadline.weight(.semibold))
                Text(notice.message).font(.footnote).foregroundStyle(.secondary)
              }
            } icon: {
              Image(systemName: notice.systemImage).foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 8)
            Button("Dismiss", systemImage: "xmark") { model.dismiss(notice) }
              .labelStyle(.iconOnly)
              .buttonStyle(.borderless)
              .foregroundStyle(.secondary)
          }
        }
      }
      if !model.requests.isEmpty, query.isEmpty {
        Section {
          Button {
            router.friendsSheet = .addFriends
          } label: {
            Label {
              Text(model.requests.count == 1 ? "1 friend request" : "\(model.requests.count) friend requests")
                .font(.body.weight(.semibold))
            } icon: {
              Image(systemName: "person.crop.circle.badge.plus").foregroundStyle(Theme.ember)
            }
          }
          .foregroundStyle(.primary)
        }
      }
      if !groups.isEmpty {
        Section("Groups") {
          ForEach(groups, id: \.id) { group in
            GroupRowView(group: group, members: group.memberAvatars.map(model.person(for:))) {
              router.autoOpenGroup = group.unreadCount > 0 ? group.id : nil
              router.friendsPath.append(.group(group.id))
            }
            .contextMenu { groupMenu(group) }
          }
        }
      }
      if !rows.isEmpty {
        Section("Friends") {
          ForEach(rows.rows) { row in
            FriendRowView(friend: row.friend, retry: { retry(row.friend) }) { model.select(row.friend) }
              .contextMenu { friendMenu(row) }
          }
        }
      }
    }
    .listStyle(.insetGrouped)
    .searchable(text: $query, prompt: "Search friends and groups")
    .refreshable { await model.refresh() }
    .overlay {
      if rows.isEmpty && groups.isEmpty {
        if query.isEmpty {
          ContentUnavailableView {
            Label("No friends yet", systemImage: "person.2")
          } description: {
            Text("Add friends by their username to start sending whisps.")
          } actions: {
            Button("Add Friends") { router.friendsSheet = .addFriends }
              .buttonStyle(.glassProminent)
          }
        } else {
          ContentUnavailableView.search(text: query)
        }
      }
    }
  }

  @ViewBuilder
  private func friendMenu(_ row: FriendRows.Row) -> some View {
    let friend = row.friend
    let subject = SafetySubject(id: friend.id, name: friend.name)
    if friend.unreadCount > 0 || model.inbox.contains(where: { $0.senderId == friend.id }) {
      Button("View Whisps", systemImage: "eye") { model.openWhisps(from: friend.id) }
    }
    if row.isFriend {
      Button("Send Whisp", systemImage: "camera") { router.compose(to: .friends([friend.id])) }
      Button("View Profile", systemImage: "person.crop.circle") {
        router.friendsSheet = .profile(Person(friend))
      }
      if let discordId = friend.discordId, let url = Links.discordProfile(discordId) {
        Link(destination: url) { Label("Open in Discord", systemImage: "arrow.up.right.square") }
      }
    }
    if FriendStatus(friend).isPaused {
      Button("Retry Sending", systemImage: "arrow.clockwise") { retry(friend) }
    }
    Divider()
    if row.isFriend {
      Button("Remove Friend", systemImage: "person.badge.minus", role: .destructive) { removing = friend }
    }
    Button("Report", systemImage: "flag") { reporting = subject }
    Button("Block", systemImage: "hand.raised", role: .destructive) { blocking = subject }
  }

  @ViewBuilder
  private func groupMenu(_ group: GroupSummary) -> some View {
    Button("Open Group", systemImage: "person.3") { router.friendsPath.append(.group(group.id)) }
    Button("Send Whisp", systemImage: "camera") { router.compose(to: .group(group.id)) }
    Button("Group Settings", systemImage: "gearshape") {
      router.friendsPath.append(contentsOf: [.group(group.id), .groupSettings(group.id)])
    }
    Divider()
    Button("Leave Group", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { leaving = group }
  }

  private var placeholderList: some View {
    List {
      Section("Friends") {
        ForEach(Friend.placeholders, id: \.id) { friend in
          FriendRowView(friend: friend) {}
        }
      }
    }
    .listStyle(.insetGrouped)
    .redacted(reason: .placeholder)
    .disabled(true)
    .accessibilityLabel("Loading friends")
  }

  private func retry(_ friend: Friend) {
    perform { try await model.retryPausedSends(to: friend.id) }
  }

  private func leave(_ group: GroupSummary) async throws {
    try await model.core.leaveGroup(groupId: group.id)
  }

  private func perform(_ action: @escaping @MainActor () async throws -> Void) {
    Task {
      do { try await action() } catch { problem = Problem(error) }
    }
  }
}

/// Tapping the row opens whisps or starts a reply; tapping "Send paused ·
/// Tap to retry" retries the paused sends instead (Expo `FriendListRow`).
struct FriendRowView: View {
  let friend: Friend
  var retry: (() -> Void)?
  let action: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  private var status: FriendStatus { FriendStatus(friend) }
  private var hasUnread: Bool { friend.unreadCount > 0 }

  var body: some View {
    Group {
      if dynamicTypeSize.isAccessibilitySize {
        // Stack vertically so long names and statuses get the full width.
        VStack(alignment: .leading, spacing: 6) {
          HStack {
            avatar
            Spacer()
            unreadBadge
          }
          name
          if friend.streak > 0 { StreakBadge(friend: friend) }
          statusLine
        }
      } else {
        HStack(spacing: 14) {
          avatar
          VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 6) {
              name.lineLimit(1)
              if friend.streak > 0 { StreakBadge(friend: friend) }
            }
            statusLine.lineLimit(1)
          }
          Spacer(minLength: 8)
          unreadBadge
        }
      }
    }
    .foregroundStyle(.primary)
    .padding(.vertical, 4)
    .frame(maxWidth: .infinity, alignment: .leading)
    .contentShape(.rect)
    // A gesture, not a Button, so the retry button inside keeps its own taps.
    .onTapGesture(perform: action)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(accessibilityText)
    .accessibilityAddTraits(.isButton)
    .accessibilityHint(hasUnread ? "Opens the whisps. Each can be viewed once." : "Takes a photo for \(friend.name)")
    .accessibilityAction(.default, action)
    .accessibilityActions {
      if let retry, status.isPaused {
        Button("Retry sending whisp to \(friend.name)", action: retry)
      }
    }
  }

  private var avatar: some View {
    Avatar(
      name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)), size: 48, showsUnreadRing: hasUnread)
  }

  private var name: some View {
    Text(friend.name).font(.body.weight(hasUnread ? .bold : .semibold))
  }

  @ViewBuilder
  private var unreadBadge: some View {
    if hasUnread {
      Text("\(friend.unreadCount)")
        .font(.caption.weight(.bold).monospacedDigit())
        .foregroundStyle(.white)
        .padding(.horizontal, 8)
        .padding(.vertical, 3)
        .background(Theme.ember, in: .capsule)
    }
  }

  @ViewBuilder
  private var statusLine: some View {
    let line = HStack(spacing: 6) {
      StatusIcon(status: status)
      statusText
    }
    .font(.subheadline)
    if let retry, status.isPaused {
      Button(action: retry) { line.contentShape(.rect.inset(by: -10)) }
        .buttonStyle(.borderless)
        .foregroundStyle(.primary)
    } else {
      line
    }
  }

  /// One `Text`, so it wraps as a sentence at large sizes.
  private var statusText: Text {
    let label: Text
    switch status {
    case .failed:
      label = Text(status.text).fontWeight(.semibold).foregroundStyle(.red)
    case .received(let kind, _, true):
      label = Text(status.text).fontWeight(.semibold).foregroundStyle(kind.tint)
    default:
      label = Text(status.text).foregroundStyle(.secondary)
    }
    guard let date = status.date else { return label }
    return Text("\(label) \(Text("· \(RelativeTime.short(date))").foregroundStyle(.secondary))")
  }

  private var accessibilityText: String {
    var parts = [friend.name]
    if hasUnread {
      parts.append(friend.unreadCount == 1 ? "1 new whisp" : "\(friend.unreadCount) new whisps")
    }
    parts.append(status.text)
    if let date = status.date { parts.append(date.formatted(.relative(presentation: .named))) }
    if friend.streak > 0 {
      parts.append("\(friend.streak) day streak")
      if friend.streakExpiresAt != nil { parts.append("streak ending soon") }
    }
    return parts.joined(separator: ", ")
  }
}

/// Snapchat-style status glyph (Expo `MessageStatusIcon`).
private struct StatusIcon: View {
  let status: FriendStatus

  var body: some View {
    switch status {
    case .sending(.blocked):
      Image(systemName: "pause.circle").foregroundStyle(.secondary)
    case .sending:
      ProgressView().controlSize(.mini)
    case .failed:
      Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
    case .needsUpdate:
      Image(systemName: "arrow.down.circle").foregroundStyle(.secondary)
    case .sent(let kind, _, let opened):
      Image(systemName: opened ? "arrowshape.turn.up.right" : "arrowshape.turn.up.right.fill")
        .foregroundStyle(opened ? Color.secondary : kind.tint)
    case .received(let kind, _, let unread):
      RoundedRectangle(cornerRadius: 2)
        .fill(unread ? kind.tint : .clear)
        .strokeBorder(unread ? .clear : Color.secondary, lineWidth: 1.5)
        .frame(width: 10, height: 10)
    case .idle:
      EmptyView()
    }
  }
}

/// Flame and day count, with an hourglass while the streak is at risk.
struct StreakBadge: View {
  let friend: Friend

  var body: some View {
    HStack(spacing: 2) {
      Image(systemName: "flame.fill").foregroundStyle(.orange)
      Text("\(friend.streak)").monospacedDigit()
      if let expires = friend.streakExpiresAt {
        Image(systemName: "hourglass")
          .font(.caption2)
          .foregroundStyle(.secondary)
          .accessibilityLabel("Ends \(expires.formatted(.relative(presentation: .named)))")
      }
    }
    .font(.subheadline.weight(.semibold))
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("\(friend.streak) day streak")
  }
}

struct GroupRowView: View {
  let group: GroupSummary
  let members: [Person]
  let action: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    Button(action: action) {
      Group {
        if dynamicTypeSize.isAccessibilitySize {
          VStack(alignment: .leading, spacing: 6) {
            HStack {
              GroupAvatar(members: members, size: 48)
              Spacer()
              unreadBadge
            }
            Text(group.name).font(.body.weight(group.unreadCount > 0 ? .bold : .semibold))
            subtitle.font(.subheadline)
          }
        } else {
          HStack(spacing: 14) {
            GroupAvatar(members: members, size: 48)
            VStack(alignment: .leading, spacing: 3) {
              Text(group.name).font(.body.weight(group.unreadCount > 0 ? .bold : .semibold)).lineLimit(1)
              subtitle.font(.subheadline).lineLimit(1)
            }
            Spacer(minLength: 8)
            unreadBadge
          }
        }
      }
      .padding(.vertical, 4)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(accessibilityText)
    .accessibilityAddTraits(.isButton)
  }

  @ViewBuilder
  private var unreadBadge: some View {
    if group.unreadCount > 0 {
      Text("\(group.unreadCount)")
        .font(.caption.weight(.bold).monospacedDigit())
        .foregroundStyle(.white)
        .padding(.horizontal, 8)
        .padding(.vertical, 3)
        .background(Theme.ember, in: .capsule)
    }
  }

  private var subtitle: Text {
    let members = Text(group.memberCount == 1 ? "1 member" : "\(group.memberCount) members").foregroundStyle(.secondary)
    guard let at = group.lastMessageAt else { return members }
    let time = Text("· \(RelativeTime.short(at))").foregroundStyle(.secondary)
    if group.unreadCount > 0 {
      return Text("\(Text("New whisp").fontWeight(.semibold).foregroundStyle(Theme.ember)) \(time)")
    }
    return Text("\(Text(group.lastSentByMe ? "Sent" : "Received").foregroundStyle(.secondary)) \(time)")
  }

  private var accessibilityText: String {
    var parts = [group.name, "group", group.memberCount == 1 ? "1 member" : "\(group.memberCount) members"]
    if group.unreadCount > 0 {
      parts.append(group.unreadCount == 1 ? "1 new whisp" : "\(group.unreadCount) new whisps")
    }
    return parts.joined(separator: ", ")
  }
}

extension Friend {
  /// Shapes for the loading skeleton.
  static let placeholders: [Friend] = ["Placeholder Name", "Name", "Longer Placeholder", "Someone", "Placeholder"]
    .enumerated()
    .map { index, name in Friend(id: "placeholder-\(index)", name: name, imageUrl: nil, streak: 0) }
}

#if DEBUG
  #Preview("Friends") {
    FriendsScreen().previewEnvironment(.signedIn)
  }

  #Preview("Friends, loading") {
    FriendsScreen().previewEnvironment(.loadingFriends)
  }

  #Preview("Friends, empty") {
    FriendsScreen().previewEnvironment(.empty)
  }
#endif
