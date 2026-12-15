@preconcurrency import BackgroundTasks
import Foundation
import os
import Synchronization
import UIKit
import WhispCore

/// Starts send runs. `SendScheduler` is the real one; previews and the
/// Simulator demo run jobs in-process without OS scheduling.
protocol SendScheduling: Sendable {
  /// Runs `jobIds` now, or every sending job when nil.
  @MainActor func runNow(jobIds: [String]?)
}

/// OS scheduling for send jobs (port of `WhispSendManager.swift`):
/// - an immediate run inside `beginBackgroundTask` whenever work arrives,
/// - a `BGProcessingTask` (`whisp.chat.send`, network required) as the safety net,
/// - a short foreground retry for transient failures and pending confirmations,
/// - background URLSession transfers that wake the app when they finish.
final class SendScheduler: SendScheduling {
  static let processingTaskIdentifier = "whisp.chat.send"

  let transfers: TransferQueue
  let backgroundEvents: BackgroundEventsRelay
  private let runner: SendRunner
  private let foregroundRetryPending = Mutex(false)

  @MainActor
  init(core: any WhispCoreProtocol, receiptDirectory: URL) {
    let events = BackgroundEventsRelay()
    // Completions hop to the main actor, so they run after `init` set `target`.
    let target = SchedulerReference()
    let transfers = TransferQueue(
      core: core, receiptDirectory: receiptDirectory, events: events,
      onFinished: { Task { @MainActor in target.scheduler?.runNow(jobIds: nil) } })
    self.backgroundEvents = events
    self.transfers = transfers
    self.runner = SendRunner(
      core: core,
      compress: { kind, source, output in try await MediaCompressor.compress(kind, from: source, to: output) },
      startTransfer: { transfer in try await transfers.start(transfer) })
    target.scheduler = self
  }

  /// Must run before `application(_:didFinishLaunchingWithOptions:)` returns.
  func registerBackgroundTask() {
    let registered = BGTaskScheduler.shared.register(
      forTaskWithIdentifier: Self.processingTaskIdentifier, using: nil
    ) { [self] task in
      handleProcessingTask(task)
    }
    if !registered {
      Logger.send.error("Registering \(Self.processingTaskIdentifier, privacy: .public) failed; check BGTaskSchedulerPermittedIdentifiers.")
    }
  }

  /// Runs now, holding a background assertion so the work survives the app
  /// moving to the background. `jobIds` nil means every sending job.
  @MainActor
  func runNow(jobIds: [String]?) {
    scheduleProcessing()
    let assertion = BackgroundAssertion()
    let runner = runner
    let work = Task { await runner.run(jobIds: jobIds) }
    assertion.begin(name: "Send encrypted whisp") { work.cancel() }
    Task { @MainActor in
      let outcome = await work.value
      assertion.end()
      if outcome.wantsForegroundRetry { retryWhileForeground() }
    }
  }

  func scheduleProcessing() {
    let request = BGProcessingTaskRequest(identifier: Self.processingTaskIdentifier)
    request.requiresNetworkConnectivity = true
    request.earliestBeginDate = Date(timeIntervalSinceNow: 60)
    do {
      try BGTaskScheduler.shared.submit(request)
    } catch {
      // Durable jobs also resume on the next activation.
      Logger.send.notice("Background send scheduling deferred: \(error.localizedDescription, privacy: .private)")
    }
  }

  private func handleProcessingTask(_ task: BGTask) {
    let handle = ProcessingTaskHandle(task: task)
    let runner = runner
    let work = Task { await runner.run() }
    let completion = OneShot { [self] success in
      handle.task.expirationHandler = nil
      // Completing may suspend the app at once, so reschedule first.
      if !success { scheduleProcessing() }
      handle.task.setTaskCompleted(success: success)
    }
    handle.task.expirationHandler = {
      work.cancel()
      completion.fire(false)
    }
    Task {
      let outcome = await work.value
      completion.fire(outcome.isComplete)
    }
  }

  /// BGProcessing is opportunistic and may not run while the app is in use.
  @MainActor
  private func retryWhileForeground() {
    guard UIApplication.shared.applicationState == .active else { return }
    let shouldSchedule = foregroundRetryPending.withLock { pending in
      if pending { return false }
      pending = true
      return true
    }
    guard shouldSchedule else { return }
    Task { @MainActor in
      do { try await Task.sleep(for: .seconds(10)) } catch { return }
      foregroundRetryPending.withLock { $0 = false }
      if UIApplication.shared.applicationState == .active { runNow(jobIds: nil) }
    }
  }
}

@MainActor
private final class SchedulerReference {
  weak var scheduler: SendScheduler?
}

/// `BGTask` is documented as safe to complete and configure from any thread,
/// but the SDK doesn't mark it `Sendable`.
private struct ProcessingTaskHandle: @unchecked Sendable {
  let task: BGTask
}

/// Expiration and normal completion race; only the first may finish the OS
/// task, and neither may wait for in-flight I/O (port of `SendTaskCompletion`).
final class OneShot: Sendable {
  private let action: Mutex<(@Sendable (Bool) -> Void)?>

  init(_ action: @escaping @Sendable (Bool) -> Void) {
    self.action = Mutex(action)
  }

  func fire(_ success: Bool) {
    let pending = action.withLock { action in
      let taken = action
      action = nil
      return taken
    }
    pending?(success)
  }
}
