import Foundation
import Synchronization

/// The time that relative times and streak clocks are written against: now,
/// or (in snapshot tests) the shared fixture's fixed instant, so renders say
/// "2m ago" on every run and on both platforms.
enum AppClock {
  private static let fixed = Mutex<Date?>(nil)

  static var now: Date { fixed.withLock { $0 } ?? .now }

  #if DEBUG
    /// Holds the clock at `date` (nil lets it run again).
    static func fix(_ date: Date?) {
      fixed.withLock { $0 = date }
    }
  #endif
}
