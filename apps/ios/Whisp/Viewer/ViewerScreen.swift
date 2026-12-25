import SwiftUI
import WhispCore

/// Full-screen, view-once whisps, story style. Each one decrypts around the
/// sender's face, opens out from its center, and burns away when you tap on. Reply
/// arms the camera for the sender. Leaving the app closes the viewer, and
/// moving on or closing deletes the decrypted file. Every animation here is
/// cosmetic: when a whisp counts as viewed is `ViewerModel`'s business.
struct ViewerScreen: View {
  @State var model: ViewerModel
  @Environment(AppModel.self) private var app
  @Environment(Router.self) private var router
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var scenePhase
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.motionFrozen) private var motionFrozen
  @Environment(\.horizontalSizeClass) private var sizeClass
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?
  /// The photo that was just left, burning away over the next one.
  @State private var burning: BurningFrame?
  /// The last photo is burning; the viewer closes when it's gone.
  @State private var isClosing = false
  @State private var reveals = 0
  @State private var burns = 0
  @State private var replies = 0
  @State private var isLandscape = false
  @State private var slowDelivery: String?

  /// The last photo burns faster than one you tap past, and the cover starts
  /// zooming back into the face part way through, so the ending is one beat.
  private static let lastBurn = 0.45
  private static let zoomBackAt = 0.6

  var body: some View {
    ZStack {
      ViewerBackdrop(sender: model.current.sender)
      ZStack {
        if waitingFor != nil {
          DecryptingView(sender: model.current.sender)
            .transition(.opacity)
        }
        content
      }
      .opacity(isClosing ? 0 : 1)
      .animation(model.canTapToAdvance && !motionFrozen ? Motion.reveal(reduceMotion) : nil, value: model.canTapToAdvance)
      if let burning {
        Burning(
          style: .photo, duration: burning.isLast ? Self.lastBurn : 0.6,
          onFinish: { if self.burning?.id == burning.id { self.burning = nil } }
        ) {
          ViewerPhoto(image: burning.image)
        }
        .ignoresSafeArea()
        .id(burning.id)
      }
      scrims
      if let waitingFor, slowDelivery == waitingFor {
        Text("Still loading")
          .font(.subheadline)
          .foregroundStyle(.white)
          .offset(y: 88)
      }
    }
    .onGeometryChange(for: Bool.self, of: { $0.size.width > $0.size.height }) { isLandscape = $0 }
    .overlay(alignment: .top) { header }
    .overlay(alignment: .bottom) { footer }
    .contentShape(.rect)
    .task(id: waitingFor) {
      slowDelivery = nil
      guard let waitingFor else { return }
      do { try await Task.sleep(for: .seconds(3)) } catch { return }
      slowDelivery = waitingFor
    }
    .onTapGesture { next() }
    .accessibilityAction(.escape) { close() }
    .accessibilityAction(.magicTap) { next() }
    .accessibilityActions {
      if model.canTapToAdvance && !model.isLast { Button("Next") { next() } }
      if let target = replyTarget { Button("Reply") { reply(to: target) } }
      Button("Close") { close() }
    }
    .task { await model.open() }
    .onChange(of: model.canTapToAdvance) { _, ready in
      guard ready, case .showing(let media) = model.phase else { return }
      switch media {
      case .photo: revealed(kind: "Photo")
      case .video: revealed(kind: "Video")
      }
    }
    .onChange(of: scenePhase) { _, phase in
      if phase != .active { close() }
    }
    .onDisappear { Task { await model.close() } }
    .statusBarHidden()
    .persistentSystemOverlays(.hidden)
    .environment(\.colorScheme, .dark)
    .sensoryFeedback(.selection, trigger: model.index)
    .sensoryFeedback(.impact(flexibility: .soft, intensity: 0.6), trigger: reveals)
    .sensoryFeedback(.impact(flexibility: .solid, intensity: 0.4), trigger: burns)
    .sensoryFeedback(.impact(weight: .medium), trigger: replies)
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in close() }
  }

  @ViewBuilder
  private var content: some View {
    switch model.phase {
    case .opening:
      Color.clear
        .task(id: model.index) { await watchForDelay() }
    case .showing(.photo(let image)):
      let deliveryId = model.current.item.deliveryId
      ViewerPhoto(image: image)
        .modifier(ViewerReveal(ready: model.canTapToAdvance))
        .ignoresSafeArea()
        .accessibilityElement()
        .accessibilityLabel("Photo from \(model.current.sender.name)")
        .accessibilityAddTraits(.isImage)
        // The image was decoded before this view exists, so appearing means
        // it is being displayed. Acknowledge only now.
        .onAppear {
          Task { await model.didDisplay(deliveryId) }
        }
        .id(deliveryId)
    case .showing(.video(let url, _)):
      // Captured now: a late ready callback acknowledges this video, never its successor.
      let deliveryId = model.current.item.deliveryId
      LoopingVideo(
        url: url, isPlaying: scenePhase == .active && reporting == nil && blocking == nil,
        fits: sizeClass == .regular || isLandscape,
        onReadyForDisplay: { Task { await model.didDisplay(deliveryId) } },
        onProgress: { model.updateProgress($0, for: deliveryId) },
        onFailure: { model.videoFailed(deliveryId) }
      )
      .modifier(ViewerReveal(ready: model.canTapToAdvance))
      .ignoresSafeArea()
      .accessibilityElement()
      .accessibilityLabel("Video from \(model.current.sender.name)")
      .accessibilityAddTraits(.startsMediaSession)
      .task(id: deliveryId) { await watchForDelay() }
      .id(deliveryId)
    case .failed(let problem):
      ProblemCard(problem: problem, systemImage: problem == FailureCopy.alreadyOpened ? "flame" : nil) {
        VStack(spacing: 12) {
          // Trying again can help: it leads. Then moving on, and Reply.
          if model.canRetry {
            Button {
              Task { await model.retry() }
            } label: {
              Label("Try Again", systemImage: "arrow.clockwise").font(.headline).frame(maxWidth: .infinity)
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.mediaAction)
            .foregroundStyle(Theme.onMediaAction)
          }
          HStack(spacing: 12) {
            Button(model.isLast ? "Close" : model.canSkipForNow ? "Skip for now" : "Next") {
              if model.isLast { close() } else { Task { _ = await model.skipFailed() } }
            }
            .font(.headline)
            .buttonStyle(.glass)
            if let target = replyTarget {
              let button = Button {
                reply(to: target)
              } label: {
                Label("Reply", systemImage: "arrowshape.turn.up.left.fill").font(.headline)
              }
              // One filled action per card: Try again when it's there.
              if model.canRetry {
                button.buttonStyle(.glass)
              } else {
                button.buttonStyle(.glassProminent).tint(Theme.mediaAction).foregroundStyle(Theme.onMediaAction)
              }
            }
          }
        }
        .controlSize(.large)
      }
      .padding(24)
    case .closed:
      EmptyView()
    }
  }

  /// Keeps the header and footer legible over bright media.
  private var scrims: some View {
    VStack(spacing: 0) {
      LinearGradient(
        stops: [.init(color: .black.opacity(0.55), location: 0), .init(color: .black.opacity(0.3), location: 0.6), .init(color: .clear, location: 1)],
        startPoint: .top, endPoint: .bottom
      )
      .frame(height: 200)
      Spacer(minLength: 0)
      LinearGradient(colors: [.clear, .black.opacity(0.45)], startPoint: .top, endPoint: .bottom)
        .frame(height: 160)
    }
    .ignoresSafeArea()
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }

  private func watchForDelay() async {
    do { try await Task.sleep(for: .seconds(15)) } catch { return }
    model.reportSlowViewer()
  }

  private var isOpening: Bool { waitingFor != nil }

  private var waitingFor: String? {
    switch model.phase {
    case .opening, .showing: model.canTapToAdvance ? nil : model.current.item.deliveryId
    case .failed, .closed: nil
    }
  }

  private var isFailed: Bool {
    if case .failed = model.phase { true } else { false }
  }

  private var header: some View {
    VStack(spacing: 12) {
      // The fuse row keeps its height when there is no fuse, so the chrome
      // never shifts between whisps.
      let showsFuse = model.showsFuse
      // Reads playback progress itself, so video ticks redraw the fuse, not the viewer.
      LiveFuse(model: model, burning: !isFailed)
        .opacity(showsFuse ? 1 : 0)
        .accessibilityHidden(!showsFuse)
      GlassEffectContainer(spacing: 12) {
        HStack(spacing: 12) {
          HStack(spacing: 10) {
            // While decrypting, the big face in the middle is the sender; the
            // small one arrives with the whisp.
            Avatar(model.current.sender, size: 32)
              .scaleEffect(isOpening && !reduceMotion ? 0.5 : 1)
              .opacity(isOpening ? 0 : 1)
              .animation(Motion.reveal(reduceMotion), value: isOpening)
            VStack(alignment: .leading, spacing: 0) {
              Text(model.current.sender.name)
                .font(.headline)
                .lineLimit(1)
              Group {
                if let groupId = model.current.item.groupId {
                  Text("\(RelativeTime.short(model.current.item.receivedAt)) in \(app.groupName(for: groupId))")
                } else {
                  Text(RelativeTime.short(model.current.item.receivedAt))
                }
              }
              .font(.caption)
              .foregroundStyle(.white.opacity(0.7))
              .lineLimit(1)
            }
          }
          .padding(.leading, 6)
          .padding(.trailing, 16)
          .padding(.vertical, 6)
          .glassEffect(.regular, in: .capsule)
          .accessibilityElement(children: .combine)
          Spacer(minLength: 0)
          Menu {
            let subject = SafetySubject(id: model.current.sender.id, name: model.current.sender.name)
            Button("Report", systemImage: "flag") { reporting = subject }
            Button("Block", systemImage: "hand.raised", role: .destructive) { blocking = subject }
          } label: {
            Image(systemName: "ellipsis")
              .font(.system(size: 17, weight: .semibold))
              .frame(width: 28, height: 28)
          }
          .buttonStyle(.glass)
          .buttonBorderShape(.circle)
          .accessibilityLabel("More options for \(model.current.sender.name)")
          GlassIconButton(systemImage: "xmark", label: "Close", size: 44) { close() }
        }
      }
    }
    .padding(.horizontal, 16)
    .padding(.top, 8)
    .foregroundStyle(.white)
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
  }

  @ViewBuilder
  private var footer: some View {
    if !isFailed, !isClosing {
      GlassEffectContainer(spacing: 10) {
        HStack(spacing: 10) {
          if model.canTapToAdvance {
            // A hint, not a control: quiet glass that stays legible on a
            // bright photo and never competes with Reply.
            Label(model.isLast ? "Viewing once · tap to close" : "Viewing once · tap for next", systemImage: "eye")
              .font(.footnote.weight(.medium))
              .foregroundStyle(.white.opacity(0.9))
              .lineLimit(1)
              .padding(.horizontal, 14)
              .frame(minHeight: 36)
              .glassEffect(.regular, in: .capsule)
              .accessibilityHidden(true)
          }
          Spacer(minLength: 0)
          if let target = replyTarget {
            Button {
              reply(to: target)
            } label: {
              Label("Reply", systemImage: "arrowshape.turn.up.left.fill")
                .font(.subheadline.weight(.bold))
                .foregroundStyle(Theme.onMediaAction)
                .padding(.horizontal, 4)
            }
            .buttonStyle(.glassProminent)
            .controlSize(.large)
            .tint(Theme.mediaAction)
            .accessibilityHint("Takes a photo for \(model.current.sender.name)")
          }
        }
      }
      .padding(.horizontal, 16)
      .padding(.bottom, 8)
      .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    }
  }

  // MARK: Actions

  private func revealed(kind: String) {
    reveals += 1
    let count = model.request.entries.count
    let position = count > 1 ? ", whisp \(model.index + 1) of \(count)" : ""
    AccessibilityNotification.Announcement("\(kind) from \(model.current.sender.name)\(position)").post()
  }

  /// Burns the photo being left (never delaying the next one), then moves on
  /// or, after the last, closes once it has burned.
  private func next() {
    guard !isClosing, model.canTapToAdvance else { return }
    if case .showing(.photo(let image)) = model.phase {
      burning = BurningFrame(image: image, isLast: model.isLast)
      burns += 1
    }
    guard !model.isLast else {
      if burning != nil {
        isClosing = true
        Task {
          let burn = reduceMotion ? Motion.burnDuration(true) : Self.lastBurn * Self.zoomBackAt
          do { try await Task.sleep(for: .seconds(burn)) } catch { return }
          close()
        }
      } else {
        close()
      }
      return
    }
    Task { _ = await model.advance() }
  }

  private var replyTarget: SendTarget? {
    guard model.canTapToAdvance || (isFailed && !model.canSkipForNow) else { return nil }
    return model.current.replyTarget(friendIds: Set((app.friends.value ?? []).map(\.id)))
  }

  private func reply(to target: SendTarget) {
    replies += 1
    Task { await model.close() }
    router.compose(to: target)
  }

  private func close() {
    Task { await model.close() }
    if router.notificationViewer?.request.id == model.request.id {
      router.viewer = nil
    } else {
      dismiss()
    }
  }
}

