import SwiftUI
import UIKit

/// Brand tokens (docs/native/design.md section 2.1). Everything else comes
/// from the system (materials, Liquid Glass, semantic colors) so the app
/// follows Dynamic Type, dark mode, and the accessibility display settings.
///
/// Grammar: ember (or violet for video) means unseen and waiting; ash means
/// seen and gone. Nothing else in the UI glows. Never put white text on
/// `ember` (2.93:1): digits on ember use `onEmber`, white labels sit on
/// `emberCTA`.
enum Theme {
  /// Discord's brand blurple, for the sign-in button only (white 4.61:1).
  static let discord = Color(hex: 0x5865F2)
  /// Ember fill: rings, glows, unread fills, count badges. (`AccentColor` is
  /// `emberCTA`, so default prominent buttons keep white labels legible.)
  static let ember = Color(hex: 0xF96A3E)
  /// Digits and glyphs on ember fills (6.16:1).
  static let onEmber = Color(hex: 0x2A0E04)
  /// Ember text on surfaces ("New whisp").
  static let emberInk = Color(
    light: 0xB83C12, dark: 0xFF8F66, increasedContrastLight: 0x9A3412, increasedContrastDark: 0xFFB59F)
  /// Tint of filled CTAs with white bold labels (white 4.29:1, 17pt bold+ only).
  static let emberCTA = Color(hex: 0xD9481F)
  /// Ring gradient stop, burn edge, fuse spark.
  static let flare = Color(hex: 0xFFB38A)
  /// Video rings and halos.
  static let video = Color(hex: 0xA855F7)
  static let videoLight = Color(hex: 0xD8B4FE)
  /// Video count badge fill with white digits (5.7:1).
  static let videoBadge = Color(hex: 0x7C3AED)
  /// Video text on surfaces ("New video").
  static let videoInk = Color(light: 0x7C3AED, dark: 0xC4A5FF)
  /// Seen glyphs and seen status text.
  static let ash = Color(
    light: 0x6B6560, dark: 0x9C958F, increasedContrastLight: 0x4F4A46, increasedContrastDark: 0xB8B1AA)

  enum Ink {
    static let deep = Color(hex: 0x0B0B0E)
    static let smoke = Color(hex: 0x1B1D24)
    static let dusk = Color(hex: 0x211A2B)
    static let emberDeep = Color(hex: 0x541F0D)
    static let emberGlow = Color(hex: 0x9E3D1A)
  }

  /// Mesh stops for the Friends header glow.
  enum Hearth {
    static let light: [Color] = [Color(hex: 0xFFF4EE), Color(hex: 0xFFDCCB), Color(hex: 0xFBE3EE), Color(hex: 0xFFF8F4)]
    static let dark: [Color] = [Ink.deep, Ink.dusk, Ink.emberDeep, Ink.emberGlow]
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
