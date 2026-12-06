import SwiftUI

/// Motion tokens (design.md section 2.6). Every token collapses to a short
/// fade with Reduce Motion.
enum Motion {
  /// Glass morphs, chips, shutter to send.
  static func glass(_ reduceMotion: Bool) -> Animation {
    reduceMotion ? .easeInOut(duration: 0.2) : .bouncy(duration: 0.45, extraBounce: 0.05)
  }

  /// Toggles, checkmarks, segment changes.
  static func select(_ reduceMotion: Bool) -> Animation {
    reduceMotion ? .easeInOut(duration: 0.2) : .snappy(duration: 0.25)
  }

  /// Badges, check pops, count changes.
  static func pop(_ reduceMotion: Bool) -> Animation {
    reduceMotion ? .easeInOut(duration: 0.2) : .bouncy(duration: 0.3, extraBounce: 0.15)
  }

  /// Viewer media reveal.
  static func reveal(_ reduceMotion: Bool) -> Animation {
    reduceMotion ? .easeInOut(duration: 0.2) : .smooth(duration: 0.45)
  }

  /// New rail entry; `index` staggers the first six by 40 ms.
  static func rail(_ reduceMotion: Bool, index: Int = 0) -> Animation {
    reduceMotion ? .easeInOut(duration: 0.2) : .bouncy(duration: 0.4).delay(Double(min(index, 6)) * 0.04)
  }

  /// Duration of the burn shader.
  static func burnDuration(_ reduceMotion: Bool) -> Double { reduceMotion ? 0.2 : 0.6 }

  /// Seconds per turn of an unread ring.
  static let ringPeriod: Double = 6
  /// Seconds per halo breath.
  static let breathePeriod: Double = 2.4
}

extension Animation {
  /// Spring used for glass morphs; collapses to a fade with Reduce Motion.
  static func glass(reduceMotion: Bool) -> Animation { Motion.glass(reduceMotion) }
}

extension EnvironmentValues {
  /// Freezes ambient motion (rings, glows, sparks, symbol effects) at a fixed
  /// frame, for deterministic snapshots. Set by `SnapshotTests`.
  @Entry var motionFrozen = false

  /// True when nothing should loop: Reduce Motion is on or motion is frozen.
  var isStill: Bool { accessibilityReduceMotion || motionFrozen }
}

/// Drives an ambient loop at 30 fps, or holds `t = 0` when still.
struct AmbientClock<Content: View>: View {
  @Environment(\.isStill) private var isStill
  @ViewBuilder let content: (_ seconds: Double) -> Content

  var body: some View {
    if isStill {
      content(0)
    } else {
      TimelineView(.animation(minimumInterval: 1 / 30)) { context in
        content(context.date.timeIntervalSinceReferenceDate)
      }
    }
  }
}
