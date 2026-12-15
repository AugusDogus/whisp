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
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @State private var step: Step?
  @State private var isRequesting = false
  /// Permissions given so far: each one brightens the ember below.
  @State private var granted: Set<Step>
  @State private var grants = 0
  /// The permissions that were missing when onboarding began: the step count
  /// counts only these.
  @State private var steps: [Step]

  /// `initialStep` skips the permission check (previews and snapshots); the
  /// steps before it count as granted.
  init(initialStep: Step? = nil) {
    _step = State(initialValue: initialStep)
    _granted = State(initialValue: Set(Step.permissions.filter { $0.rawValue < (initialStep?.rawValue ?? 0) }))
    _steps = State(initialValue: Step.permissions)
  }

  /// "Step 2 of 3" among the missing permissions; nil when there is only one.
  nonisolated static func progress(of step: Step, in steps: [Step]) -> String? {
    guard steps.count > 1, let index = steps.firstIndex(of: step) else { return nil }
    return "Step \(index + 1) of \(steps.count)"
  }

  var body: some View {
    ZStack {
      AmbientBackground()
      EmberFloor(strength: Double(granted.count) / Double(Step.permissions.count))
      switch step {
      case nil:
        ProgressView().tint(.white)
      case .terms?:
        ContentPolicyView { model.completeOnboarding() }
          .transition(.opacity)
      case let step?:
        permission(step)
      }
    }
    .preferredColorScheme(.dark)
    .animation(reduceMotion ? .easeInOut(duration: 0.2) : .smooth(duration: 0.5), value: step)
    .animation(reduceMotion ? nil : .smooth(duration: 1.2), value: granted)
    .sensoryFeedback(.success, trigger: grants)
    .task {
      guard step == nil else { return }
      granted = await Self.alreadyGranted()
      steps = await Self.missingPermissions()
      step = await Self.firstStep(after: nil)
    }
  }

  private func permission(_ step: Step) -> some View {
    VStack(spacing: 0) {
      StepTrack(current: step, steps: steps, granted: granted)
        .padding(.top, 20)

      Spacer(minLength: 16)
      ScrollView {
        StepCard(step: step)
          .id(step)
          .transition(reduceMotion ? .opacity : AnyTransition(.blurReplace).combined(with: .scale(scale: 0.96)))
          .padding(.horizontal, 24)
          .frame(maxWidth: 520)
          .frame(maxWidth: .infinity)
      }
      .scrollBounceBehavior(.basedOnSize)
      .defaultScrollAnchor(.center, for: .alignment)
      Spacer(minLength: 16)

      GlassEffectContainer {
        VStack(spacing: 12) {
          Button {
            Task { await request(step) }
          } label: {
            Group {
              if isRequesting { ProgressView().accessibilityLabel("Requesting permission") }
              else { Text(step.allowTitle) }
            }
            .font(.headline.bold())
            .frame(maxWidth: .infinity)
          }
          .buttonStyle(.glassProminent)
          .tint(Theme.primary)
          .foregroundStyle(Theme.onPrimary)
          .controlSize(.extraLarge)
          .disabled(isRequesting)
          if step == .notifications {
            Button("Maybe Later") { self.step = .terms }
              .buttonStyle(.glass)
              .controlSize(.large)
              .foregroundStyle(.white)
              .disabled(isRequesting)
          }
        }
      }
      .frame(maxWidth: 520)
      .padding(.horizontal, 24)
      .padding(.bottom, 12)
      .dynamicTypeSize(...DynamicTypeSize.accessibility3)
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
    let now = await Self.alreadyGranted()
    if now.contains(current), !granted.contains(current) { grants += 1 }
    granted = now
    step = await Self.firstStep(after: current)
  }

  /// The permission steps onboarding will ask for, in order.
  static func missingPermissions() async -> [Step] {
    let notifications = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    return Step.permissions.filter { step in
      switch step {
      case .camera: AVCaptureDevice.authorizationStatus(for: .video) != .authorized
      case .microphone: AVCaptureDevice.authorizationStatus(for: .audio) != .authorized
      case .notifications: notifications == .notDetermined
      case .terms: false
      }
    }
  }

  /// The permissions this install already has.
  static func alreadyGranted() async -> Set<Step> {
    var granted: Set<Step> = []
    if AVCaptureDevice.authorizationStatus(for: .video) == .authorized { granted.insert(.camera) }
    if AVCaptureDevice.authorizationStatus(for: .audio) == .authorized { granted.insert(.microphone) }
    let status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    if PushCoordinator.isAllowed(status) { granted.insert(.notifications) }
    return granted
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
  /// The steps that ask for a permission, in order.
  static let permissions: [Self] = [.camera, .microphone, .notifications]

  var allowTitle: String {
    switch self {
    case .camera: "Allow Camera"
    case .microphone: "Allow Microphone"
    case .notifications: "Turn On Notifications"
    case .terms: "Continue"
    }
  }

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
    case .camera: "Snap for your friends"
    case .microphone: "Add your voice"
    case .notifications: "Know when they send"
    case .terms: "Before You Share"
    }
  }

  var message: String {
    switch self {
    case .camera: "whisp opens to the camera. Take a photo or hold to record, then send it to friends."
    case .microphone: "Record videos with sound. The microphone is only on while you hold the shutter."
    case .notifications: "Get a heads-up when friends send you whisps or accept your friend requests. Notifications never show the photo."
    case .terms: "By continuing, you confirm you're 13 or older and agree to whisp's terms."
    }
  }
}

