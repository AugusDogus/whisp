import SwiftUI

/// Brand constants. Everything else comes from the system (materials, Liquid
/// Glass, semantic colors) so the app follows Dynamic Type, dark mode, and the
/// accessibility display settings for free.
enum Theme {
  /// Discord's brand blurple, for the sign-in button only.
  static let discord = Color(red: 88 / 255, green: 101 / 255, blue: 242 / 255)
  /// Ember accent (asset `AccentColor`): unread whisps and primary actions.
  static let ember = Color.accentColor
  /// Video statuses (Expo uses purple for videos, the accent for photos).
  static let video = Color(red: 0.66, green: 0.33, blue: 0.97)

  enum Ink {
    static let deep = Color(red: 0.043, green: 0.043, blue: 0.055)
    static let smoke = Color(red: 0.106, green: 0.114, blue: 0.141)
    static let dusk = Color(red: 0.13, green: 0.10, blue: 0.17)
    static let emberDeep = Color(red: 0.33, green: 0.12, blue: 0.05)
    static let emberGlow = Color(red: 0.62, green: 0.24, blue: 0.10)
  }
}

extension Font {
  /// The lowercase "whisp" wordmark.
  static func wordmark(_ style: Font.TextStyle = .largeTitle) -> Font {
    .system(style, design: .rounded, weight: .bold)
  }
}

/// Spring used for glass morphs; collapses to a fade with Reduce Motion.
extension Animation {
  static func glass(reduceMotion: Bool) -> Animation {
    reduceMotion ? .easeInOut(duration: 0.2) : .bouncy(duration: 0.45, extraBounce: 0.05)
  }
}
