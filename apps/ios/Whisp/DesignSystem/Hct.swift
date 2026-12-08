import Foundation

/// Hue, chroma and tone, as Material Color Utilities defines them: CAM16 hue
/// and chroma under default viewing conditions, and CIE L* as tone. Tone is
/// what contrast follows (L* 40 is 6.4:1 on white whatever the hue), so a
/// color picked from a photo can be moved to a tone that is legible on every
/// surface while keeping the hue that made it theirs.
///
/// A port of the MCU math whisp needs: measuring a color, and solving for the
/// sRGB color nearest a hue, chroma and tone (the bisection MCU used before
/// its closed-form solver; exact enough for a ring).
struct Hct: Equatable, Sendable {
  let hue: Double
  let chroma: Double
  let tone: Double

  init(argb: UInt32) {
    let cam = Cam16(argb: argb)
    hue = cam.hue
    chroma = cam.chroma
    tone = ColorMath.lstar(argb: argb)
  }

  /// The sRGB color nearest `hue`, `chroma` and `tone`. Chroma is reduced
  /// until the color is in gamut; tone and hue are kept.
  static func argb(hue: Double, chroma: Double, tone: Double) -> UInt32 {
    if chroma < 1 || tone.rounded() <= 0 || tone.rounded() >= 100 { return ColorMath.argb(lstar: tone) }
    let hue = ColorMath.sanitizeDegrees(hue)
    var high = chroma
    var mid = chroma
    var low = 0.0
    var isFirstLoop = true
    var answer: Cam16?
    while abs(low - high) >= 1 {
      let possible = findCamByJ(hue: hue, chroma: mid, tone: tone)
      if isFirstLoop {
        if let possible { return possible.argb }
        isFirstLoop = false
        mid = low + (high - low) / 2
        continue
      }
      if let possible {
        answer = possible
        low = mid
      } else {
        high = mid
      }
      mid = low + (high - low) / 2
    }
    return answer?.argb ?? ColorMath.argb(lstar: tone)
  }

  /// The CAM16 color of `hue` and `chroma` whose clipped sRGB has L* within
  /// 0.2 of `tone` and stays within 1 dE of the hue, if there is one.
  private static func findCamByJ(hue: Double, chroma: Double, tone: Double) -> Cam16? {
    var low = 0.0
    var high = 100.0
    var bestDL = 1000.0
    var bestDE = 1000.0
    var best: Cam16?
    while abs(low - high) > 0.01 {
      let mid = low + (high - low) / 2
      let clipped = Cam16(j: mid, chroma: chroma, hue: hue).argb
      let clippedL = ColorMath.lstar(argb: clipped)
      let dL = abs(tone - clippedL)
      if dL < 0.2 {
        let cam = Cam16(argb: clipped)
        let dE = cam.distance(to: Cam16(j: cam.j, chroma: cam.chroma, hue: hue))
        if dE <= 1 {
          bestDL = dL
          bestDE = dE
          best = cam
        }
      }
      if bestDL == 0, bestDE == 0 { break }
      if clippedL < tone { low = mid } else { high = mid }
    }
    return best
  }
}

/// CAM16 under MCU's default viewing conditions (D65, background L* 50,
/// average surround).
struct Cam16: Sendable {
  let hue: Double
  let chroma: Double
  let j: Double
  let jstar: Double
  let astar: Double
  let bstar: Double

  init(argb: UInt32) {
    let (x, y, z) = ColorMath.xyz(argb: argb)
    let vc = ViewingConditions.standard
    let rC = 0.401288 * x + 0.650173 * y - 0.051461 * z
    let gC = -0.250268 * x + 1.204414 * y + 0.045854 * z
    let bC = -0.002079 * x + 0.048952 * y + 0.953127 * z
    let rA = Self.adapt(vc.rgbD.0 * rC, fl: vc.fl)
    let gA = Self.adapt(vc.rgbD.1 * gC, fl: vc.fl)
    let bA = Self.adapt(vc.rgbD.2 * bC, fl: vc.fl)
    let a = (11 * rA - 12 * gA + bA) / 11
    let b = (rA + gA - 2 * bA) / 9
    let u = (20 * rA + 20 * gA + 21 * bA) / 20
    let p2 = (40 * rA + 20 * gA + bA) / 20
    let hue = ColorMath.sanitizeDegrees(atan2(b, a) * 180 / .pi)
    let ac = p2 * vc.nbb
    let j = 100 * pow(ac / vc.aw, vc.c * vc.z)
    let huePrime = hue < 20.14 ? hue + 360 : hue
    let eHue = 0.25 * (cos(huePrime * .pi / 180 + 2) + 3.8)
    let p1 = 50000.0 / 13 * eHue * vc.nc * vc.ncb
    let t = p1 * (a * a + b * b).squareRoot() / (u + 0.305)
    let alpha = pow(1.64 - pow(0.29, vc.n), 0.73) * pow(t, 0.9)
    self.init(hue: hue, chroma: alpha * (j / 100).squareRoot(), j: j)
  }

