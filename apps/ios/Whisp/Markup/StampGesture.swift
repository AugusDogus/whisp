import SwiftUI
import UIKit

/// One continuous edit, including any number of transitions between pinch and drag.
/// Changing finger count only resets the baseline. It never moves or deletes a stamp.
struct StampMovement {
  let id: UUID
  private(set) var delta = CGSize.zero
  private(set) var magnification: CGFloat = 1
  private(set) var rotation: CGFloat = 0
  private(set) var trash = EmoteTrash.hidden
  private(set) var distance: CGFloat = 0
  private var last: CGPoint
  private var span: CGVector?
  private var waitingForDrag = true

  init(id: UUID, start: CGPoint) {
    self.id = id
    last = start
  }

  mutating func rebase(at point: CGPoint, span: CGVector? = nil) {
    last = point
    self.span = span
    waitingForDrag = span == nil
    trash = .hidden
  }

  @discardableResult
  mutating func move(to point: CGPoint, span next: CGVector? = nil, bin: CGPoint?) -> Bool {
    let dx = point.x - last.x, dy = point.y - last.y
    if waitingForDrag && hypot(dx, dy) < 4 { return false }
    waitingForDrag = false
    delta.width += dx
    delta.height += dy
    last = point
    if let next, let span {
      magnification *= max(1, hypot(next.dx, next.dy)) / max(1, hypot(span.dx, span.dy))
      // The signed angle between samples stays continuous across the +/- pi boundary.
      rotation += atan2(span.dx * next.dy - span.dy * next.dx, span.dx * next.dx + span.dy * next.dy)
      self.span = next
    } else if let bin {
      distance = hypot(point.x - bin.x, point.y - bin.y)
      trash = trash.moved(distance: distance)
    }
    return true
  }
}

/// SwiftUI's separate drag and magnification gestures can end at different
/// times. Keep the selected stamp until the last touch leaves the canvas.
struct StampGesture: UIGestureRecognizerRepresentable {
  let editor: MarkupEditor
  let canvas: CGSize
  let origin: CGPoint
  let enabled: Bool
  @Binding var movement: StampMovement?

  func makeUIGestureRecognizer(context: Context) -> Recognizer {
    let recognizer = Recognizer()
    updateUIGestureRecognizer(recognizer, context: context)
    return recognizer
  }

  func updateUIGestureRecognizer(_ recognizer: Recognizer, context: Context) {
    recognizer.isEnabled = enabled
    recognizer.origin = origin
    recognizer.bin = editor.sendCenter
    recognizer.hit = { point, pinching in
      editor.stamps.last { $0.hit(point, in: canvas, pinching: pinching) }
    }
  }

  func handleUIGestureRecognizerAction(_ recognizer: Recognizer, context: Context) {
    switch recognizer.state {
    case .began, .changed: movement = recognizer.edit
    case .ended:
      if let edit = recognizer.edit {
        editor.finishDrag(edit.id, delta: edit.delta, magnification: edit.magnification,
          rotation: edit.rotation, trash: edit.trash, canvas: canvas)
      }
      movement = nil
    case .cancelled, .failed: movement = nil
    default: break
    }
  }

  final class Recognizer: UIGestureRecognizer {
    var origin = CGPoint.zero
    var bin: CGPoint?
    var hit: ((CGPoint, Bool) -> Stamp?)?
    private(set) var edit: StampMovement?
    private var emote = false
    // Stable order keeps the span from flipping by half a turn between samples.
    private var fingers: [UITouch] = []

    override func reset() {
      super.reset()
      fingers.removeAll()
      edit = nil
      emote = false
    }

    private var contact: (point: CGPoint, span: CGVector?) {
      let a = fingers.first?.location(in: nil) ?? .zero
      guard fingers.count == 2 else { return (a, nil) }
      let b = fingers[1].location(in: nil)
      return (CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2), CGVector(dx: b.x - a.x, dy: b.y - a.y))
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
      fingers.append(contentsOf: touches)
      guard fingers.count <= 2 else {
        state = state == .possible ? .failed : .cancelled
        return
      }
      let (point, span) = contact
      if state == .possible {
        let local = CGPoint(x: point.x - origin.x, y: point.y - origin.y)
        if let stamp = hit?(local, span != nil) {
          edit = StampMovement(id: stamp.id, start: point)
          emote = stamp.isEmote
        }
      }
      edit?.rebase(at: point, span: span)
      if span != nil, edit != nil { state = state == .possible ? .began : .changed }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
      let (point, span) = contact
      if edit?.move(to: point, span: span, bin: emote ? bin : nil) == true {
        state = state == .possible ? .began : .changed
      }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
      if fingers.count == 1, state != .possible {
        edit?.move(to: contact.point, bin: emote ? bin : nil)
      }
      fingers.removeAll { touches.contains($0) }
      if fingers.isEmpty {
        state = state == .possible ? .failed : .ended
      } else if state != .possible {
        edit?.rebase(at: contact.point)
        state = .changed
      }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) {
      state = state == .possible ? .failed : .cancelled
    }
  }
}
