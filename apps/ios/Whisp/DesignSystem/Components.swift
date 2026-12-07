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
        .contentTransition(.symbolEffect(.replace.magic(fallback: .replace)))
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
  /// Overrides the problem's symbol (an empty state's hero).
  var systemImage: String?
  @ViewBuilder var actions: Actions
  @Environment(\.isStill) private var isStill
  @State private var drawn = false

  var body: some View {
    VStack(spacing: 16) {
      Image(systemName: systemImage ?? problem.systemImage)
        .font(.system(size: 56, weight: .regular))
        .symbolRenderingMode(.hierarchical)
        .foregroundStyle(.secondary)
        .symbolEffect(.drawOn, isActive: !drawn && !isStill)
        .accessibilityHidden(true)
      VStack(spacing: 8) {
        Text(problem.title)
          .font(.system(.title2, design: .rounded, weight: .bold))
          .multilineTextAlignment(.center)
          .accessibilityAddTraits(.isHeader)
        Text(problem.message)
          .font(.subheadline)
          .foregroundStyle(.secondary)
          .multilineTextAlignment(.center)
          .fixedSize(horizontal: false, vertical: true)
      }
      actions
    }
    .padding(28)
    .frame(maxWidth: 420)
    .glassEffect(.regular, in: .rect(cornerRadius: 28))
    .accessibilityElement(children: .contain)
    .task {
      do { try await Task.sleep(for: .milliseconds(120)) } catch { return }
      drawn = true
    }
  }
}

extension ProblemCard where Actions == EmptyView {
  init(problem: Problem, systemImage: String? = nil) {
    self.init(problem: problem, systemImage: systemImage) { EmptyView() }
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

#Preview("Problem card") {
  ZStack {
    AmbientBackground()
    ProblemCard(problem: Problem(CoreError.NotImplemented(operation: "friends"))) {
      Button("Try Again") {}.buttonStyle(.glass)
    }
    .padding()
  }
}

/// A short notice in a glass capsule: a confirmation, or a send that paused,
/// skipped someone, or failed.
struct Toast: Equatable, Identifiable {
  /// What the notice reports, which picks its haptic.
  enum Tone: Equatable {
    case info
    /// Paused, or delivered to only some (`.warning`).
    case warning
    /// The send failed (`.error`).
    case failure
  }

  let id = UUID()
  let text: String
  let systemImage: String
  var tone: Tone = .info
}

/// Shows `toast` in a glass capsule for a few seconds and announces it. It
/// slides in from `edge`.
struct ToastView: View {
  @Binding var toast: Toast?
  var edge: VerticalEdge = .top

  var body: some View {
    // A stack, not a Group: the haptic needs a view that exists while empty.
    VStack(spacing: 0) {
      if let toast {
        ToastCard(toast: toast)
          .padding(edge == .top ? .top : .bottom, 8)
          .transition(.move(edge: edge == .top ? .top : .bottom).combined(with: .opacity))
      }
    }
    .toastLifecycle($toast)
  }
}

/// A toast's glass: a capsule on one line, a rounded card when it wraps.
struct ToastCard: View {
  let toast: Toast

  var body: some View {
    Label {
      Text(toast.text)
    } icon: {
      Image(systemName: toast.systemImage).foregroundStyle(Theme.emberInk)
    }
    .font(.subheadline.weight(.semibold))
    .padding(.horizontal, 18)
    .padding(.vertical, 12)
    .glassEffect(.regular, in: .rect(cornerRadius: 22))
    .accessibilityAddTraits(.updatesFrequently)
  }
}

extension View {
  /// Announces `toast`, plays its tone's haptic, and clears it after a few
  /// seconds (longer for a warning or failure). For a view that shows the
  /// toast its own way and exists while it is empty. The clock starts only
  /// while `isVisible` (a notice set under a closing sheet waits for it).
  func toastLifecycle(_ toast: Binding<Toast?>, isVisible: Bool = true) -> some View {
    modifier(ToastLifecycle(toast: toast, isVisible: isVisible))
  }
}

private struct ToastLifecycle: ViewModifier {
  @Binding var toast: Toast?
  let isVisible: Bool
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  private struct Showing: Equatable {
    let id: UUID?
    let isVisible: Bool
  }

  func body(content: Content) -> some View {
    content
      .task(id: Showing(id: toast?.id, isVisible: isVisible)) {
        guard isVisible, let shown = toast else { return }
        AccessibilityNotification.Announcement(shown.text).post()
        do { try await Task.sleep(for: .seconds(shown.tone == .info ? 2.5 : 4)) } catch { return }
        guard toast?.id == shown.id else { return }
        withAnimation(.glass(reduceMotion: reduceMotion)) { toast = nil }
      }
      .sensoryFeedback(trigger: toast?.id) { _, _ in
        switch toast?.tone {
        case .warning: .warning
        case .failure: .error
        case .info, nil: nil
        }
      }
  }
}

/// A screen's large title inside its readable column. On iPad a list is held
/// to a centered column, and the navigation bar's large title would sit far
/// to its left; there the title moves into the column, aligned with the
/// cards, and the bar keeps only its buttons.
struct ColumnTitle: View {
  let title: String

  var body: some View {
    Text(title)
      .font(.largeTitle.bold())
      .accessibilityAddTraits(.isHeader)
      .frame(maxWidth: .infinity, alignment: .leading)
      .padding(.top, 4)
      .listRowInsets(EdgeInsets(top: 0, leading: 2, bottom: 0, trailing: 0))
      .listRowBackground(Color.clear)
  }
}

extension View {
  /// The navigation bar's title for a screen whose list is a readable column:
  /// large on a phone, moved into the column (`ColumnTitle`) when `inColumn`.
  func columnTitleDisplay(inColumn: Bool) -> some View {
    navigationBarTitleDisplayMode(inColumn ? .inline : .large)
      .toolbar(removing: inColumn ? .title : nil)
  }
}