  init(j: Double, chroma: Double, hue: Double) {
    self.init(hue: hue, chroma: chroma, j: j)
  }

  private init(hue: Double, chroma: Double, j: Double) {
    let vc = ViewingConditions.standard
    self.hue = hue
    self.chroma = chroma
    self.j = j
    let m = chroma * vc.flRoot
    jstar = (1 + 100 * 0.007) * j / (1 + 0.007 * j)
    let mstar = 1 / 0.0228 * log1p(0.0228 * m)
    astar = mstar * cos(hue * .pi / 180)
    bstar = mstar * sin(hue * .pi / 180)
  }

  /// CAM16-UCS color difference.
  func distance(to other: Cam16) -> Double {
    let dJ = jstar - other.jstar
    let dA = astar - other.astar
    let dB = bstar - other.bstar
    return 1.41 * pow((dJ * dJ + dA * dA + dB * dB).squareRoot(), 0.63)
  }

  /// This color in sRGB, each channel clipped to the gamut.
  var argb: UInt32 {
    let vc = ViewingConditions.standard
    let alpha = chroma == 0 || j == 0 ? 0 : chroma / (j / 100).squareRoot()
    let t = pow(alpha / pow(1.64 - pow(0.29, vc.n), 0.73), 1 / 0.9)
    let hRad = hue * .pi / 180
    let eHue = 0.25 * (cos(hRad + 2) + 3.8)
    let ac = vc.aw * pow(j / 100, 1 / vc.c / vc.z)
    let p1 = eHue * (50000.0 / 13) * vc.nc * vc.ncb
    let p2 = ac / vc.nbb
    let hSin = sin(hRad)
    let hCos = cos(hRad)
    let gamma = 23 * (p2 + 0.305) * t / (23 * p1 + 11 * t * hCos + 108 * t * hSin)
    let a = gamma * hCos
    let b = gamma * hSin
    let rA = (460 * p2 + 451 * a + 288 * b) / 1403
    let gA = (460 * p2 - 891 * a - 261 * b) / 1403
    let bA = (460 * p2 - 220 * a - 6300 * b) / 1403
    let rF = Self.unadapt(rA, fl: vc.fl) / vc.rgbD.0
    let gF = Self.unadapt(gA, fl: vc.fl) / vc.rgbD.1
    let bF = Self.unadapt(bA, fl: vc.fl) / vc.rgbD.2
    let x = 1.86206786 * rF - 1.01125463 * gF + 0.14918677 * bF
    let y = 0.38752654 * rF + 0.62144744 * gF - 0.00897398 * bF
    let z = -0.01584150 * rF - 0.03412294 * gF + 1.04996444 * bF
    return ColorMath.argb(x: x, y: y, z: z)
  }

  private static func adapt(_ component: Double, fl: Double) -> Double {
    let f = pow(fl * abs(component) / 100, 0.42)
    return (component < 0 ? -1 : 1) * 400 * f / (f + 27.13)
  }

  private static func unadapt(_ adapted: Double, fl: Double) -> Double {
    let base = max(0, 27.13 * abs(adapted) / (400 - abs(adapted)))
    return (adapted < 0 ? -1 : 1) * (100 / fl) * pow(base, 1 / 0.42)
  }
}

private struct ViewingConditions: Sendable {
  let n: Double
  let aw: Double
  let nbb: Double
  let ncb: Double
  let c: Double
  let nc: Double
  let rgbD: (Double, Double, Double)
  let fl: Double
  let flRoot: Double
  let z: Double

