import Foundation
import Synchronization
import Sentry
import Testing
import WhispCore

@testable import Whisp

@Suite struct TelemetryScrubberTests {
  private func expectNoLeak(_ text: String, _ secrets: String..., sourceLocation: SourceLocation = #_sourceLocation) {
    for secret in secrets {
      #expect(!text.contains(secret), "\(secret) leaked in: \(text)", sourceLocation: sourceLocation)
    }
  }

  @Test func replacesEmails() {
    #expect(TelemetryScrubber.scrub("sent by ana.b+x@example.co.uk today") == "sent by [email] today")
  }

  @Test func redactsTokensCookiesAndKeyValueSecrets() {
    let text = TelemetryScrubber.scrub(
      "Authorization: Bearer abc.DEF-123_xyz Cookie: __Secure-better-auth.session_token=s3cr3tValue; "
        + "token=\"quoted secret\" api_key: phc_live")
    expectNoLeak(text, "abc.DEF-123_xyz", "s3cr3tValue", "quoted secret", "phc_live")
    #expect(TelemetryScrubber.scrub("upload with Bearer abc.DEF") == "upload with Bearer [redacted]")
  }

  @Test func reducesURLsToTheirOrigin() {
    #expect(
      TelemetryScrubber.scrub("PUT https://ufs.sh:8443/f/7f1c2d3e?X-Amz-Signature=deadbeef&expires=1 failed")
        == "PUT https://ufs.sh:8443/[redacted] failed")
    #expect(TelemetryScrubber.scrubURL("https://whisp.chat") == "https://whisp.chat")
    #expect(TelemetryScrubber.scrubURL("whisp://auth callback?code=x") == "whisp://[redacted]")
  }

  @Test func replacesIdsAndKeepsOrdinaryText() {
    #expect(
      TelemetryScrubber.scrub(
        "message 0b5e1f9a-1c2d-4e5f-8a9b-0c1d2e3f4a5b from user Xk29dLmQ81vB0pRz7Wq2 discord 123456789012345678")
        == "message [id] from user [id] discord [id]")
    let ordinary = "The whisp server could not complete mls.publish (HTTP 503)."
    #expect(TelemetryScrubber.scrub(ordinary) == ordinary)
  }

  @Test func dropsSensitiveKeysAndScrubsNestedValues() {
    let scrubbed = TelemetryScrubber.scrubDictionary([
      "session_token": "abc", "Cookie": "a=b", "name": "Ana", "url": "https://x.example/a/b?c=d",
      "nested": ["email": "a@b.co", "note": ["mail a@b.co"]], "count": 3,
    ])
    #expect(scrubbed["session_token"] as? String == TelemetryScrubber.redacted)
    #expect(scrubbed["Cookie"] as? String == TelemetryScrubber.redacted)
    #expect(scrubbed["name"] as? String == TelemetryScrubber.redacted)
    #expect(scrubbed["url"] as? String == "https://x.example/[redacted]")
    let nested = scrubbed["nested"] as? [String: Any]
    #expect(nested?["email"] as? String == TelemetryScrubber.redacted)
    #expect(nested?["note"] as? [String] == ["mail [email]"])
    #expect(scrubbed["count"] as? Int == 3)
  }
}

@Suite struct TelemetryRecordTests {
  @Test func networkTagsOnlyUseKnownTransportCategories() {
    let known = TelemetryRecord.actionFailure(CoreError.Network(reason: "the connection failed"), during: "sign in")
    #expect(known.data["transport"] == "connect")
    let unknown = TelemetryRecord.actionFailure(CoreError.Network(reason: "private"), during: "sign in")
    #expect(unknown.data["transport"] == nil)
    #expect(!String(describing: unknown).contains("private"))
  }

  @Test func actionOutagesAreReportedOncePerBurst() {
    let offline = CoreError.Network(reason: "private")
    let failure = TelemetryRecord.actionFailure(offline, during: "sign in")
    #expect(failure.delivery == .event)
    #expect(TelemetryRecord.coreError(offline).delivery == .breadcrumb)
    let welcome = TelemetryRecord.viewerFailure(CoreError.ProtocolFailure(operation: "Welcome validation", reason: "private"))
    #expect(welcome.data["stage"] == "keys")
    let now = ContinuousClock.now
    var recent = RecentReports()
    let accepted = [
      recent.accept(failure, now: now),
      recent.accept(failure, now: now.advanced(by: .seconds(16))),
      recent.accept(welcome, now: now.advanced(by: .seconds(16))),
      recent.accept(failure, now: now.advanced(by: .seconds(30))),
    ]
    #expect(accepted == [true, false, true, true])
    for key in ["body", "messageId", "delivery_id", "jobId", "filePath", "search"] {
      #expect(TelemetryScrubber.isSensitive(key: key))
    }
  }

