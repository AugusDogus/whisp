import SwiftUI
import UIKit

/// Brand tokens (docs/native/design.md section 2.1). Everything else comes
/// from the system (materials, Liquid Glass, semantic colors) so the app
/// follows Dynamic Type, dark mode, and the accessibility display settings.
///
/// Dusk: whisp is monochrome (brand neutrals at oklch hue 285.9, near-black
/// and near-white actions) with one violet signal drawn from that hue. Violet
/// means "waiting for you" and nothing else: unread rings, count badges, the
/// New rail. Photos are violet (hue 292), videos a second tone of the same
/// family, orchid (hue 318). Seen and sent are neutral. Only the burn keeps
/// real fire colors (`Fire`), because it is a momentary physical effect.
enum Theme {
  /// Discord's brand blurple, for links that leave for Discord (white 4.61:1).
  /// The sign-in button is whisp's ink: blurple would be a second accent.
  static let discord = Color(hex: 0x5865F2)

  // MARK: Signal (waiting for you)

  /// oklch(0.57 0.20 292). Unread rings, glyph fills, count badges. 4.84:1 on
  /// white, 3.51:1 on #1C1C1E, white digits on it 4.84:1.
  static let signal = Color(hex: 0x7E57E1)
  /// The ring gradient's sheen stop: deeper violet oklch(0.48 0.20 292) on
  /// light surfaces, lilac oklch(0.74 0.13 292) on dark, so every point of the
  /// ring keeps 3:1 against what it sits on.
  static let signalLight = Color(light: 0x6539C2, dark: 0xAD9BF6)
  /// Signal text on surfaces ("New whisp"): oklch(0.48 0.20 292) light
  /// (7.2:1 on white, 6.45:1 on #F2F2F7), oklch(0.78 0.12 292) dark (8.24:1 on
  /// #1C1C1E).
  static let signalInk = Color(
    light: 0x6539C2, dark: 0xB9A9FE, increasedContrastLight: 0x5528A9, increasedContrastDark: 0xD1C9FF)
  /// oklch(0.57 0.19 318), orchid. Video rings, glyphs and badges (white
  /// digits 4.91:1; 3.46:1 on #1C1C1E).
  static let video = Color(hex: 0xA449BE)
  /// The video ring's sheen stop: oklch(0.48 0.18 318) light, oklch(0.74 0.13
  /// 318) dark.
  static let videoLight = Color(light: 0x85309D, dark: 0xCD90E0)
  /// Video count badge fill, white digits (4.91:1).
  static let videoBadge = video
  /// Video text on surfaces ("New video"): 7.22:1 on white, 8.15:1 on #1C1C1E.
  static let videoInk = Color(
    light: 0x85309D, dark: 0xD5A1E5, increasedContrastLight: 0x712087, increasedContrastDark: 0xE5C3EF)

  // MARK: Monochrome

  /// Primary actions: oklch(0.25 0.005 285.9) light, oklch(0.92 0.004 285.9)
  /// dark. Labels on it use `onPrimary` (16:1 light, 13.4:1 dark).
  static let primary = Color(light: 0x212124, dark: 0xE4E4E8)
  static let onPrimary = Color(light: 0xFFFFFF, dark: 0x111114)
  /// The primary action over media (camera, review, send sheet, viewer),
  /// which is dark in both appearances: near-white with a near-black label.
  static let mediaAction = Color(hex: 0xE4E4E8)
  static let onMediaAction = Color(hex: 0x111114)
  /// Settings tile and swipe action fills with white glyphs: brand graphite
  /// that stays visible on a black list in dark (white 9.09:1).
  static let graphite = Color(light: 0x212124, dark: 0x48484D)
  /// Seen glyphs and seen status text: brand neutral grays (5.70:1 on white,
  /// 6.39:1 on #1C1C1E).
  static let ash = Color(
    light: 0x66666C, dark: 0x9E9EA5, increasedContrastLight: 0x4D4D52, increasedContrastDark: 0xBABAC0)

  /// The burn's real fire. Only the burn-away uses these.
  enum Fire {
    static let ember = Color(hex: 0xF96A3E)
    static let flare = Color(hex: 0xFFB38A)
    static let char = Color(hex: 0x2A0E04)
  }

  enum Ink {
    /// oklch(0.15 0.005 285.9): camera, viewer, launch base.
    static let deep = Color(hex: 0x0B0B0D)
    /// oklch(0.20 0.008 285.9).
    static let smoke = Color(hex: 0x16161A)
    /// oklch(0.22 0.02 292): the faint dusk in the dark meshes.
    static let dusk = Color(hex: 0x1B1923)
    /// oklch(0.26 0.04 292) and oklch(0.30 0.05 292): the deepest dusk, only
    /// in the sign-in and onboarding meshes.
    static let duskDeep = Color(hex: 0x242036)
    static let duskGlow = Color(hex: 0x2E2945)
    /// oklch(0.30 0.10 292): violet dusk on the horizon, low in the sign-in
    /// mesh behind the way in.
    static let horizon = Color(hex: 0x30205B)
  }

  /// Mesh stops for the Friends header: light, not color. A brighter wash at
  /// the top of the grouped background, stronger as more whisps wait.
  enum Hearth {
    static let light: [Color] = [Color(hex: 0xF2F2F7), Color(hex: 0xFFFFFF), Color(hex: 0xF8F8FB), Color(hex: 0xFDFDFE)]
    static let dark: [Color] = [Color(hex: 0x000000), Ink.deep, Ink.smoke, Color(hex: 0x1E1E23)]
  }
}

extension Color {
  init(hex: UInt32) {
    self.init(
      .sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
      blue: Double(hex & 0xFF) / 255)
  }

  /// A color that resolves for the appearance and the Increase Contrast setting.
  init(light: UInt32, dark: UInt32, increasedContrastLight: UInt32? = nil, increasedContrastDark: UInt32? = nil) {
    self.init(
      uiColor: UIColor { traits in
        let increased = traits.accessibilityContrast == .high
        let hex: UInt32 =
          switch (traits.userInterfaceStyle == .dark, increased) {
          case (true, true): increasedContrastDark ?? dark
          case (true, false): dark
          case (false, true): increasedContrastLight ?? light
          case (false, false): light
          }
        return UIColor(
          red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
          blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
      })
  }
}

extension Font {
  /// The lowercase "whisp" wordmark.
  static func wordmark(_ style: Font.TextStyle = .largeTitle) -> Font {
    .system(style, design: .rounded, weight: .bold)
  }

  /// whisp's voice for numbers: counts, streaks, timers.
  static func number(_ style: Font.TextStyle = .caption) -> Font {
    .system(style, design: .rounded, weight: .bold).monospacedDigit()
  }
}
