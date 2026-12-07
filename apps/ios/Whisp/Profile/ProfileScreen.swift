import SwiftUI
import WhispCore

/// Your Discord profile card, sending queue, settings, support, and build
/// info (Expo `profile.tsx`).
struct ProfileScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @State private var profile: DiscordProfileModel?
  @State private var confirmingSignOut = false
  @State private var showingEnvironment = false
  @State private var problem: Problem?

  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @State private var width: CGFloat = 0

  var body: some View {
    @Bindable var router = router
    NavigationStack(path: $router.profilePath) {
      List {
        if let account = model.account {
          Section {
            ProfileHero(
              person: Person(id: account.id, name: account.name, imageURL: account.imageUrl.flatMap(URL.init(string:))),
              model: profile
            ) {
              stats.padding(.top, 10)
            }
            .padding(.bottom, 4)
          }
          .listRowInsets(EdgeInsets())
          .listRowBackground(Color.clear)
          // The banner starts just under the bar, without a header's gap.
          .listSectionMargins(.top, 4)
        }

        TermsAcceptanceSection()

        if !model.outbox.isEmpty {
          Section {
            NavigationLink(value: ProfileRoute.outbox) {
              HStack(spacing: 8) {
                TileLabel("Sending", systemImage: "paperplane.fill", color: Theme.emberCTA)
                Spacer(minLength: 4)
                if outbox.sending > 0 { SpinnerRing(size: 14) }
                Text(outbox.text)
                  .foregroundStyle(outbox.failed > 0 ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
                  .contentTransition(.numericText())
              }
            }
            .accessibilityElement(children: .combine)
          }
        }

        Section("Account") {
          NavigationLink(value: ProfileRoute.account) {
            TileLabel("Account", systemImage: "person.crop.circle.fill", color: .gray)
          }
          NavigationLink(value: ProfileRoute.blocked) {
            TileLabel("Blocked Accounts", systemImage: "hand.raised.fill", color: .red)
          }
          NavigationLink(value: ProfileRoute.devices) {
            TileLabel("Devices", systemImage: "iphone.gen3", color: .blue)
          }
          NavigationLink(value: ProfileRoute.encryption) {
            TileLabel("Encryption Recovery", systemImage: "key.fill", color: .green)
          }
        }

        Section("App") {
          NavigationLink(value: ProfileRoute.notifications) {
            TileLabel("Notifications", systemImage: "bell.badge.fill", color: Theme.emberCTA)
          }
        }

        Section("Support") {
          if let url = Links.discord {
            ExternalLink("Join our Discord", systemImage: "bubble.left.and.bubble.right.fill", color: Theme.discord, url: url)
          }
          if let url = Links.terms { ExternalLink("Terms of Service", systemImage: "doc.text.fill", color: .gray, url: url) }
          if let url = Links.privacy {
            ExternalLink("Privacy Policy", systemImage: "hand.raised.square.fill", color: .indigo, url: url)
          }
        }

        Section {
          Button("Sign Out", role: .destructive) { confirmingSignOut = true }
            .frame(maxWidth: .infinity)
        }

        Section {
          Button {
            showingEnvironment = true
          } label: {
            LabeledContent("Version", value: BuildInfo.appVersion)
          }
          .foregroundStyle(.primary)
          .accessibilityHint("Shows build details")
          LabeledContent("Core", value: coreVersion())
        } header: {
          Text("Build")
        } footer: {
          Label(
            "Photos and videos are end-to-end encrypted with MLS. Only your friends' devices can open them.",
            systemImage: "lock.fill")
        }
      }
      .listStyle(.insetGrouped)
      .contentMargins(.horizontal, FriendsScreen.sideMargin(width), for: .scrollContent)
      .onGeometryChange(for: CGFloat.self, of: \.size.width) { width = $0 }
      .navigationTitle("Profile")
      .navigationBarTitleDisplayMode(.inline)
      .navigationDestination(for: ProfileRoute.self) { route in
        switch route {
        case .account: AccountScreen()
        case .blocked: BlockedAccountsScreen()
        case .devices: DevicesScreen()
        case .encryption: EncryptionRecoveryScreen()
        case .notifications: NotificationSettingsScreen()
        case .outbox: OutboxScreen()
        }
      }
      .refreshable { await profile?.load() }
    }
    .task(id: model.account?.id) {
      guard let account = model.account else { return }
      let profile = DiscordProfileModel(userId: account.id, core: model.core)
      self.profile = profile
      await profile.load()
    }
    .confirmationDialog("Sign out of whisp?", isPresented: $confirmingSignOut, titleVisibility: .visible) {
      Button("Sign Out", role: .destructive) {
        Task {
          do { try await model.signOut() } catch { problem = Problem(error) }
        }
      }
    } message: {
      Text("whisps you queued stay on this iPhone and send when you sign back in.")
    }
    .sheet(isPresented: $showingEnvironment) { BuildInfoSheet() }
    .problemAlert($problem)
  }

  private var outbox: OutboxSummary { OutboxSummary(model.outbox) }

  /// Friends, groups and the longest streak going, at a glance. Friends and
  /// Groups open the Friends tab.
  private var stats: some View {
    let friends = model.friends.value ?? []
    let topStreak = friends.map(\.streak).max() ?? 0
    let layout =
      dynamicTypeSize.isAccessibilitySize
      ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(alignment: .top, spacing: 10))
    return layout {
      Button {
        router.tab = .friends
      } label: {
        StatTile(value: "\(friends.count)", label: friends.count == 1 ? "Friend" : "Friends", systemImage: "person.2.fill")
      }
      .accessibilityHint("Opens Friends")
      Button {
        router.tab = .friends
      } label: {
        StatTile(
          value: "\(model.groups.count)", label: model.groups.count == 1 ? "Group" : "Groups", systemImage: "person.3.fill")
      }
      .accessibilityHint("Opens Friends")
      StatTile(
        value: "\(topStreak)", label: "Top streak", systemImage: "flame.fill",
        tint: topStreak > 0 ? Theme.ember : .secondary)
    }
    .buttonStyle(.plain)
  }

  private var outboxSummary: String { OutboxSummary(model.outbox).text }
}

