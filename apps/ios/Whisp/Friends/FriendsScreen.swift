import SwiftUI
import WhispCore

/// Home: a hearth that warms with what's waiting, a New rail of everyone with
/// unread whisps, then groups and friends with their latest activity.
/// Tapping someone with new whisps opens them; tapping anyone else starts a
/// reply on the camera. Swipe right on a friend for History, long-press for more.
struct FriendsScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Environment(\.isStill) private var isStill
  @Environment(\.colorScheme) private var colorScheme
  @Environment(\.displayScale) private var displayScale
  @State private var query: String
  @State private var leaving: GroupSummary?
  @State private var problem: Problem?
  @State private var refreshes = 0
  @State private var width: CGFloat = 0
  @Namespace private var groupZoom
  @Environment(\.horizontalSizeClass) private var sizeClass
  /// The rail as it was when the viewer opened. Held until the viewer's
  /// cover has finished dismissing, so the zoom returns into the same avatar
  /// before it leaves the rail.
  @State private var heldRail: [RailEntry]?
  /// A group whose whisps are loading for the viewer (one at a time).
  @State private var openingGroup: String?
  @State private var replayPrompt: (friend: Friend, replayable: ReplayableFriend)?
  @State private var replayHaptic = 0

  init(query: String = "") {
    _query = State(initialValue: query)
  }

  /// The widest the list grows on iPad.
  static let readableWidth: CGFloat = 640

  /// The inset-grouped side margin, widened on iPad to hold the list to
  /// `readableWidth`.
  static func sideMargin(_ width: CGFloat) -> CGFloat { max(16, (width - readableWidth) / 2) }

  /// The large title's subtitle: "3 new whisps", nothing when all is seen.
  nonisolated static func subtitle(unread: Int) -> String? {
    switch unread {
    case ...0: nil
    case 1: "1 new whisp"
    default: "\(unread) new whisps"
    }
  }

  var body: some View {
    @Bindable var router = router
    Group {
      if sizeClass == .regular {
        // iPad: the list beside what it opens, as in Messages and Mail.
        NavigationSplitView {
          content
            .navigationTitle("Friends")
            .navigationSubtitle(Self.subtitle(unread: model.unreadCount) ?? "")
            .toolbar { toolbar }
            .navigationSplitViewColumnWidth(min: 360, ideal: 400, max: 420)
        } detail: {
          NavigationStack(path: $router.friendsPath) {
            NothingChosen()
              .navigationDestination(for: FriendsRoute.self) { destination($0, zooms: false) }
          }
        }
        .navigationSplitViewStyle(.balanced)
      } else {
        NavigationStack(path: $router.friendsPath) {
          content
            .modifier(TabSwipe(.friends))
            .navigationTitle("Friends")
            .navigationSubtitle(Self.subtitle(unread: model.unreadCount) ?? "")
            .toolbar { toolbar }
            .navigationDestination(for: FriendsRoute.self) { destination($0, zooms: true) }
        }
      }
    }
    .sheet(item: $router.friendsSheet) { sheet in
      switch sheet {
      case .addFriends: AddFriendsSheet()
      case .addFriend(let username): AddFriendsSheet(initialQuery: username)
      case .createGroup: CreateGroupSheet()
      case .actions(let row): FriendActionsSheet(row: row)
      case .profile(let person): FriendProfileSheet(person: person)
      }
    }
    .confirmationDialog(
      leaving.map { "Leave \($0.name)?" } ?? "", isPresented: isPresented($leaving), titleVisibility: .visible,
      presenting: leaving
    ) { group in
      Button("Leave Group", role: .destructive) {
        perform { try await model.core.leaveGroup(groupId: group.id) }
      }
    } message: { _ in
      Text(
        "You'll stop getting this group's whisps. If you're the last member, the group is deleted. Someone in the group can add you back."
      )
    }
    // Held until the cover has finished zooming back into its face, then
    // the viewed faces scale out and the rest close the gap.
    .onChange(of: router.isViewerUp || router.viewer != nil) { _, up in
      if !up {
        withAnimation(isStill ? nil : .snappy) { heldRail = nil }
      } else if heldRail == nil {
        heldRail = model.railEntries
      }
    }
    .sensoryFeedback(.impact(weight: .light), trigger: refreshes)
    .sensoryFeedback(.impact(weight: .medium), trigger: replayHaptic)
    .alert(
      replayPrompt.map { prompt in
        prompt.replayable.count > 1
          ? "Replay \(prompt.friend.name)’s whisps?"
          : "Replay \(prompt.friend.name)’s whisp?"
      } ?? "",
      isPresented: Binding(
        get: { replayPrompt != nil },
        set: { if !$0 { replayPrompt = nil } }
      ),
      presenting: replayPrompt
    ) { prompt in
      Button("Cancel", role: .cancel) { replayPrompt = nil }
      Button("Replay") {
        replayPrompt = nil
        model.markReplayPromptSeen()
        replayHaptic += 1
        model.armReplay(for: prompt.friend.id)
      }
    } message: { _ in
      Text("Friends are notified when you replay.")
    }
    .problemAlert($problem)
  }

  @ViewBuilder
  private func destination(_ route: FriendsRoute, zooms: Bool) -> some View {
    switch route {
    case .group(let id):
      if zooms {
        // The group's screen grows out of its row's faces.
        GroupScreen(groupId: id).navigationTransition(.zoom(sourceID: "group-\(id)", in: groupZoom))
      } else {
        // Beside the list, the list is the way back.
        GroupScreen(groupId: id).navigationBarBackButtonHidden()
      }
    case .groupSettings(let id): GroupSettingsScreen(groupId: id)
    case .addMembers(let id): AddMembersScreen(groupId: id)
    }
  }

  /// The group open beside the list on iPad, marked in the list.
  private var shownGroup: String? {
    guard sizeClass == .regular, case .group(let id)? = router.friendsPath.first else { return nil }
    return id
  }

  @ToolbarContentBuilder
  private var toolbar: some ToolbarContent {
    ToolbarItem(placement: .topBarTrailing) {
      Menu {
        Button {
          router.friendsSheet = .addFriends
        } label: {
          Label("Add Friends", systemImage: "person.fill.badge.plus")
          Text(
            model.requests.isEmpty
              ? "Find someone by their username"
              : model.requests.count == 1 ? "1 friend request" : "\(model.requests.count) friend requests")
        }
        Button {
          router.friendsSheet = .createGroup
        } label: {
          Label("New Group", systemImage: "person.3.fill")
          Text("Send whisps to a few friends at once")
        }
      } label: {
        Label { Text("Add") } icon: { addIcon }
      }
      .accessibilityLabel("Add")
      .accessibilityValue(model.requests.isEmpty ? "" : "\(model.requests.count) friend requests")
    }
  }

  /// The +, with the friend request count in the accent: a request waits
  /// for you. Toolbar `.badge` draws system red (whisp's failure color) and
  /// can't be recolored, and bar items draw images, so the two are rendered
  /// to one.
  private var addIcon: Image {
    let count = model.requests.count
    guard count > 0 else { return Image(systemName: "plus") }
    return AddIconCache.shared.image(count: count, colorScheme: colorScheme, scale: displayScale)
  }

  // MARK: Content

  @ViewBuilder
  private var content: some View {
    switch model.friends {
    case .loading where model.inbox.isEmpty && model.groups.isEmpty:
      LoadingFriends()
    case .failed(let problem) where model.inbox.isEmpty && model.groups.isEmpty:
      ProblemCard(problem: Problem(kind: problem.kind, title: "Couldn't load your friends", message: problem.message)) {
        Button("Try Again") { Task { await model.refresh() } }
          .font(.headline)
          .buttonStyle(.glassProminent)
          .tint(Theme.primary)
          .foregroundStyle(Theme.onPrimary)
      }
      .padding(24)
      .refreshablePlaceholder()
      .background { Color(.systemGroupedBackground).ignoresSafeArea() }
      .refreshable { await refresh() }
    default:
      let rows = model.friendRows
      if rows.isEmpty, model.groups.isEmpty, query.isEmpty {
        NoFriendsYet { router.friendsSheet = .addFriends }
          .refreshablePlaceholder()
          .background {
            ZStack(alignment: .top) {
              Color(.systemGroupedBackground)
              EmberGlow(unread: 5, height: 640)
            }
            .ignoresSafeArea()
          }
          .refreshable { await refresh() }
      } else {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let groups = term.isEmpty ? model.groups : model.groups.filter { $0.name.localizedStandardContains(term) }
        list(rows.matching(term), groups: groups, term: term)
          .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search friends and groups")
      }
    }
  }

  private func list(_ rows: [FriendRows.Row], groups: [GroupSummary], term: String) -> some View {
    let rail = term.isEmpty ? displayedRail : []
    let friendCount = (model.friends.value ?? []).count
    let inColumn = sizeClass == .regular && Self.sideMargin(width) > 16
    return List {
      if inColumn {
        Section { ColumnTitle(title: "Friends") }
      }
      if term.isEmpty, let problem = model.inboxProblem {
        Section {
          NoticeCard(title: problem.title, message: problem.message, systemImage: problem.systemImage) {
            Button("Try Again") { Task { await model.refresh() } }
              .buttonStyle(.glass)
              .controlSize(.small)
          }
        }
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)
      }
      if !rail.isEmpty {
        railSection(rail)
      }
      let stalled = term.isEmpty ? model.needsAttention : []
      if !stalled.isEmpty {
        Section {
          // One edge-to-edge row for all the cards: a cell clips its
          // content, and a card's glass shadow cut at the cell edge read as a
          // gray band between and around the cards.
          VStack(spacing: 12) {
            ForEach(stalled) { send in
              StalledSendCard(send: send, people: people(for: send.item)) { act(on: send) }
            }
          }
          .padding(.horizontal, Self.sideMargin(width))
          .padding(.vertical, 12)
          .listRowInsets(EdgeInsets())
          .listRowBackground(Color.clear)
          .listRowSeparator(.hidden)
        } header: {
          // In line with the other headers despite the section's zero margins.
          Text("Needs attention").padding(.leading, Self.sideMargin(width))
        }
        .listSectionMargins(.horizontal, 0)
      }
      if term.isEmpty, !model.requests.isEmpty {
        Section { requestsRow }
      }
      ForEach(term.isEmpty ? model.signedInNotices : [], id: \.self) { notice in
        Section {
          NoticeCard(title: notice.title, message: notice.message, systemImage: notice.systemImage) {
            Button("Dismiss", systemImage: "xmark") { model.dismiss(notice) }
              .labelStyle(.iconOnly)
              .buttonStyle(.glass)
              .buttonBorderShape(.circle)
              .controlSize(.small)
          }
        }
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)
      }
      if !groups.isEmpty {
        Section("Groups") {
          ForEach(groups, id: \.id) { group in
            GroupRowView(
              group: group, members: group.memberAvatars.map(model.person(for:)),
              zoom: sizeClass == .regular ? nil : groupZoom
            ) {
              openGroup(group)
            }
            .listRowBackground(shownGroup == group.id ? Color(.systemFill) : nil)
            .swipeActions(edge: .leading, allowsFullSwipe: true) {
              Button("Send whisp", systemImage: "camera.fill") { router.compose(to: .group(group.id)) }
                .tint(Theme.graphite)
            }
            .contextMenu { groupMenu(group) }
          }
        }
      }
      if !rows.isEmpty {
        Section("Friends") {
          ForEach(rows) { row in
            let replayable = model.replays[row.id]
            FriendRowView(
              row: row,
              replayable: replayable,
              retry: { retry(row.friend) },
              more: { router.friendsSheet = .actions(row) },
              holdReplay: {
                guard let replayable else { return }
                if model.hasSeenReplayPrompt {
                  replayHaptic += 1
                  model.armReplay(for: row.friend.id)
                } else {
                  replayPrompt = (row.friend, replayable)
                }
              },
              openReplay: {
                guard let replayable else { return }
                model.openReplay(from: row.friend, replayable: replayable, source: "row-\(row.id)")
              }
            ) {
              model.select(row.friend, source: "row-\(row.id)")
            }
            .modifier(HistorySwipe(friend: row.isFriend ? row.friend : nil))
            .swipeActions(edge: .leading, allowsFullSwipe: true) {
              if !row.isFriend {
                Button("Send whisp", systemImage: "camera.fill") { router.compose(to: .friends([row.id])) }
                  .tint(Theme.graphite)
              }
            }
            .swipeActions(edge: .trailing) {
              if sizeClass == .regular {
                Button("More", systemImage: "ellipsis") { router.friendsSheet = .actions(row) }
                  .tint(Color(.systemGray))
              }
            }
            .accessibilityActions {
              if row.isFriend {
                Button("History", systemImage: "clock.arrow.circlepath") {
                  router.history.open(row.friend, animated: !isStill)
                }
                Button("Send whisp") { router.compose(to: .friends([row.id])) }
              }
              Button("More") { router.friendsSheet = .actions(row) }
            }
          }
        }
      }
      // Only for someone with no friends yet (groups or strangers' whisps fill the list):
      // with friends, an invitation under them reads as nagging (both apps).
      if !term.isEmpty, rows.isEmpty, groups.isEmpty {
        ContentUnavailableView.search(text: term)
          .listRowBackground(Color.clear)
      } else if term.isEmpty, friendCount == 0 {
        Section {
          FewFriendsCard { router.friendsSheet = .addFriends }
        }
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)
      }
    }
    .listStyle(.insetGrouped)
    .scrollContentBackground(.hidden)
    // A readable column on iPad (design.md 2.5): at most 640 pt wide.
    .contentMargins(.horizontal, Self.sideMargin(width), for: .scrollContent)
    .columnTitleDisplay(inColumn: inColumn)
    .onGeometryChange(for: CGFloat.self, of: \.size.width) { width = $0 }
    .background {
      ZStack(alignment: .top) {
        Color(.systemGroupedBackground)
        EmberGlow(unread: model.unreadCount)
      }
      .ignoresSafeArea()
    }
    .refreshable { await refresh() }
  }

  // MARK: New rail

  /// The held rail with live counts (a viewed sender's ring goes out at once).
  private var displayedRail: [RailEntry] {
    guard let heldRail else { return model.railEntries }
    let live = Dictionary(model.railEntries.map { ($0.id, $0) }) { first, _ in first }
    return heldRail.map { held in
      var entry = held
      entry.count = live[held.id]?.count ?? 0
      return entry
    }
  }

  @ViewBuilder
  private func railSection(_ rail: [RailEntry]) -> some View {
    if dynamicTypeSize.isAccessibilitySize {
      Section {
        ForEach(rail) { entry in
          Button { open(entry) } label: { RailRow(entry: entry) }
            .buttonStyle(.plain)
            .swipeActions(edge: .leading, allowsFullSwipe: true) {
              Button("Send whisp", systemImage: "camera.fill") { router.compose(to: entry.replyTarget) }
                .tint(Theme.graphite)
            }
            .accessibilityActions {
              Button("Send whisp") { router.compose(to: entry.replyTarget) }
            }
        }
      } header: {
        Text("New")
      }
    } else {
      // The rail draws its own header, so it comes in with the faces.
      Section {
        NewRail(entries: rail, open: open)
          .listRowInsets(EdgeInsets())
          .listRowBackground(Color.clear)
      }
    }
  }

  /// The rail is for what's new: a face, a person's or a group's, opens its
  /// whisps straight away, zooming out of that face. Rows are for places: a
  /// group row opens the group (design.md 13).
  private func open(_ entry: RailEntry) {
    switch entry.target {
    case .person:
      model.openWhisps(from: entry.id, source: "rail-\(entry.id)")
    case .group:
      openGroupWhisps(entry)
    }
  }

  private func openGroupWhisps(_ entry: RailEntry) {
    guard openingGroup == nil else { return }
    let generation = router.notificationGeneration
    openingGroup = entry.id
    Task {
      defer { openingGroup = nil }
      do {
        let items = try await model.core.groupInbox(groupId: entry.id).sorted { $0.receivedAt < $1.receivedAt }
        guard generation == router.notificationGeneration, router.opening == nil else { return }
        let entries = items.map { ViewerEntry(item: $0, sender: groupSender(of: $0)) }
        if let request = ViewerRequest(entries: entries) {
          router.view(request, from: "rail-\(entry.id)")
        } else if let group = model.groups.first(where: { $0.id == entry.id }) {
          // Opened elsewhere meanwhile: the group shows what's left.
          openGroup(group)
        }
      } catch {
        problem = Problem(error)
      }
    }
  }

  /// A group whisp's sender: a friend, or the name the group inbox carries.
  private func groupSender(of item: InboxItem) -> Person {
    let known = model.person(for: item.senderId)
    guard known.isUnknown, let name = item.senderName else { return known }
    return Person(id: item.senderId, name: name, imageURL: nil)
  }

  private func openGroup(_ group: GroupSummary) {
    if sizeClass == .regular {
      // Beside the list, one group at a time.
      router.friendsPath = [.group(group.id)]
    } else {
      router.friendsPath.append(.group(group.id))
    }
  }

  // MARK: Rows

  private var requestsRow: some View {
    Button {
      router.friendsSheet = .addFriends
    } label: {
      HStack(spacing: 14) {
        // In the avatar column, so the title lines up with the names below.
        Image(systemName: "person.crop.circle.badge.plus")
          .font(.system(size: 34))
          .symbolRenderingMode(.palette)
          .foregroundStyle(Theme.signal, .primary)
          .frame(width: 63)
          .accessibilityHidden(true)
        Text(model.requests.count == 1 ? "1 friend request" : "\(model.requests.count) friend requests")
          .font(.body.weight(.semibold))
        Spacer(minLength: 8)
        Image(systemName: "chevron.right")
          .font(.footnote.weight(.semibold))
          .foregroundStyle(.tertiary)
      }
      .frame(minHeight: 52)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .listRowInsets(FriendRowView.insets)
    .accessibilityHint("Opens Add Friends")
  }

  @ViewBuilder
  private func groupMenu(_ group: GroupSummary) -> some View {
    Button("Open Group", systemImage: "person.3") { router.friendsPath.append(.group(group.id)) }
    Button("Group Settings", systemImage: "gearshape") {
      router.friendsPath.append(contentsOf: [.group(group.id), .groupSettings(group.id)])
    }
    Button("Send whisp", systemImage: "camera") { router.compose(to: .group(group.id)) }
    Divider()
    Button("Leave Group", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { leaving = group }
  }

  // MARK: Actions

  private func refresh() async {
    refreshes += 1
    await model.refresh()
  }

  private func retry(_ friend: Friend) {
    perform { try await model.retryPausedSends(to: friend.id) }
  }

  private func act(on send: StalledSend) {
    switch send.action {
    case .retry: perform { try await model.retrySend(send.item) }
    case .dismiss, .gotIt: perform { try await model.dismissSend(send.item) }
    }
  }

  /// A stalled send's faces: its group's members, or the friends it was for.
  private func people(for item: OutboxItem) -> [Person] {
    if let groupId = item.groupId {
      return model.groups.first { $0.id == groupId }?.memberAvatars.map(model.person(for:)) ?? []
    }
    return item.recipientIds.map { model.person(for: $0) }
  }

  private func perform(_ action: @escaping @MainActor () async throws -> Void) {
    Task {
      do { try await action() } catch { problem = Problem(error, during: "update friends") }
    }
  }
}

// MARK: - Rows

/// Tapping the row opens whisps or starts a reply; tapping "Send paused ·
/// Tap to retry" retries the paused sends instead (Expo `FriendListRow`).
struct FriendRowView: View {
  let row: FriendRows.Row
  private var friend: Friend { row.friend }
  var replayable: ReplayableFriend? = nil
  var retry: (() -> Void)?
  var more: (() -> Void)?
  var holdReplay: (() -> Void)?
  var openReplay: (() -> Void)?
  let action: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Environment(\.isStill) private var isStill
  @State private var deliveries = 0

  private var status: FriendStatus { row.status }
  private var hasUnread: Bool { friend.unreadCount > 0 }
  private var replayLoaded: Bool { !hasUnread && replayable?.loaded == true }
  private var canHoldReplay: Bool { !hasUnread && replayable != nil && replayable?.loaded == false }

  var body: some View {
    Group {
      if dynamicTypeSize.isAccessibilitySize {
        // Stack vertically so long names and statuses get the full width.
        VStack(alignment: .leading, spacing: 6) {
          avatar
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
              if friend.streak > 0 { StreakBadge(friend: friend).fixedSize() }
            }
            statusLine
          }
          Spacer(minLength: 8)
        }
      }
    }
    .foregroundStyle(.primary)
    .frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
    .overlay(alignment: .leading) { failedMark }
    .contentShape(.rect)
    // A gesture, not a Button, so the retry button inside keeps its own taps.
    .gesture(
      LongPressGesture().exclusively(before: TapGesture()).onEnded { result in
        switch result {
        case .first:
          if canHoldReplay { holdReplay?() } else { more?() }
        case .second:
          if replayLoaded { openReplay?() } else { action() }
        }
      }
    )
    .listRowInsets(FriendRowView.insets)
    .onChange(of: status) { old, new in
      if case .sending = old, case .sent = new { deliveries += 1 }
    }
    .sensoryFeedback(.success, trigger: deliveries)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(accessibilityText)
    .accessibilityAddTraits(.isButton)
    .accessibilityHint(
      hasUnread ? "Opens the whisps. Each can be viewed once."
        : replayLoaded ? "Replays the whisp."
        : "Takes a photo for \(friend.name)"
    )
    .accessibilityAction(.default) {
      if replayLoaded { openReplay?() } else { action() }
    }
    .accessibilityActions {
      if canHoldReplay, let holdReplay {
        Button("Hold to replay", action: holdReplay)
      }
      if let retry, status.isPaused {
        Button("Retry sending whisp to \(friend.name)", action: retry)
      }
    }
  }

  /// Tight rows: the avatar plus 6 pt above and below.
  static let insets = EdgeInsets(top: 6, leading: 16, bottom: 6, trailing: 16)

  /// A failed send marks the row with a short red bar inside its leading
  /// edge, clear of the card's corners.
  @ViewBuilder
  private var failedMark: some View {
    if status == .failed {
      Capsule()
        .fill(.red)
        .frame(width: 3)
        .padding(.vertical, 12)
        .offset(x: -10)
        .accessibilityHidden(true)
    }
  }

  private var avatar: some View {
    let state: RingState = switch status {
    case .sent, .received: .none
    default: RingState(status, unreadCount: 0)
    }
    return EmberRing(Person(friend), diameter: 52, state: state)
      .viewerSource("row-\(friend.id)", cornerRadius: 30)
  }

  private var name: some View {
    Text(friend.name).font(.body.weight((hasUnread || replayLoaded) ? .bold : .semibold))
  }

  @ViewBuilder
  private var statusLine: some View {
    if replayLoaded, let replayable {
      let loadedStatus = FriendStatus.received(replayable.mediaKind, at: replayable.openedAt, unread: true, replayed: false)
      HStack(alignment: dynamicTypeSize.isAccessibilitySize ? .firstTextBaseline : .center, spacing: 6) {
        StatusGlyph(status: loadedStatus)
        loadedStatus.line(unreadCount: replayable.count)
      }
      .font(.subheadline)
    } else if canHoldReplay, let replayable {
      HoldToReplayLine(
        kind: replayable.mediaKind ?? status.mediaKind,
        date: status.date ?? replayable.openedAt
      )
      .font(.subheadline)
    } else {
      let line = HStack(alignment: dynamicTypeSize.isAccessibilitySize ? .firstTextBaseline : .center, spacing: 6) {
        StatusGlyph(status: status)
          .keyframeAnimator(initialValue: CGFloat.zero, trigger: isStill ? 0 : deliveries) { view, y in
            view.offset(y: y)
          } keyframes: { _ in
            KeyframeTrack {
              CubicKeyframe(CGFloat(-3), duration: 0.12)
              CubicKeyframe(CGFloat.zero, duration: 0.16)
            }
          }
        status.line(unreadCount: friend.unreadCount)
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
  }

  private var accessibilityText: String {
    var parts = [friend.name]
    parts.append(status.spokenText(unreadCount: friend.unreadCount))
    if let date = status.date { parts.append(date.formatted(.relative(presentation: .named))) }
    if friend.streak > 0 {
      parts.append(friend.streakExpiresAt == nil ? "\(friend.streak) day streak" : "\(friend.streak) day streak, ending soon")
    }
    return parts.joined(separator: ", ")
  }
}

/// Snapchat-style alternating cue for a 2-minute replayable whisp: keeps the
/// hollow regular whisp diamond stationary while vertically sliding the label
/// between "You opened · <time>" and "Hold to replay" inside clipped bounds.
private struct HoldToReplayLine: View {
  let kind: MediaKind?
  let date: Date
  @Environment(\.isStill) private var isStill
  @ScaledMetric(relativeTo: .subheadline) private var glyphSize: CGFloat = 18
  @State private var showHint = false

  var body: some View {
    HStack(spacing: 6) {
      ReceiptGlyph.received(unread: false, kind: kind)
        .frame(width: glyphSize, height: glyphSize)
      ZStack(alignment: .leading) {
        if showHint {
          Text("Hold to replay")
            .foregroundStyle(Theme.ash)
            .lineLimit(1)
            .transition(
              .asymmetric(
                insertion: .move(edge: .bottom).combined(with: .opacity),
                removal: .move(edge: .top).combined(with: .opacity)
              )
            )
        } else {
          Text("You opened · \(RelativeTime.short(date))")
            .foregroundStyle(Theme.ash)
            .lineLimit(1)
            .transition(
              .asymmetric(
                insertion: .move(edge: .bottom).combined(with: .opacity),
                removal: .move(edge: .top).combined(with: .opacity)
              )
            )
        }
      }
      .clipped()
    }
    .task(id: isStill) {
      guard !isStill else { return }
      while !Task.isCancelled {
        try? await Task.sleep(for: .seconds(3))
        guard !Task.isCancelled else { return }
        withAnimation(.easeInOut(duration: 0.24)) {
          showHint.toggle()
        }
      }
    }
  }
}

struct GroupRowView: View {
  let group: GroupSummary
  let members: [Person]
  /// Where the group's screen zooms out of, when it opens by navigation.
  var zoom: Namespace.ID?
  let action: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  private var hasUnread: Bool { group.unreadCount > 0 }

  var body: some View {
    Button(action: action) {
      Group {
        if dynamicTypeSize.isAccessibilitySize {
          VStack(alignment: .leading, spacing: 6) {
            avatar
            Text(group.name).font(.body.weight(hasUnread ? .bold : .semibold))
            subtitle.font(.subheadline)
          }
        } else {
          HStack(spacing: 14) {
            avatar
            VStack(alignment: .leading, spacing: 3) {
              Text(group.name).font(.body.weight(hasUnread ? .bold : .semibold)).lineLimit(1)
              subtitle.font(.subheadline).lineLimit(1)
            }
            Spacer(minLength: 8)
          }
        }
      }
      .frame(minHeight: 64)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .listRowInsets(FriendRowView.insets)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(accessibilityText)
    .accessibilityAddTraits(.isButton)
  }

  @ViewBuilder
  private var avatar: some View {
    let ring = EmberRing(state: .none, diameter: 52) {
      GroupAvatar(members: members, size: 52, ringed: true)
    }
    if let zoom {
      ring.matchedTransitionSource(id: "group-\(group.id)", in: zoom) { $0.clipShape(.rect(cornerRadius: 30)) }
    } else {
      ring
    }
  }

  @ViewBuilder
  private var subtitle: some View {
    if hasUnread {
      let status = FriendStatus.received(nil, at: group.lastMessageAt, unread: true, replayed: false)
      HStack(spacing: 6) {
        StatusGlyph(status: status)
        status.line(unreadCount: group.unreadCount)
      }
    } else if let at = group.lastMessageAt {
      // Groups report sends but never an opened receipt.
      HStack(spacing: 6) {
        let glyph: ReceiptGlyph = group.lastSentByMe ? .sent(opened: false) : .received(unread: false)
        glyph.frame(width: 18, height: 18)
        Text("\(group.lastSentByMe ? "Sent" : "Received") · \(RelativeTime.short(at))").foregroundStyle(Theme.ash)
      }
    } else {
      Text(group.memberCount == 1 ? "1 member" : "\(group.memberCount) members").foregroundStyle(Theme.ash)
    }
  }

  private var accessibilityText: String {
    var parts = [group.name, "group", group.memberCount == 1 ? "1 member" : "\(group.memberCount) members"]
    if hasUnread {
      parts.append(group.unreadCount == 1 ? "1 new whisp" : "\(group.unreadCount) new whisps")
    }
    return parts.joined(separator: ", ")
  }
}

// MARK: - Notices and footer

/// A glass card for something the person should know (an inbox problem, a
/// migration notice), with one trailing action.
private struct NoticeCard<Action: View>: View {
  let title: String
  let message: String
  let systemImage: String
  @ViewBuilder var action: Action

  var body: some View {
    HStack(alignment: .top, spacing: 14) {
      Image(systemName: systemImage)
        .font(.title3)
        .symbolRenderingMode(.hierarchical)
        .foregroundStyle(Theme.primary)
        .frame(width: 28)
        .accessibilityHidden(true)
      VStack(alignment: .leading, spacing: 3) {
        Text(title).font(.subheadline.weight(.semibold))
        Text(message).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
      }
      .accessibilityElement(children: .combine)
      Spacer(minLength: 4)
      action
    }
    .padding(18)
    .glassEffect(.regular, in: .rect(cornerRadius: 28))
  }
}

/// An invitation for someone with no friends yet, under their groups or
/// whisps from people who aren't friends: the mark breathing over a soft
/// halo, in a glass card.
private struct FewFriendsCard: View {
  let add: () -> Void
  @Environment(\.isStill) private var isStill

  var body: some View {
    VStack(spacing: 16) {
      ZStack {
        AmbientClock { t in
          let breath = isStill ? 1 : 0.85 + 0.15 * sin(t / Motion.breathePeriod * 2 * .pi)
          Circle()
            .fill(
              RadialGradient(
                colors: [Theme.primary.opacity(0.14), Theme.primary.opacity(0)], center: .center, startRadius: 0,
                endRadius: 44)
            )
            .frame(width: 88, height: 88)
            .scaleEffect(breath)
        }
        WhispMark()
          .foregroundStyle(Theme.primary)
          .frame(height: 40)
      }
      .frame(height: 72)
      .accessibilityHidden(true)
      VStack(spacing: 4) {
        Text("whisp is better with friends.")
          .font(.system(.headline, design: .rounded, weight: .bold))
        Text("Add someone by their username.")
          .font(.subheadline)
          .foregroundStyle(.secondary)
      }
      .multilineTextAlignment(.center)
      Button(action: add) {
        Label("Add Friends", systemImage: "person.badge.plus").font(.headline)
      }
      .buttonStyle(.glass)
      .controlSize(.large)
    }
    .frame(maxWidth: .infinity)
    .padding(.vertical, 28)
    .padding(.horizontal, 24)
    .glassEffect(.regular, in: .rect(cornerRadius: 28))
    .padding(.top, 8)
    .accessibilityElement(children: .contain)
  }
}

/// No friends at all: the hearth, an orbiting invitation, one action.
private struct NoFriendsYet: View {
  let add: () -> Void

  var body: some View {
    VStack(spacing: 28) {
      orbit
      VStack(spacing: 8) {
        Text("No friends yet")
          .font(.system(.title2, design: .rounded, weight: .bold))
          .accessibilityAddTraits(.isHeader)
        Text("Add friends by their username to start sending whisps.")
          .font(.body)
          .foregroundStyle(.secondary)
          .multilineTextAlignment(.center)
      }
      Button(action: add) {
        Label("Add Friends", systemImage: "person.badge.plus")
          .font(.headline)
          .padding(.horizontal, 8)
      }
      .buttonStyle(.glassProminent)
      .tint(Theme.primary)
      .foregroundStyle(Theme.onPrimary)
      .controlSize(.extraLarge)
    }
    .padding(32)
    .frame(maxWidth: 480)
  }

  /// `person.badge.plus` with three dotted glass circles circling it.
  private var orbit: some View {
    AmbientClock { t in
      let base = t / 12 * 2 * .pi
      ZStack {
        ForEach(0..<3, id: \.self) { index in
          let angle = base + Double(index) * 2 * .pi / 3
          Circle()
            .strokeBorder(style: StrokeStyle(lineWidth: 1.5, dash: [3, 4]))
            .foregroundStyle(Theme.primary.opacity(0.35))
            .frame(width: 36, height: 36)
            .glassEffect(.regular, in: .circle)
            .offset(x: cos(angle - .pi / 2) * 78, y: sin(angle - .pi / 2) * 78)
        }
        Image(systemName: "person.badge.plus")
          .font(.system(size: 48, weight: .medium))
          .symbolRenderingMode(.hierarchical)
          .foregroundStyle(Theme.primary)
          .frame(width: 112, height: 112)
          .glassEffect(.regular, in: .circle)
      }
      .frame(width: 200, height: 200)
    }
    .accessibilityHidden(true)
  }
}

extension View {
  /// Holds a list to `FriendsScreen.readableWidth` when there is room to
  /// spare; narrower, the system's own margins (which also keep clear of a
  /// split view's floating list column) apply.
  @ViewBuilder
  func readableColumnMargins(_ width: CGFloat) -> some View {
    let margin = FriendsScreen.sideMargin(width)
    if margin > 16 {
      contentMargins(.horizontal, margin, for: .scrollContent)
    } else {
      self
    }
  }
}

/// iPad's detail column before a group is open: what's waiting, under the
/// same hearth as the list, with the way to open it; or, when nothing is,
/// the way to send something.
private struct NothingChosen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.isStill) private var isStill
  @State private var opening = false

  var body: some View {
    let faces = model.waitingFaces
    let count = model.unreadCount
    VStack(spacing: 22) {
      if count > 0, !faces.isEmpty {
        FacePile(people: faces, size: 64, ring: Theme.signal)
          .viewerSource("detail-waiting", cornerRadius: 32)
          .frame(height: 96)
          .accessibilityHidden(true)
        text(
          title: count == 1 ? "1 new whisp" : "\(count) new whisps",
          message: "From \(model.waitingNames). Each can be viewed once.")
        VStack(spacing: 12) {
          Button {
            guard !opening else { return }
            opening = true
            Task {
              await model.openAllWhisps(source: "detail-waiting")
              opening = false
            }
          } label: {
            Label("View whisps", systemImage: "eye.fill").font(.headline).frame(minWidth: 200)
          }
          .buttonStyle(.glassProminent)
          .tint(Theme.primary)
          .foregroundStyle(Theme.onPrimary)
          .controlSize(.large)
          .accessibilityHint("Opens every new whisp, oldest first. Each can be viewed once.")
          cameraButton(prominent: false)
        }
      } else {
        mark
        text(title: "All caught up", message: nil)
        cameraButton(prominent: true)
      }
    }
    .padding(32)
    .frame(maxWidth: 440)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .background {
      ZStack(alignment: .top) {
        Color(.systemGroupedBackground)
        EmberGlow(unread: count, height: 520)
      }
      .ignoresSafeArea()
    }
    .animation(isStill ? nil : .smooth(duration: 0.4), value: count == 0)
  }

  private func text(title: String, message: String?) -> some View {
    VStack(spacing: 8) {
      Text(title)
        .font(.system(.title, design: .rounded, weight: .bold))
        .contentTransition(.numericText())
        .accessibilityAddTraits(.isHeader)
      if let message {
        Text(message)
          .font(.body)
          .foregroundStyle(.secondary)
          .fixedSize(horizontal: false, vertical: true)
      }
    }
    .multilineTextAlignment(.center)
  }

  @ViewBuilder
  private func cameraButton(prominent: Bool) -> some View {
    let button = Button {
      router.tab = .camera
    } label: {
      Label("Open Camera", systemImage: "camera.fill").font(.headline).frame(minWidth: 200)
    }
    .controlSize(.large)
    if prominent {
      button.buttonStyle(.glassProminent).tint(Theme.primary).foregroundStyle(Theme.onPrimary)
    } else {
      button.buttonStyle(.glass)
    }
  }

  /// The mark over a small breathing halo, as on the few-friends card.
  private var mark: some View {
    ZStack {
      AmbientClock { t in
        let breath = isStill ? 1 : 0.85 + 0.15 * sin(t / Motion.breathePeriod * 2 * .pi)
        Circle()
          .fill(RadialGradient(colors: [Theme.primary.opacity(0.14), .clear], center: .center, startRadius: 0, endRadius: 60))
          .frame(width: 120, height: 120)
          .scaleEffect(breath)
          .dithered()
      }
      WhispMark().foregroundStyle(Theme.primary).frame(height: 52)
    }
    .frame(height: 96)
    .accessibilityHidden(true)
  }
}

