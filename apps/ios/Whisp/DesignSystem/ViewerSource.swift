import SwiftUI

extension EnvironmentValues {
  /// The namespace the viewer's zoom transition matches avatars in (owned by
  /// `MainTabView`); nil outside the signed-in shell.
  @Entry var viewerNamespace: Namespace.ID?
}

extension View {
  /// Registers this avatar as a place the viewer can zoom out of and back
  /// into. Pair it with `router.view(_:from:)` using the same `id`.
  func viewerSource(_ id: String) -> some View {
    modifier(ViewerSourceModifier(id: id))
  }
}

private struct ViewerSourceModifier: ViewModifier {
  let id: String
  @Environment(\.viewerNamespace) private var namespace

  func body(content: Content) -> some View {
    if let namespace {
      content.matchedTransitionSource(id: id, in: namespace) { $0.clipShape(.rect(cornerRadius: 999)) }
    } else {
      content
    }
  }
}
