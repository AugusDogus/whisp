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
        Section("Account information") {
          LabeledContent("Display name", value: account.name)
          if let username = account.discordUsername {
            LabeledContent("Username", value: "@\(username)")
          }
          LabeledContent("Signed in with", value: "Discord")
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
        "This removes your account, whisps, groups you created, friendships, and reports involving you. Cloud files are queued for deletion. This can't be undone.\n\nA confirmed serious-abuse decision may keep a protected account identifier until its suspension ends. Contact whisp support to appeal or object."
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
        ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
      case .failed(let problem):
        ContentUnavailableView {
          Label("Couldn't load blocked accounts", systemImage: problem.systemImage)
        } description: {
          Text(problem.message)
        } actions: {
          Button("Try Again") { Task { await load() } }.buttonStyle(.glass)
        }
      case .loaded(let list) where list.isEmpty:
        ContentUnavailableView(
          "No blocked accounts", systemImage: "hand.raised",
          description: Text("Block someone from their profile, a whisp, or a friend request."))
      case .loaded(let list):
        List {
          Section {
            ForEach(list, id: \.id) { user in
              HStack(spacing: 12) {
                Avatar(name: user.name, imageURL: user.imageUrl.flatMap(URL.init(string:)), size: 36)
                Text(user.name)
                Spacer()
                Button("Unblock") { unblocking = user }
                  .buttonStyle(.glass)
                  .controlSize(.small)
              }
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
      Text("This device will stop receiving new whisps. Whisps it already downloaded can't be recalled.")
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
    HStack(spacing: 12) {
      Image(systemName: device.isCurrent ? "iphone.gen3" : "iphone")
        .font(.title2)
        .foregroundStyle(device.isCurrent ? Theme.ember : .secondary)
        .frame(width: 32)
        .accessibilityHidden(true)
      VStack(alignment: .leading, spacing: 2) {
        Text(device.displayName).font(.body.weight(.semibold))
        if device.isCurrent, device.name != nil {
          Text("This device").font(.subheadline).foregroundStyle(Theme.ember)
        }
        Text("Added \(device.createdAt.formatted(date: .abbreviated, time: .shortened))")
          .font(.caption)
          .foregroundStyle(.secondary)
      }
    }
    .accessibilityElement(children: .combine)
  }
}

extension RegisteredDevice {
  var displayName: String { name ?? (isCurrent ? "This device" : "Unnamed device") }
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
        VStack(alignment: .leading, spacing: 10) {
          Label("Reset encryption keys", systemImage: "key.fill").font(.headline)
          Text(
            "If whisp says your encryption keys are missing or damaged, resetting gives this iPhone new keys so you can send and receive whisps again."
          )
          Text("Whisps you received before the reset won't open on this iPhone. Your other devices aren't affected.")
            .foregroundStyle(.secondary)
        }
        .font(.subheadline)
        .padding(.vertical, 4)
      }
      if phase == .done {
        Section {
          Label("Done. This iPhone has new keys and is ready to go.", systemImage: "checkmark.seal.fill")
            .foregroundStyle(.green)
        }
      }
      Section {
        Button(role: .destructive) {
          Task { await startReset() }
        } label: {
          HStack {
            Text("Reset Keys")
            if phase == .previewing || phase == .resetting {
              Spacer()
              ProgressView()
            }
          }
        }
        .disabled(phase == .previewing || phase == .resetting)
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
    let base = "Whisps you received before now won't open on this iPhone. This can't be undone."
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
          VStack(alignment: .leading, spacing: 10) {
            Label("Notifications are off", systemImage: "bell.slash.fill").font(.headline)
            Text("Turn them on to know when friends send you whisps or accept your requests.")
              .font(.subheadline)
              .foregroundStyle(.secondary)
            Button(permission == .notDetermined ? "Turn On Notifications" : "Open Settings") {
              Task { await enable(permission) }
            }
            .buttonStyle(.glassProminent)
          }
          .padding(.vertical, 4)
        }
      }
      Section {
        Toggle("New whisps", isOn: binding(\.messages))
        Toggle("Friend requests", isOn: binding(\.friendActivity))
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
        OutboxRow(item: item, recipients: model.recipients(of: item))
          .swipeActions {
            if item.canDismiss {
              Button("Dismiss", systemImage: "xmark") { perform { try await model.dismissSend(item) } }
            }
            if item.canRetry {
              Button("Retry", systemImage: "arrow.clockwise") { perform { try await model.retrySend(item) } }
                .tint(Theme.ember)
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
        ContentUnavailableView("Nothing sending", systemImage: "paperplane", description: Text("Whisps you send show up here until they're delivered."))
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
}

private struct OutboxRow: View {
  let item: OutboxItem
  let recipients: String

  var body: some View {
    HStack(spacing: 12) {
      icon
        .font(.title3)
        .frame(width: 32)
      VStack(alignment: .leading, spacing: 2) {
        Text(item.mediaKind == .photo ? "Photo to \(recipients)" : "Video to \(recipients)")
          .font(.subheadline.weight(.semibold))
        Text(status)
          .font(.footnote)
          .foregroundStyle(.secondary)
          .lineLimit(3)
      }
      Spacer()
      Text(RelativeTime.short(item.createdAt))
        .font(.caption)
        .foregroundStyle(.tertiary)
    }
    .accessibilityElement(children: .combine)
  }

  @ViewBuilder
  private var icon: some View {
    switch item.status {
    case .sending: ProgressView()
    case .sent: Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
    case .blocked: Image(systemName: "pause.circle.fill").foregroundStyle(.orange)
    case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
    }
  }

  private var status: String {
    switch item.status {
    case .sending(let lastError, _): lastError.map { "Retrying: \($0)" } ?? "Sending…"
    case .sent: "Delivered"
    case .blocked(let reason, _): "\(reason) Swipe to retry."
    case .failed(let reason, _): reason
    }
  }
}

extension OutboxItem {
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
