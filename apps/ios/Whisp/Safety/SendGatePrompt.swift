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

  var body: some View {
    VStack(spacing: 18) {
      switch gate.prompt {
      case .terms(let saving, let error):
        terms(saving: saving, error: error)
      case .unavailable(let title, let message, let canRetry):
        unavailable(title: title, message: message, canRetry: canRetry)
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
        Text("You only need to do this once. By continuing, you confirm you're 13 or older and agree to whisp's terms.")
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
          HStack {
            if saving { ProgressView() }
            Text(saving ? "Saving…" : "Accept and Send")
          }
          .font(.headline)
          .frame(maxWidth: .infinity)
        }
        .buttonStyle(.glassProminent)
        .controlSize(.large)
        .disabled(saving)
        Button("Cancel", role: .cancel) { gate.cancel() }
          .buttonStyle(.glass)
          .controlSize(.large)
          .disabled(saving)
      }
    }
  }

  private func unavailable(title: String, message: String, canRetry: Bool) -> some View {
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
        if canRetry {
          Button {
            Task { await gate.retry() }
          } label: {
            Text("Try Again").font(.headline).frame(maxWidth: .infinity)
          }
          .buttonStyle(.glassProminent)
          .controlSize(.large)
          .disabled(gate.isChecking)
        }
        Button("Close", role: .cancel) { gate.cancel() }
          .buttonStyle(.glass)
          .controlSize(.large)
      }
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
