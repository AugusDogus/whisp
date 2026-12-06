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
