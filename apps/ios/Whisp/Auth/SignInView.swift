import AuthenticationServices
import SwiftUI

/// Discord sign-in through `ASWebAuthenticationSession`. Uses the shared
/// browser session (not ephemeral) as the core contract specifies, so an
/// existing Discord login in Safari can be reused.
struct SignInView: View {
  @Environment(AppModel.self) private var model
  @Environment(\.webAuthenticationSession) private var webAuthenticationSession
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.isStill) private var isStill
  @ScaledMetric(relativeTo: .largeTitle) private var markHeight = 96
  @ScaledMetric(relativeTo: .largeTitle) private var wordmarkSize = 44
  @Namespace private var glass
  @State private var showingDeveloperSignIn = false
  /// The mark has lit: it scales up and its halo comes on once.
  @State private var ignited = false

  var body: some View {
    @Bindable var model = model
    ZStack {
      AmbientBackground()
      GeometryReader { proxy in
        ScrollView {
          VStack(spacing: 0) {
            Spacer(minLength: 32)
            hero
            Spacer(minLength: 32)
            actions
          }
          .padding(.horizontal, 24)
          .padding(.bottom, 8)
          .frame(maxWidth: 520)
          .frame(maxWidth: .infinity, minHeight: proxy.size.height)
        }
        .scrollBounceBehavior(.basedOnSize)
      }
    }
    // Signed out, this is the root view, so alerts and the web sheet go dark too.
    .preferredColorScheme(.dark)
    .problemAlert(showingDeveloperSignIn ? .constant(nil) : $model.signInProblem)
    .onAppear {
      guard !ignited else { return }
      if isStill { ignited = true } else { withAnimation(Motion.reveal(reduceMotion).delay(0.1)) { ignited = true } }
    }
    .sensoryFeedback(.impact(weight: .light), trigger: ignited) { _, lit in lit }
    .sensoryFeedback(.error, trigger: model.signInProblem != nil) { _, failed in failed }
    #if DEBUG
      .sheet(isPresented: $showingDeveloperSignIn) { DeveloperSignInSheet() }
    #endif
  }

  private var hero: some View {
    VStack(spacing: 18) {
      ZStack {
        // The ember halo: lights with the mark, then breathes.
        AmbientClock { t in
          let breath = isStill ? 1 : 0.82 + 0.18 * sin(t / 3.2 * 2 * .pi)
          Circle()
            .fill(RadialGradient(colors: [Theme.ember.opacity(0.75), Theme.ember.opacity(0)], center: .center, startRadius: 4, endRadius: markHeight * 1.1))
            .frame(width: markHeight * 2.2, height: markHeight * 2.2)
            .scaleEffect(breath)
            .opacity(ignited ? breath : 0)
        }
        .animation(.easeOut(duration: 0.6), value: ignited)
        WhispMark()
          .foregroundStyle(.white)
          .frame(height: markHeight)
          .shadow(color: Theme.ember.opacity(0.6), radius: 18)
          .scaleEffect(ignited || reduceMotion ? 1 : 0.6)
          .opacity(ignited || reduceMotion ? 1 : 0)
      }
      .frame(height: markHeight * 1.6)
      .accessibilityHidden(true)
      Text("whisp")
        .font(.system(size: wordmarkSize, weight: .bold, design: .rounded))
        .foregroundStyle(.white)
        .accessibilityAddTraits(.isHeader)
      Text("Photos for your friends.\nSeen once, then gone.")
        .font(.title3)
        .foregroundStyle(.white.opacity(0.7))
        .multilineTextAlignment(.center)
    }
  }

  private var actions: some View {
    VStack(spacing: 16) {
      ForEach(model.signedOutNotices, id: \.self) { notice in
        Label {
          VStack(alignment: .leading, spacing: 2) {
            Text(notice.title).font(.subheadline.weight(.semibold))
            Text(notice.message).font(.footnote).foregroundStyle(.white.opacity(0.7))
          }
          .fixedSize(horizontal: false, vertical: true)
        } icon: {
          Image(systemName: notice.systemImage).foregroundStyle(Theme.flare)
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(18)
        .glassEffect(.regular, in: .rect(cornerRadius: 28))
        .accessibilityElement(children: .combine)
        .transition(.move(edge: .bottom).combined(with: .opacity))
      }
      Label("End-to-end encrypted", systemImage: "lock.fill")
        .font(.footnote.weight(.medium))
        .foregroundStyle(.white.opacity(0.75))
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .glassEffect(.regular, in: .capsule)
      discordButton
      #if DEBUG
        if model.allowsDeveloperSignIn {
          Button("Developer Sign-In", systemImage: "hammer") { showingDeveloperSignIn = true }
            .buttonStyle(.glass)
            .controlSize(.small)
            .foregroundStyle(.white)
        }
      #endif
    }
  }

  /// Full width while idle; folds into a circle of progress while the web
  /// sign-in runs, and back if it's cancelled.
  private var discordButton: some View {
    GlassEffectContainer {
      Button {
        Task { await model.signIn(authenticate: authenticate) }
      } label: {
        Group {
          if model.isSigningIn {
            ProgressView().tint(.white).frame(width: 56, height: 56)
          } else {
            Text("Continue with Discord")
              .font(.headline)
              .foregroundStyle(.white)
              .frame(maxWidth: .infinity, minHeight: 56)
          }
        }
        .contentShape(.capsule)
      }
      .buttonStyle(.plain)
      .glassEffect(.regular.tint(Theme.discord).interactive(), in: .capsule)
      .glassEffectID("cta", in: glass)
      .disabled(model.isSigningIn)
      .accessibilityLabel(model.isSigningIn ? "Signing in" : "Continue with Discord")
    }
    .frame(maxWidth: .infinity)
    .animation(.glass(reduceMotion: reduceMotion), value: model.isSigningIn)
  }

  private func authenticate(_ url: URL, _ callbackScheme: String) async throws -> URL {
    try await webAuthenticationSession.authenticate(
      using: url, callback: .customScheme(callbackScheme), preferredBrowserSession: .shared,
      additionalHeaderFields: [:])
  }
}

#if DEBUG
  #Preview {
    SignInView().previewEnvironment(.signedOut)
  }
#endif
