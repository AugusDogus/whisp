import Foundation
import Synchronization
import Testing
import WhispCore

@testable import Whisp

/// Plain wording from stable failure reasons, per-friend delivery, and
/// retrying paused sends (Expo `failure-copy.ts`, `media-upload.ts`).
@Suite struct FailureCopyTests {
  @Test func inboxOutageExplainsWhatMayBeMissing() {
    for failure: FailureReason? in [nil, .unknown, .serverUnavailable] {
      let problem = Problem(CoreError.Server(operation: "messages.inbox", status: 500, reason: "diagnostic", failure: failure))
      #expect(problem.title == "Couldn't refresh your inbox")
      #expect(problem.message == "New whisps may be missing. Try again in a moment.")
    }
  }

  @Test func namesFriendsWhoNeedToUpdate() {
    #expect(FailureCopy.needsUpdate(["Ava"]) == "Ava needs to update whisp before they can get encrypted whisps.")
    #expect(FailureCopy.needsUpdate(["Ava", "Theo"]) == "Ava and Theo need to update whisp before they can get encrypted whisps.")
    #expect(
      FailureCopy.needsUpdate(["Ava", "Theo", "Sam"])
        == "Ava, Theo, and Sam need to update whisp before they can get encrypted whisps.")
    #expect(FailureCopy.needsUpdate([]) == "Someone you picked needs to update whisp first.")
  }

  @Test func sendWordingComesFromTheReason() {
    #expect(FailureCopy.send(.offline, paused: false) == "No connection. whisp will send it when you're back online.")
    #expect(FailureCopy.send(.recipientUpdateRequired, paused: false, names: ["Ava"]).hasPrefix("Ava needs to update"))
    #expect(FailureCopy.send(.unknown, paused: true) == "This whisp is paused until you retry it.")
    #expect(FailureCopy.send(.unknown, paused: false) == "This whisp couldn't be sent. Try sending it again.")
  }

  @Test func onlyAnOfflineDownloadCanPromiseTheWhispIsUnopened() {
    let error = CoreError.Network(reason: "offline")
    let download = FailureCopy.open(error)
    #expect(download.kind == .offline)
    #expect(download.title == "Couldn't load this whisp")
    #expect(download.message == "It's still unopened. You can try again later from Friends.")
    let claim = FailureCopy.open(error, claiming: true)
    #expect(claim.title == "Couldn't open this whisp")
    #expect(claim.message == "Can't reach whisp. Check your connection and try again.")
  }

  /// Screens that aren't about sends (sign-in, startup, devices, the terms
  /// check) say whisp can't be reached, as Android does, and never mention
  /// queued whisps; anything else keeps its own cause.
  @Test func aCauseAwayFromSendsLeavesQueuedWhispsOut() {
    let offline = "Can't reach whisp. Check your connection and try again."
    #expect(FailureCopy.cause(Problem(CoreError.Network(reason: "offline"))) == offline)
    #expect(FailureCopy.cause(Problem(URLError(.notConnectedToInternet))) == offline)
    let serverOffline = Problem(
      CoreError.Server(operation: "sign_in", status: 503, reason: "no route", failure: .offline))
    #expect(FailureCopy.cause(serverOffline) == offline)
    let locked = Problem(CoreError.ProtectedDataUnavailable)
    #expect(FailureCopy.cause(locked) == locked.message)
  }

  @Test func serverTextStaysOutOfTheMessageOnceThereIsAReason() {
    let viewed = Problem(
      CoreError.Server(operation: "mls.open", status: 409, reason: "delivery d-1 already viewed", failure: .alreadyViewed))
    #expect(viewed.message == "You already saw this whisp. Each whisp can be viewed once.")

    let restricted = Problem(
      CoreError.Server(operation: "mls.begin", status: 403, reason: "policy v3 not accepted", failure: .sharingRestricted))
    #expect(restricted.message == "You can't send whisps right now. Check Profile for details.")
    #expect(!restricted.message.contains("HTTP"))
  }

  @Test func friendRowsSayWhoNeedsAnUpdateAndOfferRetry() {
    #expect(FriendStatus(.sendFailed(mediaKind: .photo, failure: .recipientUpdateRequired)) == .needsUpdate)
    #expect(FriendStatus(.sendFailed(mediaKind: .photo, failure: .expired)) == .failed)
    #expect(FriendStatus(nil, encryptionReady: false).text == "Needs to update whisp")
    #expect(FriendStatus(nil, encryptionReady: true) == .idle)
    // The latest exchange still shows for a friend who needs to update.
    let at = Date(timeIntervalSince1970: 1_000)
    #expect(FriendStatus(.sent(mediaKind: .photo, at: at, opened: true), encryptionReady: false) != .needsUpdate)
    #expect(FriendStatus(.sending(mediaKind: .photo, state: .blocked)).isPaused)
    #expect(!FriendStatus(.sending(mediaKind: .photo, state: .retrying)).isPaused)
  }

  @Test func sendPickerLeavesOutFriendsWhoNeedToUpdate() {
    let friends = [
      Friend(id: "u-maya", name: "Maya", imageUrl: nil, streak: 0),
      Friend(id: "u-lena", name: "Lena", imageUrl: nil, streak: 0, encryptionReady: false),
    ]
    #expect(SendSheet.ready(["u-lena", "u-maya", "u-me"], among: friends) == ["u-maya", "u-me"])
  }
}

