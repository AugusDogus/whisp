import SwiftUI
import WhispCore

/// Circular avatar: the photo, or initials over a lit mesh of a stable
/// palette, or a person glyph for someone whisp has no name for.
struct Avatar: View {
  let name: String
  let imageURL: URL?
  var size: CGFloat = 44
  /// No name is known (a group member who is not a friend): a person glyph.
  var isUnknown = false
  /// They need to update whisp: a faded gray face, initials still legible.
  var isDimmed = false
  @Environment(\.redactionReasons) private var redactionReasons
  /// The photo this face shows, held so it stays when the shared cache drops
  /// it. Until the face's first load, a photo already cached draws directly.
  @State private var loaded: (url: URL, image: UIImage)?

  init(name: String, imageURL: URL?, size: CGFloat = 44, isUnknown: Bool = false, isDimmed: Bool = false) {
    self.name = name
    self.imageURL = imageURL
    self.size = size
    self.isUnknown = isUnknown
    self.isDimmed = isDimmed
  }

  init(_ person: Person, size: CGFloat = 44, isDimmed: Bool = false) {
    self.init(name: person.name, imageURL: person.imageURL, size: size, isUnknown: person.isUnknown, isDimmed: isDimmed)
  }

  /// Initials on a dimmed face (7:1 or better on its faded fill).
  static let dimmedInk = Color(light: 0x4F4A46, dark: 0xE5E5EA)

  /// Initials: two letters, or one when the face is too small for two.
  static func initials(_ name: String, size: CGFloat) -> String {
    let words = name.split(separator: " ").prefix(size < 28 ? 1 : 2)
    return words.compactMap(\.first).map(String.init).joined().uppercased()
  }

  var body: some View {
    // A photo another face already loaded draws on the first frame.
    let photo = imageURL.flatMap { url in loaded?.url == url ? loaded?.image : AvatarImages.shared.cached(url) }
    Group {
      if redactionReasons.contains(.placeholder) {
        Circle().fill(.quaternary)
      } else if let photo {
        Image(uiImage: photo).resizable().scaledToFill().saturation(isDimmed ? 0 : 1).opacity(isDimmed ? 0.55 : 1)
      } else if isUnknown {
        unknown
      } else {
        initials
      }
    }
    .frame(width: size, height: size)
    .clipShape(.circle)
    .accessibilityHidden(true)
    .task(id: imageURL) {
      guard let url = imageURL else { return }
      if let image = await AvatarImages.shared.image(for: url) { loaded = (url, image) }
    }
  }

  private var initials: some View {
    let palette = Self.palettes[Self.stableIndex(name, count: Self.palettes.count)]
    return Self.mesh(palette)
      // Dimmed: only the fill fades, so the initials stay readable.
      .saturation(isDimmed ? 0 : 1)
      .opacity(isDimmed ? 0.3 : 1)
      .overlay {
        Text(Self.initials(name, size: size))
          .font(.system(size: size * (size < 28 ? 0.46 : 0.38), weight: .semibold, design: .rounded))
          .foregroundStyle(isDimmed ? Self.dimmedInk : .white)
          .shadow(color: .black.opacity(isDimmed ? 0 : 0.12), radius: 1, y: 1)
          .minimumScaleFactor(0.5)
      }
  }

  private var unknown: some View {
    Self.mesh([Color(.systemGray3), Color(.systemGray)])
      .overlay {
        Image(systemName: "person.fill")
          .font(.system(size: size * 0.46, weight: .medium))
          .foregroundStyle(.white.opacity(0.92))
          .offset(y: size * 0.04)
      }
  }

  /// Two palette stops and a mid tone, lit from the top leading corner.
  static func mesh(_ palette: [Color]) -> some View {
    let a = palette[0]
    let b = palette[1]
    let mid = a.mix(with: b, by: 0.5)
    let lit = a.mix(with: .white, by: 0.28)
    return MeshGradient(
      width: 3, height: 3,
      points: [[0, 0], [0.5, 0], [1, 0], [0, 0.5], [0.42, 0.46], [1, 0.5], [0, 1], [0.5, 1], [1, 1]],
      colors: [lit, a, mid, a, mid, b, mid, b, b.mix(with: .black, by: 0.12)])
  }

