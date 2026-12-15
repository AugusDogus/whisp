import SwiftUI
import UserNotifications
import WhispCore

/// Display name, sign-in method, and account deletion (Expo `account.tsx`).
struct AccountScreen: View {
  @Environment(AppModel.self) private var model
  @State private var confirmingDelete = false
  @State private var typed = ""
  @State private var isDeleting = false
  @State private var problem: Problem?

  /// Deletion is enabled only once DELETE is typed.
  nonisolated static func confirms(_ typed: String) -> Bool {
    typed.trimmingCharacters(in: .whitespaces) == "DELETE"
  }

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
            LabeledContent("Discord username", value: "@\(username)")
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
          typed = ""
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
      TextField("DELETE", text: $typed)
        .textInputAutocapitalization(.characters)
        .autocorrectionDisabled()
      Button("Delete Account", role: .destructive) { Task { await delete() } }
        .disabled(!Self.confirms(typed))
      Button("Cancel", role: .cancel) {}
    } message: {
      Text(
        "This removes your account, whisps, groups you created, friendships, and reports involving you. Cloud files are queued for deletion. It can't be undone.\n\nA confirmed serious-abuse decision may keep a protected account identifier until its suspension ends. Contact augie@luebbers.email to appeal or object to retention.\n\nYour Discord account stays active. Type DELETE to confirm."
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
/// Unblocking is immediate, with Undo right after.
struct BlockedAccountsScreen: View {
  @Environment(AppModel.self) private var model
  @State private var blocked: BlockedAccountsModel?
  @State private var problem: Problem?

  var body: some View {
    Group {
      switch blocked?.users ?? .loading {
      case .loading:
        // Short enough to need no placeholder: the page stays empty until the list arrives.
        Color(.systemGroupedBackground)
          .accessibilityLabel("Loading blocked accounts")
      case .failed(let problem):
        EmptyState(systemImage: problem.systemImage, title: "Couldn't load blocked accounts", message: problem.message) {
          Button("Try Again") { Task { await blocked?.load() } }.buttonStyle(.glass)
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
              BlockedRow(name: user.name, imageURL: user.imageUrl.flatMap(URL.init(string:))) {
                perform { try await blocked?.unblock(user) }
              }
            }
          } footer: {
            Text("Unblocking lets them send you friend requests again. It won't restore your friendship or old whisps.")
          }
        }
      }
    }
    .navigationTitle("Blocked Accounts")
    .overlay(alignment: .bottom) {
      if let undo = blocked?.undo {
        UndoToast(text: "Unblocked \(undo.user.name)") {
          perform { try await blocked?.undoUnblock() }
        } expire: {
          blocked?.forgetUndo()
        }
        .id(undo.user.id)
        .padding(.horizontal, 16)
        .padding(.bottom, 16)
        .transition(.move(edge: .bottom).combined(with: .opacity))
      }
    }
    .animation(.smooth(duration: 0.3), value: blocked?.undo)
    .task {
      if blocked == nil { blocked = BlockedAccountsModel(core: model.core) }
      await blocked?.load()
    }
    .refreshable { await blocked?.load() }
    .problemAlert($problem)
  }

  private func perform(_ action: @escaping @MainActor () async throws -> Void) {
    Task {
      do { try await action() } catch { problem = Problem(error) }
    }
  }
}

/// A notice with one Undo action, which expires after a few seconds.
struct UndoToast: View {
  let text: String
  let undo: () -> Void
  let expire: () -> Void

