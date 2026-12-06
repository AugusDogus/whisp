import SwiftUI
import WhispCore

/// Pick friends or one group for a capture. A group excludes individual
/// friends and vice versa (Expo `useSendModeSelection`). Selected friends
/// become glass chips that morph in and out next to the send button.
struct SendSheet: View {
  let capture: Capture
  /// Queues the capture; false means the user backed out (terms prompt).
  let send: (SendTarget) async throws(Problem) -> Bool

  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Namespace private var chips
  @State private var friendIds: [String]
  @State private var groupId: String?
  @State private var query = ""
  @State private var isSending = false
  @State private var problem: Problem?

  init(
    capture: Capture, initialTarget: SendTarget?, send: @escaping (SendTarget) async throws(Problem) -> Bool
  ) {
    self.capture = capture
    self.send = send
    switch initialTarget {
    case .friends(let ids)?:
      _friendIds = State(initialValue: ids)
      _groupId = State(initialValue: nil)
    case .group(let id)?:
      _friendIds = State(initialValue: [])
      _groupId = State(initialValue: id)
    case nil:
      _friendIds = State(initialValue: [])
      _groupId = State(initialValue: nil)
    }
  }

  private var target: SendTarget? {
    if let groupId { return .group(groupId) }
    let ids = readyFriendIds
    return ids.isEmpty ? nil : .friends(ids)
  }

  /// A reply can preselect a friend who can't receive whisps until they
  /// update; they are never sent to.
  private var readyFriendIds: [String] {
    Self.ready(friendIds, among: model.friends.value ?? [])
  }

  /// `ids` without friends who need to update whisp first.
  nonisolated static func ready(_ ids: [String], among friends: [Friend]) -> [String] {
    let needsUpdate = Set(friends.filter { !$0.encryptionReady }.map(\.id))
    return ids.filter { !needsUpdate.contains($0) }
  }

  var body: some View {
    NavigationStack {
      content
        .navigationTitle("Send to")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button(role: .close) { dismiss() }
          }
        }
        .safeAreaBar(edge: .bottom) { sendBar }
    }
    .presentationDetents([.medium, .large])
    .presentationDragIndicator(.visible)
    // Matches the camera it covers.
    .preferredColorScheme(.dark)
    .interactiveDismissDisabled(isSending)
    .sensoryFeedback(.selection, trigger: friendIds)
    .sensoryFeedback(.selection, trigger: groupId)
    .sendGatePrompt(model.sendGate)
    .problemAlert($problem)
  }

  @ViewBuilder
  private var content: some View {
    switch model.friends {
    case .loading:
      ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
    case .failed(let problem):
      ContentUnavailableView {
        Label(problem.title, systemImage: problem.systemImage)
      } description: {
        Text(problem.message)
      } actions: {
        Button("Try Again") { Task { await model.refreshFriends() } }
          .buttonStyle(.glass)
      }
    case .loaded(let friends) where friends.isEmpty && model.groups.isEmpty:
      ContentUnavailableView(
        "No friends yet", systemImage: "person.2",
        description: Text("Add friends on whisp to send them photos and videos."))
    case .loaded(let friends):
      list(friends)
    }
  }

  private func list(_ friends: [Friend]) -> some View {
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    let visible = friends
      .filter { trimmed.isEmpty || $0.name.localizedStandardContains(trimmed) }
      .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    let groups = model.groups.filter { trimmed.isEmpty || $0.name.localizedStandardContains(trimmed) }
    return List {
      if !groups.isEmpty {
        Section("Groups") {
          ForEach(groups, id: \.id) { group in
            SelectableRow(isSelected: groupId == group.id) {
              GroupAvatar(members: group.memberAvatars.map(model.person(for:)), size: 44)
            } title: {
              Text(group.name)
            } subtitle: {
              Text(group.memberCount == 1 ? "1 member" : "\(group.memberCount) members")
            } toggle: {
              groupId = groupId == group.id ? nil : group.id
              friendIds = []
            }
          }
        }
      }
      if !visible.isEmpty {
        Section("Friends") {
          ForEach(visible, id: \.id) { friend in
            SelectableRow(
              isSelected: friend.encryptionReady && friendIds.contains(friend.id), isAvailable: friend.encryptionReady
            ) {
              Avatar(name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)), size: 44)
            } title: {
              Text(friend.name)
            } subtitle: {
              if !friend.encryptionReady {
                Text("Needs update")
              } else if friend.streak > 0 {
                StreakBadge(friend: friend)
              }
            } toggle: {
              toggle(friend.id)
            }
          }
        }
      }
    }
    .listStyle(.plain)
    .scrollContentBackground(.hidden)
    // Rows must not show through between the selection chips.
    .scrollEdgeEffectStyle(.hard, for: .bottom)
    .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search friends and groups")
    .overlay {
      if visible.isEmpty && groups.isEmpty { ContentUnavailableView.search(text: trimmed) }
    }
  }

  private var selectedFriends: [Friend] {
    let byId = Dictionary((model.friends.value ?? []).map { ($0.id, $0) }) { first, _ in first }
    return readyFriendIds.compactMap { byId[$0] }
  }

  private var sendBar: some View {
    GlassEffectContainer(spacing: 10) {
      HStack(spacing: 10) {
        if let groupId {
          groupChip(groupId)
        } else if readyFriendIds.isEmpty {
          Text("Choose who gets this whisp")
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 8)
        } else {
          ScrollView(.horizontal) {
            HStack(spacing: 8) {
              ForEach(selectedFriends, id: \.id) { friend in
                chip(friend)
              }
            }
            .padding(.vertical, 6)
            .padding(.horizontal, 2)
          }
          .scrollIndicators(.hidden)
          .scrollClipDisabled()
        }
        sendButton
      }
    }
    .padding(.horizontal, 16)
    .padding(.vertical, 10)
    .animation(.glass(reduceMotion: reduceMotion), value: friendIds)
    .animation(.glass(reduceMotion: reduceMotion), value: groupId)
  }

  private func groupChip(_ id: String) -> some View {
    Button {
      groupId = nil
    } label: {
      HStack(spacing: 6) {
        Image(systemName: "person.3.fill").font(.caption)
        Text(model.groupName(for: id)).font(.subheadline.weight(.semibold)).lineLimit(1)
        Image(systemName: "xmark").font(.caption2.weight(.bold)).foregroundStyle(.secondary)
      }
      .padding(.horizontal, 12)
      .frame(minHeight: 38)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    .glassEffectID("group-\(id)", in: chips)
    .frame(maxWidth: .infinity, alignment: .leading)
    .accessibilityLabel("Remove \(model.groupName(for: id))")
  }

  private func chip(_ friend: Friend) -> some View {
    Button {
      toggle(friend.id)
    } label: {
      HStack(spacing: 6) {
        Avatar(name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)), size: 26)
        Text(friend.name.split(separator: " ").first.map(String.init) ?? friend.name)
          .font(.subheadline.weight(.semibold))
          .lineLimit(1)
        Image(systemName: "xmark")
          .font(.caption2.weight(.bold))
          .foregroundStyle(.secondary)
      }
      .padding(.leading, 5)
      .padding(.trailing, 12)
      .frame(minHeight: 38)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    .glassEffectID(friend.id, in: chips)
    .accessibilityLabel("Remove \(friend.name)")
  }

  private var sendButton: some View {
    Button {
      Task { await submit() }
    } label: {
      Group {
        if isSending {
          ProgressView().tint(.white)
        } else {
          Image(systemName: "paperplane.fill")
            .font(.title3.weight(.semibold))
        }
      }
      .frame(width: 40, height: 40)
    }
    .buttonStyle(.glassProminent)
    .buttonBorderShape(.circle)
    .tint(Theme.ember)
    .glassEffectID("send", in: chips)
    .disabled(target == nil || isSending)
    .accessibilityLabel(target.map { "Send to \(model.summary(of: $0))" } ?? "Send")
  }

  private func toggle(_ id: String) {
    groupId = nil
    if let index = friendIds.firstIndex(of: id) {
      friendIds.remove(at: index)
    } else {
      friendIds.append(id)
    }
  }

  private func submit() async {
    guard let target else { return }
    isSending = true
    defer { isSending = false }
    do {
      if try await send(target) { dismiss() }
    } catch {
      problem = Problem(error)
    }
  }
}

