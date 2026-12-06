#if DEBUG
  import SwiftUI
  import UIKit
  import WhispCore

  enum PreviewData {
    static let account = Account(id: "u-me", name: "Alex Rivera", imageUrl: nil, discordUsername: "alexr")

    static let friends: [Friend] = [
      Friend(id: "u-maya", name: "Maya Chen", imageUrl: nil, streak: 12),
      Friend(id: "u-theo", name: "Theo Park", imageUrl: nil, streak: 4),
      Friend(id: "u-jordan", name: "Jordan Lee", imageUrl: nil, streak: 0),
      Friend(id: "u-priya", name: "Priya Natarajan", imageUrl: nil, streak: 27),
      Friend(id: "u-sam", name: "Sam Okafor", imageUrl: nil, streak: 0),
      Friend(id: "u-ava", name: "Ava Thompson", imageUrl: nil, streak: 2),
      Friend(id: "u-noah", name: "Noah Kim", imageUrl: nil, streak: 0),
      Friend(id: "u-lena", name: "Lena Fischer", imageUrl: nil, streak: 0),
      Friend(id: "u-omar", name: "Omar Haddad", imageUrl: nil, streak: 9),
    ]

    static func inbox(now: Date = .now) -> [InboxItem] {
      [
        InboxItem(
          deliveryId: "d-1", messageId: "m-1", senderId: "u-maya", senderName: "Maya Chen",
          receivedAt: now.addingTimeInterval(-30 * 60), mediaKind: .photo),
        InboxItem(
          deliveryId: "d-2", messageId: "m-2", senderId: "u-maya", senderName: "Maya Chen",
          receivedAt: now.addingTimeInterval(-2 * 60), mediaKind: .photo),
        InboxItem(
          deliveryId: "d-3", messageId: "m-3", senderId: "u-priya", senderName: "Priya Natarajan",
          receivedAt: now.addingTimeInterval(-3 * 3600), mediaKind: .photo),
      ]
    }

    static func outbox(now: Date = .now) -> [OutboxItem] {
      [
        OutboxItem(
          jobId: "j-1", mediaKind: .photo, recipientIds: ["u-theo", "u-ava"], createdAt: now.addingTimeInterval(-20),
          status: .sending(lastError: nil)),
        OutboxItem(
          jobId: "j-2", mediaKind: .photo, recipientIds: ["u-omar"], createdAt: now.addingTimeInterval(-3600),
          status: .blocked(reason: "Omar hasn't opened the new whisp yet, so they have no encryption keys.")),
        OutboxItem(
          jobId: "j-3", mediaKind: .photo, recipientIds: ["u-maya"], createdAt: now.addingTimeInterval(-7200),
          status: .sent),
      ]
    }

    @MainActor
    static var capture: Capture {
      let url = URL.temporaryDirectory.appending(path: "preview-capture.jpg")
      let data = SampleArtwork.photo(seed: 0) ?? Data()
      do { try data.write(to: url, options: .atomic) } catch {
        assertionFailure("Writing the preview capture failed: \(error)")
      }
      return Capture(fileURL: url, image: UIImage(data: data) ?? UIImage(), kind: .photo)
    }
  }

  /// Ready-made app states for previews and snapshot tests.
  enum PreviewEnvironment {
    case signedOut
    case restoring
    case locked
    case signedIn
    case reviewing
    case loadingFriends
    case notImplemented

    @MainActor
    func makeModel() -> AppModel {
      let core = PreviewCore(behavior: self == .notImplemented ? .notImplemented : .working)
      let model = AppModel(
        core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil)
      let signedIn = SessionState.signedIn(account: PreviewData.account)
      switch self {
      case .signedOut:
        model.seedForPreview(session: .signedOut)
      case .restoring:
        model.seedForPreview(session: .unknown)
      case .locked:
        model.seedForPreview(session: .unknown, startupProblem: Problem(CoreError.ProtectedDataUnavailable))
      case .signedIn:
        model.seedForPreview(
          session: signedIn, friends: .loaded(PreviewData.friends), inbox: PreviewData.inbox(),
          outbox: PreviewData.outbox())
      case .reviewing:
        model.seedForPreview(session: signedIn, friends: .loaded(PreviewData.friends), inbox: PreviewData.inbox())
        model.camera.present(PreviewData.capture)
      case .loadingFriends:
        model.seedForPreview(session: signedIn)
      case .notImplemented:
        model.seedForPreview(
          session: signedIn, friends: .failed(Problem(CoreError.NotImplemented(operation: "friends"))))
      }
      return model
    }

    @MainActor
    func viewerModel() -> ViewerModel {
      let item = PreviewData.inbox()[1]
      let core = PreviewCore(behavior: self == .notImplemented ? .notImplemented : .working, latency: .zero)
      return ViewerModel(
        request: ViewerRequest(item: item, senderName: "Maya Chen", senderImageURL: nil), core: core)
    }
  }

  extension View {
    @MainActor
    func previewEnvironment(_ environment: PreviewEnvironment) -> some View {
      let model = environment.makeModel()
      return self.environment(model).environment(model.router)
    }
  }

  /// `-WhispDemo`: the full app on the in-memory core, for the Simulator.
  enum DemoRuntime {
    @MainActor
    static func make() -> AppRuntime {
      let core = PreviewCore()
      let camera = CaptureEngine.hasCamera ? CameraModel.live() : CameraModel(source: .sample)
      let model = AppModel(core: core, sends: InProcessSends(core: core), camera: camera, directories: nil)
      return AppRuntime(model: model, scheduler: nil)
    }
  }
#endif