  var body: some View {
    HStack(spacing: 12) {
      Label(text, systemImage: "checkmark.circle.fill")
        .font(.subheadline.weight(.semibold))
        .lineLimit(2)
      Spacer(minLength: 8)
      Button("Undo", action: undo)
        .font(.subheadline.weight(.bold))
        .buttonStyle(.glass)
    }
    .padding(.leading, 18)
    .padding(.trailing, 8)
    .padding(.vertical, 8)
    .glassEffect(.regular, in: .capsule)
    .accessibilityElement(children: .combine)
    .accessibilityAction(named: "Undo", undo)
    .task {
      AccessibilityNotification.Announcement(text).post()
      do { try await Task.sleep(for: .seconds(6)) } catch { return }
      expire()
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
            Label {
              VStack(alignment: .leading, spacing: 2) {
                Text("Couldn't load your devices").font(.body.weight(.semibold))
                Text(FailureCopy.cause(problem)).font(.subheadline).foregroundStyle(.secondary)
              }
            } icon: {
              Image(systemName: problem.systemImage)
            }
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
      Text(
        "It stops receiving new whisps right away. whisps it already downloaded can't be recalled. Signing in on it again sets it up as a new device."
      )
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
      problem = Problem(error, during: "revoke device")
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
  @State private var phase: Phase
  @State private var problem: Problem?

  enum Phase: Equatable {
    case idle
    case previewing
    case resetting
    case done
  }

  /// Starts idle; previews and snapshots can start at the confirmation or
  /// the result.
  init(preview: EncryptionResetPreview? = nil, phase: Phase = .idle) {
    _preview = State(initialValue: preview)
    _phase = State(initialValue: phase)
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
                ? "This \(DeviceNoun.current) has new keys and can send and receive whisps again."
                : "If whisps on this \(DeviceNoun.current) keep failing to open or send, resetting creates new encryption keys for this device."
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
            Text("whisps you received before the reset won't open on this \(DeviceNoun.current).")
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

  nonisolated static func confirmation(unsent: UInt32) -> String {
    let loss =
      switch unsent {
      case 0: "No unsent whisps will be lost."
      case 1: "1 unsent whisp will be deleted."
      default: "\(unsent) unsent whisps will be deleted."
      }
    return "\(loss) This can't be undone."
  }

  private func startReset() async {
    phase = .previewing
    do {
      preview = try await model.core.encryptionResetPreview()
      phase = .idle
    } catch {
      phase = .idle
      problem = Problem(error, during: "preview encryption reset")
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
        message: "This \(DeviceNoun.current)'s encryption changed while you were confirming. Review the reset again.")
    } catch {
      phase = .idle
      let cause = Problem(error, during: "reset encryption")
      problem = Problem(
        kind: cause.kind, title: "Couldn't reset your keys",
        message: "\(cause.message) Your current keys were kept.")
    }
  }
}

/// Push permission and per-category preferences (Expo `notification-settings.tsx`).
/// When notifications are on, just the toggles.
struct NotificationSettingsScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(\.push) private var push
  @Environment(\.openURL) private var openURL
  @Environment(\.scenePhase) private var scenePhase
  /// Set by snapshots, which can't ask the system.
  var initialPermission: UNAuthorizationStatus?
  @State private var permission: UNAuthorizationStatus?
  @State private var settings: NotificationSettingsModel?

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
      if let problem = settings?.preferences.problem {
        Section {
          EmptyState(systemImage: problem.systemImage, title: problem.title, message: problem.message) {
            Button("Try Again") { Task { await settings?.load() } }.buttonStyle(.glass)
          }
        }
        .listRowBackground(Color.clear)
      } else {
        toggles
      }
    }
    .navigationTitle("Notifications")
    .task {
      permission = initialPermission
      if settings == nil { settings = NotificationSettingsModel(core: model.core) }
      if initialPermission == nil { await refreshPermission() }
      await settings?.load()
    }
    .onChange(of: scenePhase) { _, phase in
      if phase == .active, initialPermission == nil { Task { await refreshPermission() } }
    }
  }

  private var toggles: some View {
    let preferences = settings?.preferences.value
    return Section {
      Toggle(isOn: binding(\.messages)) {
        row("New whisps", detail: "When a friend or group sends you a whisp", systemImage: "flame.fill", color: Theme.graphite)
      }
      Toggle(isOn: binding(\.friendActivity)) {
        row("Friend activity", detail: "Friend requests and accepted requests", systemImage: "person.badge.plus", color: .blue)
      }
    } header: {
      Text("Notify me about")
    } footer: {
      VStack(alignment: .leading, spacing: 6) {
        if let error = settings?.writeError {
          Label(error, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red)
        }
        Text("Notifications never include your photos or videos.")
      }
    }
    // A skeleton until the preferences arrive.
    .redacted(reason: preferences == nil ? .placeholder : [])
    .disabled(preferences == nil || settings?.isSaving == true)
  }

  private func row(_ title: String, detail: String, systemImage: String, color: Color) -> some View {
    Label {
      VStack(alignment: .leading, spacing: 2) {
        Text(title)
        Text(detail).font(.footnote).foregroundStyle(.secondary)
      }
    } icon: {
      SettingsTile(systemImage: systemImage, color: color)
    }
  }

  private func binding(_ key: WritableKeyPath<NotificationPreferences, Bool>) -> Binding<Bool> {
    Binding {
      settings?.preferences.value?[keyPath: key] ?? true
    } set: { value in
      Task { await settings?.set(key, to: value) }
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
        // The glyph sits on the first line; the full status (and its swipe
        // hint) always shows.
        HStack(alignment: .firstTextBaseline, spacing: 6) {
          glyph
          Text(status)
            .foregroundStyle(item.isFailed ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
            .fixedSize(horizontal: false, vertical: true)
        }
        .font(.subheadline)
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
