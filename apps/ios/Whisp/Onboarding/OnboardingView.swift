@preconcurrency import AVFoundation
import SwiftUI
import UserNotifications
import WhispCore

/// First-run permissions, then the content policy (Expo `onboarding.tsx`
/// and `terms.tsx`). Steps already granted are skipped; only notifications
/// and the terms can be put off.
struct OnboardingView: View {
  enum Step: Int, CaseIterable, Hashable {
    case camera, microphone, notifications, terms
  }

  @Environment(AppModel.self) private var model
  @Environment(\.push) private var push
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @State private var step: Step?
  @State private var isRequesting = false

  /// `initialStep` skips the permission check (previews and snapshots).
  init(initialStep: Step? = nil) {
    _step = State(initialValue: initialStep)
  }

  var body: some View {
    ZStack {
      AmbientBackground()
      switch step {
      case nil:
        ProgressView().tint(.white)
      case .terms?:
        ContentPolicyView { model.completeOnboarding() }
          .transition(.opacity)
      case let step?:
        permission(step)
          .id(step)
          .transition(.asymmetric(insertion: .move(edge: .trailing), removal: .move(edge: .leading)).combined(with: .opacity))
      }
    }
    .preferredColorScheme(.dark)
    .animation(reduceMotion ? .easeInOut(duration: 0.2) : .smooth(duration: 0.4), value: step)
    .task { if step == nil { step = await Self.firstStep(after: nil) } }
  }

  private func permission(_ step: Step) -> some View {
    VStack(spacing: 0) {
      HStack(spacing: 8) {
        ForEach([Step.camera, .microphone, .notifications], id: \.self) { dot in
          Capsule()
            .fill(dot == step ? Color.white : Color.white.opacity(0.3))
            .frame(width: dot == step ? 22 : 8, height: 8)
        }
      }
      .padding(.top, 24)
      .accessibilityElement()
      .accessibilityLabel("Step \(step.rawValue + 1) of 3")

      Spacer()
      VStack(spacing: 20) {
        Image(systemName: step.symbol)
          .font(.system(size: 52, weight: .semibold))
          .foregroundStyle(.white)
          .frame(width: 112, height: 112)
          .glassEffect(.regular.tint(Theme.ember.opacity(0.35)), in: .circle)
          .accessibilityHidden(true)
        Text(step.title)
          .font(.largeTitle.weight(.bold))
          .multilineTextAlignment(.center)
          .accessibilityAddTraits(.isHeader)
        Text(step.message)
          .font(.title3)
          .foregroundStyle(.white.opacity(0.75))
          .multilineTextAlignment(.center)
      }
      .foregroundStyle(.white)
      .padding(.horizontal, 28)
      Spacer()

      GlassEffectContainer {
        VStack(spacing: 12) {
          Button {
            Task { await request(step) }
          } label: {
            Text(isRequesting ? "One moment…" : "Allow")
              .font(.headline)
              .frame(maxWidth: .infinity)
          }
          .buttonStyle(.glassProminent)
          .controlSize(.extraLarge)
          .disabled(isRequesting)
          if step == .notifications {
            Button("Maybe Later") { self.step = .terms }
              .buttonStyle(.glass)
              .controlSize(.large)
              .disabled(isRequesting)
          }
        }
      }
      .padding(.horizontal, 24)
      .padding(.bottom, 12)
    }
    .sensoryFeedback(.selection, trigger: step)
  }

  private func request(_ current: Step) async {
    isRequesting = true
    defer { isRequesting = false }
    switch current {
    case .camera: _ = await AVCaptureDevice.requestAccess(for: .video)
    case .microphone: _ = await AVCaptureDevice.requestAccess(for: .audio)
    case .notifications:
      if let push { await push.requestAuthorization() }
    case .terms: break
    }
    step = await Self.firstStep(after: current)
  }

  /// The next step that still needs the user, after `current`.
  static func firstStep(after current: Step?) async -> Step {
    let start = current.map { $0.rawValue + 1 } ?? 0
    for step in Step.allCases.dropFirst(start) {
      switch step {
      case .camera where AVCaptureDevice.authorizationStatus(for: .video) != .authorized: return .camera
      case .microphone where AVCaptureDevice.authorizationStatus(for: .audio) != .authorized: return .microphone
      case .notifications:
        let status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
        if status == .notDetermined { return .notifications }
      case .terms: return .terms
      default: continue
      }
    }
    return .terms
  }
}

