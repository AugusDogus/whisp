import SwiftUI
import WhispCore

/// How far the profile list has scrolled from its resting top (negative when
/// pulled down), and where its content starts under the bar.
@Observable @MainActor private final class ProfileScroll {
  var offset: CGFloat = 0
  var contentTop: CGFloat = 0
}

/// The banner runs from the top edge and stretches when pulled.
private struct ScrollingBanner<Banner: View>: View {
  let scroll: ProfileScroll
  @ViewBuilder let banner: Banner

  var body: some View {
    let height = scroll.contentTop + ProfileHero<EmptyView>.behindHeight
    banner
      .frame(height: height + max(0, -scroll.offset))
      .offset(y: min(0, -scroll.offset))
      .frame(maxHeight: .infinity, alignment: .top)
      .ignoresSafeArea()
  }
}

/// "Profile" arrives in the bar once the banner scrolls away.
private struct ScrolledTitle: View {
  let scroll: ProfileScroll

  var body: some View {
    let shown = scroll.offset > ProfileHero<EmptyView>.behindHeight + 60
    Text("Profile")
      .font(.headline)
      .opacity(shown ? 1 : 0)
      .animation(.smooth(duration: 0.2), value: shown)
      .accessibilityAddTraits(.isHeader)
  }
}

/// Your Discord profile card, sending queue, settings, support, and build
/// info (Expo `profile.tsx`).
struct ProfileScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  private var profile: DiscordProfileModel? { model.ownProfile }
  @State private var confirmingSignOut = false
  @State private var isSigningOut = false
  /// Loaded here: a section with no rows yet never runs its own tasks.
  @State private var safety: Loadable<SafetyStatus> = .loading
  @State private var notificationSettings: NotificationSettingsModel?
  @State private var showingEnvironment = false
  @State private var problem: Problem?

  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @State private var width: CGFloat = 0
  /// How far the list has scrolled. Only the banner and the title read it, so
  /// scrolling redraws those two, never the list.
  @State private var scroll = ProfileScroll()

  private struct ScrollPosition: Equatable {
    var offset: CGFloat = 0
    var contentTop: CGFloat = 0
  }

  private static let cachedCoreVersion = coreVersion()

  var body: some View {
    @Bindable var router = router
    NavigationStack(path: $router.profilePath) {
      ScrollViewReader { proxy in
        settingsList
          .task(id: router.highlightAutoSave) {
            guard router.highlightAutoSave else { return }
            defer {
              highlighted = false
              router.highlightAutoSave = false
            }
            proxy.scrollTo(Self.autoSaveID, anchor: .center)
            do {
              try await Task.sleep(for: .milliseconds(250))
              autoSaveFocused = true
              if reduceMotion {
                highlighted = true
                try await Task.sleep(for: .seconds(2))
              } else {
                for _ in 0..<2 {
                  withAnimation(.easeOut(duration: 0.18)) { highlighted = true }
                  try await Task.sleep(for: .milliseconds(400))
                  withAnimation(.easeInOut(duration: 0.32)) { highlighted = false }
                  try await Task.sleep(for: .milliseconds(420))
                }
              }
            } catch { return }
          }
      }
      .modifier(TabSwipe(.profile))
      .listStyle(.insetGrouped)
      .contentMargins(.horizontal, FriendsScreen.sideMargin(width), for: .scrollContent)
      .onGeometryChange(for: CGFloat.self, of: \.size.width) { width = $0 }
      .onScrollGeometryChange(for: ScrollPosition.self) { geometry in
        ScrollPosition(offset: geometry.contentOffset.y + geometry.contentInsets.top, contentTop: geometry.contentInsets.top)
      } action: { _, position in
        // Observation notifies on every assignment, so set only what changed.
        if scroll.offset != position.offset { scroll.offset = position.offset }
        if scroll.contentTop != position.contentTop { scroll.contentTop = position.contentTop }
      }
      // The banner runs from the top edge, under a bar with no background,
      // and stretches when pulled; the title arrives once it scrolls away.
      .scrollContentBackground(.hidden)
      .background(alignment: .top) {
        if let account = model.account {
          ScrollingBanner(scroll: scroll) {
            ProfileBanner(
              person: person(account), cosmetics: profile?.profile.value?.cosmetics,
              ownColor: PersonalSignal.shared.hue == .violet ? nil : PersonalSignal.shared.palette.signal)
          }
        }
      }
      .background(Color(.systemGroupedBackground))
      .toolbarBackgroundVisibility(.hidden, for: .navigationBar)
      .navigationTitle("Profile")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar(removing: .title)
      .toolbar {
        ToolbarItem(placement: .principal) {
          ScrolledTitle(scroll: scroll)
        }
      }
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
      .refreshable {
        do { try await profile?.refresh() } catch {
          let cause = Problem(error)
          problem = Problem(kind: cause.kind, title: "Couldn't refresh from Discord", message: cause.message)
        }
      }
    }
    .task(id: model.account?.id) {
      guard model.account != nil else { return }
      do { safety = .loaded(try await model.core.safetyStatus()) } catch { safety = .failed(Problem(error)) }
    }
    .task(id: model.account?.id) {
      guard let account = model.account else { return }
      await model.profileForAccount(account).load()
    }
    .task(id: model.account?.id) {
      guard model.account != nil else {
        notificationSettings = nil
        return
      }
      let settings = NotificationSettingsModel(core: model.core)
      notificationSettings = settings
      await settings.load()
    }
    .confirmationDialog("Sign out of whisp?", isPresented: $confirmingSignOut, titleVisibility: .visible) {
      Button("Sign Out", role: .destructive) {
        Task {
          isSigningOut = true
          defer { isSigningOut = false }
          do { try await model.signOut() } catch { problem = Problem(error) }
        }
      }
    } message: {
      Text("whisps still sending stay on this \(DeviceNoun.current) and finish when you sign back in.")
    }
    .sheet(isPresented: $showingEnvironment) { BuildInfoSheet() }
    .problemAlert($problem)
  }

  private static let autoSaveID = "autoSaveSent"
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @State private var highlighted = false
  @AccessibilityFocusState private var autoSaveFocused: Bool

  private var autoSaveToggle: some View {
    @Bindable var model = model
    return Toggle(isOn: $model.autoSaveSent) {
      Label {
        VStack(alignment: .leading, spacing: 2) {
          Text("Auto-save sent whisps")
          Text("Save photos and videos you send to Photos on this \(DeviceNoun.current).")
            .font(.subheadline)
            .foregroundStyle(.secondary)
        }
      } icon: {
        SettingsTile(systemImage: "photo.on.rectangle", color: Theme.graphite)
      }
    }
    .accessibilityFocused($autoSaveFocused)
    .listRowBackground(Color(.secondarySystemGroupedBackground).overlay(Theme.signal.opacity(highlighted ? 0.24 : 0)))
    .id(Self.autoSaveID)
  }

  private var allowReplaysToggle: some View {
    let enabled = notificationSettings?.preferences.value?.allowReplays ?? true
    return Toggle(
      isOn: Binding(
        get: { enabled },
        set: { value in
          Task { await notificationSettings?.set(\.allowReplays, to: value) }
        }
      )
    ) {
      Label {
        VStack(alignment: .leading, spacing: 2) {
          Text("Allow replays")
          Text("Let friends replay your whisps once within 2 minutes of opening.")
            .font(.subheadline)
            .foregroundStyle(.secondary)
        }
      } icon: {
        SettingsTile(systemImage: "arrow.counterclockwise", color: Theme.graphite)
      }
    }
    .disabled(notificationSettings?.isSaving == true || notificationSettings?.preferences.value == nil)
  }

  private var settingsList: some View {
    List {
      if let account = model.account {
        Section {
          ProfileHero(person: person(account), model: profile, bannerBehind: true) {
            stats.padding(.top, 10)
          }
          .padding(.bottom, 4)
        }
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)
        .listSectionMargins(.top, 0)
      }

      TermsAcceptanceSection(status: $safety)

      if !model.outbox.isEmpty {
        Section {
          NavigationLink(value: ProfileRoute.outbox) {
            // The summary sits under the title, neutral as on Android.
            Label {
              VStack(alignment: .leading, spacing: 2) {
                Text("Sending")
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                  if outbox.sending > 0 { SpinnerRing(size: 12, lineWidth: 2) }
                  Text(outbox.text)
                    .foregroundStyle(.secondary)
                    .contentTransition(.numericText())
                }
                .font(.subheadline)
              }
            } icon: {
              SettingsTile(systemImage: "paperplane.fill", color: Theme.graphite)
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
          TileLabel("Blocked Accounts", systemImage: "person.crop.circle.badge.xmark", color: .red)
        }
        NavigationLink(value: ProfileRoute.devices) {
          TileLabel("Devices", systemImage: "iphone.gen3", color: .blue)
        }
        NavigationLink(value: ProfileRoute.encryption) {
          TileLabel("Encryption Recovery", systemImage: "key.fill", color: .green)
        }
      }

      Section("App") {
        autoSaveToggle
        allowReplaysToggle
        NavigationLink(value: ProfileRoute.notifications) {
          TileLabel("Notifications", systemImage: "bell.badge.fill", color: Theme.graphite)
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
        Button(role: .destructive) {
          confirmingSignOut = true
        } label: {
          Group {
            if isSigningOut { ProgressView().accessibilityLabel("Signing out") }
            else { Text("Sign Out") }
          }
          .frame(maxWidth: .infinity)
        }
        .disabled(isSigningOut)
      }

      Section {
        Button {
          showingEnvironment = true
        } label: {
          LabeledContent("Version", value: BuildInfo.appVersion)
        }
        .foregroundStyle(.primary)
        .accessibilityHint("Shows build details")
        LabeledContent("Core", value: Self.cachedCoreVersion)
      } header: {
        Text("About")
      } footer: {
        Label(
          "Photos and videos are end-to-end encrypted with MLS. Only your friends' devices can open them.",
          systemImage: "lock.fill")
      }
    }
  }

  private var outbox: OutboxSummary { OutboxSummary(model.outbox) }

  private func person(_ account: Account) -> Person {
    Person(id: account.id, name: account.name, imageURL: account.imageUrl.flatMap(URL.init(string:)))
  }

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
      // No streak yet is nothing to show off: the tile waits for one.
      if topStreak > 0 {
        StatTile(value: "\(topStreak)", label: "Top streak", systemImage: "flame.fill", tint: Theme.primary)
      }
    }
    .fixedSize(horizontal: false, vertical: true)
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
  @Binding var status: Loadable<SafetyStatus>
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
            Button {
              Task { await accept() }
            } label: {
              if isSaving { ProgressView().accessibilityLabel("Saving") }
              else { Text("Accept Terms") }
            }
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
      self.error = Problem(error, during: "accept content policy").message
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

#if DEBUG
  #Preview {
    ProfileScreen().previewEnvironment(.signedIn)
  }
#endif
