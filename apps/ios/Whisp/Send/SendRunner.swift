import Foundation
import os
import WhispCore

/// How one job's run ended.
enum JobOutcome: Equatable, Sendable {
  /// Sent, failed, or blocked on the user: nothing to reschedule.
  case settled
  /// The upload was handed to the background URLSession; its callback resumes the job.
  case awaitingTransfer
  /// Transient failure or unconfirmed delivery; retry with backoff.
  case retryLater
  /// Signed out or the core can't do this yet; wait for the user.
  case stopped
  /// The OS took the time back; the journal checkpoint is intact.
  case cancelled
}

/// What a run over several jobs means for OS scheduling.
struct SendRunOutcome: Equatable, Sendable {
  /// No job needs another background run.
  var isComplete = true
  /// Worth a short foreground retry (transient failure or pending confirmation).
  var wantsForegroundRetry = false

  mutating func merge(_ job: JobOutcome) {
    switch job {
    case .settled, .stopped: break
    case .awaitingTransfer, .cancelled: isComplete = false
    case .retryLater: isComplete = false; wantsForegroundRetry = true
    }
  }
}

/// Drives send jobs through the core's journal. Port of the loop in the retired
/// Expo bridge's `WhispSendManager.swift`, with Rust owning the
/// checkpoints: every `advanceSend` result is durable before it returns, so
/// cancelling a run at any await is safe.
///
/// Runs are serialized (like the old serial dispatch queue): a job is never
/// advanced by two runs at once within this process.
actor SendRunner {
  typealias Compress = @Sendable (_ kind: MediaKind, _ source: String, _ output: String) async throws -> Void
  typealias StartTransfer = @Sendable (UploadTransfer) async throws -> Void
  typealias Sleep = @Sendable (Duration) async throws -> Void
  /// Records a failure nobody sees (see `Observability`).
  typealias Report = @Sendable (_ error: any Error, _ action: StaticString) -> Void

  private let core: any WhispCoreProtocol
  private let compress: Compress
  private let startTransfer: StartTransfer
  private let sleep: Sleep
  private let report: Report
  private var tail: Task<Void, Never>?

  init(
    core: any WhispCoreProtocol,
    compress: @escaping Compress,
    startTransfer: @escaping StartTransfer,
    sleep: @escaping Sleep = { try await Task.sleep(for: $0) },
    report: @escaping Report = { Observability.recordLater($0, during: $1) }
  ) {
    self.core = core
    self.compress = compress
    self.startTransfer = startTransfer
    self.sleep = sleep
    self.report = report
  }

  /// Advances `jobIds`, or every job the outbox reports as sending when nil.
  func run(jobIds: [String]? = nil) async -> SendRunOutcome {
    let previous = tail
    let task = Task { [jobIds] in
      await previous?.value
      return await self.drain(jobIds)
    }
    tail = Task { _ = await task.value }
    return await withTaskCancellationHandler {
      await task.value
    } onCancel: {
      task.cancel()
    }
  }

  private func drain(_ jobIds: [String]?) async -> SendRunOutcome {
    var outcome = SendRunOutcome()
    let ids: [String]
    if let jobIds {
      ids = jobIds
    } else {
      do {
        ids = try await core.outbox().compactMap { item in
          if case .sending = item.status { item.jobId } else { nil }
        }
      } catch {
        outcome.merge(Self.disposition(of: error))
        Logger.send.notice("Listing the outbox failed: \(error.localizedDescription, privacy: .private)")
        report(error, "list outbox")
        return outcome
      }
    }
    for jobId in ids {
      if Task.isCancelled {
        outcome.merge(.cancelled)
        break
      }
      outcome.merge(await advance(jobId))
    }
    return outcome
  }

  private func advance(_ jobId: String) async -> JobOutcome {
    var confirmations = 0
    do {
      var step = try await core.advanceSend(jobId: jobId)
      while true {
        try Task.checkCancellation()
        switch step {
        case .compress(let kind, let source, let output):
          do {
            try await compress(kind, source, output)
          } catch is CancellationError {
            return .cancelled
          } catch {
            Logger.send.error("Compression failed for \(jobId, privacy: .private): \(error.localizedDescription, privacy: .private)")
            report(error, "compress whisp")
            step = try await core.reportSendInterruption(jobId: jobId, reason: .compression)
            continue
          }
        case .upload(let transfer):
          do {
            try await startTransfer(transfer)
            return .awaitingTransfer
          } catch is CancellationError {
            return .cancelled
          } catch {
            Logger.send.error("Starting the transfer failed for \(jobId, privacy: .private): \(error.localizedDescription, privacy: .private)")
            report(error, "start transfer")
            step = try await core.reportSendInterruption(jobId: jobId, reason: .transfer)
            continue
          }
        case .awaitDeliveryConfirmation:
          // Give a briefly delayed upload callback a chance before OS backoff.
          guard confirmations < 3 else { return .retryLater }
          try await sleep(.milliseconds(250 << confirmations))
          confirmations += 1
        case .continue:
          break
        case .retryLater(let reason):
          Logger.send.notice("Job \(jobId, privacy: .private) will retry: \(reason, privacy: .private)")
          return .retryLater
        case .blocked, .sent, .failed:
          return .settled
        }
        step = try await core.advanceSend(jobId: jobId)
      }
    } catch is CancellationError {
      return .cancelled
    } catch {
      report(error, "advance send")
      let disposition = Self.disposition(of: error)
      guard disposition == .settled else { return disposition }
      // Unexpected failure: park the job with a storage interruption so the
      // outbox shows it, instead of retrying blindly.
      Logger.send.error("Send job \(jobId, privacy: .private) failed: \(error.localizedDescription, privacy: .private)")
      do {
        _ = try await core.reportSendInterruption(jobId: jobId, reason: .storage)
      } catch {
        Logger.send.error("Recording the interruption for \(jobId, privacy: .private) failed: \(error.localizedDescription, privacy: .private)")
        report(error, "report send interruption")
      }
      return .settled
    }
  }

  /// Maps a worker error to a scheduling decision (core-contract.md, "Worker loop").
  static func disposition(of error: any Error) -> JobOutcome {
    switch error {
    case is CancellationError: .cancelled
    case CoreError.ProtectedDataUnavailable, CoreError.Network: .retryLater
    case CoreError.NotSignedIn, CoreError.Unauthorized, CoreError.NotImplemented: .stopped
    default: .settled
    }
  }
}
