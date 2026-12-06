import SwiftUI

extension EnvironmentValues {
  /// The namespace the viewer's zoom transition matches avatars in (owned by
  /// `MainTabView`); nil outside the signed-in shell.
  @Entry var viewerNamespace: Namespace.ID?
}

extension View {
  /// Registers this avatar as a place the viewer can zoom out of and back
  /// into. Pair it with `router.view(_:from:)` using the same `id`.
  /// `cornerRadius` is half the view's height for a circle or capsule: the
  /// source's clip must not exceed that, or the source draws nothing.
  func viewerSource(_ id: String, cornerRadius: CGFloat) -> some View {
    modifier(ViewerSourceModifier(id: id, cornerRadius: cornerRadius))
  }
}

private struct ViewerSourceModifier: ViewModifier {
  let id: String
  let cornerRadius: CGFloat
  @Environment(\.viewerNamespace) private var namespace

  func body(content: Content) -> some View {
    if let namespace {
      content.matchedTransitionSource(id: id, in: namespace) { $0.clipShape(.rect(cornerRadius: cornerRadius)) }
    } else {
      content
    }
  }
}