/// What a step asks for, on a glass card: its symbol drawing on, a title,
/// and why whisp needs it.
private struct StepCard: View {
  let step: OnboardingView.Step
  @Environment(\.isStill) private var isStill
  @State private var drawn = false

  var body: some View {
    VStack(spacing: 22) {
      Image(systemName: step.symbol)
        .font(.system(size: 46, weight: .semibold))
        .symbolRenderingMode(.hierarchical)
        .foregroundStyle(.white)
        .symbolEffect(.drawOn, isActive: !drawn && !isStill)
        .frame(width: 104, height: 104)
        // Neutral glass: the accent is kept for what waits for you.
        .glassEffect(.regular, in: .circle)
        .accessibilityHidden(true)
      VStack(spacing: 10) {
        Text(step.title)
          .font(.system(.title, design: .rounded, weight: .bold))
          .multilineTextAlignment(.center)
          .accessibilityAddTraits(.isHeader)
        Text(step.message)
          .font(.body)
          .foregroundStyle(.white.opacity(0.75))
          .multilineTextAlignment(.center)
          .fixedSize(horizontal: false, vertical: true)
      }
    }
    .foregroundStyle(.white)
    .padding(.horizontal, 24)
    .padding(.vertical, 32)
    .frame(maxWidth: .infinity)
    .glassEffect(.regular, in: .rect(cornerRadius: 32))
    .task {
      do { try await Task.sleep(for: .milliseconds(200)) } catch { return }
      drawn = true
    }
  }
}

/// The three permissions as small glass discs: granted ones lit ember with
/// a check, the current one outlined, the rest dim.
private struct StepTrack: View {
  let current: OnboardingView.Step
  let steps: [OnboardingView.Step]
  let granted: Set<OnboardingView.Step>

  var body: some View {
    if let progress = OnboardingView.progress(of: current, in: steps) {
      VStack(spacing: 10) {
        discs
        Text(progress)
          .font(.footnote.weight(.semibold))
          .foregroundStyle(.white.opacity(0.75))
      }
      .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
      .accessibilityElement()
      .accessibilityLabel("\(progress), \(granted.count) allowed")
    }
  }

