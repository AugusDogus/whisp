import SwiftUI
import WhispCore

/// The whisp flame glyph.
struct WhispMark: View {
  var body: some View {
    Image(decorative: "WhispMark")
      .resizable()
      .scaledToFit()
      .accessibilityHidden(true)
  }
}

/// Circular avatar with an initials fallback and an optional unread ring.
struct Avatar: View {
  let name: String
  let imageURL: URL?
  var size: CGFloat = 44
  var showsUnreadRing = false

  var body: some View {
    AsyncImage(url: imageURL) { phase in
      if let image = phase.image {
        image.resizable().scaledToFill()
      } else {
        initials
      }
    }
    .frame(width: size, height: size)
    .clipShape(.circle)
    .padding(showsUnreadRing ? 3 : 0)
    .overlay {
      if showsUnreadRing {
        Circle().strokeBorder(Theme.ember, lineWidth: 2.5)
      }
    }
    .accessibilityHidden(true)
  }

  private var initials: some View {
    let letters = name.split(separator: " ").prefix(2).compactMap(\.first).map(String.init).joined()
    let palette = Self.palettes[Self.stableIndex(name, count: Self.palettes.count)]
    return LinearGradient(colors: palette, startPoint: .topLeading, endPoint: .bottomTrailing)
      .overlay {
        Text(letters.uppercased())
          .font(.system(size: size * 0.38, weight: .semibold, design: .rounded))
          .foregroundStyle(.white)
          .minimumScaleFactor(0.5)
      }
  }

  private static let palettes: [[Color]] = [
    [Color(red: 1.0, green: 0.55, blue: 0.35), Color(red: 0.86, green: 0.25, blue: 0.32)],
    [Color(red: 0.45, green: 0.55, blue: 1.0), Color(red: 0.35, green: 0.28, blue: 0.85)],
    [Color(red: 0.30, green: 0.80, blue: 0.70), Color(red: 0.12, green: 0.52, blue: 0.62)],
    [Color(red: 0.98, green: 0.72, blue: 0.30), Color(red: 0.93, green: 0.45, blue: 0.20)],
    [Color(red: 0.80, green: 0.50, blue: 0.95), Color(red: 0.52, green: 0.30, blue: 0.80)],
    [Color(red: 0.95, green: 0.45, blue: 0.65), Color(red: 0.75, green: 0.25, blue: 0.50)],
    [Color(red: 0.50, green: 0.78, blue: 0.40), Color(red: 0.25, green: 0.55, blue: 0.35)],
  ]

  /// Deterministic across launches (unlike `hashValue`).
  private static func stableIndex(_ text: String, count: Int) -> Int {
    Int(text.unicodeScalars.reduce(UInt32(5381)) { ($0 &<< 5) &+ $0 &+ $1.value } % UInt32(count))
  }
}

/// A round Liquid Glass control for use over the camera.
struct GlassIconButton: View {
  let systemImage: String
  let label: String
  var value: String?
  var size: CGFloat = 48
  let action: () -> Void

  var body: some View {
    Button(action: action) {
      Image(systemName: systemImage)
        .font(.system(size: size * 0.4, weight: .semibold))
        .contentTransition(.symbolEffect(.replace))
        .frame(width: size - 16, height: size - 16)
    }
    .buttonStyle(.glass)
    .buttonBorderShape(.circle)
    .foregroundStyle(.white)
    .accessibilityLabel(label)
    .accessibilityValue(value ?? "")
  }
}

/// A glass card that explains a problem, with optional actions.
struct ProblemCard<Actions: View>: View {
  let problem: Problem
  @ViewBuilder var actions: Actions

  var body: some View {
    VStack(spacing: 14) {
      Image(systemName: problem.systemImage)
        .font(.title)
        .foregroundStyle(.secondary)
      VStack(spacing: 6) {
        Text(problem.title).font(.headline)
        Text(problem.message)
          .font(.subheadline)
          .foregroundStyle(.secondary)
          .multilineTextAlignment(.center)
          .fixedSize(horizontal: false, vertical: true)
      }
      actions
    }
    .padding(24)
    .frame(maxWidth: 420)
    .glassEffect(.regular, in: .rect(cornerRadius: 28))
    .accessibilityElement(children: .contain)
  }
}

