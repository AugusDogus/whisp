import SwiftUI
import Testing
import WhispCore

@testable import Whisp

/// whisp spends one accent on "waiting for you" (design.md 2.1, 3.2).
@Suite struct AccentTests {
  @Test @MainActor func videosShareThePhotoAccent() {
    #expect(MediaKind?.some(.video).fill == MediaKind?.some(.photo).fill)
    #expect(UnreadAccent.colors == (Theme.signal, Theme.signalLight))
    let video = FriendStatus.received(.video, at: .now, unread: true)
    let photo = FriendStatus.received(.photo, at: .now, unread: true)
    #expect(video.textStyle == photo.textStyle)
    #expect(video.glyph?.name != photo.glyph?.name, "the play glyph tells a video apart")
  }

  @Test func darkSurfacesSpendLessAccent() {
    for count in 1...3 {
      for diameter: CGFloat in [32, 56] {
        let light = UnreadWeight(count: count, diameter: diameter, dark: false, increasedContrast: false)
        let dark = UnreadWeight(count: count, diameter: diameter, dark: true, increasedContrast: false)
        #expect(dark.stroke <= light.stroke)
        #expect(dark.stroke >= 2, "dark unread keeps a ring")
        #expect(dark.halo <= light.halo / 3 + 0.0001)
      }
      let light = UnreadWeight(count: count, diameter: 56, dark: false, increasedContrast: false)
      let dark = UnreadWeight(count: count, diameter: 56, dark: true, increasedContrast: false)
      #expect(dark.stroke < light.stroke)
    }
  }

  @Test func theHaloGrowsWithTheCount() {
    for dark in [false, true] {
      let halos = (1...3).map { UnreadWeight(count: $0, diameter: 56, dark: dark, increasedContrast: false).halo }
      #expect(halos == halos.sorted())
      #expect(halos[0] < halos[2])
    }
  }

  @Test func increasedContrastThickensTheRing() {
    for dark in [false, true] {
      #expect(UnreadWeight(count: 1, diameter: 56, dark: dark, increasedContrast: true).stroke == 4)
    }
  }
}