  /// No violet or orchid tones: those mean "waiting for you" and only rings
  /// and badges wear them.
  static let palettes: [[Color]] = [
    [Color(red: 1.0, green: 0.55, blue: 0.35), Color(red: 0.86, green: 0.25, blue: 0.32)],
    [Color(red: 0.40, green: 0.70, blue: 1.0), Color(red: 0.02, green: 0.40, blue: 0.69)],
    [Color(red: 0.30, green: 0.80, blue: 0.70), Color(red: 0.12, green: 0.52, blue: 0.62)],
    [Color(red: 0.98, green: 0.72, blue: 0.30), Color(red: 0.93, green: 0.45, blue: 0.20)],
    [Color(red: 0.55, green: 0.62, blue: 0.74), Color(red: 0.23, green: 0.30, blue: 0.43)],
    [Color(red: 0.95, green: 0.45, blue: 0.65), Color(red: 0.75, green: 0.25, blue: 0.50)],
    [Color(red: 0.50, green: 0.78, blue: 0.40), Color(red: 0.25, green: 0.55, blue: 0.35)],
  ]

  /// Deterministic across launches (unlike `hashValue`).
  static func stableIndex(_ text: String, count: Int) -> Int {
    Int(text.unicodeScalars.reduce(UInt32(5381)) { ($0 &<< 5) &+ $0 &+ $1.value } % UInt32(count))
  }
}

/// Two to four overlapping member avatars for a group.
struct GroupAvatar: View {
  let members: [Person]
  var size: CGFloat = 44
  /// Fills the gaps between faces, so they read as cut out of the row.
  var surface: Color = Color(.secondarySystemGroupedBackground)
  /// A corner badge sits bottom trailing: at most three faces, in the other
  /// three corners, so the badge never covers one.
  var reservesBadgeCorner = false
  /// Inside an `EmberRing`: the faces draw a little smaller, so the cluster's
  /// corners stay inside the ring instead of crossing it.
  var ringed = false

  var body: some View {
    let shown = Array(members.prefix(reservesBadgeCorner || members.count > 4 ? 3 : 4))
    let inner = ringed ? size * 0.86 : size
    let small = inner * (shown.count <= 2 ? 0.68 : 0.54)
    ZStack {
      if shown.isEmpty {
        Circle().fill(.quaternary)
        Image(systemName: "person.3.fill")
          .font(.system(size: size * 0.38))
          .foregroundStyle(.secondary)
      } else {
        ForEach(Array(shown.enumerated()), id: \.element.id) { index, person in
          Avatar(person, size: small)
            .padding(1.5)
            .background(surface, in: .circle)
            // Three faces sit in a 2 x 2 grid when the fourth corner holds a
            // badge or the "+N" bubble, so neither covers a face.
            .offset(
              shown.count == 3 && (reservesBadgeCorner || overflow > 0)
                ? Self.offset(index: index, count: 4, size: inner, small: small)
                : Self.offset(index: index, count: shown.count, size: inner, small: small))
        }
        if overflow > 0 {
          // Lit like the faces beside it, in a neutral slate.
          Text("+\(overflow)")
            .font(.system(size: small * 0.38, weight: .bold, design: .rounded))
            .monospacedDigit()
            .foregroundStyle(.white)
            .shadow(color: .black.opacity(0.12), radius: 1, y: 1)
            .frame(width: small, height: small)
            .background { Avatar.mesh(Self.overflowPalette).clipShape(.circle) }
            .padding(1.5)
            .background(surface, in: .circle)
            .offset(Self.offset(index: 3, count: 4, size: inner, small: small))
        }
      }
    }
    .frame(width: size, height: size)
    .accessibilityHidden(true)
  }

  /// The "+N" bubble's slate (white digits at 5:1 or better).
  static let overflowPalette = [Color(red: 0.52, green: 0.54, blue: 0.6), Color(red: 0.32, green: 0.33, blue: 0.39)]

  /// Members beyond the three faces shown with a "+N" bubble.
  private var overflow: Int { members.count > 4 && !reservesBadgeCorner ? members.count - 3 : 0 }

  private static func offset(index: Int, count: Int, size: CGFloat, small: CGFloat) -> CGSize {
    let d = (size - small) / 2
    switch count {
    case 1: return .zero
    case 2: return index == 0 ? CGSize(width: -d, height: -d) : CGSize(width: d, height: d)
    case 3: return [CGSize(width: 0, height: -d), CGSize(width: -d, height: d), CGSize(width: d, height: d)][index]
    default:
      return [CGSize(width: -d, height: -d), CGSize(width: d, height: -d), CGSize(width: -d, height: d), CGSize(width: d, height: d)][index]
    }
  }
}

#Preview("Avatars") {
  HStack {
    Avatar(name: "Maya Chen", imageURL: nil, size: 56)
    Avatar(name: "Theo", imageURL: nil, size: 56)
    Avatar(name: "", imageURL: nil, size: 56, isUnknown: true)
  }
}
