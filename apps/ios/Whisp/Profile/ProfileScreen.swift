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

  var body: some View {
    @Bindable var router = router
    NavigationStack(path: $router.profilePath) {
      List {
        if let account = model.account, let profile {
          Section {
            DiscordProfileCard(
              person: Person(id: account.id, name: account.name, imageURL: account.imageUrl.flatMap(URL.init(string:))),
              model: profile)
          }
          .listRowInsets(EdgeInsets())
          .listRowBackground(Color.clear)
        }

        TermsAcceptanceSection()

        if !model.outbox.isEmpty {
          Section {
            NavigationLink(value: ProfileRoute.outbox) {
              Label {
                LabeledContent("Sending", value: outboxSummary)
              } icon: {
                Image(systemName: "paperplane")
              }
            }
          }
        }

        Section("Account") {
          NavigationLink(value: ProfileRoute.account) { Label("Account", systemImage: "person.crop.circle") }
          NavigationLink(value: ProfileRoute.blocked) { Label("Blocked Accounts", systemImage: "hand.raised") }
          NavigationLink(value: ProfileRoute.devices) { Label("Devices", systemImage: "iphone") }
          NavigationLink(value: ProfileRoute.encryption) { Label("Encryption Recovery", systemImage: "key") }
        }

        Section("App") {
          NavigationLink(value: ProfileRoute.notifications) { Label("Notifications", systemImage: "bell") }
        }

        Section("Support") {
          if let url = Links.discord { ExternalLink("Join our Discord", systemImage: "bubble.left.and.bubble.right", url: url) }
          if let url = Links.terms { ExternalLink("Terms of Service", systemImage: "doc.text", url: url) }
          if let url = Links.privacy { ExternalLink("Privacy Policy", systemImage: "hand.raised.square", url: url) }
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
          Text("Photos and videos are end-to-end encrypted with MLS. Only your friends' devices can open them.")
        }
      }
      .listStyle(.insetGrouped)
      .navigationTitle("Profile")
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

  private var outboxSummary: String {
    let active = model.activeSends
    if active > 0 { return active == 1 ? "1 whisp" : "\(active) whisps" }
    return model.outbox.count == 1 ? "1 item" : "\(model.outbox.count) items"
  }
}

private struct ExternalLink: View {
  let title: String
  let systemImage: String
  let url: URL

  init(_ title: String, systemImage: String, url: URL) {
    self.title = title
    self.systemImage = systemImage
    self.url = url
  }

  var body: some View {
    Link(destination: url) {
      HStack {
        Label(title, systemImage: systemImage)
        Spacer()
        Image(systemName: "arrow.up.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
      }
    }
    .foregroundStyle(.primary)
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
