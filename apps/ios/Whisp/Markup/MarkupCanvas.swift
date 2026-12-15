import SwiftUI

@Observable @MainActor final class MarkupEditor {
  enum Tool: Equatable {
    case brush(Markup.Stroke.Kind)
    case eraser
  }

  var active = false
  private(set) var lastBrush = Markup.Stroke.Kind.pen
  var tool = Tool.brush(.pen) {
    didSet {
      if case .brush(let kind) = tool { lastBrush = kind }
      cancel()
    }
  }
  var ink = Markup.Ink.white
  var weight = Markup.Weight.medium
  #if DEBUG
    var stamps: [Stamp] = []
  #endif

  var export: [Markup] {
    #if DEBUG
      history.items + stamps.map(Markup.stamp)
    #else
      history.items
    #endif
  }

  var history = MarkupHistory()
  private var previousErase: CGPoint?
  /// Committed items currently shown (updated only on commit/undo/redo/erase-hit, never while extending a stroke).
  private var erasePreview: [Markup]?
  /// In-progress brush stroke kept separate so committed strokes stay cached on GPU while drawing.
  private(set) var activeStroke: Markup.Stroke?
  /// Identifies `activeStroke` for the sealed segment layers; bumped per stroke.
  private(set) var activeSerial: Int = 0
  /// Incremental geometry of a freehand `activeStroke` (see `activeSegments(in:)`).
  @ObservationIgnored private var segments = ActiveSegments.Builder()
  /// Pixels of the active stroke's sealed parts (see `SealedTiles`).
  @ObservationIgnored let sealedTiles = SealedTiles()
  /// Hit geometry of `erasePreview`'s strokes for the current sweep, built once per stroke.
  @ObservationIgnored private var eraseTargets: [EraseTarget] = []
  /// Bumped when `activeStroke` mutates so only the active-stroke overlay redraws.
  private(set) var activeVersion: Int = 0

  var committedVisible: [Markup] { erasePreview ?? history.items }

  var visible: [Markup] {
    if let activeStroke { return committedVisible + [.stroke(activeStroke)] }
    return committedVisible
  }

  /// The active stroke at `canvas` size, as `Stroke.path(in:)` draws it on commit,
  /// split so a touch sample costs O(`ActiveSegments.samples`) however long the
  /// stroke: a freehand stroke seals every run of samples into a path that is
  /// never rebuilt or redrawn, and only the tail to the finger changes.
  func activeSegments(in canvas: CGSize) -> ActiveSegments? {
    guard let stroke = activeStroke else { return nil }
    guard stroke.kind == .pen || stroke.kind == .highlighter else {
      return ActiveSegments(sealed: [], tail: stroke.path(in: canvas))
    }
    return segments.update(stroke, canvas: canvas)
  }

  func start(at location: CGPoint, canvas: CGSize) {
    switch tool {
    case .brush(let kind):
      erasePreview = nil
      segments = ActiveSegments.Builder()
      activeStroke = Markup.Stroke(kind: kind, ink: ink, weight: weight, start: location.normalized(in: canvas))
      activeSerial &+= 1
      activeVersion &+= 1
    case .eraser:
      activeStroke = nil
      segments = ActiveSegments.Builder()
      erasePreview = history.items
      eraseTargets = history.items.map { EraseTarget($0, canvas: canvas) }
      drag(to: location, canvas: canvas)
    }
  }

  func drag(to location: CGPoint, canvas: CGSize) {
    switch tool {
    case .brush:
      guard activeStroke != nil else { return }
      activeStroke?.extend(to: location.normalized(in: canvas))
      activeVersion &+= 1
    case .eraser:
      guard let remaining = erasePreview, remaining.count == eraseTargets.count else { return }
      // Include the whole sweep even when fast motion skips over a thin stroke.
      let previous = previousErase ?? location
      let radius = EraseTarget.radius
      let dx = location.x - previous.x, dy = location.y - previous.y
      let steps = max(1, Int(ceil(hypot(dx, dy) / radius)))
      var hit = IndexSet()
      for step in 1...steps {
        let fraction = CGFloat(step) / CGFloat(steps)
        let sample = CGPoint(x: previous.x + dx * fraction, y: previous.y + dy * fraction)
        for index in eraseTargets.indices where !hit.contains(index) && eraseTargets[index].contains(sample) {
          hit.insert(index)
        }
      }
      previousErase = location
      // Publish only a sweep that removed something: the committed layer redraws on change.
      guard !hit.isEmpty else { return }
      erasePreview = remaining.enumerated().filter { !hit.contains($0.offset) }.map(\.element)
      eraseTargets = eraseTargets.enumerated().filter { !hit.contains($0.offset) }.map(\.element)
    }
  }

