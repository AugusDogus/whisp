import Foundation
import Observation
import WhispCore

/// The content-policy check before every send (port of Expo `useSendWithTerms`).
/// `confirm()` resolves true only once the server says sharing is allowed;
/// nothing is queued before that.
@Observable @MainActor
final class SendGate {
  enum Prompt: Equatable {
    /// Terms must be accepted first. `saving` while the acceptance is in flight.
    case terms(saving: Bool, error: String?)
    /// Sending isn't possible right now; `recovery` is the one way forward.
    case unavailable(title: String, message: String, recovery: Recovery)
  }

  /// What the person can do about a refused send.
  enum Recovery: Equatable {
    /// The check itself failed: check again.
    case retry
    /// Suspended: read the terms that explain why.
    case learnMore
    /// The server couldn't verify the account: sign out and back in.
    case signInAgain
  }

  private(set) var isChecking = false
  /// Shown to the user while non-nil.
  private(set) var prompt: Prompt?

  @ObservationIgnored private let core: any WhispCoreProtocol
  @ObservationIgnored private var pending: CheckedContinuation<Bool, Never>?

  init(core: any WhispCoreProtocol) {
    self.core = core
  }

  /// Checks the account's sharing status, prompting for terms when needed.
  /// A second call while one is pending resolves false immediately.
  func confirm() async -> Bool {
    guard pending == nil else { return false }
    return await withCheckedContinuation { continuation in
      pending = continuation
      Task { await check() }
    }
  }

  /// Accepts the current content policy, then checks again so a suspension
  /// imposed meanwhile still wins.
  func accept() async {
    guard pending != nil, case .terms(saving: false, _) = prompt else { return }
    prompt = .terms(saving: true, error: nil)
    do {
      try await core.acceptContentPolicy()
    } catch {
      guard pending != nil else { return }
      prompt = .terms(saving: false, error: "Couldn't save your acceptance. Nothing was sent. \(Problem(error, during: "accept content policy").message)")
      return
    }
    await check()
  }

  func retry() async {
    guard pending != nil else { return }
    await check()
  }

  /// The user backed out: nothing is sent.
  func cancel() {
    finish(false)
  }

  private func check() async {
    guard pending != nil else { return }
    isChecking = true
    defer { isChecking = false }
    let status: SafetyStatus
    do {
      status = try await core.safetyStatus()
    } catch {
      guard pending != nil else { return }
      prompt = .unavailable(
        title: "Couldn't check sharing", message: "Nothing was sent. \(Problem(error, during: "check sharing").message)", recovery: .retry)
      return
    }
    guard pending != nil else { return }
    switch status {
    case .allowed:
      finish(true)
    case .acceptanceRequired:
      prompt = .terms(saving: false, error: nil)
    case .suspended:
      prompt = .unavailable(
        title: "Sharing is suspended",
        message: "This account can still receive whisps but can't send them. Contact whisp support to appeal.",
        recovery: .learnMore)
    case .unavailable:
      prompt = .unavailable(
        title: "Couldn't verify your account", message: "Sign in again before sending. Nothing was sent.",
        recovery: .signInAgain)
    }
  }

  private func finish(_ allowed: Bool) {
    prompt = nil
    let continuation = pending
    pending = nil
    continuation?.resume(returning: allowed)
  }
}

enum Links {
  static let terms = URL(string: "https://whisp.chat/terms")
  static let privacy = URL(string: "https://whisp.chat/privacy")
  static let discord = URL(string: "https://discord.gg/DkFmaDDqgW")

  static func discordProfile(_ discordId: String) -> URL? {
    URL(string: "https://discord.com/users/\(discordId)")
  }
}