/// Placeholder rows and rail while friends first load, with a warm shimmer.
/// The rail placeholders use `NewRail`'s exact item frame and margins, so
/// nothing jumps when the real rail arrives.
private struct LoadingFriends: View {
  var body: some View {
    List {
      Section {
        VStack(alignment: .leading, spacing: 0) {
          NewRail.Header()
          HStack(spacing: NewRail.spacing) {
            ForEach(0..<3, id: \.self) { _ in
              VStack(spacing: 6) {
                Circle().fill(.quaternary)
                  .frame(width: NewRail.diameter, height: NewRail.diameter)
                  .frame(width: NewRail.ringFrame, height: NewRail.ringFrame)
                Capsule().fill(.quaternary).frame(width: 44, height: 12)
              }
              .frame(width: NewRail.itemWidth)
            }
          }
          .padding(.horizontal, NewRail.margin)
          .padding(.vertical, 6)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets())
      }
      Section("Friends") {
        ForEach(Friend.placeholders, id: \.id) { friend in
          FriendRowView(row: .init(friend: friend, isFriend: true)) {}
        }
      }
    }
    .listStyle(.insetGrouped)
    .scrollContentBackground(.hidden)
    .background {
      ZStack(alignment: .top) {
        Color(.systemGroupedBackground)
        EmberGlow(unread: 0)
      }
      .ignoresSafeArea()
    }
    .redacted(reason: .placeholder)
    .emberShimmer()
    .disabled(true)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("Loading friends")
  }
}