  func commit() {
    if let activeStroke {
      history.commit(history.items + [.stroke(activeStroke)])
      cancel()
    } else if let erasePreview {
      history.commit(erasePreview)
      cancel()
    }
  }

  func cancel() {
    activeStroke = nil
    segments = ActiveSegments.Builder()
    sealedTiles.reset()
    erasePreview = nil
    eraseTargets = []
    previousErase = nil
  }

  func finish() {
    commit()
    active = false
  }
}

extension CGPoint {
  fileprivate func normalized(in size: CGSize) -> CGPoint {
    CGPoint(x: min(1, max(0, x / size.width)), y: min(1, max(0, y / size.height)))
  }
}

/// Separate committed strokes (cached as a GPU layer) from the active stroke so
/// freehand drawing redraws only the single stroke under the finger in O(1) time.
struct MarkupLayer: View {
  let editor: MarkupEditor

  var body: some View {
    ZStack {
      CommittedMarkupLayer(items: editor.committedVisible)
      ActiveMarkupLayer(editor: editor)
    }
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }
}

private struct CommittedMarkupLayer: View, Equatable {
  let items: [Markup]

  var body: some View {
    Canvas { context, size in
      context.withCGContext { cg in
        UIGraphicsPushContext(cg)
        defer { UIGraphicsPopContext() }
        for item in items { item.draw(in: cg, canvas: size) }
      }
    }
    .drawingGroup()
  }
}

/// The active stroke as it will be committed. Sealed segments are stroked
/// once each into `SealedTiles`, whose images SwiftUI keeps while only the
/// tail redraws. Every part is drawn opaque and the group takes the stroke's
/// opacity once, so a highlighter never darkens where it overlaps itself.
private struct ActiveMarkupLayer: View {
  let editor: MarkupEditor
  @Environment(\.displayScale) private var scale

  var body: some View {
    let _ = editor.activeVersion
    GeometryReader { proxy in
      if let active = editor.activeStroke, let segments = editor.activeSegments(in: proxy.size) {
        let width = active.width(in: proxy.size)
        let tiles = editor.sealedTiles.update(
          stroke: editor.activeSerial, sealed: segments.sealed, canvas: proxy.size, scale: scale,
          ink: active.ink, width: width)
        let parts = ZStack(alignment: .topLeading) {
          SealedTilesLayer(tiles: tiles).equatable()
          Canvas { context, _ in
            context.withCGContext { cg in
              Markup.Stroke.strokeOpaque(segments.tail, in: cg, ink: active.ink, width: width)
            }
          }
        }
        if active.opacity < 1 {
          parts.compositingGroup().opacity(active.opacity)
        } else {
          parts
        }
      }
    }
  }
}

private struct SealedTilesLayer: View, Equatable {
  let tiles: SealedTiles.Snapshot

  nonisolated static func == (a: Self, b: Self) -> Bool { a.tiles.id == b.tiles.id }

