import SwiftUI
import WhispCore

/// A group's unread whisps (Expo `group.tsx`), kept current by the core's
/// group inbox listener while the screen is open.
struct GroupScreen: View {
  let groupId: String
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @State private var details: Loadable<GroupDetails> = .loading
  @State private var groupInbox: GroupInbox
  @State private var history: [GroupHistoryEntry] = []
  @State private var width: CGFloat = 0
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  init(groupId: String) {
    self.groupId = groupId
    _groupInbox = State(initialValue: GroupInbox(groupId: groupId))
  }

  private var inbox: Loadable<[InboxItem]> { groupInbox.items }

  private var summary: GroupSummary? { model.groups.first { $0.id == groupId } }
  private var name: String { details.value?.name ?? summary?.name ?? "Group" }

  var body: some View {
    content
      .navigationTitle(name)
      .navigationBarTitleDisplayMode(.inline)
      // The header names the group. The bar keeps its buttons.
      .toolbar(removing: .title)
      .toolbar {
        ToolbarItem(placement: .topBarTrailing) {
          Button("Group Settings", systemImage: "gearshape") { router.friendsPath.append(.groupSettings(groupId)) }
        }
      }
      .safeAreaBar(edge: .bottom) {
        if case .loaded = inbox {
          sendButton.padding(.horizontal, 20).padding(.bottom, 8)
        }
      }
      .refreshable { await load() }
      .task { await groupInbox.follow(core: model.core) }
      .task { await load() }
      .onChange(of: summary == nil) { _, gone in
        // Left (here or elsewhere): close the screen.
        if gone, details.value != nil { router.friendsPath.removeAll() }
      }
      .onChange(of: inbox.value?.count) { _, _ in
        Task { await loadHistory() }
      }
      .onChange(of: summary?.lastMessageId) { _, _ in
        Task { await loadHistory() }
      }
  }

  private var members: [Person] {
    if let details = details.value { return details.members.map(Person.init) }
    return summary?.memberAvatars.map(model.person(for:)) ?? []
  }

  @ViewBuilder
  private var content: some View {
    switch (details, inbox) {
    case (.failed(let problem), _), (_, .failed(let problem)):
      ContentUnavailableView {
        Label("Couldn't load this group", systemImage: problem.systemImage)
      } description: {
        Text(problem.message)
      } actions: {
        Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
      }
      .refreshablePlaceholder()
    case (_, .loading):
      List {
        Section {
          header
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
        }
        // Skeleton rows while the group's whisps load.
        Section {
          ForEach(Friend.placeholders.prefix(2), id: \.id) { friend in
            FriendRowView(row: .init(friend: friend, isFriend: true)) {}
          }
        }
        .redacted(reason: .placeholder)
        .emberShimmer()
        .disabled(true)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading the group")
      }
      .listStyle(.insetGrouped)
      .scrollContentBackground(.hidden)
      .background { Color(.systemGroupedBackground).ignoresSafeArea() }
    case (_, .loaded(let items)):
      let unreadIds = Set(items.map(\.messageId))
      let recent = history.filter { entry in
        entry.sentByMe || (entry.openedByMeAt != nil && !unreadIds.contains(entry.messageId))
      }
      List {
        Section {
          header
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
        }
        if items.isEmpty && recent.isEmpty {
          Section {
            NothingNew(name: name)
              .listRowInsets(EdgeInsets())
              .listRowBackground(Color.clear)
          }
        }
        if !items.isEmpty {
          Section("New whisps") {
            ForEach(GroupInboxSender.grouped(items)) { group in
              senderRow(group)
            }
          }
        }
        if !recent.isEmpty {
          Section("Recent") {
            ForEach(recent, id: \.messageId) { entry in
              historyRow(entry)
            }
          }
        }
      }
      .listStyle(.insetGrouped)
      .scrollContentBackground(.hidden)
      .readableColumnMargins(width)
      .onGeometryChange(for: CGFloat.self, of: \.size.width) { width = $0 }
      .background {
        ZStack(alignment: .top) {
          Color(.systemGroupedBackground)
          EmberGlow(unread: items.count, height: 300)
        }
        .ignoresSafeArea()
      }
    }
  }

