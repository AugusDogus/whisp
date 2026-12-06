import Foundation
import WhispCore

/// The process-wide objects, built once per process.
struct AppRuntime {
  let model: AppModel
  /// The OS-backed scheduler; nil for the in-process demo.
  let scheduler: SendScheduler?
}

enum Launch {
  case ready(AppRuntime)
  case failed(LaunchFailure)
  /// Hosting unit tests: build nothing, touch no Keychain or files.
  case testing

  @MainActor
  static func make(processInfo: ProcessInfo = .processInfo, bundle: Bundle = .main) -> Launch {
    if processInfo.environment["XCTestConfigurationFilePath"] != nil { return .testing }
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
    let scheduler = SendScheduler(core: core, receiptDirectory: directories.transferReceipts)
    let model = AppModel(core: core, sends: scheduler, camera: .live(), directories: directories)
    return .ready(AppRuntime(model: model, scheduler: scheduler))
  }
}
