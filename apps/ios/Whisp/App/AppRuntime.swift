import Foundation
import WhispCore

/// The process-wide objects, built once per process.
struct AppRuntime {
  let model: AppModel
  /// The OS-backed scheduler; nil for the in-process demo.
  let scheduler: SendScheduler?
  /// APNs and notification taps; nil for the in-process demo.
  let push: PushCoordinator?
}

enum Launch {
  case ready(AppRuntime)
  case failed(LaunchFailure)
  /// Hosting unit tests: build nothing, touch no Keychain or files.
  case testing

  @MainActor
  static func make(processInfo: ProcessInfo = .processInfo, bundle: Bundle = .main) -> Launch {
    if processInfo.environment["XCTestConfigurationFilePath"] != nil { return .testing }
    #if DEBUG && WHISP_AUTO_SAVE_DEMO
      let preferences = AppPreferences(defaults: UserDefaults(suiteName: "whisp.autoSaveDemo") ?? .standard)
      preferences.onboardingComplete = true
      return .ready(DemoRuntime.make(preferences: preferences))
    #elseif DEBUG && WHISP_RECEIPT_DEMO
      return .ready(DemoRuntime.receipts())
    #else
      return configured(processInfo: processInfo, bundle: bundle)
    #endif
  }

  @MainActor
  private static func configured(processInfo: ProcessInfo, bundle: Bundle) -> Launch {
    #if DEBUG
      if processInfo.arguments.contains("-WhispDemo") { return .ready(DemoRuntime.make()) }
    #endif
    let settings: BuildSettings
    switch BuildSettings.parse(infoDictionary: bundle.infoDictionary ?? [:]) {
    case .success(let value): settings = value
    case .failure(let failure): return .failed(failure)
    }
    let directories = AppDirectories.standard
    let core: WhispCore
    do {
      core = try WhispCore(
        config: .live(settings: settings, directories: directories, bundle: bundle),
        secureStore: KeychainStore())
    } catch let error as CoreError {
      return .failed(.core(error))
    } catch {
      return .failed(.core(.InvalidInput(field: "config", requirement: error.localizedDescription)))
    }
    let preferences = AppPreferences.standard
    let scheduler = SendScheduler(core: core, receiptDirectory: directories.transferReceipts)
    let model = AppModel(
      core: core, sends: scheduler, camera: Self.camera(), directories: directories, preferences: preferences,
      settings: settings, janitor: SentJobJanitor(core: core))
    let push = PushCoordinator(
      core: core, preferences: preferences,
      configuration: .init(
        expoProjectId: settings.easProjectID, environment: settings.apnsEnvironment,
        appId: bundle.bundleIdentifier ?? "whisp.chat"))
    push.model = model
    let migration = LegacyMigration(importer: LegacyImporter(core: core))
    model.beforeRestore = {
      if preferences.legacyMigrationDone { return nil }
      return await migration.run()
    }
    model.onActive = { [weak push] in push?.refreshRegistration() }
    model.onCountsChanged = { [weak push] count in push?.updateBadge(count) }
    return .ready(AppRuntime(model: model, scheduler: scheduler, push: push))
  }

  /// The Simulator has no camera; Debug Simulator builds use rendered sample
  /// photos and videos so sends can be exercised against a local server.
  @MainActor
  private static func camera() -> CameraModel {
    #if DEBUG && targetEnvironment(simulator)
      if !CaptureEngine.hasCamera { return CameraModel(source: .sample) }
    #endif
    return .live()
  }
}