  /// One person's waiting whisps: their ring, what the newest is and when,
  /// and how many. A tap opens them oldest first.
  private func senderRow(_ group: GroupInboxSender) -> some View {
    let person = sender(of: group.newest)
    let status = FriendStatus.received(group.newest.mediaKind, at: group.newest.receivedAt, unread: true, replayed: false)
    return Button {
      open(group)
    } label: {
      let avatar = EmberRing(person, diameter: 52, state: RingState(ring: .unread(group.newest.mediaKind, count: group.items.count)))
        .viewerSource("group-sender-\(group.id)", cornerRadius: 30)
      let name = Text(person.name).font(.body.bold())
      let count = CountBadge(count: group.items.count)
      Group {
        if dynamicTypeSize.isAccessibilitySize {
          VStack(alignment: .leading, spacing: 6) {
            HStack {
              avatar
              Spacer()
              count
            }
            name
            HStack(alignment: .firstTextBaseline, spacing: 6) {
              StatusGlyph(status: status)
              Text(status.text).fontWeight(.semibold).foregroundStyle(status.textStyle)
            }
            .font(.subheadline)
            Text(RelativeTime.short(group.newest.receivedAt)).font(.caption).foregroundStyle(Theme.ash)
          }
        } else {
          HStack(spacing: 14) {
            avatar
            VStack(alignment: .leading, spacing: 3) {
              name
              HStack(spacing: 6) {
                StatusGlyph(status: status)
                status.line
              }
              .font(.subheadline)
            }
            .lineLimit(1)
            Spacer(minLength: 8)
            count
          }
        }
      }
      .frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .listRowInsets(FriendRowView.insets)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(
      "\(person.name), \(group.items.count == 1 ? "1 new whisp" : "\(group.items.count) new whisps"), \(status.text), \(RelativeTime.short(group.newest.receivedAt))")
    .accessibilityAddTraits(.isButton)
    .accessibilityHint("Opens the whisps. Each can be viewed once.")
  }

  private var header: some View {
    VStack(spacing: 14) {
      VStack(spacing: 2) {
        Text(name)
          .font(.system(dynamicTypeSize.isAccessibilitySize ? .headline : .title, design: .rounded, weight: .bold))
          .multilineTextAlignment(.center)
          .accessibilityAddTraits(.isHeader)
        Text(memberCount == 1 ? "1 member" : "\(memberCount) members")
          .font(dynamicTypeSize.isAccessibilitySize ? .caption : .subheadline)
          .foregroundStyle(.secondary)
      }
      .accessibilityElement(children: .combine)
      memberStrip
    }
    .frame(maxWidth: .infinity)
    .padding(.top, 4)
    .padding(.bottom, 8)
  }

  private var memberCount: Int {
    details.value.map { $0.members.count } ?? summary.map { Int($0.memberCount) } ?? members.count
  }

  /// Everyone in the group, you first, then by name. A friend's face opens
  /// their profile.
  private var memberStrip: some View {
    let me = model.account?.id
    let sorted = members.sorted { a, b in
      if (a.id == me) != (b.id == me) { return a.id == me }
      return a.name.localizedStandardCompare(b.name) == .orderedAscending
    }
    let strip = HStack(spacing: 4) {
      ForEach(sorted) { person in
        let face = VStack(spacing: 6) {
          Avatar(person, size: 48)
          Text(person.id == me ? "you" : person.firstName)
            .font(.caption.weight(.semibold))
            .foregroundStyle(person.id == me ? .secondary : .primary)
            .lineLimit(1)
        }
        .frame(width: 64)
        .contentShape(.rect)
        // Only a friend's face is a button, for assistive technologies too.
        if model.friends.value?.contains(where: { $0.id == person.id }) == true {
          Button {
            router.friendsSheet = .profile(person)
          } label: {
            face
          }
          .buttonStyle(.plain)
          .accessibilityLabel(person.name)
          .accessibilityHint("Shows their profile")
        } else {
          face
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(person.id == me ? "You" : person.name)
        }
      }
    }
    .padding(.vertical, 4)
    // Center the members below the name when everyone fits, scroll otherwise.
    return ViewThatFits(in: .horizontal) {
      strip.padding(.horizontal, 16).frame(maxWidth: .infinity)
      ScrollView(.horizontal) { strip }
        .contentMargins(.horizontal, 16, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
    }
    // Faces are the point here; their names stop growing before they truncate.
    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    .accessibilityElement(children: .contain)
    .accessibilityLabel("Members")
  }

  private var sendButton: some View {
    Button {
      router.compose(to: .group(groupId))
    } label: {
      Label(dynamicTypeSize.isAccessibilitySize ? "Send whisp" : "Send to \(name)", systemImage: "camera.fill")
        .font(.headline.bold())
        .lineLimit(2)
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
    }
    .accessibilityLabel("Send to \(name)")
    .buttonStyle(.glassProminent)
    .tint(Theme.primary)
    .foregroundStyle(Theme.onPrimary)
    .controlSize(.extraLarge)
    .frame(maxWidth: 480)
    // Pinned over the list: it stops growing before it hides the whisps.
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
  }

  private func sender(of item: InboxItem) -> Person {
    if let member = details.value?.members.first(where: { $0.id == item.senderId }) { return Person(member) }
    guard let name = item.senderName else { return Person(id: item.senderId, name: "Someone", imageURL: nil, isUnknown: true) }
    return Person(id: item.senderId, name: name, imageURL: nil)
  }

  private func open(_ group: GroupInboxSender) {
    let entries = group.items.map { ViewerEntry(item: $0, sender: sender(of: $0)) }
    guard let request = ViewerRequest(entries: entries) else { return }
    router.view(request, from: "group-sender-\(group.id)")
  }

  private func historyRow(_ entry: GroupHistoryEntry) -> some View {
    let person = Person(id: entry.senderId, name: entry.senderName, imageURL: entry.senderImageUrl.flatMap(URL.init(string:)))
    let title = entry.sentByMe ? "You" : entry.senderName
    let statusText: String = {
      guard entry.sentByMe else { return "Received" }
      let viewers = entry.openedBy
      switch viewers.count {
      case 0: return "Delivered"
      case 1: return "Opened by \(viewers[0].name.split(separator: " ").first.map(String.init) ?? viewers[0].name)"
      case 2:
        let first = viewers[0].name.split(separator: " ").first.map(String.init) ?? viewers[0].name
        let second = viewers[1].name.split(separator: " ").first.map(String.init) ?? viewers[1].name
        return "Opened by \(first) and \(second)"
      default:
        let total = max(Int(entry.recipientCount), viewers.count)
        return "Opened by \(viewers.count) of \(total)"
      }
    }()
    let glyph: ReceiptGlyph = entry.sentByMe
      ? .sent(opened: entry.openedByAll, kind: entry.mediaKind)
      : .received(unread: false, kind: entry.mediaKind)
    return HStack(spacing: 14) {
      Avatar(person, size: 44)
      VStack(alignment: .leading, spacing: 3) {
        Text(title).font(.body.weight(.semibold)).lineLimit(1)
        HStack(spacing: 6) {
          glyph.frame(width: 16, height: 16)
          Text("\(statusText) · \(RelativeTime.short(entry.sentAt))")
            .foregroundStyle(Theme.ash)
            .lineLimit(1)
        }
        .font(.subheadline)
      }
      Spacer(minLength: 8)
    }
    .frame(minHeight: 56)
    .listRowInsets(FriendRowView.insets)
    .accessibilityElement(children: .combine)
  }

  private func load() async {
    async let details: Void = loadDetails()
    async let inbox: Void = groupInbox.load(core: model.core)
    async let history: Void = loadHistory()
    _ = await (details, inbox, history)
  }

  private func loadHistory() async {
    if let loaded = try? await model.core.groupHistory(groupId: groupId) {
      history = loaded
    }
  }

  private func loadDetails() async {
    do {
      details = .loaded(try await model.core.group(groupId: groupId))
    } catch {
      if details.value == nil { details = .failed(Problem(error)) }
    }
  }
}

/// Nothing new in a group: a calm, spent ember and an invitation to start.
private struct NothingNew: View {
  let name: String

  var body: some View {
    VStack(spacing: 12) {
      Image(systemName: "flame")
        .font(.system(size: 40, weight: .regular))
        .foregroundStyle(Theme.ash)
        .accessibilityHidden(true)
      VStack(spacing: 4) {
        Text("No new whisps")
          .font(.system(.headline, design: .rounded, weight: .bold))
        Text("whisps from \(name) land here. Each one can be viewed once.")
          .font(.subheadline)
          .foregroundStyle(.secondary)
          .fixedSize(horizontal: false, vertical: true)
      }
      .multilineTextAlignment(.center)
    }
    .frame(maxWidth: .infinity)
    .padding(.vertical, 28)
    .padding(.horizontal, 24)
    .glassEffect(.regular, in: .rect(cornerRadius: 28))
    .accessibilityElement(children: .combine)
  }
}

/// Rename, members, add members, leave (Expo `group-settings.tsx`).
struct GroupSettingsScreen: View {
  let groupId: String
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @State private var details: Loadable<GroupDetails> = .loading
  @State private var name = ""
  @State private var isSaving = false
  @State private var confirmingLeave = false
  @State private var problem: Problem?
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?
  @State private var saved = 0
  @State private var toast: Toast?
  @State private var encryption: ConversationEncryption?
  @FocusState private var nameFocused: Bool

  var body: some View {
    Group {
      switch details {
      case .loading:
        // A skeleton of the form until the group arrives.
        form(
          GroupDetails(
            id: groupId, name: "Placeholder group", createdById: "",
            members: Friend.placeholders.prefix(3).map {
              GroupMember(id: $0.id, name: $0.name, imageUrl: nil, discordId: nil)
            })
        )
        .redacted(reason: .placeholder)
        .disabled(true)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading the group")
      case .failed(let problem):
        EmptyState(systemImage: problem.systemImage, title: "Couldn't load this group", message: problem.message) {
          Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
        }
        .frame(maxHeight: .infinity)
      case .loaded(let group):
        form(group)
      }
    }
    .navigationTitle(details.value?.name ?? "Group Settings")
    .navigationBarTitleDisplayMode(.inline)
    .task { await load() }
    .task { encryption = await model.encryption(of: .group(groupId: groupId)) }
    .confirmationDialog("Leave \(details.value?.name ?? "this group")?", isPresented: $confirmingLeave, titleVisibility: .visible) {
      Button("Leave Group", role: .destructive) { Task { await leave() } }
    } message: {
      Text(
        "You'll stop getting this group's whisps. If you're the last member, the group is deleted. Someone in the group can add you back."
      )
    }
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in Task { await load() } }
    .sensoryFeedback(.success, trigger: saved)
    .overlay(alignment: .bottom) {
      ToastView(toast: $toast).padding(.horizontal, 16).padding(.bottom, 8)
    }
    .problemAlert($problem)
  }

  /// You, then whoever created the group, then everyone else by name.
  nonisolated static func ordered(_ members: [GroupMember], me: String?, creator: String) -> [GroupMember] {
    func rank(_ member: GroupMember) -> Int { member.id == me ? 0 : member.id == creator ? 1 : 2 }
    return members.sorted { a, b in
      if rank(a) != rank(b) { return rank(a) < rank(b) }
      return a.name.localizedStandardCompare(b.name) == .orderedAscending
    }
  }

  private func form(_ group: GroupDetails) -> some View {
    Form {
      Section {
        VStack(spacing: 10) {
          GroupAvatar(members: group.members.map(Person.init), size: 80)
          Text(group.members.count == 1 ? "1 member" : "\(group.members.count) members")
            .font(.subheadline)
            .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
      }
      .listRowBackground(Color.clear)
      Section {
        HStack {
          TextField("Group name", text: $name)
            .font(.body.weight(.semibold))
            .focused($nameFocused)
            .submitLabel(.done)
            .onSubmit { Task { await rename(group) } }
            .onChange(of: name) { _, value in if value.count > 64 { name = String(value.prefix(64)) } }
          if canSave(group) {
            Button("Save") { Task { await rename(group) } }
              .font(.headline)
              .buttonStyle(.glassProminent)
              .controlSize(.small)
              .disabled(isSaving)
          }
        }
      } header: {
        Text("Group name")
      } footer: {
        // The limit shows as it nears.
        if name.count >= 54 { Text("\(name.count)/64").monospacedDigit() }
      }
      Section {
        Button {
          router.friendsPath.append(.addMembers(groupId))
        } label: {
          TileLabel("Add Members", systemImage: "person.badge.plus", color: Theme.graphite)
        }
        .foregroundStyle(.primary)
        ForEach(Self.ordered(group.members, me: model.account?.id, creator: group.createdById), id: \.id) { member in
          HStack(spacing: 12) {
            Avatar(name: member.name, imageURL: member.imageUrl.flatMap(URL.init(string:)), size: 40)
            VStack(alignment: .leading, spacing: 1) {
              Text(member.id == model.account?.id ? "\(member.name) (you)" : member.name)
                .font(.body.weight(.semibold))
              if member.id == group.createdById {
                Text("Created the group").font(.caption).foregroundStyle(.secondary)
              }
            }
            Spacer()
            if member.id != model.account?.id {
              Menu {
                Button("Report", systemImage: "flag") { reporting = SafetySubject(id: member.id, name: member.name) }
                Button("Block", systemImage: "hand.raised", role: .destructive) {
                  blocking = SafetySubject(id: member.id, name: member.name)
                }
              } label: {
                Image(systemName: "ellipsis.circle").font(.title3).foregroundStyle(.secondary)
              }
              .accessibilityLabel("More options for \(member.name)")
            }
          }
        }
      } header: {
        Text("Members")
      }
      EncryptionSection(encryption: encryption) { id in
        id == model.account?.id ? "you" : group.members.first { $0.id == id }?.name ?? model.knownName(for: id)
      }
      Section {
        Button("Leave Group", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) {
          confirmingLeave = true
        }
      }
    }
  }

  private func canSave(_ group: GroupDetails) -> Bool {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    return !trimmed.isEmpty && trimmed != group.name
  }

  private func load() async {
    do {
      let group = try await model.core.group(groupId: groupId)
      details = .loaded(group)
      if !nameFocused { name = group.name }
    } catch {
      if details.value == nil { details = .failed(Problem(error)) }
    }
  }

  private func rename(_ group: GroupDetails) async {
    guard canSave(group) else { return }
    isSaving = true
    defer { isSaving = false }
    do {
      try await model.core.renameGroup(groupId: groupId, name: name.trimmingCharacters(in: .whitespacesAndNewlines))
      nameFocused = false
      saved += 1
      toast = Toast(text: "Group renamed", systemImage: "checkmark.circle.fill")
      await load()
    } catch {
      problem = Problem(error, during: "rename group")
    }
  }

  private func leave() async {
    do {
      try await model.core.leaveGroup(groupId: groupId)
      router.friendsPath.removeAll()
    } catch {
      problem = Problem(error, during: "leave group")
    }
  }
}

/// Add friends who aren't in the group yet (Expo `group-add-members.tsx`).
/// The chosen faces join the group's faces at the top; one button adds them.
struct AddMembersScreen: View {
  let groupId: String

  nonisolated static func addTitle(_ count: Int) -> String {
    count == 1 ? "Add 1 friend" : "Add \(count) friends"
  }

  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @State private var members: Loadable<[Person]> = .loading
  @State private var selection: [String] = []
  @State private var query = ""
  @State private var isAdding = false
  @State private var added = 0
  @State private var problem: Problem?

  var body: some View {
    let current = members.value ?? []
    let memberIds = Set(current.map(\.id))
    let addable = (model.friends.value ?? []).filter { !memberIds.contains($0.id) }
      .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    let visible = addable.filter { query.isEmpty || $0.name.localizedStandardContains(query) }
    Group {
      if let failure = members.problem {
        EmptyState(systemImage: failure.systemImage, title: "Couldn't load this group", message: failure.message) {
          Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
        }
        .frame(maxHeight: .infinity)
      } else if members.value == nil {
        FriendPicker(friends: Friend.placeholders, selection: .constant([])) { EmptyView() }
          .redacted(reason: .placeholder)
          .disabled(true)
          .accessibilityElement(children: .ignore)
          .accessibilityLabel("Loading friends")
      } else if addable.isEmpty {
        EmptyState(
          systemImage: "checkmark.circle", title: "Everyone's already here",
          message: "All your friends are in \(model.groupName(for: groupId)). Add more friends to invite them.")
          .frame(maxHeight: .infinity)
      } else {
        FriendPicker(friends: visible, selection: $selection) {
          GroupPreview(
            members: current + selection.compactMap { id in addable.first { $0.id == id }.map(Person.init) },
            caption: selection.isEmpty
              ? "Choose friends to add"
              : selection.count == 1 ? "Adding 1 friend" : "Adding \(selection.count) friends")
        }
        .overlay {
          if visible.isEmpty { ContentUnavailableView.search(text: query) }
        }
        .searchable(text: $query, prompt: "Search friends")
        .safeAreaBar(edge: .bottom) {
          if !selection.isEmpty {
            Button {
              Task { await add() }
            } label: {
              Group {
                if isAdding {
                  ProgressView().tint(.white)
                } else {
                  Label(Self.addTitle(selection.count), systemImage: "person.badge.plus")
                }
              }
              .font(.headline.bold())
              .frame(maxWidth: .infinity)
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.primary)
            .foregroundStyle(Theme.onPrimary)
            .controlSize(.extraLarge)
            .disabled(isAdding)
            .frame(maxWidth: 480)
            .padding(.horizontal, 20)
            .padding(.bottom, 8)
            .transition(.move(edge: .bottom).combined(with: .opacity))
          }
        }
        .animation(.glass(reduceMotion: reduceMotion), value: selection.isEmpty)
      }
    }
    .navigationTitle("Add Members")
    .navigationBarTitleDisplayMode(.inline)
    .task { await load() }
    .sensoryFeedback(.success, trigger: added)
    .problemAlert($problem)
  }

  private func load() async {
    // Coming back to this screen keeps the list up while it refreshes.
    if members.value == nil { members = .loading }
    do {
      members = .loaded(try await model.core.group(groupId: groupId).members.map(Person.init))
    } catch {
      members = .failed(Problem(error))
    }
  }

  private func add() async {
    isAdding = true
    defer { isAdding = false }
    do {
      try await model.core.addGroupMembers(groupId: groupId, userIds: selection)
      added += 1
      _ = router.friendsPath.popLast()
    } catch {
      problem = Problem(error, during: "add group members")
    }
  }
}

/// Start a group in two steps (Expo `create-group.tsx`): choose friends while
/// the group's faces fill in above, then name it.
struct CreateGroupSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.dismiss) private var dismiss
  @State private var selection: [String] = []
  @State private var query = ""
  @State private var naming = false

