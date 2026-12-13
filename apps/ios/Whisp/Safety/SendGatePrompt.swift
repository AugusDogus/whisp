import SwiftUI
import WhispCore

extension View {
  /// Presents `gate`'s terms or error prompt while this view is the top-most
  /// presenter (`isActive`). Dismissing it cancels the send.
  func sendGatePrompt(_ gate: SendGate, isActive: Bool = true) -> some View {
    sheet(
      isPresented: Binding(
        get: { isActive && gate.prompt != nil },
        set: { if !$0 { gate.cancel() } })
    ) {
      SendGatePromptSheet(gate: gate)
    }
  }
}

/// "Accept terms to send" (Expo `useSendWithTerms` dialog), as a compact sheet.
struct SendGatePromptSheet: View {
  let gate: SendGate
  @Environment(AppModel.self) private var model
  @Environment(\.openURL) private var openURL

  var body: some View {
    VStack(spacing: 18) {
      switch gate.prompt {
      case .terms(let saving, let error):
        terms(saving: saving, error: error)
      case .unavailable(let title, let message, let recovery):
        unavailable(title: title, message: message, recovery: recovery)
      case nil:
        EmptyView()
      }
    }
    .padding(24)
    .padding(.top, 8)
    .presentationDetents([.medium])
    .presentationDragIndicator(.visible)
    .interactiveDismissDisabled(gate.prompt == .terms(saving: true, error: nil))
  }

  private func terms(saving: Bool, error: String?) -> some View {
    Group {
      Image(systemName: "hand.raised.fill")
        .font(.system(size: 40))
        .foregroundStyle(Theme.primary)
        .accessibilityHidden(true)
      VStack(spacing: 8) {
        Text("Accept terms to send")
          .font(.title2.weight(.bold))
          .accessibilityAddTraits(.isHeader)
        Text(
          "You only need to do this once. By continuing, you confirm you're 13 or older and agree to the Terms of Service and Privacy Policy."
        )
          .font(.body)
          .foregroundStyle(.secondary)
          .multilineTextAlignment(.center)
      }
      TermsLinks()
      if let error {
        Text(error)
          .font(.footnote)
          .foregroundStyle(.red)
          .multilineTextAlignment(.center)
          .accessibilityAddTraits(.updatesFrequently)
      }
      Spacer(minLength: 0)
      VStack(spacing: 10) {
        Button {
          Task { await gate.accept() }
        } label: {
          Group {
            if saving { ProgressView().accessibilityLabel("Saving") }
            else { Text("Agree and Send") }
          }
          .font(.headline)
          .frame(maxWidth: .infinity)
        }
        .buttonStyle(.glassProminent)
        .controlSize(.large)
        .disabled(saving)
        Button("Not Now", role: .cancel) { gate.cancel() }
          .buttonStyle(.glass)
          .controlSize(.large)
          .disabled(saving)
      }
    }
  }

  private func unavailable(title: String, message: String, recovery: SendGate.Recovery) -> some View {
    Group {
      Image(systemName: "exclamationmark.triangle.fill")
        .font(.system(size: 40))
        .foregroundStyle(.orange)
        .accessibilityHidden(true)
      VStack(spacing: 8) {
        Text(title).font(.title2.weight(.bold)).accessibilityAddTraits(.isHeader)
        Text(message).foregroundStyle(.secondary).multilineTextAlignment(.center)
      }
      Spacer(minLength: 0)
      VStack(spacing: 10) {
        Button {
          recover(recovery)
        } label: {
          Text(recovery.title).font(.headline).frame(maxWidth: .infinity)
        }
        .buttonStyle(.glassProminent)
        .controlSize(.large)
        .disabled(gate.isChecking)
        Button("Close", role: .cancel) { gate.cancel() }
          .buttonStyle(.glass)
          .controlSize(.large)
      }
    }
  }

  private func recover(_ recovery: SendGate.Recovery) {
    switch recovery {
    case .retry:
      Task { await gate.retry() }
    case .learnMore:
      if let terms = Links.terms { openURL(terms) }
    case .signInAgain:
      gate.cancel()
      Task {
        do {
          try await model.signOut()
        } catch {
          model.sendNotice = Toast(text: Problem(error).message, systemImage: "exclamationmark.circle", tone: .failure)
        }
      }
    }
  }
}

extension SendGate.Recovery {
  var title: String {
    switch self {
    case .retry: "Try Again"
    case .learnMore: "Learn More"
    case .signInAgain: "Sign In Again"
    }
  }
}

/// Terms of Service and Privacy Policy links.
struct TermsLinks: View {
  var body: some View {
    HStack(spacing: 20) {
      if let terms = Links.terms { Link("Terms of Service", destination: terms) }
      if let privacy = Links.privacy { Link("Privacy Policy", destination: privacy) }
    }
    .font(.subheadline.weight(.medium))
  }
}
