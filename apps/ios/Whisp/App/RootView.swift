import SwiftUI
import WhispCore

/// Chooses the top-level screen from the core's session state.
struct RootView: View {
  @Environment(AppModel.self) private var model
  @Environment(\.scenePhase) private var scenePhase
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    let cover = model.onboardingComplete && model.startupProblem == nil && model.updatePolicy == .supported
      ? model.router.notificationCover : nil
    let animate = !reduceMotion && cover?.isMessage != true
    ZStack {
      if case .updateRequired(_, let updateUrl, let message) = model.updatePolicy {
        UpdateRequiredView(
          message: message,
          updateURL: updateUrl,
          checking: model.isCheckingUpdate,
          onCheckAgain: { Task { await model.checkAppVersion() } }
        )
      } else {
        switch model.session {
        case .unknown:
          if cover?.isMessage == true {
            Theme.Ink.deep.ignoresSafeArea()
          } else {
            LaunchView()
          }
        case .signedOut:
          SignInView()
        case .signedIn where !model.onboardingComplete:
          OnboardingView()
        case .signedIn:
          MainTabView()
        }
      }
    }
    .animation(animate ? .smooth(duration: 0.35) : nil, value: model.updatePolicy)
    .animation(animate ? .smooth(duration: 0.35) : nil, value: model.session)
    .animation(animate ? .smooth(duration: 0.35) : nil, value: model.onboardingComplete)
    .background {
      if let opening = cover, opening.isMessage {
        NotificationCover(opening: opening, model: model)
      }
    }
    .task { await model.start() }
    .onChange(of: scenePhase, initial: true) { old, new in
      if new == .background && old != .background {
        model.deactivate()
      } else {
        model.notificationActivityChanged(active: new == .active)
      }
      guard new == .active, old != .active else { return }
      Task { await model.activate() }
    }
  }
}

/// Shown while the session is restored, and when restoring needs help.
struct LaunchView: View {
  @Environment(AppModel.self) private var model
  @State private var signOutProblem: Problem?

  var body: some View {
    ZStack {
      AmbientBackground()
      WhispMark()
        .foregroundStyle(.white)
        .frame(height: 88)
      if let problem = model.startupProblem {
        VStack {
          Spacer()
          // Locked is expected and says what to do; anything else is a failure to start.
          ProblemCard(
            problem: problem.kind == .locked
              ? problem : Problem(kind: problem.kind, title: "whisp couldn't start", message: FailureCopy.cause(problem))
          ) {
            if problem.kind != .locked {
              HStack {
                Button("Sign Out", role: .destructive) {
                  Task {
                    do { try await model.signOut() } catch { signOutProblem = Problem(error) }
                  }
                }
                .buttonStyle(.glass)
                // Ink on the always-dark launch backdrop.
                Button("Try Again") { Task { await model.restoreSession() } }
                  .font(.headline)
                  .buttonStyle(.glassProminent)
                  .tint(Theme.mediaAction)
                  .foregroundStyle(Theme.onMediaAction)
              }
            }
          }
          .padding()
        }
        .transition(.move(edge: .bottom).combined(with: .opacity))
      }
    }
    .preferredColorScheme(.dark)
    .problemAlert($signOutProblem)
  }
}

/// Shown when this build is below the server's minimum supported version.
struct UpdateRequiredView: View {
  let message: String
  let updateURL: String
  let checking: Bool
  let onCheckAgain: () -> Void
  @Environment(\.openURL) private var openURL

  var body: some View {
    ZStack {
      AmbientBackground()
      VStack(spacing: 32) {
        Spacer()
        WhispMark()
          .foregroundStyle(.white)
          .frame(height: 72)
        ProblemCard(
          problem: Problem(kind: .failure, title: "Update whisp", message: message),
          systemImage: "arrow.down.app"
        ) {
          VStack(spacing: 12) {
            if let url = URL(string: updateURL) {
              Button {
                openURL(url)
              } label: {
                Text("Update whisp")
                  .font(.headline)
                  .frame(maxWidth: .infinity)
              }
              .buttonStyle(.glassProminent)
              .tint(Theme.mediaAction)
              .foregroundStyle(Theme.onMediaAction)
            }
            Button(action: onCheckAgain) {
              Group {
                if checking {
                  ProgressView()
                } else {
                  Text("Check Again")
                }
              }
              .frame(maxWidth: .infinity)
            }
            .buttonStyle(.glass)
            .disabled(checking)
          }
          .padding(.top, 4)
        }
        .padding(.horizontal)
        Spacer()
      }
    }
    .preferredColorScheme(.dark)
  }
}

/// The build is misconfigured; tells the developer how to fix it.
struct LaunchFailureView: View {
  let problem: Problem

  var body: some View {
    ZStack {
      AmbientBackground()
      ProblemCard(problem: problem).padding()
    }
    .environment(\.colorScheme, .dark)
  }
}

#if DEBUG
  #Preview("Launch") {
    LaunchView().previewEnvironment(.restoring)
  }

  #Preview("Launch, locked") {
    LaunchView().previewEnvironment(.locked)
  }

  #Preview("Misconfigured") {
    LaunchFailureView(problem: LaunchFailure.missingSetting(key: BuildSettings.apiBaseURLKey).problem)
  }
#endif
