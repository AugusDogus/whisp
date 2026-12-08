import SwiftUI
import UserNotifications
import WhispCore

/// Display name, sign-in method, and account deletion (Expo `account.tsx`).
struct AccountScreen: View {
  @Environment(AppModel.self) private var model
  @State private var confirmingDelete = false
  @State private var isDeleting = false
  @State private var problem: Problem?

  var body: some View {
    Form {
      if let account = model.account {
        Section {
          HStack(spacing: 16) {
            Avatar(name: account.name, imageURL: account.imageUrl.flatMap(URL.init(string:)), size: 60)
            VStack(alignment: .leading, spacing: 2) {
              Text(account.name).font(.system(.title3, design: .rounded, weight: .bold))
              if let username = account.discordUsername {
                Text("@\(username)").font(.subheadline).foregroundStyle(.secondary)
              }
            }
          }
          .padding(.vertical, 6)
          .accessibilityElement(children: .combine)
        }
        Section("Account information") {
          LabeledContent("Display name", value: account.name)
          if let username = account.discordUsername {
            LabeledContent("Username", value: "@\(username)")
          }
          LabeledContent {
            HStack(spacing: 6) {
              Image("DiscordMark")
                .resizable()
                .scaledToFit()
                .frame(width: 18, height: 18)
                .foregroundStyle(Theme.discord)
                .accessibilityHidden(true)
              Text("Discord")
            }
            .fixedSize()
          } label: {
            Text("Signed in with")
          }
        }
      }
      Section {
        Button(role: .destructive) {
          confirmingDelete = true
        } label: {
          HStack {
            Text("Delete Account")
            if isDeleting {
              Spacer()
              ProgressView()
            }
          }
        }
        .disabled(isDeleting)
      } footer: {
        Text("This only deletes your whisp account. Your Discord account stays active.")
      }
    }
    .navigationTitle("Account")
    .alert("Delete your whisp account?", isPresented: $confirmingDelete) {
      Button("Delete Account", role: .destructive) { Task { await delete() } }
      Button("Cancel", role: .cancel) {}
    } message: {
      Text(
        "This removes your account, whisps, groups you created, friendships, and reports involving you. Cloud files are queued for deletion. This can't be undone.\n\nA confirmed serious-abuse decision may keep a protected account identifier until its suspension ends. Contact augie@luebbers.email to appeal or object to retention."
      )
    }
    .problemAlert($problem)
  }

  private func delete() async {
    isDeleting = true
    defer { isDeleting = false }
    do {
      try await model.deleteAccount()
    } catch {
      problem = Problem(
        kind: error.kind, title: "Account not deleted",
        message: "Deletion couldn't be confirmed, so nothing was removed. \(error.message)")
    }
  }
}

/// Accounts you blocked, with unblock (Expo `blocked-accounts.tsx`).
struct BlockedAccountsScreen: View {
  @Environment(AppModel.self) private var model
  @State private var users: Loadable<[BlockedUser]> = .loading
  @State private var unblocking: BlockedUser?
  @State private var problem: Problem?

  var body: some View {
    Group {
      switch users {
      case .loading:
        List {
          ForEach(0..<3, id: \.self) { _ in
            BlockedRow(name: "Placeholder Name", imageURL: nil) {}
          }
        }
        .redacted(reason: .placeholder)
        .disabled(true)
        .accessibilityLabel("Loading blocked accounts")
      case .failed(let problem):
        EmptyState(systemImage: problem.systemImage, title: "Couldn't load blocked accounts", message: problem.message) {
          Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
        }
        .refreshablePlaceholder()
        .background(Color(.systemGroupedBackground))
      case .loaded(let list) where list.isEmpty:
        EmptyState(
          systemImage: "hand.raised", title: "No blocked accounts",
          message: "Block someone from their profile, a whisp, or a friend request. They won't be able to reach you.")
          .refreshablePlaceholder()
          .background(Color(.systemGroupedBackground))
      case .loaded(let list):
        List {
          Section {
            ForEach(list, id: \.id) { user in
              BlockedRow(name: user.name, imageURL: user.imageUrl.flatMap(URL.init(string:))) { unblocking = user }
            }
          } footer: {
            Text("Unblocking lets them send you friend requests again. It won't restore your friendship or old whisps.")
          }
        }
      }
    }
    .navigationTitle("Blocked Accounts")
    .task { await load() }
    .refreshable { await load() }
    .confirmationDialog(
      unblocking.map { "Unblock \($0.name)?" } ?? "", isPresented: isPresented($unblocking), titleVisibility: .visible,
      presenting: unblocking
    ) { user in
      Button("Unblock") { Task { await unblock(user) } }
    } message: { _ in
      Text("They'll be able to send you friend requests again.")
    }
    .problemAlert($problem)
  }

