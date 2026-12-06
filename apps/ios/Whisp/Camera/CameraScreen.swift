@preconcurrency import AVFoundation
import AVKit
import SwiftUI
import UIKit
import WhispCore

/// Camera-first home: full-bleed viewfinder and Liquid Glass controls. Tap
/// the shutter for a photo, hold it for a video (drag up to zoom). The review
/// state adds captions, saving, and sending; the shutter morphs into the
/// send button.
struct CameraScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.openURL) private var openURL
  @Environment(\.scenePhase) private var scenePhase
  @Namespace private var glass
  @State private var picking: Capture?
  @State private var problem: Problem?
  @State private var toast: Toast?
  @State private var frontFlash = false
  @State private var captions: [Caption] = []
  @State private var editingCaption: Caption.ID?
  @State private var canvas: CGSize = .zero
  @State private var isPreparing = false
  /// Zoom when the current pinch began.
  @State private var pinchBase: CGFloat?

  private var camera: CameraModel { model.camera }

  /// The camera runs only while it is on screen.
  private var cameraShouldRun: Bool {
    router.tab == .camera && router.viewer == nil && scenePhase != .background && model.onboardingComplete
  }

  var body: some View {
    ZStack {
      viewfinder
      if frontFlash {
        Color.white.ignoresSafeArea().transition(.opacity)
      }
      controls
    }
    .background(.black)
    .environment(\.colorScheme, .dark)
    .toolbarVisibility(camera.capture == nil && !camera.isRecording ? .automatic : .hidden, for: .tabBar)
    .overlay(alignment: .top) { ToastView(toast: $toast) }
    .sheet(item: $picking) { capture in
      SendSheet(capture: capture, initialTarget: router.target) { (target) throws(Problem) -> Bool in
        try await send(capture, to: target)
      }
    }
    .sendGatePrompt(model.sendGate, isActive: picking == nil)
    .task(id: cameraShouldRun) {
      if cameraShouldRun { await camera.start() } else { await camera.stop() }
    }
    .onChange(of: camera.capture?.id) { _, _ in
      captions = []
      editingCaption = nil
    }
    .onChange(of: camera.recordingProblem) { _, problem in
      if let problem {
        self.problem = problem
        camera.clearRecordingProblem()
      }
    }
    .sensoryFeedback(.impact(weight: .medium), trigger: camera.shutterCount)
    .sensoryFeedback(.start, trigger: camera.isRecording) { _, recording in recording }
    .problemAlert($problem)
  }

  // MARK: Viewfinder

  @ViewBuilder
  private var viewfinder: some View {
    Color.black
      .overlay {
        if let capture = camera.capture {
          media(capture).transition(.opacity)
        } else {
          switch camera.source {
          case .live(let engine):
            switch camera.status {
            case .idle, .starting, .running:
              CameraPreview(session: engine.session) { point in camera.focus(at: point) }
            case .denied, .unavailable, .failed: AmbientBackground()
            }
          case .sample:
            SampleArtwork.Scene(seed: 0)
              .accessibilityLabel("Sample viewfinder")
          }
        }
      }
      .clipped()
      .overlay {
        if camera.capture != nil {
          CaptionEditor(captions: $captions, editing: $editingCaption)
        }
      }
      .onGeometryChange(for: CGSize.self, of: \.size) { canvas = $0 }
      .ignoresSafeArea()
      .onTapGesture(count: 2) {
        guard camera.capture == nil else { return }
        Task { await camera.flip() }
      }
      .simultaneousGesture(pinchToZoom, isEnabled: camera.capture == nil)
      // Volume buttons and Camera Control take a photo (Expo `useVolumeKeyShutter`).
      // The photo output plays its own shutter sound.
      .onCameraCaptureEvent(
        isEnabled: cameraShouldRun && camera.capture == nil && !camera.isRecording, defaultSoundDisabled: true
      ) { event in
        if event.phase == .ended { Task { await shoot() } }
      }
  }

  private var pinchToZoom: some Gesture {
    MagnifyGesture()
      .onChanged { value in
        let base = pinchBase ?? camera.zoom
        pinchBase = base
        camera.setZoom(base * value.magnification)
      }
      .onEnded { _ in pinchBase = nil }
  }

  @ViewBuilder
  private func media(_ capture: Capture) -> some View {
    switch capture.media {
    case .photo(let image):
      Image(uiImage: image)
        .resizable()
        .scaledToFill()
        .accessibilityLabel("Your photo")
    case .video:
      LoopingVideo(url: capture.fileURL, isPlaying: picking == nil && scenePhase == .active)
        .accessibilityElement()
        .accessibilityLabel("Your video")
        .accessibilityAddTraits(.startsMediaSession)
    }
  }

  // MARK: Controls

  private var controls: some View {
    VStack(spacing: 0) {
      topBar
      Spacer()
      if camera.capture == nil { statusCard }
      Spacer()
      bottomBar
    }
    .padding(.horizontal, 20)
    .padding(.bottom, 12)
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    .animation(.glass(reduceMotion: reduceMotion), value: camera.capture?.id)
    .animation(.glass(reduceMotion: reduceMotion), value: camera.isRecording)
    .animation(.glass(reduceMotion: reduceMotion), value: editingCaption)
    .animation(.glass(reduceMotion: reduceMotion), value: model.unreadCount)
    .animation(.glass(reduceMotion: reduceMotion), value: router.target)
  }

  private var topBar: some View {
    GlassEffectContainer(spacing: 12) {
      HStack(alignment: .top) {
        if camera.capture != nil {
          GlassIconButton(systemImage: "xmark", label: camera.capture?.kind == .video ? "Discard video" : "Discard photo") {
            withAnimation(.glass(reduceMotion: reduceMotion)) { camera.discard() }
          }
          .glassEffectID("leading", in: glass)
        } else if camera.isRecording, let started = camera.recordingStarted {
          RecordingTimer(started: started).glassEffectID("leading", in: glass)
        } else if model.unreadCount > 0 {
          inboxPill.glassEffectID("leading", in: glass)
        }
        Spacer()
        if camera.capture != nil, editingCaption == nil {
          VStack(spacing: 12) {
            GlassIconButton(systemImage: "textformat", label: "Add caption") {
              let caption = Caption(y: CaptionStyle.clampedY(0.4, text: "", canvas: canvas))
              captions.append(caption)
              editingCaption = caption.id
            }
            GlassIconButton(systemImage: "square.and.arrow.down", label: "Save to Photos") {
              Task { await save() }
            }
            .disabled(isPreparing)
          }
          .transition(.opacity)
        } else if camera.capture == nil, camera.status == .running, !camera.isRecording {
          VStack(spacing: 12) {
            if camera.hasFlash || camera.position == .front {
              GlassIconButton(
                systemImage: camera.flash.systemImage, label: "Flash", value: camera.flash.accessibilityValue
              ) {
                camera.flash = camera.flash.next
              }
            }
            GlassIconButton(systemImage: "arrow.trianglehead.2.clockwise.rotate.90", label: "Flip camera") {
              Task { await camera.flip() }
            }
          }
          .transition(.opacity)
        }
      }
    }
    .padding(.top, 8)
  }

  private var inboxPill: some View {
    Button {
      router.tab = .friends
    } label: {
      HStack(spacing: 8) {
        Circle().fill(Theme.ember).frame(width: 10, height: 10)
        Text(model.unreadCount == 1 ? "1 new whisp" : "\(model.unreadCount) new whisps")
          .font(.subheadline.weight(.semibold))
      }
      .foregroundStyle(.white)
      .padding(.horizontal, 16)
      .frame(minHeight: 44)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    .accessibilityHint("Opens your friends list")
  }

  @ViewBuilder
  private var statusCard: some View {
    switch camera.status {
    case .denied:
      ProblemCard(
        problem: Problem(
          kind: .failure, title: "Camera access is off",
          message: "Allow camera access in Settings to take photos and videos for your friends.")
      ) {
        Button("Open Settings") {
          if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
        }
        .buttonStyle(.glassProminent)
      }
    case .unavailable:
      ProblemCard(
        problem: Problem(
          kind: .failure, title: "No camera available",
          message: "This device doesn't have a camera whisp can use."))
    case .failed(let problem):
      ProblemCard(problem: problem) {
        Button("Try Again") { Task { await camera.start() } }
          .buttonStyle(.glass)
      }
    case .idle, .starting, .running:
      EmptyView()
    }
  }

  private var bottomBar: some View {
    GlassEffectContainer(spacing: 24) {
      VStack(spacing: 16) {
        if camera.capture == nil, !camera.isRecording, let target = router.target {
          targetChip(target)
        }
        HStack {
          if camera.capture != nil {
            Spacer()
            if editingCaption != nil {
              Button("Done") {
                captions.removeAll(where: \.isEmpty)
                editingCaption = nil
              }
              .buttonStyle(.glassProminent)
              .controlSize(.large)
              .glassEffectID("primary", in: glass)
            } else {
              sendButton.glassEffectID("primary", in: glass)
            }
          } else {
            ShutterButton(camera: camera, reduceMotion: reduceMotion) { await shoot() } onProblem: { problem = $0 }
              .glassEffectID("primary", in: glass)
              .disabled(camera.status != .running)
          }
        }
      }
    }
  }

  private func targetChip(_ target: SendTarget) -> some View {
    Button {
      router.target = nil
    } label: {
      HStack(spacing: 8) {
        Image(systemName: target.isGroup ? "person.3.fill" : "paperplane.fill")
        Text("To \(model.summary(of: target))").lineLimit(1)
        Image(systemName: "xmark").font(.caption.weight(.bold)).foregroundStyle(.secondary)
      }
      .font(.subheadline.weight(.semibold))
      .foregroundStyle(.white)
      .padding(.horizontal, 14)
      .frame(minHeight: 38)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    .accessibilityLabel("Sending to \(model.summary(of: target))")
    .accessibilityHint("Clears the recipient")
  }

  private var sendButton: some View {
    Button {
      guard let capture = camera.capture else { return }
      if let target = router.target {
        Task { await sendDirectly(capture, to: target) }
      } else {
        picking = capture
      }
    } label: {
      HStack(spacing: 10) {
        if isPreparing {
          ProgressView().tint(.white)
        } else {
          Text(sendTitle)
          Image(systemName: "paperplane.fill")
        }
      }
      .font(.headline)
      .padding(.horizontal, 10)
      .padding(.vertical, 8)
    }
    .buttonStyle(.glassProminent)
    .buttonBorderShape(.capsule)
    .controlSize(.large)
    .tint(Theme.ember)
    .disabled(isPreparing)
  }

  private var sendTitle: String {
    router.target.map { "Send to \(model.summary(of: $0))" } ?? "Send to"
  }

  // MARK: Actions

  private func shoot() async {
    guard camera.position == .front, camera.flash == .on else { return await capturePhoto() }
    // Screen flash: a white screen at full brightness lights the subject.
    guard !frontFlash else { return }
    let screen = UIApplication.shared.connectedScenes.lazy.compactMap { ($0 as? UIWindowScene)?.screen }.first
    let brightness = screen?.brightness
    frontFlash = true
    screen?.brightness = 1
    defer {
      if let screen, let brightness { screen.brightness = brightness }
      withAnimation(.easeOut(duration: 0.25)) { frontFlash = false }
    }
    // Let the overlay and brightness reach the display before the exposure.
    do { try await Task.sleep(for: .milliseconds(150)) } catch { return }
    await capturePhoto()
  }

  private func capturePhoto() async {
    do {
      try await camera.shoot()
    } catch {
      problem = Problem(error)
    }
  }

  /// Draws the captions in, then queues the result. The original capture is
  /// kept until the send is queued, so backing out keeps the captions editable.
  private func send(_ capture: Capture, to target: SendTarget) async throws(Problem) -> Bool {
    isPreparing = true
    defer { isPreparing = false }
    let rendered: Capture
    do {
      rendered = try await CaptionRenderer.render(capture, captions: captions, canvas: canvas)
    } catch {
      throw Problem(error)
    }
    defer { if rendered.fileURL != capture.fileURL { CaptureStore.remove(rendered.fileURL) } }
    guard try await model.send(rendered, to: target) else { return false }
    showToast(Toast(text: "Sending to \(model.summary(of: target))", systemImage: "paperplane.fill"))
    return true
  }

  private func sendDirectly(_ capture: Capture, to target: SendTarget) async {
    do {
      _ = try await send(capture, to: target)
    } catch {
      problem = Problem(error)
    }
  }

  private func save() async {
    guard let capture = camera.capture else { return }
    isPreparing = true
    defer { isPreparing = false }
    do {
      let rendered = try await CaptionRenderer.render(capture, captions: captions, canvas: canvas)
      defer { if rendered.fileURL != capture.fileURL { CaptureStore.remove(rendered.fileURL) } }
      try await PhotoLibrary.save(rendered)
      showToast(Toast(text: "Saved to Photos", systemImage: "checkmark.circle.fill"))
    } catch {
      problem = Problem(error)
    }
  }

  private func showToast(_ value: Toast) {
    withAnimation(.glass(reduceMotion: reduceMotion)) { toast = value }
  }
}

extension SendTarget {
  var isGroup: Bool {
    if case .group = self { true } else { false }
  }
}

/// Tap for a photo; hold for a video (200 ms, as in Expo), drag up to zoom.
private struct ShutterButton: View {
  let camera: CameraModel
  let reduceMotion: Bool
  let takePhoto: () async -> Void
  let onProblem: (Problem) -> Void

  @Environment(\.isEnabled) private var isEnabled
  @State private var pressStart: Date?
  @State private var holdTask: Task<Void, Never>?
  @State private var zoomBase: CGFloat = 1

  private static let holdDelay: Duration = .milliseconds(200)
  private static let size: CGFloat = 84

  var body: some View {
    ZStack {
      if let started = camera.recordingStarted {
        TimelineView(.animation) { context in
          let progress = context.date.timeIntervalSince(started) / CaptureEngine.maxRecordingDuration.seconds
          Circle()
            .trim(from: 0, to: min(1, progress))
            .stroke(.red, style: StrokeStyle(lineWidth: 6, lineCap: .round))
            .rotationEffect(.degrees(-90))
        }
        .padding(3)
        Circle().fill(.red).padding(camera.isRecording ? 26 : 9)
      } else {
        Circle().strokeBorder(.white, lineWidth: 5).padding(9)
      }
    }
    .frame(width: Self.size, height: Self.size)
    .scaleEffect(pressStart != nil && !reduceMotion ? (camera.isRecording ? 1.15 : 0.92) : 1)
    .animation(.snappy(duration: 0.2), value: pressStart != nil)
    .animation(.snappy(duration: 0.2), value: camera.isRecording)
    .contentShape(.circle)
    .glassEffect(.clear.interactive(), in: .circle)
    .gesture(press, isEnabled: isEnabled)
    .accessibilityElement()
    .accessibilityLabel(camera.isRecording ? "Stop recording" : "Take photo")
    .accessibilityHint(camera.isRecording ? "" : "Use the Record Video action to record a video")
    .accessibilityAddTraits(.isButton)
    .accessibilityAction {
      if camera.isRecording {
        Task { await camera.stopRecording() }
      } else {
        Task { await takePhoto() }
      }
    }
    .accessibilityAction(named: "Record video") {
      guard !camera.isRecording else { return }
      Task { await record() }
    }
  }

  private var press: some Gesture {
    DragGesture(minimumDistance: 0, coordinateSpace: .global)
      .onChanged { value in
        if pressStart == nil {
          pressStart = .now
          zoomBase = camera.zoom
          holdTask = Task {
            do { try await Task.sleep(for: Self.holdDelay) } catch { return }
            guard !Task.isCancelled else { return }
            await record()
          }
        }
        if camera.isRecording {
          // 200 pt upward covers the zoom range, like the Expo shutter.
          let lift = max(0, -value.translation.height)
          camera.setZoom(zoomBase * (1 + lift / 200 * 4))
        }
      }
      .onEnded { _ in
        let started = pressStart
        pressStart = nil
        holdTask?.cancel()
        holdTask = nil
        let isTap = started.map { Date.now.timeIntervalSince($0) < 0.2 } ?? false
        if isTap, !camera.isRecording {
          Task { await takePhoto() }
        } else {
          // Also stops a recording that is still starting (microphone prompt).
          Task { await camera.stopRecording() }
        }
      }
  }

  private func record() async {
    do {
      try await camera.startRecording()
    } catch {
      onProblem(Problem(error))
    }
  }
}

/// Red dot and elapsed time while recording.
private struct RecordingTimer: View {
  let started: Date

  var body: some View {
    TimelineView(.periodic(from: started, by: 1)) { context in
      let seconds = Int(context.date.timeIntervalSince(started))
      HStack(spacing: 8) {
        Circle().fill(.red).frame(width: 10, height: 10)
        Text(Duration.seconds(seconds), format: .time(pattern: .minuteSecond))
          .font(.subheadline.weight(.semibold).monospacedDigit())
      }
      .foregroundStyle(.white)
      .padding(.horizontal, 16)
      .frame(minHeight: 44)
      .glassEffect(.regular, in: .capsule)
      .accessibilityElement(children: .combine)
      .accessibilityLabel("Recording, \(seconds) seconds")
    }
  }
}

/// "Maya", "Maya and Theo", "Maya and 3 others".
enum RecipientSummary {
  static func text(_ names: [String]) -> String {
    switch names.count {
    case 0: ""
    case 1: names[0]
    case 2: "\(names[0]) and \(names[1])"
    default: "\(names[0]) and \(names.count - 1) others"
    }
  }
}

#if DEBUG
  #Preview("Camera") {
    MainTabView().previewEnvironment(.signedIn)
  }

  #Preview("Camera, review") {
    MainTabView().previewEnvironment(.reviewing)
  }
#endif
