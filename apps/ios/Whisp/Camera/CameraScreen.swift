@preconcurrency import AVFoundation
import AVKit
import os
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
  @Environment(\.horizontalSizeClass) private var sizeClass
  @Namespace private var glass
  // Resizing behind the recipient sheet must not reveal more than the last review.
  private struct Selection: Identifiable {
    let capture: Capture
    let canvas: CGSize
    var id: UUID { capture.id }
  }
  @State private var picking: Selection?
  /// The review's Send hides the instant the send sheet is asked for and
  /// returns only once the sheet is gone: glass under a translucent sheet
  /// shows through as an ember band, and a fade would show it while the
  /// sheet slides in or out.
  @State private var sheetCoversSend = false
  @State private var problem: Problem?
  @State private var toast: Toast?
  @State private var frontFlash = false
  @State private var captions: [Caption] = []
  @State private var editingCaption: Caption.ID?
  @State private var canvas: CGSize = .zero
  @State private var isPreparing = false
  /// Zoom when the current pinch began.
  @State private var pinchBase: CGFloat?
  /// The zoom stops show while pinching and for a moment after.
  @State private var showsZoom = false
  @State private var zoomTouches = 0
  @State private var savedCapture: Capture.ID?
  @State private var saves = 0
  /// The white edge vignette that confirms a photo was taken.
  @State private var shutterFlash = false
  /// Where the controls end with the tab bar showing. Review and recording
  /// hide the bar; the controls keep this line so send lands where the
  /// shutter was.
  @State private var shutterLine: CGFloat?
  @State private var controlsBottom: CGFloat = 0
  /// Recording haptics: every 10 s, and once in the last 3 s.
  @State private var recordingTicks = 0
  @State private var recordingWarnings = 0
  /// The tab bar hides for review and recording.
  @State private var barHidden = false
  /// The hearth pill is gathering group whisps to open.
  @State private var openingAll = false

  private var camera: CameraModel { model.camera }

  /// iPad in landscape: the shutter (and the review's Send after it) sits at
  /// the trailing edge, vertically centered, as in the system Camera.
  private var isLandscape: Bool { sizeClass == .regular && canvas.width > canvas.height }

  /// The camera runs only while it is on screen.
  private var cameraShouldRun: Bool {
    router.tab == .camera && router.viewer == nil && camera.capture == nil && scenePhase != .background && model.onboardingComplete
  }

  var body: some View {
    ZStack {
      viewfinder
      if frontFlash {
        Color.white.ignoresSafeArea().transition(.opacity)
      }
      if shutterFlash {
        RadialGradient(colors: [.clear, .white.opacity(0.25)], center: .center, startRadius: 120, endRadius: 520)
          .ignoresSafeArea()
          .allowsHitTesting(false)
          .transition(.opacity)
      }
      controls
    }
    .background(.black)
    .environment(\.colorScheme, .dark)
    // The viewfinder may be bright or dark. Keep the selected camera legible
    // without waiting for the glass to sample the video.
    .toolbarColorScheme(.dark, for: .tabBar)
    .toolbarVisibility(barHidden ? .hidden : .automatic, for: .tabBar)
    // The bar leaves with the shutter's morph, not in one cut frame.
    .onChange(of: camera.capture == nil && !camera.isRecording, initial: true) { _, idle in
      withAnimation(.glass(reduceMotion: reduceMotion)) { barHidden = !idle }
    }
    .overlay(alignment: .top) {
      // In review the leading corner is Discard, so a notice comes from the
      // top; otherwise it takes the hearth pill's place (see `topBar`).
      if camera.capture != nil, let toast {
        ToastCard(toast: toast)
          .padding(.top, 8)
          .transition(.move(edge: .top).combined(with: .opacity))
      }
    }
    .background {
      // Timers, announcements and haptics for the notices shown here.
      Color.clear.toastLifecycle($toast, isVisible: picking == nil)
      if router.tab == .camera {
        @Bindable var model = model
        Color.clear.toastLifecycle($model.sendNotice, isVisible: picking == nil)
      }
    }
    .sheet(item: $picking, onDismiss: {
      withAnimation(.glass(reduceMotion: reduceMotion)) { sheetCoversSend = false }
    }) { selection in
      SendSheet(capture: selection.capture, initialTarget: router.target) { (target) throws(Problem) -> Bool in
        try await send(selection.capture, canvas: selection.canvas, to: target)
      }
    }
    .sendGatePrompt(model.sendGate, isActive: picking == nil)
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
    .onChange(of: camera.shutterCount) { _, _ in
      guard !camera.isRecording, !reduceMotion else { return }
      shutterFlash = true
      withAnimation(.easeOut(duration: 0.12)) { shutterFlash = false }
    }
    .task(id: camera.recordingStarted) { await tickWhileRecording() }
    .sensoryFeedback(.impact(weight: .medium), trigger: camera.shutterCount) { _, _ in !camera.isRecording }
    .sensoryFeedback(.start, trigger: camera.isRecording) { _, recording in recording }
    .sensoryFeedback(.stop, trigger: camera.isRecording) { was, recording in was && !recording }
    .sensoryFeedback(.impact(weight: .light, intensity: 0.5), trigger: recordingTicks)
    .sensoryFeedback(.warning, trigger: recordingWarnings)
    .sensoryFeedback(.selection, trigger: camera.viewfinderCode != nil) { _, found in found }
    .sensoryFeedback(.success, trigger: saves)
    .sensoryFeedback(.selection, trigger: zoomTouches)
    .sensoryFeedback(.levelChange, trigger: Int(camera.zoom)) { _, _ in pinchBase != nil }
    .sensoryFeedback(.impact(weight: .light, intensity: 0.5), trigger: model.unreadCount) { old, new in
      new > old && cameraShouldRun
    }
    .problemAlert($problem)
  }

  // MARK: Viewfinder

  @ViewBuilder
  private var viewfinder: some View {
    Color.black
      .overlay {
        switch camera.source {
        case .live(let engine):
          switch camera.status {
          case .idle, .starting, .running:
            // Keep the preview attached while the session stops. Tearing it
            // down at the same time can block the main thread in AVFoundation.
            CameraPreview(session: engine.session) { point in camera.focus(at: point) }
              .opacity(camera.capture == nil ? 1 : 0)
              .allowsHitTesting(camera.capture == nil)
              .accessibilityHidden(camera.capture != nil)
          case .denied, .unavailable, .failed: AmbientBackground()
          }
        case .sample:
          if camera.capture == nil {
            SampleArtwork.Scene(seed: camera.sampleSeed)
              .accessibilityLabel("Sample viewfinder")
          }
        }
      }
      .overlay {
        if let capture = camera.capture { media(capture) }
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
      .modifier(TabSwipe(.camera))
      .simultaneousGesture(pinchToZoom, isEnabled: camera.capture == nil)
      // Volume buttons and Camera Control take a photo (Expo `useVolumeKeyShutter`).
      // The photo output plays its own shutter sound.
      .onCameraCaptureEvent(
        isEnabled: cameraShouldRun && !camera.isRecording, defaultSoundDisabled: true
      ) { event in
        if event.phase == .ended { Task { await shoot() } }
      }
  }

  private var pinchToZoom: some Gesture {
    MagnifyGesture()
      .onChanged { value in
        let base = pinchBase ?? camera.zoom
        pinchBase = base
        showsZoom = true
        camera.setZoom(base * value.magnification)
      }
      .onEnded { _ in
        pinchBase = nil
        hideZoomSoon()
      }
  }

  private func hideZoomSoon() {
    let touches = zoomTouches
    Task {
      do { try await Task.sleep(for: .seconds(1.5)) } catch { return }
      guard pinchBase == nil, zoomTouches == touches else { return }
      withAnimation(.glass(reduceMotion: reduceMotion)) { showsZoom = false }
    }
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

  @ViewBuilder
  private var controls: some View {
    Group {
      if isLandscape {
        ZStack {
          VStack(spacing: 0) {
            topBar
            Spacer()
            if camera.capture == nil { statusCard }
            Spacer()
          }
          bottomBar
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 12)
      } else {
        VStack(spacing: 0) {
          topBar
          Spacer()
          if camera.capture == nil { statusCard }
          Spacer()
          bottomBar
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 12 + max(0, controlsBottom - (shutterLine ?? controlsBottom)))
      }
    }
    .onGeometryChange(for: CGFloat.self, of: { $0.frame(in: .global).maxY }) { bottom in
      controlsBottom = bottom
      if camera.capture == nil, !camera.isRecording, !isLandscape { shutterLine = bottom }
    }
    // A line kept from the other orientation would lift Send off the bottom
    // (rotating an iPad during review): forget it.
    .onChange(of: isLandscape) { shutterLine = nil }
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    .animation(.glass(reduceMotion: reduceMotion), value: camera.capture?.id)
    .animation(.glass(reduceMotion: reduceMotion), value: camera.isRecording)
    .animation(.glass(reduceMotion: reduceMotion), value: editingCaption)
    .animation(.glass(reduceMotion: reduceMotion), value: model.unreadCount)
    .animation(.glass(reduceMotion: reduceMotion), value: model.sendNotice?.id)
    .animation(.glass(reduceMotion: reduceMotion), value: toast?.id)
    .animation(.glass(reduceMotion: reduceMotion), value: router.target)
    .animation(.glass(reduceMotion: reduceMotion), value: showsZoom)
  }

  private var topBar: some View {
    GlassEffectContainer(spacing: 12) {
      HStack(alignment: .top) {
        if camera.capture != nil {
          GlassIconButton(systemImage: "xmark", label: camera.capture?.kind == .video ? "Discard video" : "Discard photo") {
            discard()
          }
          .glassEffectID("leading", in: glass)
        } else if camera.isRecording, let started = camera.recordingStarted {
          RecordingTimer(started: started).glassEffectID("leading", in: glass)
        } else if let notice = toast ?? model.sendNotice {
          // A send's notice takes the hearth's place for a moment and morphs
          // back into it, so it never lands on top of the pill.
          noticePill(notice).glassEffectID("leading", in: glass)
        } else if model.unreadCount > 0 {
          hearthPill.glassEffectID("leading", in: glass)
        }
        Spacer()
        if camera.capture != nil, editingCaption == nil {
          VStack(spacing: 12) {
            // Edits the caption you already wrote; tapping the photo adds another.
            GlassIconButton(systemImage: "textformat", label: captions.isEmpty ? "Add caption" : "Edit caption") {
              if let last = captions.last {
                editingCaption = last.id
              } else {
                let caption = Caption(y: CaptionStyle.clampedY(0.4, text: "", canvas: canvas))
                captions.append(caption)
                editingCaption = caption.id
              }
            }
            GlassIconButton(
              systemImage: savedCapture == camera.capture?.id ? "checkmark" : "square.and.arrow.down",
              label: savedCapture == camera.capture?.id ? "Saved to Photos" : "Save to Photos"
            ) {
              Task { await save() }
            }
            .disabled(isPreparing || savedCapture == camera.capture?.id)
          }
          .frame(width: isLandscape ? ShutterButton.size : nil)
          .transition(.opacity)
        } else if camera.capture == nil, camera.lens != nil, !camera.isRecording {
          // Keep the last lens's controls in place through a tab round trip.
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
          .frame(width: isLandscape ? ShutterButton.size : nil)
          .disabled(camera.status != .running)
          .transition(.opacity)
        }
      }
    }
    .padding(.top, 8)
  }

  /// The camera's hearth: faces of who's waiting, and the same count as the
  /// Friends badge. A tap opens every unread whisp, oldest first.
  private var hearthPill: some View {
    let faces = model.waitingFaces
    let names = model.waitingNames
    let count = model.unreadCount
    return Button {
      guard !openingAll else { return }
      openingAll = true
      Task {
        await model.openAllWhisps(source: "camera-hearth")
        openingAll = false
      }
    } label: {
      HStack(spacing: 8) {
        FacePile(people: faces, size: 24, ring: Theme.signal)
        Text("\(count) new")
          .font(.system(.subheadline, design: .rounded, weight: .semibold))
          .monospacedDigit()
          .contentTransition(.numericText(value: Double(count)))
      }
      .foregroundStyle(.white)
      .padding(.leading, 8)
      .padding(.trailing, 16)
      .frame(minHeight: 44)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    // Outside the glass: a transition source inside glass hides its content.
    .viewerSource("camera-hearth", cornerRadius: 22)
    .accessibilityLabel(count == 1 ? "1 new whisp from \(names)" : "\(count) new whisps from \(names)")
    .accessibilityHint("Opens the whisps. Each can be viewed once.")
  }

  /// A notice in the hearth pill's place, on the camera's dark glass.
  private func noticePill(_ notice: Toast) -> some View {
    Label {
      Text(notice.text).lineLimit(2)
    } icon: {
      Image(systemName: notice.systemImage).foregroundStyle(notice.tone == .failure ? Color.red : .white)
    }
    .font(.subheadline.weight(.semibold))
    .foregroundStyle(.white)
    .padding(.horizontal, 16)
    .padding(.vertical, 8)
    .frame(minHeight: 44)
    .glassEffect(.regular, in: .capsule)
    .accessibilityAddTraits(.updatesFrequently)
  }

  @ViewBuilder
  private var statusCard: some View {
    switch camera.status {
    case .denied:
      ProblemCard(
        problem: Problem(
          kind: .failure, title: "whisp needs your camera",
          message:
            "Your camera is only used while you're taking a whisp. Photos and videos are encrypted on this \(DeviceNoun.current) before they're sent."
        ),
        systemImage: "camera.fill"
      ) {
        Button("Open Settings") {
          if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
        }
        .font(.headline)
        .buttonStyle(.glassProminent)
      }
    case .unavailable:
      ProblemCard(
        problem: Problem(
          kind: .failure, title: "No camera available",
          message: "This device doesn't have a camera whisp can use."),
        systemImage: "camera")
    case .failed:
      // The engine's reason is logged; the person needs what to do.
      ProblemCard(
        problem: Problem(
          kind: .failure, title: "Camera unavailable",
          message: "The camera couldn't start. Close other camera apps and try again."),
        systemImage: "camera"
      ) {
        Button("Try Again") { Task { await camera.start() } }
          .buttonStyle(.glass)
      }
    case .idle, .starting, .running:
      EmptyView()
    }
  }

  private var bottomBar: some View {
    GlassEffectContainer(spacing: 24) {
      if isLandscape {
        // The trailing edge, centered: the chip and zoom stops beside it.
        HStack(spacing: 16) {
          Spacer(minLength: 0)
          VStack(alignment: .trailing, spacing: 16) { accessories }
          primary.frame(minWidth: ShutterButton.size, minHeight: ShutterButton.size, alignment: .trailing)
        }
      } else {
        VStack(spacing: 16) {
          accessories
          primary.frame(maxWidth: .infinity, minHeight: ShutterButton.size)
        }
      }
    }
    // The send sheet is translucent glass: the review's own Send must not
    // show through it as a second send button, not even mid-slide.
    .opacity(sheetCoversSend ? 0 : 1)
    .allowsHitTesting(!sheetCoversSend)
  }

  @ViewBuilder
  private var accessories: some View {
    if let username = friendCodeToAdd {
      addFriendChip(username).transition(.scale(scale: 0.85).combined(with: .opacity))
    }
    if editingCaption == nil, !camera.isRecording, let target = router.target {
      targetChip(target)
    }
    if showsZoom, camera.capture == nil {
      zoomStops.transition(.scale(scale: 0.8).combined(with: .opacity))
    }
  }

  /// Send takes the shutter's place. While editing, the keyboard's Done key
  /// finishes the caption and the photo stays clear of controls.
  private var primary: some View {
    ZStack {
      if camera.capture != nil {
        if editingCaption == nil {
          sendButton.glassEffectID("primary", in: glass)
        }
      } else {
        ShutterButton(camera: camera, reduceMotion: reduceMotion, isAddressed: router.target != nil) {
          await shoot()
        } onProblem: {
          problem = $0
        }
        .glassEffectID("primary", in: glass)
        .disabled(camera.status != .running)
      }
    }
  }

  /// 0.5x (with an ultra wide lens), 1x and 2x, the live value on the active
  /// stop while pinching between them.
  private var zoomStops: some View {
    let stops = CameraModel.zoomStops(minZoom: camera.minZoom)
    let current = CameraModel.activeStop(for: camera.zoom, in: stops)
    return HStack(spacing: 4) {
      ForEach(stops, id: \.self) { stop in
        let active = stop == current
        Button {
          zoomTouches += 1
          withAnimation(.snappy(duration: 0.25)) { camera.setZoom(stop) }
          hideZoomSoon()
        } label: {
          Text(active ? Self.zoomLabel(camera.zoom) : Self.zoomLabel(stop))
            .font(.system(.footnote, design: .rounded, weight: .bold))
            .monospacedDigit()
            .foregroundStyle(active ? .white : .white.opacity(0.8))
            .frame(width: 44, height: 36)
            .background(active ? .black.opacity(0.35) : .clear, in: .circle)
            .contentShape(.circle)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(Double(stop).formatted()) times zoom")
        .accessibilityAddTraits(active ? .isSelected : [])
      }
    }
    .padding(4)
    .glassEffect(.regular, in: .capsule)
  }

  private static func zoomLabel(_ zoom: CGFloat) -> String {
    let rounded = (zoom * 10).rounded() / 10
    if rounded < 1 { return String(format: ".%d×", Int((rounded * 10).rounded())) }
    return rounded == rounded.rounded() ? "\(Int(rounded))×" : String(format: "%.1f×", rounded)
  }

  /// A whisp code in view or in the photo under review, not your own: add them.
  private var friendCodeToAdd: String? {
    guard editingCaption == nil else { return nil }
    let username: String? =
      if camera.capture != nil { camera.capturedFriendCode } else if camera.isRecording { nil } else { camera.viewfinderCode }
    guard let username, username != model.account?.discordUsername else { return nil }
    return username
  }

  private func addFriendChip(_ username: String) -> some View {
    Button {
      model.showFriendLink(username)
    } label: {
      Label("Add @\(username)", systemImage: "person.badge.plus")
        .lineLimit(1)
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(.white)
        .padding(.horizontal, 14)
        .frame(minHeight: 38)
        .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
  }

  private func targetChip(_ target: SendTarget) -> some View {
    Button {
      router.target = nil
    } label: {
      HStack(spacing: 8) {
        FacePile(people: chipFaces(target), size: 22)
        Text("To \(model.shortSummary(of: target))").lineLimit(1)
        Image(systemName: "xmark").font(.caption.weight(.bold)).foregroundStyle(.white.opacity(0.7))
      }
      .font(.subheadline.weight(.semibold))
      .foregroundStyle(.white)
      .padding(.leading, 8)
      .padding(.trailing, 14)
      .frame(minHeight: 38)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    .accessibilityLabel("Sending to \(model.summary(of: target))")
    .accessibilityHint("Clears the recipient")
  }

  /// Up to three faces: the people a target names, or a group's members.
  private func chipFaces(_ target: SendTarget) -> [Person] {
    switch target {
    case .friends: Array(model.people(in: target).prefix(3))
    case .group(let id):
      Array((model.groups.first { $0.id == id }?.memberAvatars ?? []).prefix(3).map(model.person(for:)))
    }
  }

  /// Opens the send sheet (preselecting the target, when there is one).
  private func choose(_ capture: Capture) {
    // Hidden before the sheet starts to rise, without a fade.
    var hide = Transaction()
    hide.disablesAnimations = true
    withTransaction(hide) { sheetCoversSend = true }
    picking = Selection(capture: capture, canvas: canvas)
  }

  /// Addressed: Send goes straight there, and Choose opens the sheet to
  /// change who gets it. Unaddressed: Send to opens the sheet.
  @ViewBuilder
  private var sendButton: some View {
    if router.target != nil {
      HStack(spacing: 10) {
        Button {
          if let capture = camera.capture { choose(capture) }
        } label: {
          Text("Choose")
            .font(.headline)
            .foregroundStyle(.white)
            .padding(.horizontal, 20)
            .frame(minHeight: 56)
            .contentShape(.capsule)
        }
        .buttonStyle(.plain)
        .glassEffect(.regular.interactive(), in: .capsule)
        .disabled(isPreparing)
        .accessibilityHint("Choose who gets this whisp")
        mainSend
      }
      .frame(maxWidth: isLandscape ? nil : Self.sendWidth)
    } else {
      mainSend
    }
  }

  private var mainSend: some View {
    Button {
      guard let capture = camera.capture else { return }
      if let target = router.target {
        Task { await sendDirectly(capture, to: target) }
      } else {
        choose(capture)
      }
    } label: {
      HStack(spacing: 10) {
        if isPreparing {
          ProgressView().tint(Theme.onMediaAction)
        } else {
          Image(systemName: "paperplane.fill")
            .symbolEffect(.bounce.up, options: .nonRepeating, value: camera.capture?.id)
          Text(sendTitle).lineLimit(1)
        }
      }
      .font(.headline.bold())
      .foregroundStyle(Theme.onMediaAction)
      // Full width minus the margins on a phone; a thumb's reach on iPad; its
      // label's width at the trailing edge in landscape.
      .padding(.horizontal, isLandscape ? 24 : 0)
      .frame(maxWidth: isLandscape ? nil : Self.sendWidth, minHeight: 56)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.tint(Theme.mediaAction).interactive(), in: .capsule)
    .disabled(isPreparing)
    .accessibilityLabel(sendTitle)
  }

  /// The review's Send never grows past this (iPad).
  static let sendWidth: CGFloat = 440

  private var sendTitle: String {
    router.target.map { "Send to \(model.shortSummary(of: $0))" } ?? "Send to"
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
  private func send(_ capture: Capture, canvas: CGSize, to target: SendTarget) async throws(Problem) -> Bool {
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
      _ = try await send(capture, canvas: canvas, to: target)
    } catch {
      problem = Problem(error)
    }
  }

  /// Deletes the capture. It is your own, so it just goes: the viewfinder is
  /// there at once, with no animation.
  private func discard() {
    guard camera.capture != nil else { return }
    var transaction = Transaction()
    transaction.disablesAnimations = true
    withTransaction(transaction) { camera.discard() }
  }

  /// A light tick every 10 s while recording, and a warning 3 s before the end.
  private func tickWhileRecording() async {
    guard let started = camera.recordingStarted else { return }
    let limit = CaptureEngine.maxRecordingDuration.seconds
    var second = 0
    while !Task.isCancelled {
      second += 1
      do { try await Task.sleep(until: .now + .seconds(started.timeIntervalSinceNow + Double(second))) } catch {
        return
      }
      if second % 10 == 0, Double(second) < limit { recordingTicks += 1 }
      if Double(second) == limit - 3 { recordingWarnings += 1 }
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
      saves += 1
      withAnimation(Motion.pop(reduceMotion)) { savedCapture = capture.id }
      showToast(Toast(text: "Saved to Photos", systemImage: "checkmark.circle.fill"))
    } catch {
      Logger.camera.error("Saving to Photos failed: \(error.localizedDescription, privacy: .public)")
      problem = Problem(
        kind: Problem(error).kind, title: "Not saved",
        message: "This couldn't be saved to your photos. It's still here to send.")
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
  /// A recipient is armed: a white and lilac glint turns slowly around the ring.
  var isAddressed = false
  let takePhoto: () async -> Void
  let onProblem: (Problem) -> Void

  @Environment(\.isEnabled) private var isEnabled
  @State private var pressStart: Date?
  @State private var holdTask: Task<Void, Never>?
  @State private var zoomBase: CGFloat = 1

  private static let holdDelay: Duration = .milliseconds(200)
  static let size: CGFloat = 84

  var body: some View {
    ZStack {
      if let started = camera.recordingStarted {
        // The fuse: white turning to red as the clip nears its limit.
        TimelineView(.animation(minimumInterval: 1 / 30)) { context in
          let progress = min(1, context.date.timeIntervalSince(started) / CaptureEngine.maxRecordingDuration.seconds)
          Circle()
            .trim(from: 0, to: progress)
            .stroke(Color.white.mix(with: .red, by: progress), style: StrokeStyle(lineWidth: 6, lineCap: .round))
            .rotationEffect(.degrees(-90))
        }
        .padding(3)
      } else if isAddressed {
        AmbientClock { t in
          Circle()
            .strokeBorder(
              AngularGradient(
                colors: [.white, Theme.signalLight, .white, Theme.signalLight, .white], center: .center,
                angle: .radians(t / 8 * 2 * .pi)),
              lineWidth: 4)
        }
        .padding(4)
        .shadow(color: Theme.signalLight.opacity(0.5), radius: 8)
      } else {
        Circle().strokeBorder(.white, lineWidth: 4).padding(4)
      }
      // The brightest thing on screen: a white disc inside the ring, which
      // morphs into a red rounded stop square while recording.
      RoundedRectangle(cornerRadius: camera.isRecording ? 8 : 30, style: .continuous)
        .fill(camera.isRecording ? Color.red : .white.opacity(0.95))
        .frame(width: camera.isRecording ? 26 : 60, height: camera.isRecording ? 26 : 60)
        .animation(reduceMotion ? nil : .bouncy(duration: 0.35), value: camera.isRecording)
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
  /// Every name: "maya", "maya and theo", "maya, theo and dave".
  static func list(_ names: [String]) -> String {
    guard let last = names.last else { return "" }
    guard names.count > 1 else { return last }
    return "\(names.dropLast().joined(separator: ", ")) and \(last)"
  }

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