extension OnboardingView.Step {
  var symbol: String {
    switch self {
    case .camera: "camera.fill"
    case .microphone: "mic.fill"
    case .notifications: "bell.badge.fill"
    case .terms: "hand.raised.fill"
    }
  }

  var title: String {
    switch self {
    case .camera: "Camera Access"
    case .microphone: "Microphone Access"
    case .notifications: "Stay Updated"
    case .terms: "Before You Share"
    }
  }

  var message: String {
    switch self {
    case .camera: "whisp needs your camera to capture photos and videos for your friends."
    case .microphone: "Allow the microphone to record videos with sound."
    case .notifications: "Get notified when friends send you whisps or accept your friend requests."
    case .terms: "By continuing, you confirm you're 13 or older and agree to whisp's terms."
    }
  }
}

/// "Before you share": accept the content policy, or put it off until the
/// first send (Expo `content-policy-screen.tsx`).
struct ContentPolicyView: View {
  let onContinue: () -> Void
  @Environment(AppModel.self) private var model
  @State private var status: Loadable<SafetyStatus> = .loading
  @State private var isSaving = false
  @State private var error: String?

  var body: some View {
    VStack(spacing: 0) {
      Spacer()
      switch status {
      case .loading:
        ProgressView("Checking account…").tint(.white).foregroundStyle(.white)
      case .loaded, .failed:
        VStack(spacing: 20) {
          Image(systemName: "hand.raised.fill")
            .font(.system(size: 52, weight: .semibold))
            .frame(width: 112, height: 112)
            .glassEffect(.regular.tint(Theme.ember.opacity(0.35)), in: .circle)
            .accessibilityHidden(true)
          Text("Before You Share")
            .font(.largeTitle.weight(.bold))
            .accessibilityAddTraits(.isHeader)
          Text("By continuing, you confirm you're 13 or older and agree to whisp's terms.")
            .font(.title3)
            .foregroundStyle(.white.opacity(0.75))
            .multilineTextAlignment(.center)
          TermsLinks().tint(.white)
          if let message = error ?? status.problem.map({ "Couldn't check your account. \($0.message) You can accept later from Profile." }) {
            Text(message)
              .font(.footnote)
              .foregroundStyle(.orange)
              .multilineTextAlignment(.center)
          }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 28)
      }
      Spacer()
      GlassEffectContainer {
        VStack(spacing: 12) {
          if case .loaded(.acceptanceRequired) = status {
            Button {
              Task { await accept() }
            } label: {
              Text(isSaving ? "Saving…" : "Agree and Continue").font(.headline).frame(maxWidth: .infinity)
            }
            .buttonStyle(.glassProminent)
            .controlSize(.extraLarge)
            .disabled(isSaving)
          } else if status.problem != nil {
            Button {
              Task { await load() }
            } label: {
              Text("Try Again").font(.headline).frame(maxWidth: .infinity)
            }
            .buttonStyle(.glassProminent)
            .controlSize(.extraLarge)
          }
          Button("Not Now", action: onContinue)
            .buttonStyle(.glass)
            .controlSize(.large)
            .disabled(isSaving)
        }
      }
      .padding(.horizontal, 24)
      .padding(.bottom, 12)
    }
    .task { await load() }
  }

  private func load() async {
    status = .loading
    do {
      let value = try await model.core.safetyStatus()
      switch value {
      case .allowed, .suspended: onContinue()
      case .acceptanceRequired, .unavailable: status = .loaded(value)
      }
    } catch {
      status = .failed(Problem(error))
    }
  }

  private func accept() async {
    isSaving = true
    defer { isSaving = false }
    do {
      try await model.core.acceptContentPolicy()
      onContinue()
    } catch {
      self.error = "Couldn't save your acceptance. \(Problem(error).message)"
    }
  }
}

#if DEBUG
  #Preview {
    OnboardingView().previewEnvironment(.signedIn)
  }
#endif