  private var discs: some View {
    HStack(spacing: 10) {
      ForEach(steps, id: \.self) { step in
        let done = granted.contains(step)
        Image(systemName: done ? "checkmark" : step.symbol)
          .font(.system(size: 13, weight: .bold))
          .foregroundStyle(done ? Theme.onMediaAction : .white.opacity(step == current ? 1 : 0.45))
          .contentTransition(.symbolEffect(.replace))
          .frame(width: 34, height: 34)
          .background(done ? Theme.mediaAction : .clear, in: .circle)
          .overlay { if step == current, !done { Circle().strokeBorder(.white.opacity(0.9), lineWidth: 1.5) } }
          .glassEffect(.regular, in: .circle)
        if step != steps.last {
          Capsule()
            .fill(done ? Theme.mediaAction.opacity(0.8) : .white.opacity(0.2))
            .frame(width: 18, height: 2)
        }
      }
    }
    .accessibilityHidden(true)
  }
}

/// The dusk below the onboarding cards: faint at first, brighter with
/// every permission given.
private struct EmberFloor: View {
  /// 0 to 1.
  let strength: Double
  @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

  var body: some View {
    LinearGradient(
      stops: [
        .init(color: Theme.Ink.duskGlow.opacity(0.6), location: 0),
        .init(color: Theme.Ink.duskGlow.opacity(0.28), location: 0.3),
        .init(color: Theme.Ink.duskDeep.opacity(0), location: 0.7),
      ], startPoint: .bottom, endPoint: .top
    )
    // Blend in extended range, then dither, so the dark ramp doesn't band.
    .drawingGroup(colorMode: .extendedLinear)
    .overlay { Grain(opacity: 0.04) }
    .opacity(reduceTransparency ? 0 : 0.15 + 0.85 * strength)
    .ignoresSafeArea()
    .allowsHitTesting(false)
    .accessibilityHidden(true)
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
        ProgressView().tint(.white).accessibilityLabel("Checking account")
      case .loaded, .failed:
        VStack(spacing: 20) {
          Image(systemName: "hand.raised.fill")
            .font(.system(size: 46, weight: .semibold))
            .frame(width: 104, height: 104)
            .glassEffect(.regular, in: .circle)
            .accessibilityHidden(true)
          Text("Before you share")
            .font(.system(.title, design: .rounded, weight: .bold))
            .accessibilityAddTraits(.isHeader)
          Text("By continuing, you confirm you're 13 or older and agree to whisp's terms. Be kind: every whisp is seen once, by real friends.")
            .font(.body)
            .foregroundStyle(.white.opacity(0.75))
            .multilineTextAlignment(.center)
          TermsLinks().tint(.white)
          if let message = error ?? status.problem.map({ "Couldn't check your account. \(FailureCopy.cause($0)) You can accept later from Profile." }) {
            Text(message)
              .font(.footnote)
              .foregroundStyle(.orange)
              .multilineTextAlignment(.center)
          }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 24)
        .padding(.vertical, 32)
        .glassEffect(.regular, in: .rect(cornerRadius: 32))
        .padding(.horizontal, 24)
        .frame(maxWidth: 520)
      }
      Spacer()
      GlassEffectContainer {
        VStack(spacing: 12) {
          if case .loaded(.acceptanceRequired) = status {
            Button {
              Task { await accept() }
            } label: {
              Group {
                if isSaving { ProgressView().accessibilityLabel("Saving") }
                else { Text("Agree and Continue") }
              }
              .font(.headline.bold())
              .frame(maxWidth: .infinity)
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.primary)
            .foregroundStyle(Theme.onPrimary)
            .controlSize(.extraLarge)
            .disabled(isSaving)
          } else if status.problem != nil {
            Button {
              Task { await load() }
            } label: {
              Text("Try Again").font(.headline).frame(maxWidth: .infinity)
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.primary)
            .foregroundStyle(Theme.onPrimary)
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
      self.error = "Couldn't save your acceptance. \(Problem(error, during: "accept content policy").message)"
    }
  }
}

#if DEBUG
  #Preview {
    OnboardingView().previewEnvironment(.signedIn)
  }
#endif