extension View {
  /// A warm sweep across placeholder content (off with Reduce Motion).
  func emberShimmer() -> some View {
    modifier(EmberShimmer())
  }
}

private struct EmberShimmer: ViewModifier {
  @Environment(\.isStill) private var isStill

  func body(content: Content) -> some View {
    content.overlay {
      if !isStill {
        AmbientClock { t in
          let phase = (t / 1.2).truncatingRemainder(dividingBy: 1)
          GeometryReader { proxy in
            LinearGradient(
              colors: [.clear, Theme.primary.opacity(0.07), .clear], startPoint: .leading, endPoint: .trailing
            )
            .frame(width: proxy.size.width * 0.6)
            .offset(x: (phase * 1.6 - 0.6) * proxy.size.width)
          }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
      }
    }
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

/// Caches the rendered `+` toolbar badge so FriendsScreen body re-evaluations and tab switches
/// never run `ImageRenderer` synchronously on the main thread.
@MainActor final class AddIconCache {
  static let shared = AddIconCache()

  private struct Key: Equatable {
    let count: Int
    let colorScheme: ColorScheme
    let scale: CGFloat
    let hue: SignalHue
  }

  private var entries: [(key: Key, image: Image)] = []
  private var lastEntry: (key: Key, image: Image)?

  func image(count: Int, colorScheme: ColorScheme, scale: CGFloat) -> Image {
    let key = Key(count: count, colorScheme: colorScheme, scale: scale, hue: PersonalSignal.shared.hue)
    if let last = lastEntry, last.key == key { return last.image }
    if let hit = entries.first(where: { $0.key == key }) {
      lastEntry = hit
      return hit.image
    }
    let renderer = ImageRenderer(content: AddIcon(count: count).environment(\.colorScheme, colorScheme))
    renderer.scale = scale
    guard let rendered = renderer.uiImage else { return Image(systemName: "plus") }
    let image = Image(uiImage: rendered.withRenderingMode(.alwaysOriginal))
    let entry = (key, image)
    if entries.count >= 8 { entries.removeFirst() }
    entries.append(entry)
    lastEntry = entry
    return image
  }

  func clear() {
    entries.removeAll()
    lastEntry = nil
  }
}

/// The + with a count capsule at its top trailing corner, in the accent with
/// white digits like every count badge.
private struct AddIcon: View {
  let count: Int

  var body: some View {
    Image(systemName: "plus")
      .font(.system(size: 19, weight: .medium))
      .foregroundStyle(Color.primary)
      .frame(width: 34, height: 30)
      .overlay(alignment: .topTrailing) {
        Text("\(count)")
          .font(.system(size: 11, weight: .bold, design: .rounded).monospacedDigit())
          .foregroundStyle(.white)
          .padding(.horizontal, 4)
          .frame(minWidth: 15, minHeight: 15)
          .background(Theme.signal, in: .capsule)
      }
  }
}