  var body: some View {
    let all = (model.friends.value ?? []).sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    let friends = all.filter { query.isEmpty || $0.name.localizedStandardContains(query) }
    let chosen = selection.compactMap { id in all.first { $0.id == id }.map(Person.init) }
    NavigationStack {
      Group {
        if all.isEmpty {
          EmptyState(
            systemImage: "person.3", title: "Groups need friends",
            message: "Add a few friends first, then start a group to send whisps to all of them at once.", isWarm: true
          ) {
            Button {
              router.friendsSheet = .addFriends
            } label: {
              Label("Add Friends", systemImage: "person.badge.plus").font(.headline.bold())
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.primary)
            .foregroundStyle(Theme.onPrimary)
            .controlSize(.large)
          }
          .frame(maxHeight: .infinity)
          // The same grouped surface as Add Friends, its sibling sheet.
          .background(Color(.systemGroupedBackground))
        } else {
          FriendPicker(friends: friends, selection: $selection) {
            GroupPreview(
              members: chosen + (model.account.map { [Person(id: $0.id, name: $0.name, imageURL: $0.imageUrl.flatMap(URL.init(string:)))] } ?? []),
              caption: chosen.isEmpty ? "Choose who's in it" : RecipientSummary.list(chosen.map(\.firstName) + ["you"]))
          }
          .overlay {
            if friends.isEmpty, !query.isEmpty { ContentUnavailableView.search(text: query) }
          }
          .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search friends")
        }
      }
      .navigationTitle("New Group")
      // No steps to count while there is no one to pick.
      .navigationSubtitle(all.isEmpty ? "" : selection.isEmpty ? "Step 1 of 2" : "\(selection.count) selected")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button(role: .close) { dismiss() } }
        if !all.isEmpty {
          ToolbarItem(placement: .confirmationAction) {
            Button("Next") { naming = true }
              .font(.headline)
              .buttonStyle(.glassProminent)
              .disabled(selection.isEmpty)
          }
        }
      }
      .navigationDestination(isPresented: $naming) {
        NameGroupStep(members: chosen) { groupId in
          dismiss()
          router.friendsPath = [.group(groupId)]
        }
      }
    }
  }
}