extension ProblemCard where Actions == EmptyView {
  init(problem: Problem) {
    self.init(problem: problem) { EmptyView() }
  }
}

extension View {
  /// Puts a full-screen placeholder (an empty or failed state) in a scroll
  /// view so the screen's `.refreshable` can still be pulled.
  func refreshablePlaceholder() -> some View {
    ScrollView { containerRelativeFrame([.horizontal, .vertical]) }
  }

  /// Presents `problem` as an alert while it is non-nil.
  func problemAlert(_ problem: Binding<Problem?>) -> some View {
    alert(
      problem.wrappedValue?.title ?? "",
      isPresented: Binding(
        get: { problem.wrappedValue != nil },
        set: { if !$0 { problem.wrappedValue = nil } }),
      presenting: problem.wrappedValue
    ) { _ in
      Button("OK", role: .cancel) {}
    } message: { problem in
      Text(problem.message)
    }
  }
}

#Preview("Avatars") {
  HStack {
    Avatar(name: "Maya Chen", imageURL: nil, size: 56, showsUnreadRing: true)
    Avatar(name: "Theo", imageURL: nil, size: 56)
    Avatar(name: "Jordan Lee", imageURL: nil, size: 56)
  }
}

#Preview("Problem card") {
  ZStack {
    AmbientBackground()
    ProblemCard(problem: Problem(CoreError.NotImplemented(operation: "friends"))) {
      Button("Try Again") {}.buttonStyle(.glass)
    }
    .padding()
  }
}

/// A short confirmation shown at the top of the screen.
struct Toast: Equatable, Identifiable {
  let id = UUID()
  let text: String
  let systemImage: String
}

/// Shows `toast` in a glass capsule for a few seconds and announces it.
struct ToastView: View {
  @Binding var toast: Toast?
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    if let toast {
      Label(toast.text, systemImage: toast.systemImage)
        .font(.subheadline.weight(.semibold))
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        // A capsule on one line; longer notices wrap into a rounded card.
        .glassEffect(.regular, in: .rect(cornerRadius: 22))
        .padding(.top, 8)
        .transition(.move(edge: .top).combined(with: .opacity))
        .accessibilityAddTraits(.updatesFrequently)
        .onAppear { AccessibilityNotification.Announcement(toast.text).post() }
        .task(id: toast.id) {
          do { try await Task.sleep(for: .seconds(2.5)) } catch { return }
          withAnimation(.glass(reduceMotion: reduceMotion)) { self.toast = nil }
        }
    }
  }
}

/// Two to four overlapping member avatars for a group.
struct GroupAvatar: View {
  let members: [Person]
  var size: CGFloat = 44

  var body: some View {
    let shown = Array(members.prefix(members.count > 4 ? 3 : 4))
    let small = size * (shown.count <= 2 ? 0.68 : 0.54)
    ZStack {
      Circle().fill(.quaternary)
      if shown.isEmpty {
        Image(systemName: "person.3.fill")
          .font(.system(size: size * 0.38))
          .foregroundStyle(.secondary)
      } else {
        ForEach(Array(shown.enumerated()), id: \.element.id) { index, person in
          Avatar(name: person.name, imageURL: person.imageURL, size: small)
            .overlay { Circle().strokeBorder(Color(.systemBackground), lineWidth: 1.5) }
            .offset(Self.offset(index: index, count: shown.count, size: size, small: small))
        }
        if members.count > 4 {
          Text("+\(members.count - 3)")
            .font(.system(size: small * 0.36, weight: .bold, design: .rounded))
            .frame(width: small, height: small)
            .background(.thinMaterial, in: .circle)
            .offset(Self.offset(index: 3, count: 4, size: size, small: small))
        }
      }
    }
    .frame(width: size, height: size)
    .accessibilityHidden(true)
  }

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
