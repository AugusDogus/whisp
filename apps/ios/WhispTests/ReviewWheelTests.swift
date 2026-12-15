#if DEBUG
  import SwiftUI
  import Testing
  @testable import Whisp

  @Suite struct ReviewWheelTests {
    @Test func reviewOpensWithTheEmoteArc() {
      #expect(EnvironmentValues().reviewLayout == .arc)
      #expect(ReviewTool.allCases.map(\.title) == ["Text", "Draw", "Emotes", "Save"])
    }

    @Test func arcFollowsTheToolsThroughTheFold() {
      let folded = ToolArc(flat: false, progress: 0)
      let middle = ToolArc(flat: false, progress: 0.5)
      let open = ToolArc(flat: false, progress: 1)
      #expect(abs(middle.width - (folded.width + open.width) / 2) < 0.01)
      for arc in [folded, middle, open] {
        let bounds = CGRect(x: 0, y: 0, width: arc.width, height: arc.height)
        let path = arc.path(in: bounds)
        #expect(abs(path.boundingRect.width - bounds.width) < 0.1)
        #expect(abs(path.boundingRect.height - bounds.height) < 0.1)
        for tool in ReviewTool.allCases {
          #expect(path.contains(arc.position(tool)))
        }
      }
    }

    @Test func textToolsStraightenWithoutShrinkingOrMovingSideways() {
      let open = ToolArc(flat: false, progress: 1)
      for bend: CGFloat in [1, 0.5, 0] {
        let arc = ToolArc(flat: false, progress: 1, bend: bend)
        let bounds = CGRect(x: 0, y: 0, width: arc.width, height: arc.height)
        let path = arc.path(in: bounds)
        #expect(abs(path.boundingRect.width - open.width) < 0.1)
        #expect(abs(path.boundingRect.height - (56 + 36 * bend)) < 0.1)
        for slot in -2...2 {
          let button = arc.position(slot: slot)
          #expect(path.contains(button))
          #expect(button.x == open.position(slot: slot).x)
          #expect(abs(button.y - (28 + (open.position(slot: slot).y - 28) * bend)) < 0.01)
        }
      }
    }

    @Test func directionsAndCancellation() {
      func tool(_ x: CGFloat, _ y: CGFloat) -> ReviewTool? {
        ReviewTool.at(CGPoint(x: 112 + x, y: 112 + y), radius: 112)
      }
      #expect(tool(0, -80) == .text)
      #expect(tool(80, 0) == .draw)
      #expect(tool(0, 80) == .emote)
      #expect(tool(-80, 0) == .save)
      #expect(tool(0, 0) == nil)
      #expect(tool(55, -55) == nil)
      #expect(tool(0, 130) == nil)
    }
  }
#endif