  static let standard: ViewingConditions = {
    let white = (95.047, 100.0, 108.883)
    let adaptingLuminance = 200 / Double.pi * ColorMath.y(lstar: 50) / 100
    let backgroundLstar = 50.0
    let surround = 2.0
    let rW = white.0 * 0.401288 + white.1 * 0.650173 + white.2 * -0.051461
    let gW = white.0 * -0.250268 + white.1 * 1.204414 + white.2 * 0.045854
    let bW = white.0 * -0.002079 + white.1 * 0.048952 + white.2 * 0.953127
    let f = 0.8 + surround / 10
    let c = f >= 0.9 ? 0.59 + (0.69 - 0.59) * ((f - 0.9) * 10) : 0.525 + (0.59 - 0.525) * ((f - 0.8) * 10)
    let d = min(1, max(0, f * (1 - (1 / 3.6) * exp((-adaptingLuminance - 42) / 92))))
    let rgbD = (d * (100 / rW) + 1 - d, d * (100 / gW) + 1 - d, d * (100 / bW) + 1 - d)
    let k = 1 / (5 * adaptingLuminance + 1)
    let k4 = k * k * k * k
    let k4F = 1 - k4
    let fl = k4 * adaptingLuminance + 0.1 * k4F * k4F * cbrt(5 * adaptingLuminance)
    let n = ColorMath.y(lstar: backgroundLstar) / white.1
    let z = 1.48 + n.squareRoot()
    let nbb = 0.725 / pow(n, 0.2)
    func adapted(_ v: Double) -> Double {
      let factor = pow(fl * v / 100, 0.42)
      return 400 * factor / (factor + 27.13)
    }
    let aw = (2 * adapted(rgbD.0 * rW) + adapted(rgbD.1 * gW) + 0.05 * adapted(rgbD.2 * bW)) * nbb
    return ViewingConditions(
      n: n, aw: aw, nbb: nbb, ncb: nbb, c: c, nc: f, rgbD: rgbD, fl: fl, flRoot: pow(fl, 0.25), z: z)
  }()
}

/// sRGB, XYZ and L* conversions (MCU's ColorUtils).
enum ColorMath {
  static func sanitizeDegrees(_ degrees: Double) -> Double {
    let r = degrees.truncatingRemainder(dividingBy: 360)
    return r < 0 ? r + 360 : r
  }

  /// 0...100 linear light for an 8-bit sRGB channel.
  static func linearized(_ channel: UInt32) -> Double {
    let normalized = Double(channel) / 255
    return normalized <= 0.040449936
      ? normalized / 12.92 * 100 : pow((normalized + 0.055) / 1.055, 2.4) * 100
  }

  static func delinearized(_ linear: Double) -> UInt32 {
    let normalized = linear / 100
    let value = normalized <= 0.0031308 ? normalized * 12.92 : 1.055 * pow(normalized, 1 / 2.4) - 0.055
    return UInt32(min(255, max(0, (value * 255).rounded())))
  }

  static func xyz(argb: UInt32) -> (Double, Double, Double) {
    let r = linearized((argb >> 16) & 0xFF)
    let g = linearized((argb >> 8) & 0xFF)
    let b = linearized(argb & 0xFF)
    return (
      0.41233895 * r + 0.35762064 * g + 0.18051042 * b,
      0.2126 * r + 0.7152 * g + 0.0722 * b,
      0.01932141 * r + 0.11916382 * g + 0.95034478 * b
    )
  }

  static func argb(x: Double, y: Double, z: Double) -> UInt32 {
    let r = delinearized(3.2413774792388685 * x - 1.5376652402851851 * y - 0.49885366846268053 * z)
    let g = delinearized(-0.9691452513005321 * x + 1.8758853451067872 * y + 0.041556017530349834 * z)
    let b = delinearized(0.05562093689691305 * x - 0.20395524564742123 * y + 1.0571799111220335 * z)
    return 0xFF00_0000 | (r << 16) | (g << 8) | b
  }

  static func lstar(argb: UInt32) -> Double {
    116 * labF(xyz(argb: argb).1 / 100) - 16
  }

  static func y(lstar: Double) -> Double {
    100 * labInvF((lstar + 16) / 116)
  }

  /// The gray of L* `lstar`.
  static func argb(lstar: Double) -> UInt32 {
    let component = delinearized(y(lstar: lstar))
    return 0xFF00_0000 | (component << 16) | (component << 8) | component
  }

  /// WCAG relative luminance, 0...1.
  static func luminance(argb: UInt32) -> Double {
    xyz(argb: argb).1 / 100
  }

  /// WCAG contrast ratio of two colors, 1...21.
  static func contrast(_ a: UInt32, _ b: UInt32) -> Double {
    let la = luminance(argb: a)
    let lb = luminance(argb: b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
  }

  private static let epsilon = 216.0 / 24389
  private static let kappa = 24389.0 / 27

  private static func labF(_ t: Double) -> Double {
    t > epsilon ? cbrt(t) : (kappa * t + 16) / 116
  }

  private static func labInvF(_ ft: Double) -> Double {
    let ft3 = ft * ft * ft
    return ft3 > epsilon ? ft3 : (116 * ft - 16) / kappa
  }
}
