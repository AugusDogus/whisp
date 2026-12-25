import SwiftUI
import Testing
import UIKit
import WhispCore

@testable import Whisp

/// The signal in the signed-in person's own color, for four people: a
/// Discord accent (teal), no accent and a colorful photo (the parrot), no
/// accent and a black and white photo (violet), and a near-black accent
/// (violet: a gray accent does not fall through to the photo). Each color
/// comes from the production path: `PersonalSignal` reading the profile and
/// the fixture photo. References `personal-<user>-<screen>`.
/// Part of `SnapshotTests`, so it never runs beside the other renders while
/// it changes the shared signal.
extension SnapshotTests {
  /// A signed-in person: their Discord accent and their own photo.
  enum Me: String, CaseIterable, Sendable {
    case teal, avatar, gray, dark

    var name: String {
      switch self {
      case .teal: "Mara"
      case .avatar: "Augie"
      case .gray: "Jules"
      case .dark: "Sol"
      }
    }

    var photo: String {
      switch self {
      case .teal: "eagle"
      case .avatar: "parrot"
      case .gray: "zebra-mono"
      case .dark: "guitar"
      }
    }

    var accent: UInt32? {
      switch self {
      case .teal: 0x1ABC9C
      case .dark: 0x202225
      case .avatar, .gray: nil
      }
    }

    /// `dark` and `gray` are both violet, so one stands for both. The profile shows the accent itself.
    static let distinctColors: [Me] = [.teal, .avatar, .gray]

    var account: Account {
      Account(
        id: PreviewData.account.id, name: name, imageUrl: AvatarFixtures.url(photo).absoluteString,
        discordUsername: name.lowercased())
    }

    var profile: DiscordProfile {
      DiscordProfile(
        name: name, username: name.lowercased(), avatarUrl: AvatarFixtures.url(photo).absoluteString,
        cosmetics: DiscordCosmetics(
          bannerUrl: nil, accentColor: accent, avatarDecorationUrl: nil, guildTag: nil, nameplateUrl: nil,
          badges: ["Active Developer", "HypeSquad Balance"], lastSyncedAt: .now),
        needsRefresh: false)
    }
  }

  /// Friends' photos, by user ID.
  private static let friendPhotos = [
    "u-maya": "lotus", "u-theo": "owl", "u-priya": "sunflower", "u-sam": "snowflake", "u-noah": "leaf",
    "u-ava": "earth", "u-omar": "penguin",
  ]

  /// Signed in as `me`, with the sample friends wearing photos, and `me`'s
  /// color derived as the app derives it.
  private func signedIn(_ me: Me) async throws -> AppModel {
    for name in Set(Self.friendPhotos.values).union([me.photo]) {
      AvatarImages.shared.insert(try AvatarFixtures.image(name), for: AvatarFixtures.url(name))
    }
    let friends = PreviewData.friends().map { friend in
      var friend = friend
      friend.imageUrl = Self.friendPhotos[friend.id].map { AvatarFixtures.url($0).absoluteString }
      return friend
    }
    let groups = PreviewData.groups().map { group in
      var group = group
      group.memberAvatars = group.memberAvatars.map { member in
        var member = member
        member.imageUrl = Self.friendPhotos[member.userId].map { AvatarFixtures.url($0).absoluteString }
        return member
      }
      return group
    }
    let core = PreviewCore(friends: friends, groups: groups, profiles: [me.account.id: me.profile])
    let model = AppModel(
      core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil,
      preferences: .ephemeral(onboarded: true),
      settings: BuildSettings(apiBaseURL: "http://localhost:3000", transportSecurity: .allowCleartextForDevelopment))
    model.seedForPreview(
      session: .signedIn(account: me.account), friends: .loaded(friends), inbox: PreviewData.inbox(),
      outbox: PreviewData.outbox(), requests: PreviewData.requests, groups: groups)
    PersonalSignal.shared.signedOut()
    await PersonalSignal.shared.signedIn(me.account, core: core)
    return model
  }

  private func renderPersonal(
    _ me: Me, _ screen: String, style: UIUserInterfaceStyle = .light, tab: AppTab? = nil, target: SendTarget? = nil,
    @ViewBuilder _ content: () -> some View
  ) async throws {
    let model = try await signedIn(me)
    if let tab { model.router.tab = tab }
    model.router.target = target
    defer { PersonalSignal.shared.signedOut() }
    try await render("personal-\(me.rawValue)-\(screen)", style: style, settle: .seconds(3)) {
      content().environment(model).environment(model.router)
    }
  }

  @Test(arguments: Me.distinctColors) func personalFriendsLight(_ me: Me) async throws {
    try await renderPersonal(me, "friends-light", tab: .friends) { MainTabView() }
  }

  @Test(arguments: Me.distinctColors) func personalFriendsDark(_ me: Me) async throws {
    try await renderPersonal(me, "friends-dark", style: .dark, tab: .friends) { MainTabView() }
  }

  @Test(arguments: Me.allCases) func personalProfileLight(_ me: Me) async throws {
    try await renderPersonal(me, "profile-light", tab: .profile) { MainTabView() }
  }

  /// Aimed at Maya: the target ring, the hearth's faces and the Friends badge wear the signal.
  @Test(arguments: Me.distinctColors) func personalCamera(_ me: Me) async throws {
    try await renderPersonal(me, "camera", tab: .camera, target: .friends(["u-maya"])) { MainTabView() }
  }
}