/// What still needs the person's attention in the outbox: sends in flight,
/// paused ones, failures. Delivered sends are history and are not counted.
struct OutboxSummary: Equatable {
  let sending: Int
  let paused: Int
  let failed: Int

  init(_ outbox: [OutboxItem]) {
    var sending = 0
    var paused = 0
    var failed = 0
    for item in outbox {
      switch item.status {
      case .sending: sending += 1
      case .blocked: paused += 1
      case .failed: failed += 1
      case .sent: break
      }
    }
    self.sending = sending
    self.paused = paused
    self.failed = failed
  }

  var isSettled: Bool { sending + paused + failed == 0 }

  /// "2 sending, 1 paused", or "All sent" when nothing is pending.
  var text: String {
    let parts = [(sending, "sending"), (paused, "paused"), (failed, "failed")].filter { $0.0 > 0 }.map { "\($0.0) \($0.1)" }
    return parts.isEmpty ? "All sent" : parts.joined(separator: ", ")
  }
}

private struct ExternalLink: View {
  let title: String
  let systemImage: String
  let color: Color
  let url: URL

  init(_ title: String, systemImage: String, color: Color, url: URL) {
    self.title = title
    self.systemImage = systemImage
    self.color = color
    self.url = url
  }

  var body: some View {
    Link(destination: url) {
      HStack {
        TileLabel(title, systemImage: systemImage, color: color)
        Spacer()
        Image(systemName: "arrow.up.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
      }
    }
    .foregroundStyle(.primary)
    .accessibilityHint("Opens in Safari")
  }
}

/// Accept the terms from Profile when the account still needs to.
private struct TermsAcceptanceSection: View {
  @Environment(AppModel.self) private var model
  @State private var status: Loadable<SafetyStatus> = .loading
  @State private var isSaving = false
  @State private var error: String?

  var body: some View {
    Group {
      switch status {
      case .loaded(.acceptanceRequired):
        Section {
          VStack(alignment: .leading, spacing: 10) {
            Label("Accept the Terms of Service to share on whisp.", systemImage: "hand.raised.fill")
              .font(.subheadline.weight(.semibold))
            TermsLinks()
            if let error { Text(error).font(.footnote).foregroundStyle(.red) }
            Button(isSaving ? "Saving…" : "Accept Terms") { Task { await accept() } }
              .font(.headline)
              .buttonStyle(.glassProminent)
              .disabled(isSaving)
          }
          .padding(.vertical, 4)
        }
      case .loaded(.suspended):
        Section {
          Label("Sharing is suspended for this account. You can still receive whisps.", systemImage: "exclamationmark.octagon")
            .font(.subheadline)
        }
      default:
        EmptyView()
      }
    }
    .task { await load() }
  }

  private func load() async {
    do { status = .loaded(try await model.core.safetyStatus()) } catch { status = .failed(Problem(error)) }
  }

  private func accept() async {
    isSaving = true
    defer { isSaving = false }
    do {
      try await model.core.acceptContentPolicy()
      error = nil
      await load()
    } catch {
      self.error = Problem(error).message
    }
  }
}

enum BuildInfo {
  static var appVersion: String {
    let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
    let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"
    return "\(version) (\(build))"
  }
}

/// Build and environment details (Expo's triple-tap environment dialog).
private struct BuildInfoSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      List {
        LabeledContent("App version", value: BuildInfo.appVersion)
        LabeledContent("Core", value: coreVersion())
        LabeledContent("Bundle", value: Bundle.main.bundleIdentifier ?? "?")
        if let settings = model.settings {
          LabeledContent("API server", value: settings.apiBaseURL)
          LabeledContent(
            "Transport", value: settings.transportSecurity == .requireHttps ? "HTTPS only" : "Cleartext allowed (development)")
          LabeledContent("Push environment", value: settings.apnsEnvironment == .production ? "Production" : "Development")
          LabeledContent("Push project", value: settings.easProjectID ?? "Not set")
        }
        LabeledContent("Content policy", value: contentPolicyVersion())
        #if DEBUG
          LabeledContent("Configuration", value: "Debug")
        #else
          LabeledContent("Configuration", value: "Release")
        #endif
      }
      .textSelection(.enabled)
      .navigationTitle("Build Info")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button(role: .close) { dismiss() } }
      }
    }
    .presentationDetents([.medium, .large])
  }
}

extension AppModel {
  var activeSends: Int {
    outbox.count { if case .sending = $0.status { true } else { false } }
  }
}

#if DEBUG
  #Preview {
    ProfileScreen().previewEnvironment(.signedIn)
  }
#endif
