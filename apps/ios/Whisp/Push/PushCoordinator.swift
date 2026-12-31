import Foundation
import os
import UIKit
import UserNotifications
import WhispCore

/// APNs registration through the core, notification permission, and taps.
///
/// The server sends through Expo's push service, so the core exchanges the
/// APNs token for an Expo token (core-contract.md, "Push notifications").
/// Push data is only a navigation hint: taps go through
/// `AppModel.open(_:)`, which refreshes before showing anything.
@MainActor
final class PushCoordinator: NSObject {
  struct Configuration: Equatable, Sendable {
    /// EAS project UUID; push registration is skipped without it.
    var expoProjectId: String?
    /// Must match the `aps-environment` entitlement.
    var environment: ApnsEnvironment
    var appId = "whisp.chat"
  }

  private let core: any WhispCoreProtocol
  private let preferences: AppPreferences
  private let configuration: Configuration
  weak var model: AppModel?
  /// The Expo token from the last successful registration.
  private(set) var expoToken: String?
  private var lastDeviceToken: String?

  init(core: any WhispCoreProtocol, preferences: AppPreferences, configuration: Configuration) {
    self.core = core
    self.preferences = preferences
    self.configuration = configuration
    super.init()
  }

  /// Installs the notification delegate. Call during launch so a tap that
  /// launched the app is delivered.
  func install() {
    UNUserNotificationCenter.current().delegate = self
  }

  /// Signed in and active: re-register so the server has a current token.
  func refreshRegistration() {
    Task {
      let settings = await UNUserNotificationCenter.current().notificationSettings()
      guard Self.isAllowed(settings.authorizationStatus) else { return }
      UIApplication.shared.registerForRemoteNotifications()
    }
  }

  /// Asks for alert, sound, and badge permission, then registers on success.
  @discardableResult
  func requestAuthorization() async -> Bool {
    do {
      let granted = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
      if granted { UIApplication.shared.registerForRemoteNotifications() }
      return granted
    } catch {
      Observability.recordLater(error, during: "notification permission")
      Logger.push.error("Requesting notification permission failed: \(error.localizedDescription, privacy: .private)")
      return false
    }
  }

  static func isAllowed(_ status: UNAuthorizationStatus) -> Bool {
    switch status {
    case .authorized, .provisional, .ephemeral: true
    case .denied, .notDetermined: false
    @unknown default: false
    }
  }

  func didRegister(deviceToken: Data) {
    let hex = deviceToken.map { String(format: "%02x", $0) }.joined()
    guard let projectId = configuration.expoProjectId else {
      Logger.push.notice("Push registration skipped: WhispEASProjectID is not set for this build.")
      return
    }
    guard model?.account != nil else { return }
    lastDeviceToken = hex
    let registration = PushRegistration(
      deviceToken: hex, service: .apns(environment: configuration.environment),
      installationId: preferences.installationId, appId: configuration.appId, expoProjectId: projectId)
    let core = core
    Task {
      do {
        expoToken = try await core.registerPushToken(registration: registration)
      } catch {
        // Notifications stay off for this session; the next activation retries.
        Logger.push.error("Registering the push token failed: \(error.localizedDescription, privacy: .private)")
        Observability.recordLater(error, during: "register push token")
      }
    }
  }

  func didFailToRegister(_ error: any Error) {
    Observability.recordLater(error, during: "register APNs")
    Logger.push.error("APNs registration failed: \(error.localizedDescription, privacy: .private)")
  }

  /// Mirrors unread whisps on the app icon.
  func updateBadge(_ count: Int) {
    Task {
      let settings = await UNUserNotificationCenter.current().notificationSettings()
      guard settings.badgeSetting == .enabled else { return }
      do {
        try await UNUserNotificationCenter.current().setBadgeCount(count)
      } catch {
        Observability.recordLater(error, during: "update badge")
        Logger.push.notice("Updating the badge failed: \(error.localizedDescription, privacy: .private)")
      }
    }
  }

  /// Remove every copy of this alert without waiting on Notification Center during playback.
  func dismissViewed(_ deliveryId: String) {
    UNUserNotificationCenter.current().getDeliveredNotifications { @Sendable notifications in
      let ids = Self.viewedIdentifiers(in: notifications.map(\.request), deliveryId: deliveryId)
      if !ids.isEmpty { UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids) }
    }
  }

  nonisolated static func viewedIdentifiers(in requests: [UNNotificationRequest], deliveryId: String) -> [String] {
    guard !deliveryId.isEmpty else { return [] }
    return requests.compactMap { request in
      let data = messageData(request.content.userInfo)
      guard data["type"] as? String == "message", data["deliveryId"] as? String == deliveryId else { return nil }
      return request.identifier
    }
  }

  /// Group navigation only carries the group ID. Read the delivery from the original Expo payload.
  private nonisolated static func messageData(_ info: [AnyHashable: Any]) -> [AnyHashable: Any] {
    if info["type"] != nil { return info }
    if let body = info["body"] as? [AnyHashable: Any] { return body }
    if let text = info["body"] as? String,
      let body = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [AnyHashable: Any]
    { return body }
    return info
  }

  struct Tap: Equatable, Sendable {
    let identifier: String
    let date: Date
    let target: NotificationTarget
  }

  // Scene connection and the notification delegate can deliver the same tap.
  private var lastTap: Tap?

  func open(_ tap: Tap) {
    guard tap != lastTap, let model else { return }
    lastTap = tap
    model.open(tap.target)
  }

  /// In the foreground the lists update instead of a banner (as in Expo).
  private func refresh(payload: String?) async {
    guard let payload, let target = parseNotification(payload: payload), model != nil else { return }
    if case .updateRequired = target {
      await model?.checkAppVersion()
      return
    }
    do { try await core.refreshForNotification(target: target) } catch {
      Logger.push.notice("Refreshing for a notification failed: \(error.localizedDescription, privacy: .private)")
      Observability.recordLater(error, during: "refresh for notification")
    }
  }

  nonisolated static func payload(_ userInfo: [AnyHashable: Any]) -> String? {
    let object = Dictionary(uniqueKeysWithValues: userInfo.compactMap { key, value in (key as? String).map { ($0, value) } })
    guard JSONSerialization.isValidJSONObject(object),
      let data = try? JSONSerialization.data(withJSONObject: object)
    else { return nil }
    return String(decoding: data, as: UTF8.self)
  }
}

extension PushCoordinator.Tap {
  init?(_ response: UNNotificationResponse) {
    let request = response.notification.request
    guard response.actionIdentifier == UNNotificationDefaultActionIdentifier,
      let payload = PushCoordinator.payload(request.content.userInfo),
      let target = parseNotification(payload: payload) else { return nil }
    self.init(identifier: request.identifier, date: response.notification.date, target: target)
  }
}

// UIKit requires its completion handlers on the main thread. The async versions
// of these methods call them from a background thread, which can crash the app.
extension PushCoordinator: @MainActor UNUserNotificationCenterDelegate {
  func userNotificationCenter(
    _ center: UNUserNotificationCenter, willPresent notification: UNNotification,
    withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
  ) {
    let payload = Self.payload(notification.request.content.userInfo)
    Task { await refresh(payload: payload) }
    completionHandler([])
  }

  func userNotificationCenter(
    _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
    withCompletionHandler completionHandler: @escaping () -> Void
  ) {
    defer { completionHandler() }
    if let tap = Tap(response) { open(tap) }
  }
}