  @Test func viewerStagesReachSentryWithoutDiagnostics() {
    let url = "https://example.org/private?signature=test"
    let download = TelemetryRecord.viewerFailure(CoreError.Server(operation: "media download", status: 503, reason: url, failure: nil))
    #expect(download.delivery == .event)
    let event = CrashReporting.scrub(CrashReporting.event(download))
    #expect(event.tags?["stage"] == "download")
    #expect(event.tags?["status"] == "503")
    #expect(!String(describing: download).contains("example.org"))
    let decrypt = TelemetryRecord.viewerFailure(CoreError.ProtocolFailure(operation: "attachment authentication", reason: url))
    #expect(decrypt.data["stage"] == "decrypt")
    #expect(decrypt.fingerprint != download.fingerprint)
    let viewed = TelemetryRecord.viewerFailure(
      CoreError.Server(operation: "mls.claimView", status: 412, reason: "", failure: .alreadyViewed), claiming: true)
    #expect(viewed.delivery == .breadcrumb)
    #expect(viewed.data["stage"] == "claim")
  }

  @Test func serverErrorsKeepOperationStatusAndFailureButNotTheReason() {
    let record = TelemetryRecord.coreError(
      .Server(
        operation: "mls.open", status: 409,
        reason: "delivery 0b5e1f9a-1c2d-4e5f-8a9b-0c1d2e3f4a5b for ana@example.com was viewed",
        failure: .alreadyViewed),
      during: "open whisp")
    #expect(record.delivery == .breadcrumb)
    #expect(record.message == "CoreError.Server")
    #expect(
      record.data == [
        "action": "open whisp", "operation": "mls.open", "status": "409", "failure": "already_viewed",
        "error": "Server",
      ])
    let everything = "\(record)"
    #expect(!everything.contains("ana@") && !everything.contains("0b5e1f9a"))
  }

  @Test func unexpectedServerAnswersAreEvents() {
    func delivery(_ status: UInt16, _ failure: FailureReason? = nil) -> TelemetryRecord.Delivery {
      TelemetryRecord.coreError(.Server(operation: "friends.list", status: status, reason: "x", failure: failure))
        .delivery
    }
    #expect(delivery(400) == .event)
    #expect(delivery(404) == .event)
    #expect(delivery(503) == .breadcrumb)
    #expect(delivery(429) == .breadcrumb)
    #expect(delivery(409, .recipientUpdateRequired) == .breadcrumb)
  }

  @Test func everyCaseMapsToAFixedKindWithoutItsText() {
    let secret = "token=abc ana@example.com"
    let cases: [(CoreError, String, TelemetryRecord.Delivery)] = [
      (.NotSignedIn, "NotSignedIn", .breadcrumb),
      (.Unauthorized, "Unauthorized", .breadcrumb),
      (.Network(reason: secret), "Network", .breadcrumb),
      (.SignInFailed(reason: secret), "SignInFailed", .event),
      (.ProtocolFailure(operation: "mls.process", reason: secret), "ProtocolFailure", .event),
      (.Storage(operation: "send journal", reason: secret), "Storage", .event),
      (.ProtectedDataUnavailable, "ProtectedDataUnavailable", .breadcrumb),
      (.AccountChanged(operation: "refresh inbox"), "AccountChanged", .breadcrumb),
      (.InvalidInput(field: "recipientIds", requirement: secret), "InvalidInput", .event),
      (.NotFound(what: secret), "NotFound", .breadcrumb),
      (.NotImplemented(operation: "groups.rename"), "NotImplemented", .event),
    ]
    for (error, kind, delivery) in cases {
      let record = TelemetryRecord.coreError(error)
      #expect(record.message == "CoreError.\(kind)")
      #expect(record.delivery == delivery)
      #expect(record.data["error"] == kind)
      #expect(!"\(record)".contains("abc") && !"\(record)".contains("ana@"))
    }
  }

  @Test func pendingImportRefusalIsAWarningBreadcrumb() {
    // The expected "Finishing your upgrade" state, not a bug: it must not file an error event.
    let record = TelemetryRecord.coreError(.ProtocolFailure(operation: "encryption setup", reason: "x"), during: "send whisp")
    #expect(record.delivery == .breadcrumb)
    #expect(record.level == .warning)
    #expect(record.data["operation"] == "encryption setup")
    #expect(TelemetryRecord.coreError(.ProtocolFailure(operation: "mls.process", reason: "x")).delivery == .event)
  }

  @Test func scrubsOperationNames() {
    let record = TelemetryRecord.coreError(.Storage(operation: "write ana@example.com", reason: "x"))
    #expect(record.data["operation"] == "write [email]")
  }

  @Test func otherErrorsKeepOnlyTypeDomainAndCode() {
    let error = NSError(
      domain: NSCocoaErrorDomain, code: 4, userInfo: [NSFilePathErrorKey: "/var/mobile/ana.jpg"])
    let record = TelemetryRecord.error(error, during: "compress")
    #expect(record.delivery == .event)
    #expect(record.data["domain"] == NSCocoaErrorDomain)
    #expect(record.data["code"] == "4")
    #expect(record.data["action"] == "compress")
    #expect(!"\(record)".contains("ana.jpg"))
  }

  private func item(
    _ id: String, _ status: OutboxStatus, recipients: [RecipientDelivery] = [], groupId: String? = nil
  ) -> OutboxItem {
    OutboxItem(
      jobId: id, mediaKind: .video, recipientIds: ["u1", "u2"], createdAt: .distantPast, status: status,
      groupId: groupId, recipients: recipients)
  }

  @Test func outboxReportsEachNewFailureOnceAfterTheBaseline() {
    var telemetry = OutboxTelemetry()
    let old = item("old", .failed(reason: "x", failure: .expired))
    #expect(telemetry.records(for: [old]).isEmpty)
    #expect(telemetry.records(for: [old, item("job", .sending(lastError: nil))]).isEmpty)

    let failed = item("job", .failed(reason: "disk full at /var/x", failure: .storage))
    let records = telemetry.records(for: [old, failed])
    #expect(records.count == 1)
    #expect(records.first?.delivery == .event)
    #expect(records.first?.message == "Send failed")
    #expect(
      records.first?.data == ["media_kind": "video", "target": "friends", "recipient_count": "2", "failure": "storage"])
    #expect(!"\(records)".contains("job") && !"\(records)".contains("/var"))
    #expect(telemetry.records(for: [old, failed]).isEmpty)
  }

  @Test func blockedSendsAndSkippedRecipientsAreBreadcrumbs() {
    var telemetry = OutboxTelemetry()
    _ = telemetry.records(for: [])
    let records = telemetry.records(for: [
      item("a", .blocked(reason: "x", failure: .sharingRestricted), groupId: "g"),
      item(
        "b", .sent,
        recipients: [.init(userId: "u1", status: .delivered), .init(userId: "u2", status: .skipped)]),
      item("c", .sent, recipients: [.init(userId: "u1", status: .delivered)]),
      item("d", .failed(reason: "x", failure: .recipientUpdateRequired)),
    ])
    #expect(records.map(\.message) == ["Send blocked", "Send skipped recipients", "Send failed"])
    #expect(records.allSatisfy { $0.delivery == .breadcrumb })
    #expect(records[0].data["target"] == "group")
    #expect(records[1].data["skipped_count"] == "1")
    #expect(records[2].data["failure"] == "recipient_update_required")
  }
}

