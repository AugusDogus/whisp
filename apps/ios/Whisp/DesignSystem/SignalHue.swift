import Foundation
import SwiftUI

/// The hue whisp's one signal ("waiting for you") takes (spec 2.1).
///
/// whisp's signal family is designed in violet: the signal, its sheen stops
/// and the "New whisp" inks at each contrast step. It wears the signed-in person's own color (`PersonalColor`): every color
/// of the family is turned so violet lands on that hue, at the same relative
/// luminance. Same luminance means the same contrast against anything, so the
/// tone mapping keeps each stop's guarantee (the signal 3:1 on light and dark
/// surfaces, white digits 4.5:1 on it, the inks 7:1). Chroma stays whisp's, as
/// far as sRGB allows at that hue and luminance. Surfaces and actions never
/// take the hue. Photos and videos share it (the play glyph tells a video
/// apart). The same mapping as Android's `SignalHue.kt`.
enum SignalHue: Hashable, Sendable {
  /// whisp violet: no color of its own, or a source too gray to carry meaning.
  case violet
  /// The violet family turned to this OKLCH hue, in degrees.
  case turned(Double)

  /// The OKLCH hue whisp's signal family is designed at.
  static let violetHue = 292.0
  /// Below this OKLCH chroma a source reads as gray (near black, near white,
  /// a black and white photo), and a gray signal would read as ink: whisp
  /// keeps violet.
  static let minimumChroma = 0.03
  /// OKLCH hues that read as error red (the system red is near 29, Android's
  /// error #BA1A1A at 27). A signal here would say "failed" instead of "new".
  static let errorRed = 12.0...47.0

  /// `hue` clear of `errorRed`: inside it, the nearer edge, raspberry below
  /// the middle and orange above. A red-orange photo's signal is orange.
  static func clearOfError(_ hue: Double) -> Double {
    guard errorRed.contains(hue) else { return hue }
    return hue < (errorRed.lowerBound + errorRed.upperBound) / 2 ? errorRed.lowerBound : errorRed.upperBound
  }

  /// The signal hue for a source color (`0xRRGGBB`): a Discord accent or an
  /// avatar's dominant color.
  static func of(rgb: UInt32) -> SignalHue {
    let lch = Oklch(rgb: rgb)
    return lch.c < minimumChroma ? .violet : .turned(clearOfError(lch.h))
  }

  /// How far the violet family turns.
  var turn: Double {
    switch self {
    case .violet: 0
    case .turned(let hue): hue - Self.violetHue
    }
  }

  /// This violet-family color (`0xRRGGBB`) in this hue.
  func signal(_ rgb: UInt32) -> UInt32 {
    if case .violet = self { return rgb }
    return Oklch.turn(rgb, by: turn)
  }

}

/// Every color of the signal family for one hue, as `0xRRGGBB`.
struct SignalPalette: Equatable, Sendable {
  /// A color for light and dark, and both with Increase Contrast.
  struct Tones: Equatable, Sendable {
    let light: UInt32
    let dark: UInt32
    let increasedLight: UInt32
    let increasedDark: UInt32

    var color: Color { Color(light: light, dark: dark, increasedContrastLight: increasedLight, increasedContrastDark: increasedDark) }

    func map(_ transform: (UInt32) -> UInt32) -> Tones {
      Tones(
        light: transform(light), dark: transform(dark), increasedLight: transform(increasedLight),
        increasedDark: transform(increasedDark))
    }
  }

  let hue: SignalHue
  /// oklch(0.57 0.20 292) in violet: unread rings, glyph fills, count badges.
  /// 4.84:1 on white, 3.51:1 on #1C1C1E, white digits on it 4.84:1.
  let signal: UInt32
  /// The ring gradient's sheen stop: deeper on light surfaces, lighter on
  /// dark, so every point of the ring keeps 3:1 against what it sits on.
  let signalSheen: Tones
  /// Accent text on surfaces ("New whisp", "New video"): 7.2:1 on white,
  /// 8.24:1 on #1C1C1E.
  let signalInk: Tones

  /// The violet design every hue is turned from.
  static let violet = SignalPalette(
    hue: .violet,
    signal: 0x7E57E1,
    signalSheen: Tones(light: 0x6539C2, dark: 0xAD9BF6, increasedLight: 0x6539C2, increasedDark: 0xAD9BF6),
    signalInk: Tones(light: 0x6539C2, dark: 0xB9A9FE, increasedLight: 0x5528A9, increasedDark: 0xD1C9FF))