@Suite struct OutboxCopyTests {
  let names: (String) -> String? = { ["u-sam": "Sam", "u-noah": "Noah"][$0] }

  private func item(
    _ status: OutboxStatus, to recipients: [String] = ["u-sam", "u-noah"], groupId: String? = nil,
    deliveries: [RecipientDelivery] = []
  ) -> OutboxItem {
    OutboxItem(
      jobId: "j-1", mediaKind: .photo, recipientIds: recipients, createdAt: .now, status: status, groupId: groupId,
      recipients: deliveries)
  }

  @Test func sendingScreenUsesPlainWording() {
    #expect(item(.sending(lastError: nil)).statusText(names: names) == "Sending")
    #expect(item(.sending(lastError: "HTTP 502")).statusText(names: names) == "Waiting to retry")
    #expect(
      item(.sending(lastError: "connect timeout", lastFailure: .offline)).statusText(names: names)
        == "No connection. whisp will send it when you're back online.")
    #expect(
      item(.blocked(reason: "device key missing", failure: .deviceUnavailable)).statusText(names: names)
        == "whisp is still setting up on this \(DeviceNoun.current). Reopen whisp, then try again. Swipe to retry.")
    #expect(
      item(.failed(reason: "no keys", failure: .recipientUpdateRequired)).statusText(names: names)
        == "Sam and Noah need to update whisp before they can get encrypted whisps.")
    #expect(
      item(.failed(reason: "no keys", failure: .recipientUpdateRequired), to: ["u-sam", "u-gone"])
        .statusText(names: names) == "Someone you picked needs to update whisp first.")
  }

  @Test func partialDeliveryNamesTheSkippedFriends() {
    let partial = item(
      .sent,
      deliveries: [
        RecipientDelivery(userId: "u-sam", status: .delivered), RecipientDelivery(userId: "u-noah", status: .skipped),
      ])
    #expect(partial.skippedRecipientIds == ["u-noah"])
    #expect(partial.statusText(names: names) == "Delivered. Noah needs to update whisp before they can get encrypted whisps.")
    #expect(item(.sent).statusText(names: names) == "Delivered")
  }

  @Test func feedbackAnnouncesEachChangeOnce() {
    var feedback = SendFeedback()
    #expect(feedback.update([item(.failed(reason: "old", failure: .expired))], names: names) == nil,
      "a job first seen finished is not announced")
    #expect(feedback.update([], names: names) == nil)

    #expect(feedback.update([item(.sending(lastError: nil))], names: names) == nil)
    let skipped = item(
      .sent,
      deliveries: [
        RecipientDelivery(userId: "u-sam", status: .delivered), RecipientDelivery(userId: "u-noah", status: .skipped),
      ])
    #expect(
      feedback.update([skipped], names: names)?.text == "Delivered. Noah needs to update whisp before they can get encrypted whisps.")
    #expect(feedback.update([skipped], names: names) == nil)

    var other = SendFeedback()
    _ = other.update([item(.sending(lastError: nil))], names: names)
    #expect(other.update([item(.sent)], names: names) == nil, "a full delivery needs no notice")

    var paused = SendFeedback()
    _ = paused.update([item(.sending(lastError: nil))], names: names)
    let notice = paused.update([item(.blocked(reason: "signed out", failure: .signedOut))], names: names)
    #expect(notice?.text == "Sign in again to finish sending this whisp.")
    #expect(notice?.systemImage == "pause.circle")
  }
}

