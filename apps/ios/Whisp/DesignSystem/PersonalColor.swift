import CoreGraphics
import Foundation
import Observation
import SwiftUI
import UIKit
import WhispCore
import os

/// Where the signed-in person's own color comes from (spec 2.1). Everyone
/// sees one signal color, and it is yours:
///
/// 1. your Discord accent (the banner color you chose), if set;
/// 2. otherwise the dominant color of your own avatar, as Discord derives a
///    default banner color from it;
/// 3. otherwise whisp violet.
///
/// A color too gray to read as a hue (near black, near white, a black and
/// white photo) is violet too. A gray accent is a choice, so it does not fall
/// through to the avatar: it is violet. `SignalHue.of` turns the color into
/// the hue the violet family is tone-mapped to.
enum PersonalColor: Hashable, Sendable {
  /// The Discord accent color, `0xRRGGBB`.
  case accent(UInt32)
  /// No accent: the dominant color of the avatar at this URL, once it is read.
  case avatar(URL)
  /// Neither an accent nor a photo.
  case none

  init(accent: UInt32?, avatar: URL?) {
    if let accent {
      self = .accent(accent & 0xFFFFFF)
    } else if let avatar {
      self = .avatar(avatar)
    } else {
      self = .none
    }
  }

  init(_ profile: DiscordProfile, fallbackAvatar: URL? = nil) {
    self.init(
      accent: profile.cosmetics?.accentColor, avatar: profile.avatarUrl.flatMap(URL.init(string:)) ?? fallbackAvatar)
  }

  /// What a derived hue was computed from: a new key means the profile
  /// changed and the hue is derived again.
  var key: String {
    switch self {
    case .accent(let rgb): "accent:" + String(format: "%06x", rgb)
    case .avatar(let url): "avatar:" + url.absoluteString
    case .none: "none"
    }
  }

  /// The hue for a photo's dominant color (`AvatarColor.seed`); none (no
  /// color of its own) is violet.
  static func hue(avatarSeed seed: UInt32?) -> SignalHue {
    seed.map(SignalHue.of(rgb:)) ?? .violet
  }
}

/// A personal color as derived: whose, from what (`PersonalColor.key`), and
/// the hue it gave. Stored so a launch paints it before the profile loads.
struct DerivedPersonalColor: Equatable, Sendable {
  let userId: String
  let key: String
  let hue: SignalHue

  private static let separator = "\n"
  private static let violet = "violet"

  var encoded: String {
    let hue =
      switch hue {
      case .violet: Self.violet
      case .turned(let degrees): String(degrees)
      }
    return [userId, key, hue].joined(separator: Self.separator)
  }

  init(userId: String, key: String, hue: SignalHue) {
    self.userId = userId
    self.key = key
    self.hue = hue
  }

  /// Nil for anything this version did not write; the color is then derived again.
  init?(encoded: String) {
    let parts = encoded.components(separatedBy: Self.separator)
    guard parts.count == 3 else { return nil }
    if parts[2] == Self.violet {
      hue = .violet
    } else if let degrees = Double(parts[2]) {
      hue = .turned(degrees)
    } else {
      return nil
    }
    userId = parts[0]
    key = parts[1]
  }
}

/// The accent every screen reads (`Accent.current`, `Theme.signal` and its family), for
/// the signed-in person's own color. Derived from their profile once and
/// kept in `AppPreferences`, so a launch paints it at once; derived again
/// only when the accent or avatar it came from changes (the profile is read
/// at sign-in and on every session update, and Profile offers each load).
/// Violet while signed out, and until the first derivation finishes.
@Observable @MainActor
final class PersonalSignal {
  static let shared = PersonalSignal(preferences: .standard)

  private(set) var palette: SignalPalette
  /// SwiftUI colors of `palette`, built once per hue: `Accent.current`.
  private(set) var accent: Accent

  @ObservationIgnored private let preferences: AppPreferences
  /// Reads a profile photo; nil when it cannot be loaded right now.
  @ObservationIgnored var loadAvatar: @MainActor (URL) async -> CGImage? = { url in
    await AvatarImages.shared.image(for: url)?.cgImage
  }
  @ObservationIgnored private var userId: String?
  /// The account the profile was last read for; the same account again reads nothing.
  @ObservationIgnored private var account: Account?

  init(preferences: AppPreferences) {
    self.preferences = preferences
    // Before the session is restored: the last account's color, usually the same account.
    let palette = SignalPalette(preferences.personalColor?.hue ?? .violet)
    self.palette = palette
    accent = Accent(palette)
  }

  var hue: SignalHue { palette.hue }

  /// Signed in, or the account changed (a new avatar republishes it): wear
  /// the cached color, then read the profile and derive again if needed.
  @discardableResult
  func signedIn(_ account: Account, core: any WhispCoreProtocol) async -> DiscordProfile? {
    guard account != self.account else { return nil }
    self.account = account
    userId = account.id
    wear(preferences.personalColor.flatMap { $0.userId == account.id ? $0.hue : nil } ?? .violet)
    do {
      let profile = try await core.discordProfile(userId: account.id)
      guard self.account == account else { return nil }
      let images = [account.imageUrl, profile.avatarUrl, profile.cosmetics?.bannerUrl, profile.cosmetics?.avatarDecorationUrl]
      AvatarImages.shared.prefetch(images.compactMap { $0.flatMap(URL.init(string:)) })
      await derive(
        userId: account.id, from: PersonalColor(profile, fallbackAvatar: account.imageUrl.flatMap(URL.init(string:))))
      return profile
    } catch {
      // The accent only comes with the saved profile. Unreachable: keep the
      // cached color (or violet); the next session update or Profile visit
      // tries again.
      if self.account == account { self.account = nil }
      Logger.app.notice(
        "Loading your profile for your signal color failed: \(error.localizedDescription, privacy: .private)")
      return nil
    }
  }

  func signedOut() {
    account = nil
    userId = nil
    preferences.personalColor = nil
    wear(.violet)
  }

  /// A profile Profile loaded or refreshed: derive again if its accent or
  /// avatar changed.
  func offer(userId: String, profile: DiscordProfile) async {
    await derive(userId: userId, from: PersonalColor(profile))
  }

  /// Derives `source` for `userId`, unless that is what the cached color
  /// came from. A photo that cannot be read keeps the current color.
  func derive(userId: String, from source: PersonalColor) async {
    let hue: SignalHue
    if let known = preferences.personalColor, known.userId == userId, known.key == source.key {
      hue = known.hue
    } else {
      switch source {
      case .accent(let rgb): hue = SignalHue.of(rgb: rgb)
      case .avatar(let url):
        guard let photo = await loadAvatar(url) else { return }
        let seed = await Task.detached(priority: .userInitiated) { AvatarColor.seed(of: photo) }.value
        hue = PersonalColor.hue(avatarSeed: seed)
      case .none: hue = .violet
      }
    }
    // Signed out or another account since: this color is no one's now.
    guard self.userId == userId else { return }
    preferences.personalColor = DerivedPersonalColor(userId: userId, key: source.key, hue: hue)
    wear(hue)
  }

  private func wear(_ hue: SignalHue) {
    guard hue != palette.hue else { return }
    palette = SignalPalette(hue)
    accent = Accent(palette)
  }
}