/// A list row with a trailing selection check. An unavailable row is dimmed,
/// can't be selected, and shows no check.
private struct SelectableRow<Leading: View, Title: View, Subtitle: View>: View {
  let isSelected: Bool
  var isAvailable = true
  @ViewBuilder let leading: Leading
  @ViewBuilder let title: Title
  @ViewBuilder let subtitle: Subtitle
  let toggle: () -> Void

  var body: some View {
    Button(action: toggle) {
      HStack(spacing: 14) {
        leading
        VStack(alignment: .leading, spacing: 2) {
          title.font(.body.weight(.semibold))
          subtitle.font(.caption).foregroundStyle(.secondary)
        }
        Spacer()
        if isAvailable {
          Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
            .font(.title2)
            .foregroundStyle(isSelected ? AnyShapeStyle(Theme.ember) : AnyShapeStyle(.tertiary))
            .contentTransition(.symbolEffect(.replace))
            .accessibilityHidden(true)
        }
      }
      .contentShape(.rect)
      .opacity(isAvailable ? 1 : 0.5)
    }
    .buttonStyle(.plain)
    .disabled(!isAvailable)
    .listRowBackground(Color.clear)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(isSelected ? .isSelected : [])
  }
}

extension AppModel {
  /// The avatar's own name (the core fills it from the server, your friends,
  /// or your account) wins over a lookup that falls back to "Someone".
  func person(for avatar: GroupMemberAvatar) -> Person {
    let known = person(for: avatar.userId)
    return Person(
      id: avatar.userId, name: avatar.name ?? known.name,
      imageURL: avatar.imageUrl.flatMap(URL.init(string:)) ?? known.imageURL,
      isUnknown: avatar.name == nil && known.isUnknown)
  }
}

#if DEBUG
  #Preview("Send sheet") {
    Color.black
      .sheet(isPresented: .constant(true)) {
        SendSheet(capture: PreviewData.capture, initialTarget: .friends(["u-theo"])) { _ in true }
      }
      .previewEnvironment(.signedIn)
  }
#endif