@Suite struct CrashReportingScrubTests {
  @Test func beforeSendRemovesPersonalDataAndKeepsTheUserId() {
    let event = Event(level: .error)
    event.message = SentryMessage(formatted: "open failed for ana@example.com token=abc123")
    event.exceptions = [Exception(value: "GET https://ufs.sh/f/key?sig=1 failed", type: "Error")]
    event.serverName = "Ana's iPhone"
    event.tags = ["operation": "mls.open", "session": "s3cr3t"]
    event.extra = ["caption": "hi Ana"]
    let user = User(userId: "user-1")
    user.email = "ana@example.com"
    user.username = "ana"
    user.ipAddress = "10.0.0.1"
    event.user = user
    let request = SentryRequest()
    request.url = "https://whisp.chat/api/trpc/mls.open?input=x"
    request.queryString = "input=x"
    request.cookies = "__Secure-better-auth.session_token=abc"
    request.headers = ["Authorization": "Bearer abc"]
    event.request = request
    event.context = ["device": ["name": "Ana's iPhone", "model": "iPhone17,1"], "custom": ["email": "a@b.co"]]
    let crumb = Breadcrumb(level: .info, category: "navigation")
    crumb.message = "deep link whisp://open?d=1"
    crumb.setData(value: "a@b.co", key: "email")
    event.breadcrumbs = [crumb]

    let scrubbed = CrashReporting.scrub(event)

    #expect(scrubbed.message?.formatted == "open failed for [email] token=[redacted]")
    #expect(scrubbed.exceptions?.first?.value == "GET https://ufs.sh/[redacted] failed")
    #expect(scrubbed.serverName == nil)
    #expect(scrubbed.tags == ["operation": "mls.open", "session": TelemetryScrubber.redacted])
    #expect(scrubbed.extra?["caption"] as? String == TelemetryScrubber.redacted)
    #expect(scrubbed.user?.userId == "user-1")
    #expect(scrubbed.user?.email == nil)
    #expect(scrubbed.user?.username == nil)
    #expect(scrubbed.user?.ipAddress == nil)
    #expect(scrubbed.request?.url == "https://whisp.chat/[redacted]")
    #expect(scrubbed.request?.queryString == nil)
    #expect(scrubbed.request?.cookies == nil)
    #expect(scrubbed.request?.headers == nil)
    #expect(scrubbed.context?["device"]?["name"] == nil)
    #expect(scrubbed.context?["device"]?["model"] as? String == "iPhone17,1")
    #expect(scrubbed.context?["custom"]?["email"] as? String == TelemetryScrubber.redacted)
    #expect(scrubbed.breadcrumbs?.first?.message == "deep link whisp://open/[redacted]")
    #expect(scrubbed.breadcrumbs?.first?.data?["email"] as? String == TelemetryScrubber.redacted)
  }