/// The new group's faces and who is in it, above the picker. Faces pop in
/// as they are chosen.
private struct GroupPreview: View {
  let members: [Person]
  let caption: String
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    VStack(spacing: 10) {
      GroupAvatar(members: members, size: 72)
        .animation(Motion.pop(reduceMotion), value: members.map(\.id))
      Text(caption)
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(.secondary)
        .multilineTextAlignment(.center)
        .lineLimit(2)
        .contentTransition(.opacity)
        .animation(.smooth, value: caption)
    }
    .frame(maxWidth: .infinity)
    .padding(.vertical, 8)
    .accessibilityElement(children: .combine)
  }
}

struct NameGroupStep: View {
  let members: [Person]
  let created: (String) -> Void
  @Environment(AppModel.self) private var model
  @State private var name = ""
  @State private var isCreating = false
  @State private var problem: Problem?
  @State private var made = 0
  @FocusState private var focused: Bool

  private var everyone: [Person] {
    members + (model.account.map { [Person(id: $0.id, name: $0.name, imageURL: $0.imageUrl.flatMap(URL.init(string:)))] } ?? [])
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 20) {
        GroupAvatar(members: everyone, size: 112)
          .padding(.top, 24)
        TextField("Name your group", text: $name)
          .font(.system(.title2, design: .rounded, weight: .bold))
          .multilineTextAlignment(.center)
          .focused($focused)
          .textInputAutocapitalization(.words)
          .submitLabel(.done)
          .onSubmit { Task { await create() } }
          .onChange(of: name) { _, value in if value.count > 64 { name = String(value.prefix(64)) } }
          .padding(.horizontal, 20)
          .frame(minHeight: 56)
          .glassEffect(.regular.interactive(), in: .capsule)
        Text(RecipientSummary.list(members.map(\.firstName) + ["you"]))
          .font(.subheadline)
          .foregroundStyle(.secondary)
          .multilineTextAlignment(.center)
      }
      .padding(.horizontal, 24)
      .frame(maxWidth: 520)
      .frame(maxWidth: .infinity)
    }
    .background(Color(.systemGroupedBackground))
    .navigationTitle("Name Your Group")
    .navigationSubtitle("Step 2 of 2")
    .navigationBarTitleDisplayMode(.inline)
    .toolbar {
      ToolbarItem(placement: .confirmationAction) {
        Button {
          Task { await create() }
        } label: {
          if isCreating { ProgressView() } else { Text("Create") }
        }
        .font(.headline)
        .buttonStyle(.glassProminent)
        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || isCreating)
      }
    }
    .onAppear { focused = true }
    .sensoryFeedback(.success, trigger: made)
    .problemAlert($problem)
  }

  private func create() async {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty, !isCreating else { return }
    isCreating = true
    defer { isCreating = false }
    do {
      let id = try await model.core.createGroup(name: trimmed, memberIds: members.map(\.id))
      await model.refreshGroups()
      made += 1
      created(id)
    } catch {
      problem = Problem(error, during: "create group")
    }
  }
}