/// A photo that has just left, burning away.
private struct BurningFrame: Identifiable {
  let id = UUID()
  let image: UIImage
  let isLast: Bool
}

/// Keep the player mounted while it prepares its first frame. Only the
/// current delivery's display callback opens the mask.
private struct ViewerReveal: ViewModifier {
  let ready: Bool
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  func body(content: Content) -> some View {
    content
      .clipShape(RevealCircle(progress: ready || reduceMotion ? 1 : 0))
      .opacity(ready || !reduceMotion ? 1 : 0)
      .accessibilityHidden(!ready)
  }
}

struct RevealCircle: Shape {
  var progress: CGFloat

  var animatableData: CGFloat {
    get { progress }
    set { progress = newValue }
  }

  func path(in rect: CGRect) -> Path {
    guard progress > 0 else { return Path() }
    guard progress < 1 else { return Path(rect) }
    let diameter = hypot(rect.width, rect.height) * progress
    return Path(ellipseIn: CGRect(x: rect.midX - diameter / 2, y: rect.midY - diameter / 2, width: diameter, height: diameter))
  }
}

/// A photo edge to edge. On iPad, or when it is turned the other way from
/// the screen (a portrait photo in landscape), it fits over a blurred fill
/// copy of itself instead of cropping what the sender framed or letterboxing
/// in black.
private struct ViewerPhoto: View {
  let image: UIImage
  @Environment(\.horizontalSizeClass) private var sizeClass

