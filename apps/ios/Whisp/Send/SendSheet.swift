@preconcurrency import AVFoundation
import SwiftUI
import WhispCore

/// Pick friends or one group for a capture. A group excludes individual
/// friends and vice versa (Expo `useSendModeSelection`). Recent people come
/// first (streaks at risk before all), chosen faces light up, and the
/// selection becomes glass chips that split off the send button.
struct SendSheet: View {
  let capture: Capture
  let edits: CaptureEdits?
  /// Queues the capture; false means the user backed out (terms prompt).
  let send: (SendTarget) async throws(Problem) -> Bool

  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.dismiss) private var dismiss
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @Namespace private var chips
  @State private var friendIds: [String]
  @State private var groupId: String?
  @State private var query = ""
  @State private var isSending = false
  /// The paper plane has left: the send went out.
  @State private var launched = false
  @State private var launches = 0
  /// The send is taking longer than the plane's flight.
  @State private var showsProgress = false
  @State private var explaining: String?
  @State private var problem: Problem?
  /// Opens tall: Recent, Groups and Friends all in reach above the chips.
  @State private var detent: PresentationDetent = .large
  /// Recent and Groups keep the order they opened with. Sending changes
  /// streaks and activity, and nothing may reshuffle while the sheet leaves.
  @State private var recentOrder: [String]?
  @State private var groupOrder: [String]?

  /// The Recent row's length.
  nonisolated static let recentLimit = 8

  init(
    capture: Capture, edits: CaptureEdits? = nil, initialTarget: SendTarget?,
    send: @escaping (SendTarget) async throws(Problem) -> Bool
  ) {
    self.capture = capture
    self.edits = edits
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

  /// Streaks about to end first, then the longest streaks, then whoever you
  /// traded whisps with most recently. Only friends who can receive whisps.
  nonisolated static func recent(_ friends: [Friend], limit: Int = recentLimit) -> [Friend] {
    let candidates = friends.filter { $0.encryptionReady && ($0.streak > 0 || $0.activity != nil) }
    return Array(
      candidates.sorted { a, b in
        let aRisk = a.streakExpiresAt != nil && a.streak > 0
        let bRisk = b.streakExpiresAt != nil && b.streak > 0
        if aRisk != bRisk { return aRisk }
        if a.streak != b.streak { return a.streak > b.streak }
        return (FriendStatus(a).date ?? .distantPast) > (FriendStatus(b).date ?? .distantPast)
      }
      .prefix(limit))
  }

  /// The latest exchange first, friends who need to update whisp last, then
  /// by name.
  nonisolated static func friendOrder(_ friends: [Friend]) -> [Friend] {
    friends.sorted { a, b in
      if a.encryptionReady != b.encryptionReady { return a.encryptionReady }
      let aDate = FriendStatus(a.activity).date ?? .distantPast
      let bDate = FriendStatus(b.activity).date ?? .distantPast
      if aDate != bDate { return aDate > bDate }
      return a.name.localizedStandardCompare(b.name) == .orderedAscending
    }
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
          ToolbarItem(placement: .topBarTrailing) {
            CaptureThumbnail(capture: capture, edits: edits)
          }
          .sharedBackgroundVisibility(.hidden)
        }
        .safeAreaBar(edge: .bottom) {
          if hasRecipients { sendBar }
        }
    }
    // A form sheet on iPad: one height, a readable width.
    .presentationDetents([.medium, .large], selection: $detent)
    .presentationSizing(.form)
    .presentationDragIndicator(.visible)
    .onAppear(perform: freezeOrder)
    .onChange(of: model.friends.value == nil) { _, _ in freezeOrder() }
    // Matches the camera it covers.
    .preferredColorScheme(.dark)
    .interactiveDismissDisabled(isSending)
    .sensoryFeedback(.selection, trigger: friendIds)
    .sensoryFeedback(.selection, trigger: groupId)
    .sensoryFeedback(.success, trigger: launches)
    .sendGatePrompt(model.sendGate)
    .problemAlert($problem)
  }

  private var hasRecipients: Bool {
    !(model.friends.value ?? []).isEmpty || !model.groups.isEmpty
  }

  @ViewBuilder
  private var content: some View {
    switch model.friends {
    case .loading:
      ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
    case .failed(let problem):
      ProblemCard(problem: problem) {
        Button("Try Again") { Task { await model.refreshFriends() } }
          .font(.headline)
          .buttonStyle(.glassProminent)
      }
      .padding(24)
      .frame(maxWidth: .infinity, maxHeight: .infinity)
    case .loaded(let friends) where friends.isEmpty && model.groups.isEmpty:
      ProblemCard(
        problem: Problem(
          kind: .failure, title: "No friends yet", message: "Add friends on whisp to send them photos and videos."),
        systemImage: "person.2"
      ) {
        Button("Add Friends", systemImage: "person.badge.plus") { addFriends() }
          .font(.headline)
          .buttonStyle(.glassProminent)
          .controlSize(.large)
      }
      .padding(24)
      .frame(maxWidth: .infinity, maxHeight: .infinity)
    case .loaded(let friends):
      list(friends)
    }
  }

  private func list(_ friends: [Friend]) -> some View {
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    let visible = Self.friendOrder(friends.filter { trimmed.isEmpty || $0.name.localizedStandardContains(trimmed) })
    let groups = Self.ordered(model.groups, by: groupOrder, id: \.id)
      .filter { trimmed.isEmpty || $0.name.localizedStandardContains(trimmed) }
    let recent =
      trimmed.isEmpty
      ? recentOrder.map { order in
        Self.ordered(friends.filter(\.encryptionReady), by: order, id: \.id).filter { order.contains($0.id) }
      } ?? Self.recent(friends) : []
    return List {
      if !recent.isEmpty {
        Section("Recent") {
          if dynamicTypeSize.isAccessibilitySize {
            ForEach(recent, id: \.id) { friend in friendRow(friend) }
          } else {
            // A 72 pt pitch from a 16 pt margin: on a phone the sixth face
            // peeks in by half, which reads as "scroll for more".
            ScrollView(.horizontal) {
              HStack(spacing: 4) {
                // Names line up under a streak line only when someone has one.
                let reservesStreak = recent.contains { $0.streak > 0 }
                ForEach(recent, id: \.id) { friend in recentItem(friend, reservesStreak: reservesStreak) }
              }
              .padding(.vertical, 6)
            }
            .contentMargins(.horizontal, 16, for: .scrollContent)
            .scrollIndicators(.hidden)
            .scrollClipDisabled()
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
          }
        }
        .listSectionSeparator(.hidden)
      }
      if !groups.isEmpty {
        Section("Groups") {
          ForEach(groups, id: \.id) { group in
            let selected = groupId == group.id
            SelectableRow(isSelected: selected) {
              EmberRing(state: RingState(ring: selected ? .selected : .none), diameter: 44, surface: .clear) {
                GroupAvatar(
                  members: group.memberAvatars.map(model.person(for:)), size: 44, surface: Color(.systemBackground),
                  ringed: true)
              }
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
          ForEach(visible, id: \.id) { friend in friendRow(friend) }
        }
      }
    }
    .listStyle(.plain)
    .contentMargins(.top, 0, for: .scrollContent)
    .scrollContentBackground(.hidden)
    // Rows must not show through between the selection chips.
    .scrollEdgeEffectStyle(.hard, for: .bottom)
    .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search friends and groups")
    .overlay {
      if visible.isEmpty && groups.isEmpty { ContentUnavailableView.search(text: trimmed) }
    }
  }

  /// Takes the first order it sees and keeps it until the sheet closes.
  private func freezeOrder() {
    guard recentOrder == nil, let friends = model.friends.value else { return }
    recentOrder = Self.recent(friends).map(\.id)
    groupOrder = model.groups.map(\.id)
  }

  /// `items` in `order`; anything new goes after, in its own order.
  nonisolated static func ordered<Item>(_ items: [Item], by order: [String]?, id: (Item) -> String) -> [Item] {
    guard let order else { return items }
    let rank = Dictionary(order.enumerated().map { ($1, $0) }) { first, _ in first }
    return items.enumerated()
      .sorted { a, b in
        (rank[id(a.element)] ?? order.count + a.offset, a.offset) < (rank[id(b.element)] ?? order.count + b.offset, b.offset)
      }
      .map(\.element)
  }

  private func isSelected(_ friend: Friend) -> Bool {
    friend.encryptionReady && friendIds.contains(friend.id)
  }

  private func friendRow(_ friend: Friend) -> some View {
    let selected = isSelected(friend)
    return SelectableRow(isSelected: selected, isAvailable: friend.encryptionReady) {
      EmberRing(
        Person(friend), diameter: 44,
        state: friend.encryptionReady
          ? RingState(ring: selected ? .selected : .none) : RingState(badge: .needsUpdate, isDimmed: true),
        surface: Color(.systemBackground))
    } title: {
      Text(friend.name)
    } subtitle: {
      if !friend.encryptionReady {
        Text("Needs update")
      } else if friend.streak > 0 {
        StreakBadge(friend: friend)
      }
    } accessory: {
      if !friend.encryptionReady {
        Button {
          explaining = friend.id
        } label: {
          Image(systemName: "info.circle")
            .font(.title3)
            .foregroundStyle(.secondary)
            .frame(width: 44, height: 44)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Why \(friend.name) can't get whisps")
        .popover(isPresented: Binding(get: { explaining == friend.id }, set: { if !$0 { explaining = nil } })) {
          Text("\(friend.name) needs to update whisp before they can get encrypted whisps.")
            .font(.subheadline)
            .padding(18)
            .frame(idealWidth: 280)
            .fixedSize(horizontal: false, vertical: true)
            .presentationCompactAdaptation(.popover)
        }
      }
    } toggle: {
      toggle(friend.id)
    }
  }

  private func recentItem(_ friend: Friend, reservesStreak: Bool) -> some View {
    let selected = isSelected(friend)
    return Button {
      toggle(friend.id)
    } label: {
      VStack(spacing: 6) {
        EmberRing(
          Person(friend), diameter: 56, state: RingState(ring: selected ? .selected : .none, badge: selected ? .selected : nil),
          surface: Color(.systemBackground))
        Text(Person(friend).firstName)
          .font(.caption.weight(.semibold))
          .lineLimit(1)
        Group {
          if friend.streak > 0, let expiresAt = friend.streakExpiresAt {
            // At risk: the flame drains with the hours left, then the hourglass.
            HStack(spacing: 2) {
              Image(systemName: "flame", variableValue: min(1, max(0, expiresAt.timeIntervalSince(AppClock.now) / 3600) / 24))
                .symbolVariableValueMode(.draw)
                .foregroundStyle(.primary)
              Text("\(friend.streak)").font(.number(.caption2))
              Image(systemName: "hourglass").foregroundStyle(Theme.signalInk)
            }
          } else if friend.streak > 0 {
            HStack(spacing: 2) {
              Image(systemName: "flame.fill").foregroundStyle(.primary)
              Text("\(friend.streak)").font(.number(.caption2))
            }
          } else if reservesStreak {
            Text(" ")
          }
        }
        .font(.caption2.weight(.bold))
      }
      .frame(width: 68)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .animation(Motion.pop(reduceMotion), value: selected)
    // The button's own label: one element per face.
    .accessibilityLabel(
      friend.streak > 0
        ? "\(friend.name), \(friend.streak) day streak\(friend.streakExpiresAt == nil ? "" : ", ending soon")" : friend.name)
    .accessibilityAddTraits(selected ? .isSelected : [])
  }

  private var selectedFriends: [Friend] {
    let byId = Dictionary((model.friends.value ?? []).map { ($0.id, $0) }) { first, _ in first }
    return readyFriendIds.compactMap { byId[$0] }
  }

  /// One capsule while nothing is chosen; the first choice splits the send
  /// button off it and chips morph in beside it.
  private var sendBar: some View {
    GlassEffectContainer(spacing: 10) {
      HStack(spacing: 10) {
        if let groupId {
          groupChip(groupId)
        } else if readyFriendIds.isEmpty {
          Text("Choose who gets this whisp")
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .padding(.leading, 18)
            .glassEffect(.regular, in: .capsule)
            .glassEffectUnion(id: "bar", namespace: chips)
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
        GroupAvatar(
          members: (model.groups.first { $0.id == id }?.memberAvatars ?? []).map(model.person(for:)), size: 28,
          surface: .clear)
        Text(model.groupName(for: id)).font(.subheadline.weight(.semibold)).lineLimit(1)
        Image(systemName: "xmark").font(.caption2.weight(.bold)).foregroundStyle(.secondary)
      }
      .padding(.leading, 5)
      .padding(.trailing, 12)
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
        Avatar(Person(friend), size: 26)
        Text(Person(friend).firstName)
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
    let empty = target == nil
    return Button {
      Task { await submit() }
    } label: {
      Image(systemName: "paperplane.fill")
        .font(.title3.weight(.semibold))
        .foregroundStyle(empty ? AnyShapeStyle(.tertiary) : AnyShapeStyle(Theme.onMediaAction))
        .offset(x: launched && !reduceMotion ? 24 : 0, y: launched && !reduceMotion ? -24 : 0)
        .opacity(launched ? 0 : 1)
        .frame(width: 48, height: 48)
        // Captions take a moment to draw in: once the plane has flown, the
        // circle shows it is still working rather than sitting empty.
        .overlay {
          if showsProgress { ProgressView().tint(Theme.onMediaAction).transition(.opacity) }
        }
        .contentShape(.circle)
    }
    .buttonStyle(SendPressStyle())
    .glassEffect(empty ? .regular : .regular.tint(Theme.mediaAction).interactive(), in: .circle)
    .glassEffectUnion(id: empty ? "bar" : "send", namespace: chips)
    .glassEffectID("send", in: chips)
    .disabled(empty || isSending)
    .accessibilityLabel(target.map { "Send to \(model.shortSummary(of: $0))" } ?? "Choose who gets this whisp")
  }

  private func toggle(_ id: String) {
    groupId = nil
    if let index = friendIds.firstIndex(of: id) {
      friendIds.remove(at: index)
    } else {
      friendIds.append(id)
    }
  }

  private func addFriends() {
    dismiss()
    router.tab = .friends
    Task {
      do { try await Task.sleep(for: .milliseconds(450)) } catch { return }
      router.friendsSheet = .addFriends
    }
  }

  private func submit() async {
    guard let target else { return }
    isSending = true
    let progress = Task {
      do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
      withAnimation(.easeOut(duration: 0.15)) { showsProgress = true }
    }
    defer {
      isSending = false
      progress.cancel()
      showsProgress = false
    }
    withAnimation(.easeOut(duration: 0.26)) { launched = true }
    do {
      if try await send(target) {
        launches += 1
        dismiss()
      } else {
        launched = false
      }
    } catch {
      launched = false
      problem = Problem(error)
    }
  }
}

/// The send circle compresses under the thumb.
private struct SendPressStyle: ButtonStyle {
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .scaleEffect(configuration.isPressed && !reduceMotion ? 0.9 : 1)
      .animation(.snappy(duration: 0.08), value: configuration.isPressed)
  }
}

/// A list row with a trailing selection check that bounces in. An
/// unavailable row is dimmed, can't be selected, and shows no check.
private struct SelectableRow<Leading: View, Title: View, Subtitle: View, Accessory: View>: View {
  let isSelected: Bool
  var isAvailable = true
  @ViewBuilder let leading: Leading
  @ViewBuilder let title: Title
  @ViewBuilder let subtitle: Subtitle
  @ViewBuilder let accessory: Accessory
  let toggle: () -> Void

  var body: some View {
    HStack(spacing: 14) {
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
              .foregroundStyle(isSelected ? AnyShapeStyle(Theme.primary) : AnyShapeStyle(.tertiary))
              .contentTransition(.symbolEffect(.replace))
              .symbolEffect(.bounce, value: isSelected)
              .accessibilityHidden(true)
          }
        }
        .contentShape(.rect)
        .opacity(isAvailable ? 1 : 0.6)
      }
      .buttonStyle(.plain)
      .disabled(!isAvailable)
      .accessibilityElement(children: .combine)
      .accessibilityAddTraits(isSelected ? .isSelected : [])
      accessory
    }
    .listRowInsets(EdgeInsets(top: 6, leading: 16, bottom: 6, trailing: 16))
    .listRowBackground(Color.clear)
  }
}

extension SelectableRow where Accessory == EmptyView {
  init(
    isSelected: Bool, isAvailable: Bool = true, @ViewBuilder leading: () -> Leading, @ViewBuilder title: () -> Title,
    @ViewBuilder subtitle: () -> Subtitle, toggle: @escaping () -> Void
  ) {
    self.init(
      isSelected: isSelected, isAvailable: isAvailable, leading: leading, title: title, subtitle: subtitle,
      accessory: { EmptyView() }, toggle: toggle)
  }
}

/// The capture being sent, small, in the sheet's corner (a video's first frame).
private struct CaptureThumbnail: View {
  let capture: Capture
  let edits: CaptureEdits?
  @State private var frame: UIImage?

  var body: some View {
    ZStack {
      if let frame {
        Image(uiImage: frame).resizable().scaledToFill()
      } else {
        Color(.tertiarySystemFill)
      }
      if capture.kind == .video {
        Image(systemName: "play.fill").font(.caption2).foregroundStyle(.white).shadow(radius: 2)
      }
    }
    .task(id: capture.id) {
      let image: UIImage?
      switch capture.media {
      case .photo(let photo): image = photo
      case .video: image = await Self.firstFrame(of: capture.fileURL)
      }
      guard let image else { return }
      if let edits { frame = await edits.thumbnail(image) } else { frame = image }
    }
    .frame(width: 40, height: 56)
    .clipShape(.rect(cornerRadius: 12))
    .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(.white.opacity(0.2), lineWidth: 1) }
    .accessibilityHidden(true)
  }

  private static func firstFrame(of url: URL) async -> UIImage? {
    let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
    generator.appliesPreferredTrackTransform = true
    generator.maximumSize = CGSize(width: 160, height: 160)
    guard let (image, _) = try? await generator.image(at: .zero) else { return nil }
    return UIImage(cgImage: image)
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
