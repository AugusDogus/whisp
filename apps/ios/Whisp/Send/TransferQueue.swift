import Foundation
import os
import WhispCore

/// Executes upload bodies the core prepared, on a background URLSession that
/// keeps going after the app suspends. Completion is recorded with
/// `recordTransferResult`, which needs no Keychain access, so it works while
/// the phone is locked.
final class TransferQueue: Sendable {
  static let sessionIdentifier = "whisp.chat.send.transfer"

  enum Failure: Error, LocalizedError, Equatable {
    case insecureURL

    var errorDescription: String? {
      switch self {
      case .insecureURL: "The upload destination is not an https URL. The whisp stays queued."
      }
    }
  }

  private let session: URLSession
  private let delegate: TransferDelegate
  private let receiptDirectory: URL

  /// - Parameters:
  ///   - receiptDirectory: where the core writes receipts (`<tag>.json`), used to
  ///     avoid restarting a transfer that just finished.
  ///   - events: completes the system's background-events handler.
  ///   - onFinished: runs after each transfer's result was recorded. Installed
  ///     before the session exists, because a background relaunch can deliver
  ///     completions as soon as the session is created.
  init(
    core: any WhispCoreProtocol, receiptDirectory: URL, events: BackgroundEventsRelay,
    onFinished: @escaping @Sendable () -> Void
  ) {
    delegate = TransferDelegate(core: core, events: events, onFinished: onFinished)
    let configuration = URLSessionConfiguration.background(withIdentifier: Self.sessionIdentifier)
    configuration.isDiscretionary = false
    configuration.sessionSendsLaunchEvents = true
    session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
    self.receiptDirectory = receiptDirectory
  }

  /// Starts `transfer` unless the same transfer is already running or has a
  /// receipt waiting to be applied.
  func start(_ transfer: UploadTransfer) async throws {
    guard let url = URL(string: transfer.url), url.scheme == "https" else { throw Failure.insecureURL }
    let tasks = await session.allTasks
    if Self.isRunning(transfer.tag, among: tasks.map(\.taskDescription)) { return }
    // The delegate records a receipt before the system drops the task, so a
    // transfer can finish between `advanceSend` and `allTasks`. Recheck.
    let receipt = receiptDirectory.appending(path: "\(transfer.tag).json")
    if FileManager.default.fileExists(atPath: receipt.path(percentEncoded: false)) { return }

    var request = URLRequest(url: url)
    request.httpMethod = transfer.method
    for header in transfer.headers {
      request.setValue(header.value, forHTTPHeaderField: header.name)
    }
    let task = session.uploadTask(with: request, fromFile: URL(fileURLWithPath: transfer.bodyPath))
    task.taskDescription = transfer.tag
    task.resume()
  }

  /// The core's transfer tag (`<device>.<job>`) for a task in this session.
  /// The Expo app used the same session identifier and tagged its uploads
  /// `<device>:<job>`, so an upload it started before the update can finish
  /// here (docs/native/migration.md, "In-flight sends"). Anything else is
  /// returned unchanged; the core validates it.
  static func coreTag(forTaskDescription description: String) -> String {
    let parts = description.split(separator: ":", omittingEmptySubsequences: false)
    guard parts.count == 2 else { return description }
    return "\(parts[0]).\(parts[1])"
  }

  /// Whether a task in the session (native or Expo) is already uploading `tag`.
  static func isRunning(_ tag: String, among taskDescriptions: [String?]) -> Bool {
    taskDescriptions.contains { $0.map(coreTag(forTaskDescription:)) == tag }
  }

  /// Records a finished task's result under the core's tag. A task without a
  /// description is not one of ours.
  static func recordCompletion(
    taskDescription: String?, response: URLResponse?, error: (any Error)?, core: any WhispCoreProtocol,
    report: SendRunner.Report = { Observability.recordLater($0, during: $1) }
  ) {
    guard let tag = taskDescription.map(coreTag(forTaskDescription:)) else { return }
    let status = (response as? HTTPURLResponse).map { UInt16(clamping: $0.statusCode) }
    let outcome: TransferOutcome =
      if error == nil, let status { .completed(httpStatus: status) } else { .transportError }
    do {
      try core.recordTransferResult(transferTag: tag, outcome: outcome)
    } catch {
      // The job stays in its upload checkpoint; the next run re-checks delivery.
      Logger.send.error("Recording a transfer result failed: \(error.localizedDescription, privacy: .private)")
      report(error, "record transfer result")
    }
  }
}

/// Holds the system's completion handler for background URLSession events
/// until the session reports it delivered everything.
@MainActor
final class BackgroundEventsRelay {
  private var completions: [() -> Void] = []

  func add(_ completion: @escaping () -> Void) {
    completions.append(completion)
  }

  func finish() {
    let pending = completions
    completions.removeAll()
    pending.forEach { $0() }
  }
}

private final class TransferDelegate: NSObject, URLSessionTaskDelegate, Sendable {
  let core: any WhispCoreProtocol
  let events: BackgroundEventsRelay
  let onFinished: @Sendable () -> Void

  init(core: any WhispCoreProtocol, events: BackgroundEventsRelay, onFinished: @escaping @Sendable () -> Void) {
    self.core = core
    self.events = events
    self.onFinished = onFinished
  }

  func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
    guard task.taskDescription != nil else { return }
    TransferQueue.recordCompletion(
      taskDescription: task.taskDescription, response: task.response, error: error, core: core)
    onFinished()
  }

  /// Signed upload URLs must not be redirected elsewhere.
  func urlSession(
    _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
    newRequest request: URLRequest
  ) async -> URLRequest? {
    nil
  }

  func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
    let events = events
    Task { @MainActor in events.finish() }
  }
}