  private func load() async {
    do { users = .loaded(try await model.core.blockedUsers()) } catch {
      if users.value == nil { users = .failed(Problem(error)) }
    }
  }

  private func unblock(_ user: BlockedUser) async {
    do {
      try await model.core.unblockUser(userId: user.id)
      await load()
    } catch {
      problem = Problem(error)
    }
  }
}

/// A blocked account: a quiet, dimmed face and an Unblock button.
private struct BlockedRow: View {
  let name: String
  let imageURL: URL?
  let unblock: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    let layout =
      dynamicTypeSize.isAccessibilitySize
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: 10)) : AnyLayout(HStackLayout(spacing: 14))
    layout {
      HStack(spacing: 14) {
        Avatar(name: name, imageURL: imageURL, size: 44, isDimmed: true)
        Text(name).font(.body.weight(.semibold))
      }
      if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 8) }
      Button("Unblock", action: unblock)
        .buttonStyle(.glass)
        .accessibilityLabel("Unblock \(name)")
    }
    .padding(.vertical, 4)
  }
}

/// Devices that can receive your whisps, with revoke (Expo `devices.tsx`).
struct DevicesScreen: View {
  @Environment(AppModel.self) private var model
  @State private var devices: Loadable<[RegisteredDevice]> = .loading
  @State private var revoking: RegisteredDevice?
  @State private var problem: Problem?

  var body: some View {
    List {
      Section {
        switch devices {
        case .loading:
          ForEach(0..<2, id: \.self) { _ in
            DeviceRow(device: RegisteredDevice(id: "-", name: "Placeholder iPhone", createdAt: .now, isCurrent: false))
              .redacted(reason: .placeholder)
          }
          .accessibilityLabel("Loading devices")
        case .failed(let problem):
          VStack(alignment: .leading, spacing: 8) {
            Label(problem.message, systemImage: problem.systemImage)
            Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
          }
        case .loaded(let list):
          ForEach(list, id: \.id) { device in
            DeviceRow(device: device)
              .swipeActions {
                if !device.isCurrent {
                  Button("Remove", role: .destructive) { revoking = device }
                }
              }
              .contextMenu {
                if !device.isCurrent {
                  Button("Remove Device", systemImage: "trash", role: .destructive) { revoking = device }
                }
              }
          }
        }
      } footer: {
        Text(
          "These devices can receive your encrypted whisps. Remove a device you no longer use or have lost. Older installations show their model name after they open the updated app."
        )
      }
    }
    .navigationTitle("Devices")
    .task { await load() }
    .refreshable { await load() }
    .confirmationDialog(
      revoking.map { "Remove \($0.displayName)?" } ?? "", isPresented: isPresented($revoking),
      titleVisibility: .visible, presenting: revoking
    ) { device in
      Button("Remove Device", role: .destructive) { Task { await revoke(device) } }
    } message: { _ in
      Text("This device will stop receiving new whisps. whisps it already downloaded can't be recalled.")
    }
    .problemAlert($problem)
  }

  private func load() async {
    do {
      // Registers this install first so it is listed and marked.
      _ = try await model.core.prepareDevice()
      devices = .loaded(try await model.core.devices())
    } catch {
      if devices.value == nil { devices = .failed(Problem(error)) }
    }
  }

  private func revoke(_ device: RegisteredDevice) async {
    do {
      try await model.core.revokeDevice(deviceId: device.id)
      await load()
    } catch {
      problem = Problem(error)
    }
  }
}

private struct DeviceRow: View {
  let device: RegisteredDevice