  @Test func recordsBecomeEventsAndBreadcrumbs() {
    let record = TelemetryRecord.coreError(.ProtocolFailure(operation: "mls.process", reason: "bad"), during: "open whisp")
    let event = CrashReporting.event(record)
    #expect(event.message?.formatted == "CoreError.ProtocolFailure")
    #expect(event.tags?["operation"] == "mls.process")
    #expect(event.tags?["category"] == "core")
    #expect(event.fingerprint == ["core-error", "ProtocolFailure", "mls.process"])

    let crumb = CrashReporting.breadcrumb(record)
    #expect(crumb.category == "core")
    #expect(crumb.data?["action"] as? String == "open whisp")
  }
}

@Suite struct AnalyticsScrubTests {
  @Test func removesElementTextAndLabels() {
    let chain = #"UIButton:text="Send to Ana"attr__class="UIButton"attr_id="send"attr__aria-label="Ana Smith";UIView:attr__class="UIView""#
    #expect(
      Analytics.scrub(elementsChain: chain)
        == #"UIButton:attr__class="UIButton"attr_id="send";UIView:attr__class="UIView""#)
    #expect(Analytics.scrub(elementsChain: #"UILabel:text="Ana""#) == "UILabel")
  }

  @Test func beforeSendDropsElementText() {
    let properties = Analytics.scrub(properties: [
      "$el_text": "Ana", "$elements_chain": #"UILabel:text="Ana""#, "$screen_name": "Friends",
    ])
    #expect(properties["$el_text"] == nil)
    #expect(properties["$elements_chain"] as? String == "UILabel")
    #expect(properties["$screen_name"] as? String == "Friends")
  }
}

@Suite struct ObservabilitySettingsTests {
  @Test func nothingConfiguredLeavesBothOff() {
    let settings = ObservabilitySettings.parse(
      infoDictionary: [
        "WhispSentryDSN": "", "WhispPostHogAPIKey": "$(WHISP_POSTHOG_API_KEY)", "WhispPostHogSessionReplay": "YES",
      ], isDebug: false)
    #expect(settings.sentry == nil)
    #expect(settings.postHog == nil)
    #expect(settings.issues.isEmpty)
  }

