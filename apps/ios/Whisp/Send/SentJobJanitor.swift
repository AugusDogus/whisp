import Foundation
import WhispCore

/// Removes delivered jobs from the send journal, as Android's `SentJobJanitor`
/// and the Expo app (which forgets finished uploads) do. Friend rows are
/// refreshed first so the server's "Sent" replaces the job's; the core keeps
/// the job's photo/video kind for 30 days. Failed and blocked jobs stay for the
/// user to retry or dismiss.
///
/// A job that skipped friends (they need to update whisp) stays for
/// `partialHold` first, so their rows show the failed send like Expo's partial
/// delivery does.
@MainActor
final class SentJobJanitor {
  private let core: any WhispCoreProtocol
  private let partialHold: Duration
  private var held: Set<String> = []

  init(core: any WhispCoreProtocol, partialHold: Duration = .seconds(60)) {
    self.core = core
    self.partialHold = partialHold
  }

  func update(_ items: [OutboxItem]) {
    let sent = items.filter { $0.status == .sent }
    guard !sent.isEmpty else { return }
    let core = core
    let complete = sent.filter { !$0.skippedAnyone }
    if !complete.isEmpty {
      Task {
        _ = try? await core.friends()
        for job in complete { try? await core.dismissSend(jobId: job.jobId) }
      }
    }
    let hold = partialHold
    for job in sent where job.skippedAnyone && held.insert(job.jobId).inserted {
      Task {
        try? await Task.sleep(for: hold)
        _ = try? await core.friends()
        try? await core.dismissSend(jobId: job.jobId)
      }
    }
  }
}

extension OutboxItem {
  /// A sent direct whisp that left out friends who cannot receive whisps yet.
  var skippedAnyone: Bool { recipients.contains { $0.status == .skipped } }
}
