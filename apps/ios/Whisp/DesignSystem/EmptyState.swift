import SwiftUI

/// A designed empty or nothing-yet state (design.md 6): a hero symbol that
/// draws on inside a softly lit glass disc, a rounded title, one sentence,
/// and at most one action. Calm by default; `isWarm` lights the disc ember
/// for states that invite the person to start something.
struct EmptyState<Action: View>: View {
  let systemImage: String
  let title: String
  let message: String
  var isWarm = false
  @ViewBuilder var action: Action
  @Environment(\.isStill) private var isStill
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @State private var drawn = false

  var body: some View {
    VStack(spacing: 18) {
      ZStack {
        if isWarm {
          Circle()
            .fill(RadialGradient(colors: [Theme.ember.opacity(0.32), .clear], center: .center, startRadius: 0, endRadius: 70))
            .frame(width: 140, height: 140)
            .dithered()
        }
        Image(systemName: systemImage)
          .font(.system(size: 40, weight: .medium))
          .symbolRenderingMode(.hierarchical)
          .foregroundStyle(isWarm ? AnyShapeStyle(Theme.emberInk) : AnyShapeStyle(.secondary))
          .symbolEffect(.drawOn, isActive: !drawn && !isStill)
          .frame(width: 92, height: 92)
          .glassEffect(.regular, in: .circle)
      }
      .frame(height: dynamicTypeSize.isAccessibilitySize ? 96 : 120)
      .accessibilityHidden(true)
      VStack(spacing: 6) {
        Text(title)
          .font(.system(.title2, design: .rounded, weight: .bold))
          .accessibilityAddTraits(.isHeader)
        Text(message)
          .font(.subheadline)
          .foregroundStyle(.secondary)
          .fixedSize(horizontal: false, vertical: true)
      }
      .multilineTextAlignment(.center)
      action
    }
    .padding(.horizontal, 24)
    .padding(.vertical, 20)
    .frame(maxWidth: 420)
    .frame(maxWidth: .infinity)
    .accessibilityElement(children: .contain)
    .task {
      do { try await Task.sleep(for: .milliseconds(150)) } catch { return }
      drawn = true
    }
  }
}

extension EmptyState where Action == EmptyView {
  init(systemImage: String, title: String, message: String, isWarm: Bool = false) {
    self.init(systemImage: systemImage, title: title, message: message, isWarm: isWarm) { EmptyView() }
  }
}

/// A Settings-style icon: a white symbol on a small rounded square of color.
/// It grows with Dynamic Type.
struct SettingsTile: View {
  let systemImage: String
  let color: Color
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 30

  var body: some View {
    Image(systemName: systemImage)
      .font(.system(size: side * 0.5, weight: .semibold))
      .foregroundStyle(.white)
      .frame(width: side, height: side)
      .background(color.gradient, in: .rect(cornerRadius: side * 0.27, style: .continuous))
      .accessibilityHidden(true)
  }
}

/// A list row label with a `SettingsTile`.
struct TileLabel: View {
  let title: String
  let systemImage: String
  let color: Color

  init(_ title: String, systemImage: String, color: Color) {
    self.title = title
    self.systemImage = systemImage
    self.color = color
  }

  var body: some View {
    Label {
      Text(title)
    } icon: {
      SettingsTile(systemImage: systemImage, color: color)
    }
  }
}

#Preview("Empty state") {
  EmptyState(
    systemImage: "person.badge.plus", title: "Find your friends", message: "Search for someone by their username.",
    isWarm: true)
}