  @Test func validValuesEnableTheSDKs() {
    let settings = ObservabilitySettings.parse(
      infoDictionary: [
        "WhispSentryDSN": "https://key@o1.ingest.example/42", "WhispPostHogAPIKey": "phc_test",
        "WhispPostHogHost": "https://eu.i.posthog.com", "WhispPostHogSessionReplay": "NO",
      ], isDebug: true)
    #expect(settings.sentry == .init(dsn: "https://key@o1.ingest.example/42", environment: "development"))
    #expect(
      settings.postHog == .init(apiKey: "phc_test", host: URL(string: "https://eu.i.posthog.com"), sessionReplay: false))
  }

  @Test func invalidValuesTurnTheSDKOffAndSayWhy() {
    let settings = ObservabilitySettings.parse(
      infoDictionary: [
        "WhispSentryDSN": "http://o1.ingest.example/42", "WhispPostHogAPIKey": "phc_test",
        "WhispPostHogHost": "http://posthog.local", "WhispPostHogSessionReplay": "maybe",
      ], isDebug: false)
    #expect(settings.sentry == nil)
    #expect(settings.postHog == nil)
    #expect(settings.issues == [.invalidSentryDSN, .invalidSessionReplay("maybe"), .invalidPostHogHost])
  }
}

@Suite struct ScreenTests {
  @Test func usesTheExpoRouteNames() {
    #expect(ScreenState(session: .unknown).screen == .splash)
    #expect(ScreenState(session: .signedOut).screen == .login)
    #expect(ScreenState(session: .onboarding).screen == .onboarding)
    #expect(ScreenState(session: .signedIn).screen.rawValue == "Camera")
    #expect(ScreenState(session: .signedIn, hasCapture: true).screen.rawValue == "Media")
    #expect(ScreenState(session: .signedIn, tab: .friends, viewerOpen: true).screen == .viewer)
    #expect(ScreenState(session: .signedIn, tab: .friends, friendsRoute: .groupSettings("g1")).screen.rawValue == "GroupSettings")
    #expect(ScreenState(session: .signedIn, tab: .friends, friendsSheet: .addFriends).screen.rawValue == "AddFriends")
    #expect(ScreenState(session: .signedIn, tab: .profile, profileRoute: .encryption).screen.rawValue == "EncryptionRecovery")
  }

  @Test func onlyMediaScreensPauseReplay() {
    #expect(Set(Screen.allCases.filter(\.showsMedia)) == [.camera, .media, .viewer])
  }
}

@Suite struct IdentityTrackerTests {
  private let ana = Account(id: "ana", name: "Ana", imageUrl: nil, discordUsername: nil)
  private let bo = Account(id: "bo", name: "Bo", imageUrl: nil, discordUsername: nil)

  @Test func identifiesOncePerAccountAndResetsOncePerSignOut() {
    var tracker = IdentityTracker()
    #expect(tracker.next(.unknown) == nil)
    #expect(tracker.next(.signedIn(account: ana)) == .identify(ana, previousAccount: false))
    #expect(tracker.next(.signedIn(account: ana)) == nil)
    #expect(tracker.next(.signedIn(account: bo)) == .identify(bo, previousAccount: true))
    #expect(tracker.next(.signedOut) == .reset)
    #expect(tracker.next(.signedOut) == nil)
    #expect(tracker.next(.signedIn(account: ana)) == .identify(ana, previousAccount: false))
  }

  @Test func signedOutLaunchResetsOnce() {
    var tracker = IdentityTracker()
    #expect(tracker.next(.signedOut) == .reset)
  }
}

@Suite @MainActor struct ObservabilityLaunchTests {
  /// The test host launched through `AppDelegate`, which must start crash
  /// reporting and analytics before anything else so launch crashes are reported.
  @Test func appLaunchStartsObservability() {
    #expect(Observability.isStarted)
  }
}

/// Core errors the app catches without showing them still reach crash
/// reporting, as typed records only.
@Suite(.serialized) @MainActor struct ObservabilityCallSiteTests {
  /// Collects records until the test ends. Other tests run in parallel, so
  /// each test looks for its own records.
  private func recording() -> RecordedTelemetry {
    let recorded = RecordedTelemetry()
    Observability.sink = { recorded.records.append($0) }
    return recorded
  }

  @Test func problemsRecordTheCoreErrorTheyDescribe() async throws {
    let recorded = recording()
    defer { Observability.sink = nil }

    _ = Problem(CoreError.Storage(operation: "observability test", reason: "disk full at /private/var/u-me"))

    try await waitUntil { recorded.first(operation: "observability test") != nil }
    let record = try #require(recorded.first(operation: "observability test"))
    #expect(record.message == "CoreError.Storage")
    #expect(!record.data.values.contains { $0.contains("disk full") || $0.contains("u-me") })
  }

