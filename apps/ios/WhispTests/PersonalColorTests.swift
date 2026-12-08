import CoreGraphics
import Foundation
import Synchronization
import Testing
import UIKit
import WhispCore

@testable import Whisp

/// Fixture profile photos (macOS user pictures, 240 px; zebra-mono is zebra
/// in black and white) in the test bundle.
enum AvatarFixtures {
  private final class Token {}

  static func image(_ name: String) throws -> UIImage {
    let url = try #require(Bundle(for: Token.self).url(forResource: name, withExtension: "jpg"), "missing fixture \(name).jpg")
    return try #require(UIImage(contentsOfFile: url.path(percentEncoded: false)))
  }

  static func cgImage(_ name: String) throws -> CGImage {
    try #require(try image(name).cgImage)
  }

  /// The URL a fixture stands in for, as an account's `imageUrl`.
  static func url(_ name: String) -> URL {
    URL(string: "https://preview.whisp.invalid/avatars/\(name).jpg") ?? URL(filePath: "/")
  }
}

@Suite struct PersonalColorTests {
  private func turned(_ hue: SignalHue) throws -> Double {
    guard case .turned(let degrees) = hue else {
      Issue.record("expected a turned hue, got \(hue)")
      throw CancellationError()
    }
    return degrees
  }

  @Test func aDiscordAccentWinsOverTheAvatar() throws {
    let color = PersonalColor(accent: 0x1ABC9C, avatar: AvatarFixtures.url("parrot"))
    #expect(color == .accent(0x1ABC9C))
    // Teal: OKLCH hue 172, nowhere near the parrot's red-orange.
    let hue = try turned(SignalHue.of(rgb: 0x1ABC9C))
    #expect(abs(hue - 172) < 3, "teal at \(hue)")
  }

  @Test func withoutAnAccentTheAvatarsDominantColorIsTheHue() throws {
    #expect(PersonalColor(accent: nil, avatar: AvatarFixtures.url("parrot")) == .avatar(AvatarFixtures.url("parrot")))
    let seed = try #require(AvatarColor.seed(of: try AvatarFixtures.cgImage("parrot")), "the parrot has a color")
    let hue = try turned(PersonalColor.hue(avatarSeed: seed))
    // The scarlet macaw's red-orange, moved clear of error red to orange.
    #expect((20.0...60.0).contains(hue), "parrot at \(hue)")
    #expect(abs(hue - SignalHue.clearOfError(Oklch(rgb: seed).h)) < 0.001)
  }

  /// Discord's red and the system red: orange or raspberry, never the failure color.
  @Test(arguments: [UInt32(0xE74C3C), 0xBA1A1A, 0xFF3B30])
  func aRedSourceMovesClearOfErrorRed(_ red: UInt32) throws {
    let hue = try turned(SignalHue.of(rgb: red))
    #expect(!(12.01...46.99).contains(hue), "\(String(red, radix: 16)) at \(hue)")
  }

  @Test func pinkAndAmberKeepTheirHue() {
    #expect(SignalHue.clearOfError(355) == 355)
    #expect(SignalHue.clearOfError(70) == 70)
    #expect(SignalHue.clearOfError(33) == SignalHue.errorRed.upperBound)
    #expect(SignalHue.clearOfError(20) == SignalHue.errorRed.lowerBound)
  }

  @Test func aGrayAvatarFallsBackToViolet() throws {
    #expect(AvatarColor.seed(of: try AvatarFixtures.cgImage("zebra-mono")) == nil, "a black and white photo has no color")
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let ramp = UIGraphicsImageRenderer(size: CGSize(width: 64, height: 64), format: format).image { context in
      for index in 0..<8 {
        UIColor(white: CGFloat(index) / 7, alpha: 1).setFill()
        context.fill(CGRect(x: index * 8, y: 0, width: 8, height: 64))
      }
    }
    #expect(AvatarColor.seed(of: try #require(ramp.cgImage)) == nil)
    #expect(PersonalColor.hue(avatarSeed: nil) == .violet)
  }

  /// Discord's dark theme gray is a common banner color: a choice, so it
  /// does not fall through to the avatar; it is violet.
  @Test(arguments: [UInt32(0x202225), 0x000000, 0xFFFFFF, 0x99AAB5])
  func aNearBlackOrGrayAccentFallsBackToViolet(_ accent: UInt32) {
    #expect(SignalHue.of(rgb: accent) == .violet)
  }

  @Test func noAccentAndNoPhotoIsViolet() {
    #expect(PersonalColor(accent: nil, avatar: nil) == PersonalColor.none)
  }