  var body: some View {
    GeometryReader { proxy in
      let screenIsWide = proxy.size.width > proxy.size.height
      let photoIsWide = image.size.width > image.size.height
      if sizeClass == .regular || screenIsWide != photoIsWide {
        // The fill copy is an overlay of a clear frame, so its larger size
        // never widens the stack and pushes the fitted photo out of view.
        ZStack {
          Color.clear.overlay {
            Image(uiImage: image).resizable().scaledToFill().blur(radius: 60).brightness(-0.2)
          }
          .clipped()
          Image(uiImage: image).resizable().scaledToFit()
        }
        .frame(width: proxy.size.width, height: proxy.size.height)
      } else {
        Image(uiImage: image).resizable().scaledToFill()
          .frame(width: proxy.size.width, height: proxy.size.height)
      }
    }
    .clipped()
  }
}

/// The sender's palette, blurred and deep: never a flat black screen, and
/// dark enough that a burn's glow over it reads as ember, not pink.
struct ViewerBackdrop: View {
  let sender: Person

  var body: some View {
    let palette = Avatar.palettes[Avatar.stableIndex(sender.name, count: Avatar.palettes.count)]
    Avatar.mesh(sender.isUnknown ? [Color(.systemGray3), Color(.systemGray)] : palette)
      .blur(radius: 60)
      .overlay(Theme.Ink.deep.opacity(0.7))
      .ignoresSafeArea()
      .accessibilityHidden(true)
  }
}