  @Test func viewerReportsVisibleNetworkAndFirstFrameFailures() async throws {
    let recorded = recording()
    defer { Observability.sink = nil }
    let core = GatedOpenCore()
    let sender = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let viewer = ViewerModel(request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[0], sender: sender), []), core: core)
    let opening = Task { await viewer.open() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    viewer.reportSlowViewer()
    #expect(recorded.records.last?.message == "Viewer slow: open")
    #expect(viewer.phase == .opening)
    core.fail("d-1")
    await opening.value
    let network = try #require(recorded.records.last { $0.category == "viewer" && $0.data["error"] == "Network" })
    #expect(network.delivery == .event)
    #expect(network.data["stage"] == "open")
    #expect(!network.data.values.contains("offline"))

    let retry = Task { await viewer.retry() }
    try await waitUntil { core.pendingOpens == ["d-1"] }
    core.resolve("d-1")
    await retry.value
    let before = recorded.records.count
    viewer.videoFailed("stale")
    viewer.videoFailed("d-1")
    viewer.videoFailed("d-1")
    #expect(recorded.records.count == before + 1)
    #expect(recorded.records.last?.data["stage"] == "video_playback")
    await viewer.close()
    let count = recorded.records.count
    viewer.reportSlowViewer()
    #expect(recorded.records.count == count)
  }

  @Test func coreErrorsCaughtDuringStartupAreRecorded() async throws {
    let recorded = recording()
    defer { Observability.sink = nil }

    let model = makeModel(PreviewCore(behavior: .notImplemented, latency: .zero))
    await model.start()

    try await waitUntil { recorded.first(action: "prepare device") != nil }
    #expect(recorded.first(action: "prepare device")?.message == "CoreError.NotImplemented")
  }

  @Test func launchFailuresAreRecordedWithoutTheirValues() {
    let setting = LaunchFailure.invalidSetting(key: "WhispAPIBaseURL", value: "ftp://user:secret@example.com").telemetry
    #expect(setting.data["action"] == "launch")
    #expect(!setting.data.values.contains { $0.contains("secret") || $0.contains("ftp") })

    let core = LaunchFailure.core(.InvalidInput(field: "api_base_url", requirement: "https only")).telemetry
    #expect(core.message == "CoreError.InvalidInput")
    #expect(core.data["field"] == "api_base_url")
    #expect(core.data["action"] == "launch")
  }

  @Test func legacyImportFailuresAreRecordedByKind() {
    let storage = TelemetryRecord.legacyImport(.storage(operation: "legacy key write", reason: "errSecInteractionNotAllowed"))
    #expect(storage.message == "Legacy import failed")
    #expect(storage.data == ["failure": "storage", "operation": "legacy key write"])
    let verification = TelemetryRecord.legacyImport(.verificationFailed(userId: "u-me"))
    #expect(verification.data == ["failure": "verification_failed"])
    #expect(verification.delivery == .event)
  }

  @Test func backgroundSendFailuresAreRecorded() async {
    let reported = Mutex<[String]>([])
    let report: SendRunner.Report = { _, action in reported.withLock { $0.append("\(action)") } }
    let compressing = SendRunner(
      core: ScriptedCore(
        steps: [.success(.compress(mediaKind: .photo, sourcePath: "/a", outputPath: "/b"))],
        interruptionStep: .blocked(reason: "compression")),
      compress: { _, _, _ in throw MediaCompressor.Failure.encodingFailed }, startTransfer: { _ in }, report: report)
    _ = await compressing.run(jobIds: ["job"])

    let broken = SendRunner(
      core: ScriptedCore(steps: [.failure(.Storage(operation: "journal", reason: "full"))]),
      compress: { _, _, _ in }, startTransfer: { _ in }, report: report)
    _ = await broken.run(jobIds: ["job"])

    #expect(reported.withLock { $0 } == ["compress whisp", "advance send"])
  }

  @Test func transferResultsTheCoreRejectsAreRecorded() {
    let reported = Mutex<[String]>([])
    TransferQueue.recordCompletion(
      taskDescription: "not-a-tag", response: nil, error: nil, core: RejectingTransferCore(),
      report: { _, action in reported.withLock { $0.append("\(action)") } })
    #expect(reported.withLock { $0 } == ["record transfer result"])
  }
}

@MainActor
private final class RecordedTelemetry {
  var records: [TelemetryRecord] = []

