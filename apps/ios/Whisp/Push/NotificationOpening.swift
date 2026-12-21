import SwiftUI
import WhispCore

@MainActor @Observable
final class NotificationOpening {
  let target: NotificationTarget
  var problem: Problem?

  init(_ target: NotificationTarget) { self.target = target }

  var isMessage: Bool {
    switch target {
    case .whisp, .groupWhisp: true
    case .friendRequest, .friendAccepted: false
    }
  }
}

/// Cover the whole scene, including any sheet already presented. A second SwiftUI
/// cover would compete with the viewer for presentation when the refresh finishes.
struct NotificationCover: UIViewRepresentable {
  let opening: NotificationOpening
  let model: AppModel

  func makeUIView(context: Context) -> Anchor {
    let anchor = Anchor()
    anchor.content = OpeningWhisp(opening: opening, model: model)
    return anchor
  }

  func updateUIView(_ anchor: Anchor, context: Context) {
    anchor.content = OpeningWhisp(opening: opening, model: model)
  }

  final class Anchor: UIView {
    private var cover: UIWindow?
    var content: OpeningWhisp? {
      didSet {
        if let host = cover?.rootViewController as? UIHostingController<OpeningWhisp>, let content {
          host.rootView = content
        }
      }
    }

    override func didMoveToWindow() {
      super.didMoveToWindow()
      cover?.isHidden = true
      cover = nil
      guard let scene = window?.windowScene, let content else { return }
      let overlay = UIWindow(windowScene: scene)
      overlay.windowLevel = .normal + 1
      overlay.rootViewController = UIHostingController(rootView: content)
      overlay.accessibilityViewIsModal = true
      overlay.isHidden = false
      cover = overlay
    }
  }
}

struct OpeningWhisp: View {
  let opening: NotificationOpening
  let model: AppModel

  private func cancel() {
    if model.router.opening === opening { model.cancelNotification() }
  }

  var body: some View {
    ZStack {
      AmbientBackground()
      ScrollView {
        VStack(spacing: 16) {
          if let problem = opening.problem {
            Text("Couldn’t open this whisp").font(.headline)
            Text(problem.message)
            Button("Try Again") {
              if model.router.opening === opening { model.open(opening.target) }
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.mediaAction)
            .foregroundStyle(Theme.onMediaAction)
          } else {
            ProgressView().controlSize(.large)
            Text("Opening whisp…").font(.headline)
          }
          Button("Cancel", action: cancel).buttonStyle(.glass)
        }
        .padding(24)
        .multilineTextAlignment(.center)
        .frame(maxWidth: 420)
      }
      .defaultScrollAnchor(.center, for: .alignment)
      .scrollBounceBehavior(.basedOnSize)
    }
    .foregroundStyle(.white)
    .environment(\.colorScheme, .dark)
    .accessibilityAction(.escape, cancel)
  }
}
