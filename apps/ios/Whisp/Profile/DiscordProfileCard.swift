import SwiftUI
import WhispCore

/// Loads a saved Discord profile and refreshes it once per visit when stale
/// (Expo `useDiscordProfile`).
@Observable @MainActor
final class DiscordProfileModel {
  let userId: String
  private(set) var profile: Loadable<DiscordProfile> = .loading
  @ObservationIgnored private let core: any WhispCoreProtocol
  @ObservationIgnored private var request = 0
  /// Every profile loaded or refreshed, so your own color follows a new accent or avatar.
  @ObservationIgnored private let onProfile: @MainActor (DiscordProfile) async -> Void

  init(userId: String, core: any WhispCoreProtocol, onProfile: @escaping @MainActor (DiscordProfile) async -> Void = { _ in }) {
    self.userId = userId
    self.core = core
    self.onProfile = onProfile
  }

  func seedIfNeeded(_ saved: DiscordProfile) {
    if profile.value == nil { profile = .loaded(saved) }
  }

  func load() async {
    // Sign-in or a previous visit may already have the server's profile.
    // Discord cosmetics expire after a day. A failed refresh retries on the next visit.
    let cached = profile.value
    if let cached, !cached.needsRefresh, let synced = cached.cosmetics?.lastSyncedAt,
      AppClock.now.timeIntervalSince(synced) < 24 * 60 * 60 { return }

    request += 1
    let current = request
    do {
      if cached == nil {
        let saved = try await core.discordProfile(userId: userId)
        guard current == request else { return }
        profile = .loaded(saved)
        await onProfile(saved)
        guard saved.needsRefresh, current == request else { return }
      }
      let fresh = try await core.refreshDiscordProfile(userId: userId, mode: .ifStale)
      guard current == request else { return }
      profile = .loaded(fresh)
      await onProfile(fresh)
    } catch {
      if current == request, profile.value == nil { profile = .failed(Problem(error)) }
    }
  }

  /// Fetches from Discord now, whatever the saved profile's age (pull to
  /// refresh). The saved profile stays on screen when it fails.
  func refresh() async throws(Problem) {
    do {
      let fresh = try await core.refreshDiscordProfile(userId: userId, mode: .force)
      // A saved profile request still in flight must not undo a successful pull.
      request += 1
      profile = .loaded(fresh)
      await onProfile(fresh)
    } catch {
      throw Problem(error, during: "refresh Discord profile")
    }
  }
}

/// Discord-style profile card: banner or accent color, avatar with its
/// decoration, name and nameplate, server tag, and badges. Collapses to an
/// avatar-and-name row when there is no banner or accent.
struct DiscordProfileCard: View {
  let person: Person
  let model: DiscordProfileModel
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  private var profile: DiscordProfile? { model.profile.value }
  private var cosmetics: DiscordCosmetics? { profile?.cosmetics }
  private var name: String { profile?.name ?? person.name }
  private var avatarURL: URL? { profile?.avatarUrl.flatMap(URL.init(string:)) ?? person.imageURL }
  private var compact: Bool { cosmetics?.bannerUrl == nil && cosmetics?.accentColor == nil }