/// Opening: the sender's face inside a fast-turning accent ring, locked, its
/// glow faint because the viewer is always dark.
struct DecryptingView: View {
  let sender: Person

  var body: some View {
    ZStack {
      AmbientClock { t in
        Circle()
          .strokeBorder(
            AngularGradient(
              colors: [Theme.signal, Theme.signalLight, Theme.signal.opacity(0.35), Theme.signal], center: .center,
              angle: .radians(t / 2.6 * 2 * .pi)),
            lineWidth: 4)
          .shadow(color: Theme.signal.opacity(0.25), radius: 14)
      }
      .frame(width: 110, height: 110)
      Avatar(sender, size: 96)
    }
    .overlay(alignment: .bottomTrailing) {
      Image(systemName: "lock.fill")
        .font(.system(size: 13, weight: .bold))
        .foregroundStyle(.white)
        .frame(width: 30, height: 30)
        .glassEffect(.regular.tint(Theme.signal), in: .circle)
        .offset(x: 2, y: 2)
    }
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("Decrypting a whisp from \(sender.name)")
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .ignoresSafeArea()
  }
}

/// The fuse for the viewer's current whisp, observing `progress` on its own.
private struct LiveFuse: View {
  let model: ViewerModel
  let burning: Bool

  var body: some View {
    Fuse(count: model.request.entries.count, index: model.index, progress: model.progress, burning: burning)
  }
}