  func first(operation: String) -> TelemetryRecord? { records.first { $0.data["operation"] == operation } }
  func first(action: String) -> TelemetryRecord? { records.first { $0.data["action"] == action } }
}

private final class RejectingTransferCore: StubCore, @unchecked Sendable {
  override func recordTransferResult(transferTag: String, outcome: TransferOutcome) throws {
    throw CoreError.InvalidInput(field: "transfer_tag", requirement: "must be the tag from UploadTransfer")
  }
}

/// `PrivacyInfo.xcprivacy` declares what whisp and its crash reporting and
/// analytics actually collect: no more, no less.
@Suite struct PrivacyManifestTests {
  private struct Declaration: Equatable {
    var linked: Bool
    var tracking: Bool
    var purposes: Set<String>
  }

  private static let functionality = "NSPrivacyCollectedDataTypePurposeAppFunctionality"
  private static let analytics = "NSPrivacyCollectedDataTypePurposeAnalytics"

  private func declarations() throws -> (tracking: Bool, collected: [String: Declaration]) {
    let url = try #require(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
    let plist = try #require(
      try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil) as? [String: Any])
    let types = try #require(plist["NSPrivacyCollectedDataTypes"] as? [[String: Any]])
    var collected: [String: Declaration] = [:]
    for entry in types {
      let type = try #require(entry["NSPrivacyCollectedDataType"] as? String)
      collected[type] = Declaration(
        linked: try #require(entry["NSPrivacyCollectedDataTypeLinked"] as? Bool),
        tracking: try #require(entry["NSPrivacyCollectedDataTypeTracking"] as? Bool),
        purposes: Set(try #require(entry["NSPrivacyCollectedDataTypePurposes"] as? [String])))
    }
    return (try #require(plist["NSPrivacyTracking"] as? Bool), collected)
  }

  @Test func declaresWhatWhispAndObservabilitySend() throws {
    let (tracking, collected) = try declarations()
    #expect(!tracking)
    let searchHistory = "NSPrivacyCollectedDataTypeSearchHistory"
    let both: Set = [Self.functionality, Self.analytics]
    let expected: [String: Set<String>] = [
      // Profile name: friends see it; not sent to PostHog.
      "NSPrivacyCollectedDataTypeName": [Self.functionality],
      "NSPrivacyCollectedDataTypeEmailAddress": [Self.functionality],
      // Account id: Sentry user and PostHog distinct id.
      "NSPrivacyCollectedDataTypeUserID": both,
      // Push installation id; Sentry's installation id while signed out; PostHog's anonymous id.
      "NSPrivacyCollectedDataTypeDeviceID": both,
      "NSPrivacyCollectedDataTypeOtherUserContent": [Self.functionality],
      searchHistory: [Self.functionality],
      // PostHog: taps and screens; session replay when a build enables it; GeoIP off.
      "NSPrivacyCollectedDataTypeProductInteraction": [Self.analytics],
      "NSPrivacyCollectedDataTypeOtherUsageData": [Self.analytics],
      // Sentry: crashes, errors, breadcrumbs, sessions. No performance data (no tracing or hangs).
      "NSPrivacyCollectedDataTypeCrashData": [Self.functionality],
      "NSPrivacyCollectedDataTypeOtherDiagnosticData": [Self.functionality],
    ]
    #expect(Set(collected.keys) == Set(expected.keys))
    for (type, purposes) in expected {
      #expect(collected[type] == Declaration(linked: type != searchHistory, tracking: false, purposes: purposes), "\(type)")
    }
  }

  /// The settings behind the declarations above.
  @Test func observabilitySendsNoPerformanceDataAndDisablesGeoIP() {
    let sentry = CrashReporting.options(.init(dsn: "https://key@o1.ingest.sentry.io/1", environment: "test"))
    #expect(!sentry.isTracingEnabled)
    #expect(!sentry.enableAppHangTracking, "Hang rate is performance data, which the manifest does not declare")
    #expect(!sentry.sendDefaultPii)

    let postHog = Analytics.config(.init(apiKey: "phc_test", host: nil, sessionReplay: false))
    #expect(postHog.disableGeoIp, "IP-based location must stay off")
    #expect(!postHog.errorTrackingConfig.autoCapture)
    let scrubbed = Analytics.scrub(properties: [:])
    #expect(scrubbed["$geoip_disable"] as? Bool == true)
  }
}
