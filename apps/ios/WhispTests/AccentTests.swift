import SwiftUI
import Testing
import WhispCore

@testable import Whisp

@Suite struct AccentTests {
  @Test @MainActor func receiptsUseMediaColorsAndTheRailKeepsThePersonalAccent() {
    #expect(UnreadAccent.colors == (Theme.signal, Theme.signalLight))
    let video = FriendStatus.received(.video, at: .now, unread: true)
    let photo = FriendStatus.received(.photo, at: .now, unread: true)
    #expect(video.textStyle != photo.textStyle)
    #expect(FriendStatus.received(nil, at: nil, unread: true).textStyle == Theme.signalInk)
    #expect(FriendStatus.received(.video, at: .now, unread: false).textStyle == Theme.ash)
    for style in [UIUserInterfaceStyle.light, .dark] {
      for contrast in [UIAccessibilityContrast.normal, .high] {
        let traits = UITraitCollection(traitsFrom: [.init(userInterfaceStyle: style), .init(accessibilityContrast: contrast)])
        func channels(_ ink: Color) -> (red: CGFloat, blue: CGFloat) {
          var red: CGFloat = 0
          var blue: CGFloat = 0
          let color = UIColor(ink).resolvedColor(with: traits)
          #expect(color.getRed(&red, green: nil, blue: &blue, alpha: nil))
          return (red, blue)
        }
        let red = channels(photo.textStyle)
        let purple = channels(video.textStyle)
        #expect(red.red > red.blue)
        #expect(purple.blue > purple.red)
      }
    }
  }

  @Test @MainActor func friendsAndHistoryMatchForEveryDirectionMediaAndOpenState() {
    for opened in [true, false] {
      for outgoing in [true, false] {
        for kind in [MediaKind.photo, .video, nil] {
          let now = Date.now
          let entry = FriendHistoryEntry(id: "test", sentByMe: outgoing, sentAt: now, openedAt: opened ? now : nil, mediaKind: kind)
          let status: FriendStatus = outgoing ? .sent(kind, at: now, opened: opened) : .received(kind, at: now, unread: !opened)
          let expected: ReceiptGlyph = outgoing ? .sent(opened: opened, kind: kind) : .received(unread: !opened, kind: kind)
          #expect(status.receipt == expected)
          #expect(ReceiptGlyph(entry) == expected)
        }
      }
    }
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
