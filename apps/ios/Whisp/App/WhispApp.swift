import SwiftUI
import UIKit

@main
struct WhispApp: App {
  @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
  @Environment(\.scenePhase) private var scenePhase

  var body: some Scene {
    WindowGroup {
      switch appDelegate.launch {
      case .ready(let runtime):
        RootView()
          .onOpenURL { runtime.model.open(friendLink: $0) }
          .environment(runtime.model)
          .environment(runtime.model.router)
          .environment(\.push, runtime.push)
          .onChange(of: scenePhase == .active && runtime.model.session != .unknown, initial: true) { _, ready in
            guard ready, SevenTV.claimFirstLaunch(in: .standard) else { return }
            Task.detached(priority: .utility) { await SevenTV.shared.prefetchPopularPreviews() }
          }
      case .failed(let failure):
        LaunchFailureView(problem: failure.problem)
      case .testing:
        Color.clear
      }
    }
  }
}

@MainActor
final class AppDelegate: NSObject, UIApplicationDelegate {
  /// Built on first access, which is `didFinishLaunching` for both foreground
  /// and background launches, so the background URLSession reconnects early.
  private(set) lazy var launch = Launch.make()

  func application(
    _ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
  ) -> Bool {
    DeviceNoun.adopt(UIDevice.current.userInterfaceIdiom)
    // Before `launch` is built, so crashes while building it are reported.
    Observability.start()
    if case .failed(let failure) = launch { Observability.record(failure.telemetry) }
    if case .ready(let runtime) = launch {
      Observability.observe(runtime.model)
      runtime.scheduler?.registerBackgroundTask()
      runtime.push?.install()
    }
    return true
  }

  func application(
    _ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
    completionHandler: @escaping () -> Void
  ) {
    guard identifier == TransferQueue.sessionIdentifier, case .ready(let runtime) = launch,
      let scheduler = runtime.scheduler
    else {
      completionHandler()
      return
    }
    scheduler.backgroundEvents.add(completionHandler)
  }

  func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
    if case .ready(let runtime) = launch { runtime.push?.didRegister(deviceToken: deviceToken) }
  }

  func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: any Error) {
    if case .ready(let runtime) = launch { runtime.push?.didFailToRegister(error) }
  }

  func applicationDidReceiveMemoryWarning(_ application: UIApplication) {
    Observability.breadcrumb("memory warning")
  }
}

extension EnvironmentValues {
  /// Notification permission and registration; nil in previews and the demo.
  @Entry var push: PushCoordinator?
}