  var body: some View {
    ZStack(alignment: .topLeading) {
      ForEach(tiles.tiles) { tile in
        Image(decorative: tile.image, scale: tiles.scale)
          .offset(x: tile.origin.x, y: tile.origin.y)
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
  }
}

/// The sealed parts of the active stroke, stroked once each into fixed tiles of
/// `side` points at display scale. Only tiles the stroke touches exist, so
/// memory is bounded by the canvas (one screen of pixels plus the snapshots of
/// tiles changed since they were last shown) however long the stroke, where a
/// layer per sealed part would hold a full-screen backing each. Sealing a part
/// strokes it and snapshots only the tiles under it, so no sample pays for the
/// stroke's length or copies the whole raster. Tile origins are whole pixels
/// and every tile strokes the same geometry, so tiles join without seams.
@MainActor final class SealedTiles {
  static let side: CGFloat = 128

  struct Tile: Identifiable {
    let id: Key
    let origin: CGPoint
    let image: CGImage
  }

  struct Key: Hashable, Comparable {
    let row: Int
    let column: Int

    static func < (a: Key, b: Key) -> Bool { (a.row, a.column) < (b.row, b.column) }
  }

  /// What `SealedTilesLayer` shows; `id` changes whenever a tile does.
  struct Snapshot {
    let id: Int
    let scale: CGFloat
    let tiles: [Tile]
  }

  private var contexts: [Key: CGContext] = [:]
  private var images: [Key: CGImage] = [:]
  private var stroke = -1
  private var canvas = CGSize.zero
  private var scale: CGFloat = 0
  private var drawn = 0
  private var version = 0
  private var snapshot = Snapshot(id: 0, scale: 1, tiles: [])

  /// Tiles that hold pixels, for memory checks.
  var tileCount: Int { contexts.count }

  /// Frees every tile once no stroke is active.
  func reset() {
    contexts = [:]
    images = [:]
    stroke = -1
    drawn = 0
    version &+= 1
    snapshot = Snapshot(id: version, scale: 1, tiles: [])
  }

  /// Strokes `sealed` paths not drawn yet. A new stroke, canvas or scale starts over.
  func update(
    stroke: Int, sealed: [CGPath], canvas: CGSize, scale: CGFloat, ink: Markup.Ink, width: CGFloat
  ) -> Snapshot {
    if stroke != self.stroke || canvas != self.canvas || scale != self.scale || drawn > sealed.count {
      contexts = [:]
      images = [:]
      drawn = 0
      self.stroke = stroke
      self.canvas = canvas
      self.scale = scale
      version &+= 1
      snapshot = Snapshot(id: version, scale: scale, tiles: [])
    }
    guard drawn < sealed.count, scale > 0 else { return snapshot }
    let bounds = CGRect(origin: .zero, size: canvas)
    let reach = width / 2 + 1
    var dirty = Set<Key>()
    for path in sealed[drawn...] {
      let box = path.boundingBoxOfPath.insetBy(dx: -reach, dy: -reach).intersection(bounds)
      guard !box.isNull, !box.isEmpty else { continue }
      let side = Self.side
      let firstRow = Int(box.minY / side), lastRow = Int((box.maxY - 0.001) / side)
      let firstColumn = Int(box.minX / side), lastColumn = Int((box.maxX - 0.001) / side)
      // A box ending within 0.001 point past a tile edge leaves that tile out. A box lying
      // entirely in such a sliver (clipped at the canvas edge) has no tile at all; it holds
      // no visible pixels, since the box already pads the ink by a point.
      guard firstRow <= lastRow, firstColumn <= lastColumn else { continue }
      // Outlined once and filled per tile: a part spanning several tiles is not
      // stroked again for each one.
      let outline = path.copy(strokingWithWidth: width, lineCap: .round, lineJoin: .round, miterLimit: 10)
      for row in firstRow...lastRow {
        for column in firstColumn...lastColumn {
          let key = Key(row: row, column: column)
          guard let context = context(for: key) else { continue }
          context.setFillColor(ink.color.cgColor)
          context.addPath(outline)
          context.fillPath()
          dirty.insert(key)
        }
      }
    }
    drawn = sealed.count
    guard !dirty.isEmpty else { return snapshot }
    for key in dirty { images[key] = contexts[key]?.makeImage() }
    version &+= 1
    snapshot = Snapshot(
      id: version, scale: scale,
      tiles: images.keys.sorted().compactMap { key in
        images[key].map { Tile(id: key, origin: origin(of: key), image: $0) }
      })
    return snapshot
  }

  private func origin(of key: Key) -> CGPoint {
    CGPoint(x: CGFloat(key.column) * Self.side, y: CGFloat(key.row) * Self.side)
  }

  private func context(for key: Key) -> CGContext? {
    if let context = contexts[key] { return context }
    let pixels = Int((Self.side * scale).rounded())
    guard
      let space = CGColorSpace(name: CGColorSpace.sRGB),
      let context = CGContext(
        data: nil, width: pixels, height: pixels, bitsPerComponent: 8, bytesPerRow: 0, space: space,
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    else { return nil }
    // Top-left origin in canvas points, as the editor and exports draw.
    let origin = origin(of: key)
    context.translateBy(x: 0, y: CGFloat(pixels))
    context.scaleBy(x: scale, y: -scale)
    context.translateBy(x: -origin.x, y: -origin.y)
    contexts[key] = context
    return context
  }
}

/// A freehand stroke's geometry while it is drawn: `sealed` paths each hold
/// `samples` curves and are final (`SealedTiles` strokes each once); `tail`
/// holds the rest and ends at the finger.
/// Together they cover exactly `Stroke.path(in:)`: each part starts where the
/// previous one ended, and round caps fill the joins.
struct ActiveSegments {
  static let samples = 64

  let sealed: [CGPath]
  let tail: CGPath

  struct Builder {
    private var sealed: [CGPath] = []
    private var open: CGMutablePath?
    private var canvas: CGSize = .zero
    private var previous: CGPoint = .zero
    private var built = 0
    private var openCount = 0

    mutating func update(_ stroke: Markup.Stroke, canvas: CGSize) -> ActiveSegments {
      if open == nil || self.canvas != canvas || built > stroke.points.count {
        let start = CGPoint(x: stroke.start.x * canvas.width, y: stroke.start.y * canvas.height)
        let path = CGMutablePath()
        path.move(to: start)
        self = Builder()
        self.open = path
        self.canvas = canvas
        self.previous = start
      }
      var path = open ?? CGMutablePath()
      for point in stroke.points.dropFirst(built) {
        let p = CGPoint(x: point.x * canvas.width, y: point.y * canvas.height)
        let mid = CGPoint(x: (p.x + previous.x) / 2, y: (p.y + previous.y) / 2)
        path.addQuadCurve(to: mid, control: previous)
        previous = p
        openCount += 1
        if openCount == ActiveSegments.samples {
          sealed.append(path)
          path = CGMutablePath()
          path.move(to: mid)
          openCount = 0
        }
      }
      self.open = path
      built = stroke.points.count
      let tail = path.mutableCopy() ?? CGMutablePath()
      tail.addLine(to: previous)
      return ActiveSegments(sealed: sealed, tail: tail)
    }
  }
}

/// One finger or Pencil draws. A second contact immediately cancels the draft
/// so a pinch never changes the frame or leaves stray dots.
struct MarkupInput: UIViewRepresentable {
  let editor: MarkupEditor

  func makeUIView(context: Context) -> InputView {
    let view = InputView()
    view.isMultipleTouchEnabled = true
    view.editor = editor
    return view
  }

  func updateUIView(_ view: InputView, context: Context) { view.editor = editor }

  final class InputView: UIView {
    weak var editor: MarkupEditor?
    private func hasMultipleTouches(_ event: UIEvent?) -> Bool {
      guard let touches = event?.touches(for: self), touches.count > 1 else { return false }
      editor?.cancel()
      return true
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
      guard !hasMultipleTouches(event), let touch = touches.first else { return }
      editor?.start(at: touch.location(in: self), canvas: bounds.size)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
      guard !hasMultipleTouches(event), let touch = touches.first else { return }
      for sample in event?.coalescedTouches(for: touch) ?? [touch] {
        editor?.drag(to: sample.location(in: self), canvas: bounds.size)
      }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
      if let touch = touches.first { editor?.drag(to: touch.location(in: self), canvas: bounds.size) }
      editor?.commit()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
      editor?.cancel()
    }
  }
}

/// One stroke's eraser hit geometry for a sweep: its path and stroked outline are
/// built once, the outline only when a sample lands inside the stroke's bounds.
private final class EraseTarget {
  static let radius: CGFloat = 10
  private let item: Markup
  private let canvas: CGSize
  private let bounds: CGRect
  private let path: CGPath?
  private let width: CGFloat
  private lazy var outline: CGPath? = path?.copy(
    strokingWithWidth: width, lineCap: .round, lineJoin: .round, miterLimit: 1)

  init(_ item: Markup, canvas: CGSize) {
    self.item = item
    self.canvas = canvas
    switch item {
    case .stroke(let stroke):
      let path = stroke.path(in: canvas)
      width = stroke.width(in: canvas) + 2 * Self.radius
      self.path = path
      bounds = path.boundingBox.insetBy(dx: -width, dy: -width)
    #if DEBUG
      case .stamp:
        width = 0
        path = nil
        bounds = .null
    #endif
    }
  }

  /// `Markup.contains(_:in:tolerance:)` with `radius`, without rebuilding geometry.
  func contains(_ point: CGPoint) -> Bool {
    guard path != nil, bounds.contains(point) else { return false }
    return outline?.contains(point) ?? false
  }
}