  init(hue: SignalHue, signal: UInt32, signalSheen: Tones, signalInk: Tones) {
    self.hue = hue
    self.signal = signal
    self.signalSheen = signalSheen
    self.signalInk = signalInk
  }

  /// The violet design turned to `hue`.
  init(_ hue: SignalHue) {
    let violet = Self.violet
    self.init(
      hue: hue, signal: hue.signal(violet.signal), signalSheen: violet.signalSheen.map(hue.signal),
      signalInk: violet.signalInk.map(hue.signal))
  }
}

/// OKLCH (Björn Ottosson's OKLab in polar form) over sRGB, for turning signal colors.
struct Oklch: Equatable, Sendable {
  let l: Double
  let c: Double
  /// Degrees, 0..<360.
  let h: Double

  init(rgb: UInt32) {
    let (l, a, b) = Linear(rgb: rgb).oklab
    self.l = l
    c = (a * a + b * b).squareRoot()
    let degrees = atan2(b, a) * 180 / .pi
    h = degrees < 0 ? degrees + 360 : degrees
  }

  /// `rgb` turned by `degrees` of hue at its own relative luminance. Where
  /// sRGB cannot hold its chroma at the new hue and luminance, chroma drops
  /// (bisection) until it can; luminance never moves.
  static func turn(_ rgb: UInt32, by degrees: Double) -> UInt32 {
    let source = Oklch(rgb: rgb)
    let target = Linear(rgb: rgb).luminance
    let turned = (source.h + degrees).truncatingRemainder(dividingBy: 360)
    let radians = (turned < 0 ? turned + 360 : turned) * .pi / 180
    func at(_ chroma: Double) -> Linear {
      let a = chroma * cos(radians)
      let b = chroma * sin(radians)
      var low = 0.0
      var high = 1.0
      for _ in 0..<32 {
        let mid = (low + high) / 2
        if Linear(oklabL: mid, a: a, b: b).luminance < target { low = mid } else { high = mid }
      }
      return Linear(oklabL: (low + high) / 2, a: a, b: b)
    }
    var best = at(source.c)
    if !best.inGamut {
      var low = 0.0
      var high = source.c
      for _ in 0..<24 {
        let mid = (low + high) / 2
        if at(mid).inGamut { low = mid } else { high = mid }
      }
      best = at(low)
    }
    return best.rgb
  }
}

/// Linear-light sRGB.
private struct Linear {
  let r: Double
  let g: Double
  let b: Double

  init(r: Double, g: Double, b: Double) {
    self.r = r
    self.g = g
    self.b = b
  }

  init(rgb: UInt32) {
    r = Self.linear((rgb >> 16) & 0xFF)
    g = Self.linear((rgb >> 8) & 0xFF)
    b = Self.linear(rgb & 0xFF)
  }

  init(oklabL lightness: Double, a: Double, b: Double) {
    let l = pow(lightness + 0.3963377774 * a + 0.2158037573 * b, 3)
    let m = pow(lightness - 0.1055613458 * a - 0.0638541728 * b, 3)
    let s = pow(lightness - 0.0894841775 * a - 1.2914855480 * b, 3)
    self.init(
      r: 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
      g: -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
      b: -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s)
  }

  /// WCAG relative luminance.
  var luminance: Double { 0.2126 * r + 0.7152 * g + 0.0722 * b }

  var inGamut: Bool { [r, g, b].allSatisfy { (-Self.epsilon...(1 + Self.epsilon)).contains($0) } }

  var oklab: (Double, Double, Double) {
    let l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    let m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    let s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    return (
      0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
      1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
      0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
    )
  }

  var rgb: UInt32 { Self.encode(r) << 16 | Self.encode(g) << 8 | Self.encode(b) }

  private static let epsilon = 0.0005

  private static func linear(_ channel: UInt32) -> Double {
    let c = Double(channel) / 255
    return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
  }

  private static func encode(_ linear: Double) -> UInt32 {
    let v = min(max(linear, 0), 1)
    let c = v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1 / 2.4) - 0.055
    return UInt32((c * 255).rounded())
  }
}
