import SwiftUI
import WhispCore

@MainActor @Observable
final class NotificationOpening {
  let target: NotificationTarget
  var problem: Problem?

  init(_ target: NotificationTarget) { self.target = target }

  func sender(in model: AppModel) -> Person? {
    guard case .whisp(let id, _) = target, model.account != nil else { return nil }
    let sender = model.person(for: id)
    return sender.isUnknown ? nil : sender
  }

  var isMessage: Bool {
    switch target {
    case .whisp, .groupWhisp: true
    case .friendRequest, .friendAccepted, .replayed, .updateRequired: false
    }
  }
}

/// Cover the whole scene, including any sheet already presented. A second SwiftUI
/// cover would compete with the viewer for presentation when the refresh finishes.
struct NotificationCover: UIViewRepresentable {
  let opening: NotificationOpening
  let model: AppModel
  @Environment(\.push) private var push
  @Environment(\.scenePhase) private var scenePhase

  private var content: OpeningWhisp {
    OpeningWhisp(opening: opening, model: model, push: push, scenePhase: scenePhase)
  }

  func makeUIView(context: Context) -> Anchor {
    let anchor = Anchor()
    anchor.content = content
    return anchor
  }

  func updateUIView(_ anchor: Anchor, context: Context) {
    anchor.content = content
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
  let push: PushCoordinator?
  let scenePhase: ScenePhase

  private func cancel() {
    if model.router.notificationCover === opening { model.cancelNotification() }
  }

  var body: some View {
    if let viewer = model.router.notificationViewer, viewer.opening === opening {
      ViewerScreen(model: ViewerModel(request: viewer.request, core: model.core, onClaimed: push?.dismissViewed))
        .environment(model)
        .environment(model.router)
        .environment(\.scenePhase, scenePhase)
        .id(viewer.request.id)
        .onDisappear { Task { await model.refresh() } }
    } else {
      loading
    }
  }

  private var loading: some View {
    Group {
      if case .whisp = opening.target, opening.problem == nil {
        let sender = opening.sender(in: model)
        ZStack {
          if let sender {
            ViewerBackdrop(sender: sender)
            DecryptingView(sender: sender)
          } else {
            Theme.Ink.deep.ignoresSafeArea()
              .overlay(alignment: .bottom) { Text("Opening whisp").font(.headline).padding(24) }
          }
        }
        .overlay(alignment: .topTrailing) {
          GlassIconButton(systemImage: "xmark", label: "Cancel", size: 44, action: cancel)
            .padding(.horizontal, 16)
            .padding(.top, 23)
        }
      } else {
        status
      }
    }
    .foregroundStyle(.white)
    .environment(\.colorScheme, .dark)
    .accessibilityAction(.escape, cancel)
  }

  private var status: some View {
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
            Text("Opening whisp").font(.headline)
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
  }
}