/// A multi-select list of friends, in the send sheet's style: a chosen face
/// lights its ring and the check pops in. `header` sits above the rows.
struct FriendPicker<Header: View>: View {
  let friends: [Friend]
  @Binding var selection: [String]
  @ViewBuilder var header: Header
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    List {
      Section { header }
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
      Section {
        ForEach(friends, id: \.id) { friend in
          let selected = selection.contains(friend.id)
          Button {
            withAnimation(Motion.pop(reduceMotion)) {
              if let index = selection.firstIndex(of: friend.id) { selection.remove(at: index) } else { selection.append(friend.id) }
            }
          } label: {
            HStack(spacing: 14) {
              EmberRing(Person(friend), diameter: 44, state: RingState(ring: selected ? .selected : .none))
              Text(friend.name).font(.body.weight(.semibold))
              if friend.streak > 0 { StreakBadge(friend: friend).fixedSize() }
              Spacer()
              Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                .font(.title2)
                .foregroundStyle(selected ? AnyShapeStyle(Theme.primary) : AnyShapeStyle(.tertiary))
                .contentTransition(.symbolEffect(.replace))
                .symbolEffect(.bounce, value: selected)
                .accessibilityHidden(true)
            }
            .contentShape(.rect)
          }
          .buttonStyle(.plain)
          .listRowInsets(EdgeInsets(top: 6, leading: 16, bottom: 6, trailing: 16))
          .accessibilityAddTraits(selected ? .isSelected : [])
        }
      }
    }
    .listStyle(.insetGrouped)
    .sensoryFeedback(.selection, trigger: selection)
  }
}

#if DEBUG
  #Preview("Group") {
    NavigationStack { GroupScreen(groupId: "g-climb") }.previewEnvironment(.signedIn)
  }

  #Preview("Group settings") {
    NavigationStack { GroupSettingsScreen(groupId: "g-climb") }.previewEnvironment(.signedIn)
  }
#endif