@Suite @MainActor struct RetryPausedSendsTests {
  @Test func retriesOnlyThatFriendsPausedDirectSends() async throws {
    let core = RetryCore()
    let sends = RecordingSends()
    let model = AppModel(
      core: core, sends: sends, camera: CameraModel(source: .sample), directories: nil,
      preferences: .ephemeral(onboarded: true))
    let paused = OutboxStatus.blocked(reason: "signed out", failure: .signedOut)
    model.seedForPreview(
      session: .signedIn(account: PreviewData.account),
      outbox: [
        OutboxItem(jobId: "j-omar", mediaKind: .photo, recipientIds: ["u-omar", "u-ava"], createdAt: .now, status: paused),
        OutboxItem(jobId: "j-ava", mediaKind: .photo, recipientIds: ["u-ava"], createdAt: .now, status: paused),
        OutboxItem(
          jobId: "j-group", mediaKind: .photo, recipientIds: [], createdAt: .now, status: paused, groupId: "g-climb"),
        OutboxItem(
          jobId: "j-sending", mediaKind: .photo, recipientIds: ["u-omar"], createdAt: .now,
          status: .sending(lastError: nil)),
        OutboxItem(jobId: "j-omar-2", mediaKind: .video, recipientIds: ["u-omar"], createdAt: .now, status: paused),
      ])

    try await model.retryPausedSends(to: "u-omar")

    #expect(core.retried == ["j-omar", "j-omar-2"])
    #expect(sends.runs == [["j-omar", "j-omar-2"]])
  }

  @Test func groupAvatarsUseTheNameTheCoreGave() {
    let model = makeModel(StubCore())
    model.seedForPreview(session: .signedIn(account: PreviewData.account), friends: .loaded(PreviewData.friends()))

    #expect(model.person(for: GroupMemberAvatar(userId: "u-robin", imageUrl: nil, name: "Robin Vale")).name == "Robin Vale")
    #expect(model.person(for: GroupMemberAvatar(userId: "u-maya", imageUrl: nil)).name == "Maya Chen")
    #expect(model.person(for: GroupMemberAvatar(userId: "u-robin", imageUrl: nil)).name == "Someone")
  }

