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
  @State private var width: CGFloat = 0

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
  }

  private var members: [Person] {
    if let details = details.value { return details.members.map(Person.init) }
    return summary?.memberAvatars.map(model.person(for:)) ?? []
  }

  private var memberNames: String {
    let others = members.filter { $0.id != model.account?.id }.map(\.firstName)
    let includesYou = others.count < members.count
    let names = RecipientSummary.list(includesYou && !others.isEmpty ? others + ["you"] : others)
    let count = details.value.map { $0.members.count } ?? summary.map { Int($0.memberCount) } ?? members.count
    return names.isEmpty ? (count == 1 ? "1 member" : "\(count) members") : names
  }

  @ViewBuilder
  private var content: some View {
    switch (details, inbox) {
    case (.failed(let problem), _), (_, .failed(let problem)):
      ContentUnavailableView {
        Label(problem.title, systemImage: problem.systemImage)
      } description: {
        Text(problem.message)
      } actions: {
        Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
      }
      .refreshablePlaceholder()
    case (_, .loading):
      ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
    case (_, .loaded(let items)):
      List {
        Section {
          header(unread: items.count)
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
        }
        if items.isEmpty {
          Section {
            NothingNew(name: name)
              .listRowInsets(EdgeInsets())
              .listRowBackground(Color.clear)
          }
        } else {
          Section {
            ForEach(Array(items.enumerated()), id: \.element.deliveryId) { index, item in
              Button {
                open(items, from: index)
              } label: {
                HStack(spacing: 14) {
                  let sender = sender(of: item)
                  EmberRing(sender, diameter: 52, state: RingState(ring: .unread(item.mediaKind, count: 1)))
                    .viewerSource("group-item-\(item.deliveryId)", cornerRadius: 30)
                  VStack(alignment: .leading, spacing: 3) {
                    Text(sender.name).font(.body.weight(.bold)).lineLimit(1)
                    HStack(spacing: 6) {
                      StatusGlyph(status: .received(item.mediaKind, at: item.receivedAt, unread: true))
                      FriendStatus.received(item.mediaKind, at: item.receivedAt, unread: true).line
                    }
                    .font(.subheadline)
                    .lineLimit(1)
                  }
                  Spacer()
                }
                .frame(minHeight: 64)
                .contentShape(.rect)
              }
              .buttonStyle(.plain)
              .listRowInsets(FriendRowView.insets)
              .accessibilityHint("Opens the whisp. It can be viewed once.")
            }
          } header: {
            Text(items.count == 1 ? "1 unread whisp" : "\(items.count) unread whisps")
          }
        }
      }
      .listStyle(.insetGrouped)
      .scrollContentBackground(.hidden)
      .contentMargins(.horizontal, max(0, (width - FriendsScreen.readableWidth) / 2), for: .scrollContent)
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

  /// The group's faces, lit when something is waiting, and who is in it.
  private func header(unread: Int) -> some View {
    VStack(spacing: 12) {
      EmberRing(
        state: RingState(ring: unread > 0 ? .unread(.photo, count: unread) : .none), diameter: 80,
        surface: Color(.systemGroupedBackground)
      ) {
        GroupAvatar(members: members, size: 80, surface: Color(.systemGroupedBackground))
      }
      Text(memberNames)
        .font(.subheadline)
        .foregroundStyle(.secondary)
        .multilineTextAlignment(.center)
        .lineLimit(2)
    }
    .frame(maxWidth: .infinity)
    .padding(.top, 4)
    .padding(.bottom, 8)
    .padding(.horizontal, 24)
    .accessibilityElement(children: .combine)
    .accessibilityLabel("\(name), \(memberNames)")
  }

  private var sendButton: some View {
    Button {
      router.compose(to: .group(groupId))
    } label: {
      Label("Send a whisp", systemImage: "camera.fill")
        .font(.headline)
        .frame(maxWidth: .infinity)
    }
    .buttonStyle(.glassProminent)
    .tint(Theme.emberCTA)
    .controlSize(.extraLarge)
    .frame(maxWidth: 480)
  }

  private func sender(of item: InboxItem) -> Person {
    if let member = details.value?.members.first(where: { $0.id == item.senderId }) { return Person(member) }
    guard let name = item.senderName else { return Person(id: item.senderId, name: "Someone", imageURL: nil, isUnknown: true) }
    return Person(id: item.senderId, name: name, imageURL: nil)
  }

  private func open(_ items: [InboxItem], from index: Int) {
    let entries = items[index...].map { ViewerEntry(item: $0, sender: sender(of: $0)) }
    guard let request = ViewerRequest(entries: Array(entries)) else { return }
    router.view(request, from: "group-item-\(items[index].deliveryId)")
  }

  private func load() async {
    async let details: Void = loadDetails()
    async let inbox = groupInbox.load(core: model.core)
    let (_, items) = await (details, inbox)
    if router.autoOpenGroup == groupId, let items, !items.isEmpty {
      router.autoOpenGroup = nil
      open(items, from: 0)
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
        Text("New whisps from \(name) land here. Each one can be viewed once.")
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
  @State private var encryption: ConversationEncryption?
  @FocusState private var nameFocused: Bool

  var body: some View {
    Group {
      switch details {
      case .loading:
        ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
      case .failed(let problem):
        ContentUnavailableView {
          Label(problem.title, systemImage: problem.systemImage)
        } description: {
          Text(problem.message)
        } actions: {
          Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
        }
      case .loaded(let group):
        form(group)
      }
    }
    .navigationTitle("Group Settings")
    .navigationBarTitleDisplayMode(.inline)
    .task { await load() }
    .task { encryption = await model.encryption(of: .group(groupId: groupId)) }
    .confirmationDialog("Leave \(details.value?.name ?? "this group")?", isPresented: $confirmingLeave, titleVisibility: .visible) {
      Button("Leave Group", role: .destructive) { Task { await leave() } }
    } message: {
      Text("You'll stop getting this group's whisps. If you're the last member, the group is deleted.")
    }
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in Task { await load() } }
    .sensoryFeedback(.success, trigger: saved)
    .problemAlert($problem)
  }

  private func form(_ group: GroupDetails) -> some View {
    Form {
      Section("Name") {
        HStack {
          TextField("Group name", text: $name)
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
      }
      Section {
        ForEach(group.members, id: \.id) { member in
          HStack(spacing: 12) {
            Avatar(name: member.name, imageURL: member.imageUrl.flatMap(URL.init(string:)), size: 36)
            Text(member.name)
            if member.id == model.account?.id {
              Text("You").font(.subheadline).foregroundStyle(.secondary)
            }
            if member.id == group.createdById {
              Text("Creator").font(.caption).foregroundStyle(.secondary)
                .padding(.horizontal, 6).padding(.vertical, 2)
                .background(.fill.tertiary, in: .capsule)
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
        Button("Add Members", systemImage: "person.badge.plus") { router.friendsPath.append(.addMembers(groupId)) }
      } header: {
        Text("Members (\(group.members.count))")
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
      await load()
    } catch {
      problem = Problem(error)
    }
  }

  private func leave() async {
    do {
      try await model.core.leaveGroup(groupId: groupId)
      router.friendsPath.removeAll()
    } catch {
      problem = Problem(error)
    }
  }
}

/// Add friends who aren't in the group yet (Expo `group-add-members.tsx`).
struct AddMembersScreen: View {
  let groupId: String
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @State private var memberIds: Set<String>?
  @State private var selection: Set<String> = []
  @State private var query = ""
  @State private var isAdding = false
  @State private var problem: Problem?

  var body: some View {
    let addable = (model.friends.value ?? []).filter { !(memberIds ?? []).contains($0.id) }
    let visible = addable.filter { query.isEmpty || $0.name.localizedStandardContains(query) }
    FriendPicker(friends: visible, selection: $selection)
      .overlay {
        if memberIds == nil {
          ProgressView()
        } else if addable.isEmpty {
          ContentUnavailableView(
            "Everyone's already here", systemImage: "checkmark.circle",
            description: Text("All your friends are in this group."))
        } else if visible.isEmpty {
          ContentUnavailableView.search(text: query)
        }
      }
      .searchable(text: $query, prompt: "Search friends")
      .navigationTitle("Add Members")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .confirmationAction) {
          Button(selection.isEmpty ? "Add" : "Add \(selection.count)") { Task { await add() } }
            .font(.headline)
            .buttonStyle(.glassProminent)
            .disabled(selection.isEmpty || isAdding)
        }
      }
      .task {
        do {
          memberIds = Set(try await model.core.group(groupId: groupId).members.map(\.id))
        } catch {
          problem = Problem(error)
          memberIds = []
        }
      }
      .problemAlert($problem)
  }

  private func add() async {
    isAdding = true
    defer { isAdding = false }
    do {
      try await model.core.addGroupMembers(groupId: groupId, userIds: Array(selection))
      _ = router.friendsPath.popLast()
    } catch {
      problem = Problem(error)
    }
  }
}

/// Pick friends to start a group, then name it (Expo `create-group.tsx`).
struct CreateGroupSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.dismiss) private var dismiss
  @State private var selection: Set<String> = []
  @State private var query = ""
  @State private var naming = false

  var body: some View {
    let friends = (model.friends.value ?? [])
      .filter { query.isEmpty || $0.name.localizedStandardContains(query) }
      .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    NavigationStack {
      FriendPicker(friends: friends, selection: $selection)
        .overlay {
          if model.friends.value?.isEmpty == true {
            ContentUnavailableView(
              "No friends yet", systemImage: "person.2", description: Text("Add some friends first to create a group."))
          } else if friends.isEmpty, !query.isEmpty {
            ContentUnavailableView.search(text: query)
          }
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search friends")
        .navigationTitle("New Group")
        .navigationSubtitle(selection.isEmpty ? "Choose members" : "\(selection.count) selected")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) { Button(role: .close) { dismiss() } }
          ToolbarItem(placement: .confirmationAction) {
            Button("Next") { naming = true }
              .font(.headline)
              .buttonStyle(.glassProminent)
              .disabled(selection.isEmpty)
          }
        }
        .navigationDestination(isPresented: $naming) {
          NameGroupStep(memberIds: Array(selection)) { groupId in
            dismiss()
            router.friendsPath = [.group(groupId)]
          }
        }
    }
  }
}

private struct NameGroupStep: View {
  let memberIds: [String]
  let created: (String) -> Void
  @Environment(AppModel.self) private var model
  @State private var name = ""
  @State private var isCreating = false
  @State private var problem: Problem?
  @FocusState private var focused: Bool

  var body: some View {
    Form {
      Section {
        TextField("Group name", text: $name)
          .focused($focused)
          .textInputAutocapitalization(.words)
          .submitLabel(.done)
          .onSubmit { Task { await create() } }
          .onChange(of: name) { _, value in if value.count > 64 { name = String(value.prefix(64)) } }
      } footer: {
        Text(memberIds.count == 1 ? "With 1 friend and you." : "With \(memberIds.count) friends and you.")
      }
    }
    .navigationTitle("Name Your Group")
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
    .problemAlert($problem)
  }

  private func create() async {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty, !isCreating else { return }
    isCreating = true
    defer { isCreating = false }
    do {
      let id = try await model.core.createGroup(name: trimmed, memberIds: memberIds)
      await model.refreshGroups()
      created(id)
    } catch {
      problem = Problem(error)
    }
  }
}

/// A multi-select list of friends.
struct FriendPicker: View {
  let friends: [Friend]
  @Binding var selection: Set<String>

  var body: some View {
    List(friends, id: \.id) { friend in
      let selected = selection.contains(friend.id)
      Button {
        if selected { selection.remove(friend.id) } else { selection.insert(friend.id) }
      } label: {
        HStack(spacing: 14) {
          Avatar(name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)), size: 44)
          Text(friend.name).font(.body.weight(.semibold))
          Spacer()
          Image(systemName: selected ? "checkmark.circle.fill" : "circle")
            .font(.title2)
            .foregroundStyle(selected ? AnyShapeStyle(Theme.ember) : AnyShapeStyle(.tertiary))
            .contentTransition(.symbolEffect(.replace))
            .accessibilityHidden(true)
        }
        .contentShape(.rect)
      }
      .buttonStyle(.plain)
      .accessibilityAddTraits(selected ? .isSelected : [])
    }
    .listStyle(.plain)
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
