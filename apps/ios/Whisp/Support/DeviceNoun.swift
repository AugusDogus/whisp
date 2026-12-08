import Synchronization
import UIKit

/// What copy calls this device: "iPhone", or "device" on iPad (as Android
/// says "phone" on phones and "device" on tablets). Read anywhere; set once
/// at launch, on the main actor, from the interface idiom.
enum DeviceNoun {
  private static let value = Mutex("iPhone")

  static var current: String { value.withLock { $0 } }

  @MainActor static func adopt(_ idiom: UIUserInterfaceIdiom) {
    value.withLock { $0 = idiom == .pad ? "device" : "iPhone" }
  }
}
