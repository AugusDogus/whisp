@preconcurrency import AVFoundation
import SwiftUI
import UIKit
import WhispCore

/// Camera-first home: full-bleed viewfinder, Liquid Glass controls, and a
/// review state where the shutter morphs into the send button.
struct CameraScreen: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.openURL) private var openURL
  @Environment(\.scenePhase) private var scenePhase
  @Namespace private var glass
  @State private var sending: Capture?
  @State private var problem: Problem?
  @State private var toast: String?
  @State private var frontFlash = false

  private var camera: CameraModel { model.camera }

  /// The camera runs only while it is on screen.
  private var cameraShouldRun: Bool {
    router.tab == .camera && router.viewer == nil && !router.showingProfile && scenePhase != .background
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
    .toolbarVisibility(camera.capture == nil ? .automatic : .hidden, for: .tabBar)
    .toolbarColorScheme(.dark, for: .tabBar)
    .overlay(alignment: .top) { toastView }
    .sheet(item: $sending) { capture in
      SendSheet(capture: capture, initialSelection: router.replyRecipients) { summary in
        showToast("Sending to \(summary)")
      }
    }
    .task(id: cameraShouldRun) {
      if cameraShouldRun { await camera.start() } else { await camera.stop() }
    }
    .sensoryFeedback(.impact(weight: .medium), trigger: camera.shutterCount)
    .problemAlert($problem)
  }

  // MARK: Viewfinder

  @ViewBuilder
  private var viewfinder: some View {
    Color.black
      .overlay {
        if let capture = camera.capture {
          Image(uiImage: capture.image)
            .resizable()
            .scaledToFill()
            .accessibilityLabel("Your photo")
            .transition(.opacity)
        } else {
          switch camera.source {
          case .live(let engine):
            switch camera.status {
            case .idle, .starting, .running: CameraPreview(session: engine.session)
            case .denied, .unavailable, .failed: AmbientBackground()
            }
          case .sample:
            SampleArtwork.Scene(seed: 0)
              .accessibilityLabel("Sample viewfinder")
          }
        }
      }
      .clipped()
      .ignoresSafeArea()
      .onTapGesture(count: 2) {
        guard camera.capture == nil else { return }
        Task { await camera.flip() }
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
    .animation(.glass(reduceMotion: reduceMotion), value: model.unreadCount)
  }

  private var topBar: some View {
    GlassEffectContainer(spacing: 12) {
      HStack(alignment: .top) {
        if camera.capture != nil {
          GlassIconButton(systemImage: "xmark", label: "Discard photo") {
            withAnimation(.glass(reduceMotion: reduceMotion)) { camera.discard() }
          }
          .glassEffectID("leading", in: glass)
        } else if model.unreadCount > 0 {
          inboxPill.glassEffectID("leading", in: glass)
        }
        Spacer()
        if camera.capture == nil, camera.status == .running {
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
          message: "Allow camera access in Settings to take photos for your friends.")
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
      HStack {
        if camera.capture != nil {
          Spacer()
          sendButton.glassEffectID("primary", in: glass)
        } else {
          shutter.glassEffectID("primary", in: glass)
        }
      }
    }
  }

  private var shutter: some View {
    Button {
      Task { await shoot() }
    } label: {
      Circle()
        .strokeBorder(.white, lineWidth: 5)
        .padding(9)
        .frame(width: 84, height: 84)
        .contentShape(.circle)
    }
    .buttonStyle(ShutterButtonStyle(reduceMotion: reduceMotion))
    .glassEffect(.clear.interactive(), in: .circle)
    .disabled(camera.status != .running || camera.isCapturing)
    .accessibilityLabel("Take photo")
  }

  private var sendButton: some View {
    Button {
      sending = camera.capture
    } label: {
      HStack(spacing: 10) {
        Text(sendTitle)
        Image(systemName: "paperplane.fill")
      }
      .font(.headline)
      .padding(.horizontal, 10)
      .padding(.vertical, 8)
    }
    .buttonStyle(.glassProminent)
    .buttonBorderShape(.capsule)
    .controlSize(.large)
    .tint(Theme.ember)
  }

  private var sendTitle: String {
    let names = router.replyRecipients.map { model.name(for: $0) }
    return names.isEmpty ? "Send to" : "Send to \(RecipientSummary.text(names))"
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

  private func showToast(_ text: String) {
    withAnimation(.glass(reduceMotion: reduceMotion)) { toast = text }
    Task {
      do { try await Task.sleep(for: .seconds(2.5)) } catch { return }
      withAnimation(.glass(reduceMotion: reduceMotion)) { toast = nil }
    }
  }

  @ViewBuilder
  private var toastView: some View {
    if let toast {
      Label(toast, systemImage: "paperplane.fill")
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(.white)
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .glassEffect(.regular, in: .capsule)
        .padding(.top, 8)
        .transition(.move(edge: .top).combined(with: .opacity))
        .accessibilityAddTraits(.updatesFrequently)
        .onAppear { AccessibilityNotification.Announcement(toast).post() }
    }
  }
}

private struct ShutterButtonStyle: ButtonStyle {
  let reduceMotion: Bool

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .scaleEffect(configuration.isPressed && !reduceMotion ? 0.9 : 1)
      .animation(.snappy(duration: 0.15), value: configuration.isPressed)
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