  @Test func violetIsTheDesignAsIs() {
    #expect(SignalPalette(.violet) == .violet)
    let same = SignalPalette(.turned(SignalHue.violetHue))
    for (turnedColor, design) in [(same.signal, SignalPalette.violet.signal), (same.signalInk.dark, SignalPalette.violet.signalInk.dark)] {
      for shift in [16, 8, 0] {
        let channel = { (value: UInt32) in Int((value >> UInt32(shift)) & 0xFF) }
        #expect(abs(channel(turnedColor) - channel(design)) <= 2)
      }
    }
  }

  /// An accent at every 10 degrees of hue keeps every stop's floor: marks
  /// 3:1 and white digits 4.5:1, the inks AA, light and dark, with and
  /// without Increase Contrast.
  @Test func everyPersonalHueKeepsTheContrastFloors() {
    let light: [UInt32] = [0xFFFFFF, 0xF2F2F7]
    let dark: [UInt32] = [0x1C1C1E, 0x000000, 0x0B0B0D]
    for degrees in stride(from: 0.0, to: 360, by: 10) {
      let accent = Oklch.turn(0x7E57E1, by: degrees - SignalHue.violetHue)
      let palette = SignalPalette(SignalHue.of(rgb: accent))
      let at = "at \(degrees) (\(palette.hue))"
      for surface in light + dark {
        #expect(ColorMath.contrast(palette.signal, surface) >= 3, "signal mark on \(surface) \(at)")
      }
      #expect(ColorMath.contrast(0xFFFFFF, palette.signal) >= 4.5, "white digits on signal \(at)")
      for tones in [palette.signalSheen] {
        for surface in light { #expect(ColorMath.contrast(tones.light, surface) >= 3, "sheen on \(surface) \(at)") }
        for surface in dark { #expect(ColorMath.contrast(tones.dark, surface) >= 3, "sheen on \(surface) \(at)") }
      }
      for ink in [palette.signalInk] {
        for surface in light {
          #expect(ColorMath.contrast(ink.light, surface) >= 4.5, "ink on \(surface) \(at)")
          #expect(ColorMath.contrast(ink.increasedLight, surface) >= 7, "increased ink on \(surface) \(at)")
        }
        for surface in dark {
          #expect(ColorMath.contrast(ink.dark, surface) >= 4.5, "ink on \(surface) \(at)")
          #expect(ColorMath.contrast(ink.increasedDark, surface) >= 7, "increased ink on \(surface) \(at)")
        }
      }
    }
  }

  @Test func theDerivedColorRoundTrips() {
    let preferences = AppPreferences.ephemeral(onboarded: true)
    let derived = DerivedPersonalColor(userId: "me", key: "avatar:https://x/y.png", hue: .turned(41.5))
    preferences.personalColor = derived
    #expect(preferences.personalColor == derived)
    preferences.personalColor = DerivedPersonalColor(userId: "me", key: "none", hue: .violet)
    #expect(preferences.personalColor?.hue == .violet)
    #expect(DerivedPersonalColor(encoded: "garbage") == nil)
  }
}

/// A core whose only answer is your own saved profile.
private final class ProfileCore: StubCore, @unchecked Sendable {
  private let profile: Mutex<DiscordProfile?>

  init(_ profile: DiscordProfile?) {
    self.profile = Mutex(profile)
  }

  override func discordProfile(userId: String) async throws -> DiscordProfile {
    guard let profile = profile.withLock({ $0 }) else { throw stub("discord_profile") }
    return profile
  }
}

@Suite @MainActor struct PersonalSignalTests {
  let me = Account(id: "me", name: "Augie", imageUrl: AvatarFixtures.url("parrot").absoluteString, discordUsername: "augie")

  static func profile(accent: UInt32?, avatar: URL? = AvatarFixtures.url("parrot")) -> DiscordProfile {
    DiscordProfile(
      name: "Augie", username: "augie", avatarUrl: avatar?.absoluteString,
      cosmetics: DiscordCosmetics(
        bannerUrl: nil, accentColor: accent, avatarDecorationUrl: nil, guildTag: nil, nameplateUrl: nil, badges: [],
        lastSyncedAt: .now),
      needsRefresh: false)
  }

  /// A signal that reads fixture photos by URL and counts the reads.
  final class Photos {
    var loads: [URL] = []
    var available = true
  }

  private func signal(_ preferences: AppPreferences = .ephemeral(onboarded: true), photos: Photos) -> PersonalSignal {
    let signal = PersonalSignal(preferences: preferences)
    signal.loadAvatar = { url in
      photos.loads.append(url)
      guard photos.available, let name = url.deletingPathExtension().lastPathComponent.removingPercentEncoding else { return nil }
      return try? AvatarFixtures.cgImage(name)
    }
    return signal
  }

  @Test func theAccentIsDerivedAtSignInWithoutReadingThePhoto() async throws {
    let photos = Photos()
    let signal = signal(photos: photos)
    await signal.signedIn(me, core: ProfileCore(Self.profile(accent: 0x1ABC9C)))
    guard case .turned(let hue) = signal.hue else { throw CancellationError() }
    #expect(abs(hue - 172) < 3)
    #expect(photos.loads.isEmpty)
  }

  @Test func noAccentDerivesThePhotosColorOnceAndCachesIt() async throws {
    let preferences = AppPreferences.ephemeral(onboarded: true)
    let photos = Photos()
    await signal(preferences, photos: photos).signedIn(me, core: ProfileCore(Self.profile(accent: nil)))
    #expect(photos.loads == [AvatarFixtures.url("parrot")])
    let cached = try #require(preferences.personalColor)
    #expect(cached.key == "avatar:" + AvatarFixtures.url("parrot").absoluteString)

    // The next launch paints the cached color at once and does not read the photo again.
    photos.loads = []
    let relaunch = signal(preferences, photos: photos)
    #expect(relaunch.hue == cached.hue)
    await relaunch.signedIn(me, core: ProfileCore(Self.profile(accent: nil)))
    #expect(relaunch.hue == cached.hue)
    #expect(photos.loads.isEmpty)
  }

  @Test func aChangedProfileDerivesAgain() async throws {
    let signal = signal(photos: Photos())
    await signal.signedIn(me, core: ProfileCore(Self.profile(accent: nil)))
    let fromPhoto = signal.hue
    await signal.offer(userId: "me", profile: Self.profile(accent: 0x1ABC9C))
    #expect(signal.hue == SignalHue.of(rgb: 0x1ABC9C))
    #expect(signal.hue != fromPhoto)
    // Removing the accent goes back to the photo.
    await signal.offer(userId: "me", profile: Self.profile(accent: nil))
    #expect(signal.hue == fromPhoto)
  }

  @Test func aGrayPhotoOrANearBlackAccentIsViolet() async {
    let gray = signal(photos: Photos())
    await gray.signedIn(me, core: ProfileCore(Self.profile(accent: nil, avatar: AvatarFixtures.url("zebra-mono"))))
    #expect(gray.hue == .violet)
    let dark = signal(photos: Photos())
    await dark.signedIn(me, core: ProfileCore(Self.profile(accent: 0x202225)))
    #expect(dark.hue == .violet)
  }

  @Test func aPhotoThatCannotLoadKeepsTheCurrentColorAndIsTriedAgain() async {
    let preferences = AppPreferences.ephemeral(onboarded: true)
    let photos = Photos()
    photos.available = false
    let signal = signal(preferences, photos: photos)
    await signal.signedIn(me, core: ProfileCore(Self.profile(accent: nil)))
    #expect(signal.hue == .violet)
    #expect(preferences.personalColor == nil)
    photos.available = true
    await signal.offer(userId: "me", profile: Self.profile(accent: nil))
    #expect(signal.hue != .violet)
  }

  @Test func anUnreachableProfileKeepsTheCachedColor() async {
    let preferences = AppPreferences.ephemeral(onboarded: true)
    preferences.personalColor = DerivedPersonalColor(userId: "me", key: "accent:1abc9c", hue: .turned(172))
    let signal = signal(preferences, photos: Photos())
    await signal.signedIn(me, core: ProfileCore(nil))
    #expect(signal.hue == .turned(172))
  }

  @Test func signingOutForgetsTheColor() {
    let preferences = AppPreferences.ephemeral(onboarded: true)
    preferences.personalColor = DerivedPersonalColor(userId: "me", key: "accent:1abc9c", hue: .turned(172))
    let signal = signal(preferences, photos: Photos())
    signal.signedOut()
    #expect(signal.hue == .violet)
    #expect(preferences.personalColor == nil)
  }

  @Test func anotherAccountsCachedColorIsNotWorn() async {
    let preferences = AppPreferences.ephemeral(onboarded: true)
    preferences.personalColor = DerivedPersonalColor(userId: "someone-else", key: "accent:1abc9c", hue: .turned(172))
    let signal = signal(preferences, photos: Photos())
    await signal.signedIn(me, core: ProfileCore(nil))
    #expect(signal.hue == .violet)
  }
}