/// Progress segments; the active one burns like a fuse, with a spark at its
/// head (hidden with Reduce Motion).
private struct Fuse: View {
  let count: Int
  let index: Int
  let progress: Double
  /// False on a failed or already-opened whisp: nothing is burning, no spark.
  var burning = true

  var body: some View {
    HStack(spacing: 4) {
      ForEach(0..<count, id: \.self) { segment in
        Capsule()
          .fill(.white.opacity(0.25))
          .overlay(alignment: .leading) {
            GeometryReader { proxy in
              let fill = segment < index ? 1 : segment > index ? 0 : max(0.04, progress)
              Capsule()
                .fill(.white)
                .frame(width: proxy.size.width * fill)
                .overlay(alignment: .trailing) {
                  if burning, segment == index, fill < 1 { Spark().offset(x: 3) }
                }
            }
          }
          .frame(height: 3)
      }
    }
    .accessibilityElement()
    .accessibilityLabel("whisp \(index + 1) of \(count)")
  }
}

private struct Spark: View {
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    if !reduceMotion {
      AmbientClock { t in
        let flicker = Int(t / 0.14) % 2 == 0 ? 1.0 : 0.8
        Circle()
          .fill(RadialGradient(colors: [.white, .white.opacity(0.45), .clear], center: .center, startRadius: 0, endRadius: 5))
          .frame(width: 10, height: 10)
          .blur(radius: 1)
          .opacity(flicker)
      }
      .frame(width: 10, height: 10)
      .accessibilityHidden(true)
    }
  }
}

#if DEBUG
  #Preview("Viewer") {
    ViewerScreen(model: PreviewEnvironment.signedIn.viewerModel())
      .previewEnvironment(.signedIn)
  }

  #Preview("Viewer, failed") {
    ViewerScreen(model: PreviewEnvironment.notImplemented.viewerModel())
      .previewEnvironment(.signedIn)
  }
#endif
