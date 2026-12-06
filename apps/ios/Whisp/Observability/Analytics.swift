import Foundation
import PostHog
import WhispCore

/// PostHog product analytics (posthog-ios), replacing `posthog-react-native`.
/// Matches the Expo app: manual screen events named after routes
/// (`captureScreens: false`), touch autocapture (`captureTouches: true`), and
/// session replay off unless the build opts in. Autocapture never reads
/// control text or accessibility labels, which hold friends' names and captions.
/// PostHog keeps its default IP-based location (GeoIP) and error tracking stays
/// off. Keep `PrivacyInfo.xcprivacy` in step with what this sends.
enum Analytics {
  static func start(_ settings: ObservabilitySettings.PostHog) {
    PostHogSDK.shared.setup(config(settings))
  }

  static func config(_ settings: ObservabilitySettings.PostHog) -> PostHogConfig {
    let config =
      if let host = settings.host {
        PostHogConfig(projectToken: settings.apiKey, host: host.absoluteString)
      } else {
        PostHogConfig(projectToken: settings.apiKey)
      }
    config.captureScreenViews = false
    config.captureApplicationLifecycleEvents = false
    config.captureElementInteractions = true
    config.captureSwiftUIElementInteractions = true
    config.captureAutocaptureElementText = false
    config.surveys = false
    config.sessionReplay = settings.sessionReplay
    config.sessionReplayConfig.maskAllTextInputs = true
    config.sessionReplayConfig.maskAllImages = true
    config.sessionReplayConfig.maskAllSandboxedViews = true
    config.sessionReplayConfig.captureNetworkTelemetry = false
    config.setBeforeSend { event in scrub(event) }
    return config
  }

  /// Same identity as the Expo app: the user id, with the name as a person
  /// property. The native core does not expose the email the Expo app also sent.
  static func identify(_ account: Account) {
    PostHogSDK.shared.identify(account.id, userProperties: ["name": account.name])
  }

  static func reset() {
    PostHogSDK.shared.reset()
  }

  /// Resets only an identified install, so each signed-out launch keeps its anonymous id.
  static func resetIfIdentified() {
    let sdk = PostHogSDK.shared
    if sdk.getDistinctId() != sdk.getAnonymousId() { sdk.reset() }
  }

  static func screen(_ screen: Screen, replayEnabled: Bool) {
    PostHogSDK.shared.screen(screen.rawValue)
    guard replayEnabled else { return }
    if screen.showsMedia {
      PostHogSDK.shared.stopSessionRecording()
    } else if !PostHogSDK.shared.isSessionReplayActive() {
      PostHogSDK.shared.startSessionRecording(resumeCurrent: true)
    }
  }

  static func scrub(_ event: PostHogEvent) -> PostHogEvent {
    event.properties = scrub(properties: event.properties)
    return event
  }

  /// Autocapture describes the tapped element; drop anything that is user
  /// content (its text and accessibility label) and keep the element classes.
  static func scrub(properties: [String: Any]) -> [String: Any] {
    var properties = properties
    properties["$el_text"] = nil
    if let chain = properties["$elements_chain"] as? String {
      properties["$elements_chain"] = scrub(elementsChain: chain)
    }
    return properties
  }

  private static let elementText = TelemetryScrubber.regex(
    #"(?<=[:"])(text|attr__aria-label|attr__title|attr__placeholder|attr__value)="(?:[^"\\]|\\.)*""#)

  /// The `:` left behind when every attribute of an element was removed.
  private static let emptyAttributes = TelemetryScrubber.regex(#":(?=;|$)"#)

  /// Keeps element classes and ids; drops text and labels (friends' names, captions).
  static func scrub(elementsChain chain: String) -> String {
    let stripped = elementText.stringByReplacingMatches(
      in: chain, range: NSRange(chain.startIndex..., in: chain), withTemplate: "")
    return emptyAttributes.stringByReplacingMatches(
      in: stripped, range: NSRange(stripped.startIndex..., in: stripped), withTemplate: "")
  }
}
