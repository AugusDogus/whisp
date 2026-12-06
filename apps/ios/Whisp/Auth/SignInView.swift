import AuthenticationServices
import SwiftUI

/// Discord sign-in through `ASWebAuthenticationSession`. Uses the shared
/// browser session (not ephemeral) as the core contract specifies, so an
/// existing Discord login in Safari can be reused.
struct SignInView: View {
  @Environment(AppModel.self) private var model
  @Environment(\.webAuthenticationSession) private var webAuthenticationSession
  @ScaledMetric(relativeTo: .largeTitle) private var markHeight = 104
  @State private var showingDeveloperSignIn = false

  var body: some View {
    @Bindable var model = model
    ZStack {
      AmbientBackground()
      VStack(spacing: 0) {
        Spacer()
        hero
        Spacer()
        actions
      }
      .padding(.horizontal, 24)
      .padding(.bottom, 8)
    }
    // Signed out, this is the root view, so alerts and the web sheet go dark too.
    .preferredColorScheme(.dark)
    .problemAlert(showingDeveloperSignIn ? .constant(nil) : $model.signInProblem)
    #if DEBUG
      .sheet(isPresented: $showingDeveloperSignIn) { DeveloperSignInSheet() }
    #endif
  }

  private var hero: some View {
    VStack(spacing: 18) {
      WhispMark()
        .foregroundStyle(.white)
        .frame(height: markHeight)
        .shadow(color: Theme.ember.opacity(0.45), radius: 24)
      Text("whisp")
        .font(.system(size: 56, weight: .bold, design: .rounded))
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
        } icon: {
          Image(systemName: notice.systemImage)
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .glassEffect(.regular, in: .rect(cornerRadius: 22))
        .accessibilityElement(children: .combine)
      }
      Button {
        Task { await model.signIn(authenticate: authenticate) }
      } label: {
        HStack(spacing: 10) {
          if model.isSigningIn {
            ProgressView().tint(.white)
          }
          Text(model.isSigningIn ? "Signing in…" : "Continue with Discord")
        }
        .font(.headline)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 4)
      }
      .buttonStyle(.glassProminent)
      .tint(Theme.discord)
      .controlSize(.extraLarge)
      .disabled(model.isSigningIn)

      Label("End-to-end encrypted", systemImage: "lock.fill")
        .font(.footnote.weight(.medium))
        .foregroundStyle(.white.opacity(0.6))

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