  var body: some View {
    HStack(spacing: 14) {
      SettingsTile(systemImage: device.symbol, color: device.isCurrent ? Theme.graphite : Color(.systemGray))
      VStack(alignment: .leading, spacing: 3) {
        HStack(spacing: 8) {
          Text(device.displayName).font(.body.weight(.semibold))
          if device.isCurrent, device.name != nil {
            Text("This device")
              .font(.caption.weight(.bold))
              .foregroundStyle(.primary)
              .padding(.horizontal, 8)
              .padding(.vertical, 2)
              .background(Theme.primary.opacity(0.08), in: .capsule)
          }
        }
        Text("Added \(device.createdAt.formatted(date: .abbreviated, time: .omitted))")
          .font(.subheadline)
          .foregroundStyle(.secondary)
      }
    }
    .padding(.vertical, 4)
    .accessibilityElement(children: .combine)
  }
}

extension RegisteredDevice {
  var displayName: String { name ?? (isCurrent ? "This device" : "Unnamed device") }

  /// The device's kind, from its model name.
  var symbol: String {
    let name = (name ?? "").lowercased()
    if name.contains("ipad") { return "ipad" }
    if name.contains("pixel") || name.contains("android") || name.contains("galaxy") { return "smartphone" }
    return "iphone.gen3"
  }
}

/// Two-step local encryption reset (Expo `encryption-recovery.tsx`): preview
/// what is discarded, confirm, then reset with the previewed device.
struct EncryptionRecoveryScreen: View {
  @Environment(AppModel.self) private var model
  @State private var preview: EncryptionResetPreview?
  @State private var phase = Phase.idle
  @State private var problem: Problem?

  enum Phase: Equatable {
    case idle
    case previewing
    case resetting
    case done
  }

  var body: some View {
    Form {
      Section {
        VStack(spacing: 14) {
          Image(systemName: phase == .done ? "checkmark.seal.fill" : "key.fill")
            .font(.system(size: 34, weight: .semibold))
            .foregroundStyle(phase == .done ? AnyShapeStyle(.green) : AnyShapeStyle(.white))
            .contentTransition(.symbolEffect(.replace))
            .frame(width: 72, height: 72)
            .background(
              (phase == .done ? Color.green.opacity(0.15) : Color.green).gradient, in: .rect(cornerRadius: 20, style: .continuous)
            )
            .accessibilityHidden(true)
          VStack(spacing: 6) {
            Text(phase == .done ? "New keys are ready" : "Reset encryption keys")
              .font(.system(.title3, design: .rounded, weight: .bold))
              .accessibilityAddTraits(.isHeader)
            Text(
              phase == .done
                ? "This iPhone has new keys and can send and receive whisps again."
                : "If whisp says your encryption keys are missing or damaged, resetting gives this iPhone new keys so you can send and receive whisps again."
            )
            .font(.subheadline)
            .foregroundStyle(.secondary)
          }
          .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .animation(.smooth, value: phase)
      }
      if phase != .done {
        Section {
          Label {
            Text("whisps you received before the reset won't open on this iPhone.")
          } icon: {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
          }
          Label {
            Text("Your other devices, friends and groups aren't affected.")
          } icon: {
            Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
          }
        }
        .font(.subheadline)
        Section {
          Button(role: .destructive) {
            Task { await startReset() }
          } label: {
            HStack {
              Spacer()
              if phase == .previewing || phase == .resetting {
                ProgressView()
              } else {
                Text("Reset Keys").font(.headline)
              }
              Spacer()
            }
          }
          .disabled(phase == .previewing || phase == .resetting)
        }
      }
    }
    .navigationTitle("Encryption Recovery")
    .alert("Reset encryption keys?", isPresented: isPresented($preview), presenting: preview) { preview in
      Button("Reset Keys", role: .destructive) { Task { await reset(preview) } }
      Button("Cancel", role: .cancel) {}
    } message: { preview in
      Text(Self.confirmation(unsent: preview.unsentWhisps))
    }
    .sensoryFeedback(.success, trigger: phase) { _, new in new == .done }
    .problemAlert($problem)
  }

  static func confirmation(unsent: UInt32) -> String {
    let base = "whisps you received before now won't open on this iPhone. This can't be undone."
    switch unsent {
    case 0: return base
    case 1: return "\(base) 1 unsent whisp will be deleted."
    default: return "\(base) \(unsent) unsent whisps will be deleted."
    }
  }

  private func startReset() async {
    phase = .previewing
    do {
      preview = try await model.core.encryptionResetPreview()
      phase = .idle
    } catch {
      phase = .idle
      problem = Problem(error)
    }
  }

  private func reset(_ preview: EncryptionResetPreview) async {
    phase = .resetting
    do {
      _ = try await model.core.resetEncryption(confirmedDeviceId: preview.deviceId)
      phase = .done
    } catch CoreError.AccountChanged {
      phase = .idle
      problem = Problem(
        kind: .failure, title: "Nothing was reset",
        message: "This iPhone's encryption changed while you were confirming. Review the reset again.")
    } catch {
      phase = .idle
      problem = Problem(
        kind: Problem(error).kind, title: "Couldn't reset your keys",
        message: "\(Problem(error).message) Your current keys were kept.")
    }
  }
}

/// Push permission and per-category preferences (Expo `notification-settings.tsx`).
struct NotificationSettingsScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(\.push) private var push
  @Environment(\.openURL) private var openURL
  @Environment(\.scenePhase) private var scenePhase
  @State private var permission: UNAuthorizationStatus?
  @State private var preferences = NotificationPreferences(messages: true, friendActivity: true)
  @State private var loaded = false
  /// One write at a time, so the server sees changes in order and a failed
  /// write can't undo a later one.
  @State private var saving = false
  @State private var problem: Problem?