  var body: some View {
    VStack(alignment: .leading, spacing: 0) {
      if !compact { banner }
      VStack(alignment: .leading, spacing: 12) {
        if compact {
          HStack(spacing: 16) {
            avatar(size: 64)
            nameBlock
          }
        } else {
          avatar(size: 88)
            .padding(4)
            .background(Color(.secondarySystemGroupedBackground), in: .circle)
            .padding(.top, -48)
          nameBlock
        }
        if let tag = cosmetics?.guildTag { guildTag(tag) }
        if let badges = cosmetics?.badges, !badges.isEmpty { badgeRow(badges) }
      }
      .padding(16)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .background(Color(.secondarySystemGroupedBackground))
    .clipShape(.rect(cornerRadius: 26))
    .redacted(reason: model.profile == .loading && profile == nil ? .placeholder : [])
    .accessibilityElement(children: .contain)
  }

  private var banner: some View {
    Rectangle()
      .fill(cosmetics?.accentColor.map(Color.init(rgb:)) ?? Color(.tertiarySystemFill))
      .overlay {
        if let url = cosmetics?.bannerUrl.flatMap(URL.init(string:)) {
          CachedImage(url: url) { image in image.resizable().scaledToFill() } placeholder: { Color.clear }
        }
      }
      .aspectRatio(20 / 7, contentMode: .fit)
      .clipped()
      .accessibilityLabel("\(name)'s Discord banner")
  }

  private func avatar(size: CGFloat) -> some View {
    Avatar(name: name, imageURL: avatarURL, size: size)
      .overlay {
        if let url = cosmetics?.avatarDecorationUrl.flatMap(URL.init(string:)) {
          CachedImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
            .frame(width: size * 1.27, height: size * 1.27)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
      }
  }

  private var nameBlock: some View {
    HStack(spacing: 12) {
      VStack(alignment: .leading, spacing: 2) {
        Text(name).font(compact ? .title3.weight(.bold) : .title2.weight(.bold))
        if let username = profile?.username {
          Text("@\(username)").font(.subheadline).foregroundStyle(.secondary)
        }
      }
      .accessibilityElement(children: .combine)
      Spacer(minLength: 0)
      if let url = cosmetics?.nameplateUrl.flatMap(URL.init(string:)) {
        CachedImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
          .frame(maxWidth: 140, maxHeight: 28)
          .accessibilityLabel("Discord nameplate")
      }
    }
  }

  private func guildTag(_ tag: GuildTag) -> some View {
    HStack(spacing: 6) {
      if let url = tag.badgeUrl.flatMap(URL.init(string:)) {
        CachedImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
          .frame(width: 18, height: 18)
      }
      Text(tag.tag).font(.subheadline.weight(.semibold))
    }
    .padding(.horizontal, 10)
    .padding(.vertical, 5)
    .background(.fill.tertiary, in: .rect(cornerRadius: 8))
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("Discord server tag: \(tag.tag)")
  }

  private func badgeRow(_ badges: [String]) -> some View {
    HStack(spacing: 6) {
      ForEach(badges, id: \.self) { badge in
        if let asset = DiscordBadge.asset(for: badge) {
          Image(asset)
            .resizable()
            .scaledToFit()
            .frame(width: 24, height: 24)
            .accessibilityLabel(badge)
        } else {
          Text(badge)
            .font(.caption.weight(.medium))
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(.fill.tertiary, in: .rect(cornerRadius: 8))
        }
      }
    }
  }
}

/// Bundled Discord badge artwork (copied from the Expo app's assets).
enum DiscordBadge {
  static func asset(for label: String) -> String? {
    switch label {
    case "Discord Staff": "BadgeDiscordStaff"
    case "Partnered Server Owner": "BadgeDiscordPartner"
    case "HypeSquad Events": "BadgeHypeSquadEvents"
    case "Bug Hunter Level 1": "BadgeBugHunterLevel1"
    case "HypeSquad Bravery": "BadgeHypeSquadBravery"
    case "HypeSquad Brilliance": "BadgeHypeSquadBrilliance"
    case "HypeSquad Balance": "BadgeHypeSquadBalance"
    case "Early Nitro Supporter": "BadgeEarlyNitroSupporter"
    case "Bug Hunter Level 2": "BadgeBugHunterLevel2"
    case "Early Verified Bot Developer": "BadgeEarlyVerifiedBotDeveloper"
    case "Moderator Programs Alumni": "BadgeModeratorProgramsAlumni"
    case "Active Developer": "BadgeActiveDeveloper"
    default: nil
    }
  }
}

extension Color {
  /// From `0xRRGGBB`.
  init(rgb: UInt32) {
    self.init(
      red: Double((rgb >> 16) & 0xFF) / 255, green: Double((rgb >> 8) & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255)
  }
}

/// A friend's profile with actions (Expo `FriendActionsSheet`).
struct FriendProfileSheet: View {
  let person: Person
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.dismiss) private var dismiss
  @State private var profile: DiscordProfileModel?
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?
  @State private var confirmingRemove = false
  @State private var problem: Problem?
  @State private var encryption: ConversationEncryption?

  private var friend: Friend? { model.friends.value?.first { $0.id == person.id } }
  private var unread: Int { model.inbox.count { $0.senderId == person.id && $0.groupId == nil } }

  private var ring: RingState {
    guard let friend else { return .none }
    return RingState(FriendStatus(friend), unreadCount: unread)
  }

  /// The streak and where things stand, under the name.
  @ViewBuilder
  private var summary: some View {
    if let friend {
      let status = FriendStatus(friend)
      VStack(spacing: 6) {
        if friend.streak > 0 { StreakBadge(friend: friend).font(.subheadline) }
        HStack(spacing: 6) {
          StatusGlyph(status: status)
          status.line
        }
        .font(.subheadline)
      }
      .accessibilityElement(children: .combine)
    }
  }

  /// Send (or open what's waiting) first, Discord beside it.
  private var actions: some View {
    HStack(spacing: 10) {
      if unread > 0 {
        Button {
          dismiss()
          model.openWhisps(from: person.id)
        } label: {
          Label(unread == 1 ? "Open 1 whisp" : "Open \(unread) whisps", systemImage: "eye.fill")
            .font(.headline)
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.glassProminent)
        .tint(Theme.primary)
        .foregroundStyle(Theme.onPrimary)
      } else {
        Button {
          router.compose(to: .friends([person.id]))
        } label: {
          Label("Send whisp", systemImage: "camera.fill")
            .font(.headline)
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.glassProminent)
        .tint(Theme.primary)
        .foregroundStyle(Theme.onPrimary)
      }
      if let discordId = friend?.discordId, let url = Links.discordProfile(discordId) {
        Link(destination: url) {
          Image("DiscordMark")
            .resizable()
            .scaledToFit()
            .frame(width: 22, height: 22)
            .foregroundStyle(Theme.discord)
        }
        .buttonStyle(.glass)
        .buttonBorderShape(.circle)
        .accessibilityLabel("Open in Discord")
      }
    }
    .controlSize(.large)
    .frame(maxWidth: 420)
  }

  var body: some View {
    NavigationStack {
      List {
        Section {
          ProfileHero(person: person, model: profile, ring: ring) {
            summary
            actions.padding(.top, 6)
          }
          .padding(.bottom, 4)
        }
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)

        EncryptionSection(encryption: encryption) { id in
          id == model.account?.id ? "you" : id == person.id ? person.name : model.knownName(for: id)
        }
        Section {
          Button("Remove Friend", systemImage: "person.badge.minus", role: .destructive) { confirmingRemove = true }
          Button("Report", systemImage: "flag") { reporting = SafetySubject(id: person.id, name: person.name) }
            .foregroundStyle(.primary)
          Button("Block", systemImage: "hand.raised", role: .destructive) {
            blocking = SafetySubject(id: person.id, name: person.name)
          }
        }
      }
      .listStyle(.insetGrouped)
      .navigationTitle(person.name)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar(removing: .title)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button(role: .close) { dismiss() } }
      }
    }
    .presentationDetents([.medium, .large])
    .task {
      let profile = DiscordProfileModel(userId: person.id, core: model.core)
      self.profile = profile
      async let encryption = model.encryption(of: .direct(userId: person.id))
      await profile.load()
      self.encryption = await encryption
    }
    .confirmationDialog("Remove \(person.name)?", isPresented: $confirmingRemove, titleVisibility: .visible) {
      Button("Remove Friend", role: .destructive) {
        Task {
          do {
            try await model.removeFriend(person.id)
            dismiss()
          } catch {
            problem = Problem(error)
          }
        }
      }
    } message: {
      Text("You'll stop seeing each other's whisps and your streak ends. You can add them again later.")
    }
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in dismiss() }
    .problemAlert($problem)
  }
}