  @Test func openingAnAlreadyViewedWhispSaysSo() async throws {
    let viewer = ViewerModel(request: try #require(viewerRequest()), core: FailingOpenCore(.alreadyViewed))
    await viewer.open()
    #expect(viewer.phase == .failed(Problem(kind: .failure, title: "Already opened", message: "You already saw this whisp. Each whisp can be viewed once.")))

    let broken = ViewerModel(request: try #require(viewerRequest()), core: FailingOpenCore(nil))
    await broken.open()
    guard case .failed(let problem) = broken.phase else {
      Issue.record("expected a failure, got \(broken.phase)")
      return
    }
    #expect(problem.message == "Close it and try again. It stays unread.")
    let lostClaim = FailureCopy.open(CoreError.Server(operation: "mls.claimView", status: 500, reason: "timeout", failure: nil), claiming: true)
    #expect(lostClaim.message == "Refresh your inbox and try again.")
  }

  @Test func anIncompleteInvitationCannotBeRetried() async throws {
    let viewer = ViewerModel(request: try #require(viewerRequest()), core: IncompleteInvitationCore())
    await viewer.open()
    #expect(viewer.phase == .failed(FailureCopy.incompleteInvitation))
    #expect(!viewer.canRetry)
  }

  private func viewerRequest() -> ViewerRequest? {
    ViewerRequest(entries: [
      ViewerEntry(
        item: PreviewData.inbox()[0], sender: Person(id: "u-maya", name: "Maya Chen", imageURL: nil))
    ])
  }
}

/// Records `retrySend` calls.
private final class RetryCore: StubCore, @unchecked Sendable {
  private let calls = Mutex<[String]>([])
  var retried: [String] { calls.withLock { $0 } }

  override func retrySend(jobId: String) async throws {
    calls.withLock { $0.append(jobId) }
  }
}

private final class IncompleteInvitationCore: StubCore, @unchecked Sendable {
  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    throw CoreError.ProtocolFailure(operation: "missing Welcome tree", reason: "diagnostic")
  }
}

/// `openWhisp` fails as the server does: with a stable reason, or with a
/// protocol failure when `failure` is nil.
private final class FailingOpenCore: StubCore, @unchecked Sendable {
  let failure: FailureReason?
  init(_ failure: FailureReason?) { self.failure = failure }

  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    if let failure {
      throw CoreError.Server(operation: "mls.open", status: 409, reason: "diagnostic", failure: failure)
    }
    throw CoreError.ProtocolFailure(operation: "attachment decrypt", reason: "tag mismatch")
  }
}

@MainActor
private final class RecordingSends: SendScheduling {
  private(set) var runs: [[String]?] = []
  func runNow(jobIds: [String]?) { runs.append(jobIds) }
}

@Suite struct EncryptionCopyTests {
  let names: (String) -> String? = { ["u-bea": "Bea", "u-me": "you"][$0] }

  @Test func downgradeNamesWhoseDeviceTurnedProtectionOff() throws {
    let copy = try #require(EncryptionCopy(.downgraded(classicalUserIds: ["u-bea"]), names: names))
    #expect(copy.title == "Post-quantum protection is off")
    #expect(
      copy.message
        == "Turned off by an older whisp on a device belonging to Bea. whisps here stay end-to-end encrypted.")
    #expect(copy.systemImage == "lock.open")

    // As on Android: everyone is listed once, people whisp can't name as "someone".
    let unknown = try #require(
      EncryptionCopy(.downgraded(classicalUserIds: ["u-bea", "u-gone", "u-me", "u-bea", "u-left"]), names: names))
    #expect(
      unknown.message
        == "Turned off by an older whisp on a device belonging to Bea, someone, and you. whisps here stay end-to-end encrypted.")
  }

  @Test func onlyADowngradeIsWorthSaying() {
    #expect(EncryptionCopy(.notEstablished, names: names) == nil)
    #expect(EncryptionCopy(.postQuantum, names: names) == nil)
    #expect(EncryptionCopy(.classical, names: names) == nil)
  }
}

@MainActor @Suite struct ConversationEncryptionLoadTests {
  @Test func aServerWithoutPostQuantumSupportShowsNothing() async {
    let model = makeModel(EncryptionCore(.failure(.Server(operation: "mls.encryption", status: 404, reason: "Not Found", failure: nil))))
    #expect(await model.encryption(of: .direct(userId: "u-bea")) == nil)
  }

  @Test func aDowngradeIsLoaded() async {
    let model = makeModel(EncryptionCore(.success(.downgraded(classicalUserIds: ["u-bea"]))))
    #expect(await model.encryption(of: .group(groupId: "g")) == .downgraded(classicalUserIds: ["u-bea"]))
  }
}

private final class EncryptionCore: StubCore, @unchecked Sendable {
  let result: Result<ConversationEncryption, CoreError>
  init(_ result: Result<ConversationEncryption, CoreError>) { self.result = result }

  override func conversationEncryption(target: ConversationTarget) async throws -> ConversationEncryption {
    try result.get()
  }
}