  var body: some View {
    Form {
      if let permission, !PushCoordinator.isAllowed(permission) {
        Section {
          EmptyState(
            systemImage: "bell.slash.fill", title: "Notifications are off",
            message: "Turn them on to know when friends send you whisps or accept your requests.", isWarm: true
          ) {
            Button {
              Task { await enable(permission) }
            } label: {
              Text(permission == .notDetermined ? "Turn On Notifications" : "Open Settings").font(.headline)
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.primary)
            .foregroundStyle(Theme.onPrimary)
            .controlSize(.large)
          }
          .padding(.horizontal, -12)
        }
        .listRowBackground(Color.clear)
      }
      Section {
        Toggle(isOn: binding(\.messages)) {
          TileLabel("New whisps", systemImage: "flame.fill", color: Theme.graphite)
        }
        Toggle(isOn: binding(\.friendActivity)) {
          TileLabel("Friend requests", systemImage: "person.badge.plus", color: .blue)
        }
      } header: {
        Text("Push notifications")
      } footer: {
        Text("Notifications never include your photos or videos.")
      }
      .disabled(!loaded || saving)
    }
    .navigationTitle("Notifications")
    .task { await load() }
    .onChange(of: scenePhase) { _, phase in
      if phase == .active { Task { await refreshPermission() } }
    }
    .problemAlert($problem)
  }

  private func binding(_ key: WritableKeyPath<NotificationPreferences, Bool>) -> Binding<Bool> {
    Binding {
      preferences[keyPath: key]
    } set: { value in
      guard !saving else { return }
      let previous = preferences
      preferences[keyPath: key] = value
      let next = preferences
      saving = true
      Task {
        defer { saving = false }
        do {
          try await model.core.setNotificationPreferences(preferences: next)
        } catch {
          preferences = previous
          problem = Problem(error)
        }
      }
    }
  }

  private func load() async {
    await refreshPermission()
    do {
      preferences = try await model.core.notificationPreferences()
      loaded = true
    } catch {
      problem = Problem(error)
    }
  }

  private func refreshPermission() async {
    permission = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
  }

  private func enable(_ status: UNAuthorizationStatus) async {
    if status == .notDetermined, let push {
      await push.requestAuthorization()
      await refreshPermission()
    } else if let url = URL(string: UIApplication.openNotificationSettingsURLString) {
      openURL(url)
    }
  }
}

/// Whisps queued on this iPhone: progress, retry, dismiss.
struct OutboxScreen: View {
  @Environment(AppModel.self) private var model
  @State private var problem: Problem?

  var body: some View {
    List {
      ForEach(model.outbox, id: \.jobId) { item in
        OutboxRow(
          item: item, recipients: model.recipients(of: item), status: item.statusText(names: model.knownName(for:)),
          faces: faces(of: item))
          .swipeActions {
            if item.canDismiss {
              Button("Dismiss", systemImage: "xmark") { perform { try await model.dismissSend(item) } }
            }
            if item.canRetry {
              Button("Retry", systemImage: "arrow.clockwise") { perform { try await model.retrySend(item) } }
                .tint(Theme.graphite)
            }
          }
          .contextMenu {
            if item.canRetry {
              Button("Retry", systemImage: "arrow.clockwise") { perform { try await model.retrySend(item) } }
            }
            if item.canDismiss {
              Button("Dismiss", systemImage: "xmark") { perform { try await model.dismissSend(item) } }
            }
          }
      }
    }
    .overlay {
      if model.outbox.isEmpty {
        EmptyState(
          systemImage: "paperplane", title: "Nothing sending",
          message: "whisps you send show up here until they're delivered.")
      }
    }
    .navigationTitle("Sending")
    .problemAlert($problem)
  }

  private func perform(_ action: @escaping @MainActor () async throws -> Void) {
    Task {
      do { try await action() } catch { problem = Problem(error) }
    }
  }

  /// A group's faces, or the people it went to.
  private func faces(of item: OutboxItem) -> OutboxRow.Faces {
    if let groupId = item.groupId {
      let members = model.groups.first { $0.id == groupId }?.memberAvatars.map(model.person(for:)) ?? []
      return .group(members)
    }
    return .people(item.recipientIds.map { model.person(for: $0) })
  }
}

/// A send: who it went to, ringed by where it stands (sending, paused,
/// failed; nothing once sent), what kind it is, and when.
private struct OutboxRow: View {
  enum Faces {
    case people([Person])
    case group([Person])
  }

  let item: OutboxItem
  let recipients: String
  let status: String
  let faces: Faces

  var body: some View {
    HStack(spacing: 14) {
      avatar
      VStack(alignment: .leading, spacing: 3) {
        Text(item.mediaKind == .video ? "Video to \(recipients)" : "Photo to \(recipients)")
          .font(.body.weight(.semibold))
          .lineLimit(2)
        HStack(spacing: 6) {
          glyph
          Text(status)
            .foregroundStyle(item.isFailed ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
        }
        .font(.subheadline)
        .lineLimit(3)
      }
      Spacer(minLength: 8)
      Text(RelativeTime.short(item.createdAt))
        .font(.caption)
        .foregroundStyle(.secondary)
    }
    .padding(.vertical, 4)
    .accessibilityElement(children: .combine)
  }

  private var ring: RingState {
    switch item.status {
    case .sending: RingState(ring: .sending)
    case .blocked: RingState(ring: .paused, badge: .paused)
    case .failed: RingState(ring: .failed, badge: .failed)
    case .sent: .none
    }
  }

  @ViewBuilder
  private var avatar: some View {
    switch faces {
    case .group(let members):
      EmberRing(state: ring, diameter: 44) { GroupAvatar(members: members, size: 44, ringed: true) }
    case .people(let people):
      if let first = people.first {
        EmberRing(first, diameter: 44, state: ring)
          .overlay(alignment: .topTrailing) {
            if people.count > 1 {
              Text("+\(people.count - 1)")
                .font(.number(.caption2))
                .padding(.horizontal, 5)
                .frame(minHeight: 18)
                .background(.thinMaterial, in: .capsule)
                .offset(x: 4, y: -2)
                .accessibilityHidden(true)
            }
          }
      } else {
        EmberRing(state: ring, diameter: 44) { GroupAvatar(members: [], size: 44) }
      }
    }
  }

  @ViewBuilder
  private var glyph: some View {
    switch item.status {
    case .sending:
      Image(systemName: "arrow.up.circle.dotted").foregroundStyle(Theme.primary).symbolEffect(.variableColor.iterative)
    case .sent: Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
    case .blocked: Image(systemName: "pause.circle").foregroundStyle(Theme.ash)
    case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
    }
  }
}

extension OutboxItem {
  var isFailed: Bool {
    if case .failed = status { true } else { false }
  }

  var canRetry: Bool {
    if case .blocked = status { true } else { false }
  }

  var canDismiss: Bool {
    switch status {
    case .sent, .failed: true
    case .sending, .blocked: false
    }
  }
}
