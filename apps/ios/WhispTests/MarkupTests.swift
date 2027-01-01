import AVFoundation
import SwiftUI
import Testing
import UIKit

@testable import Whisp

@Suite @MainActor struct MarkupTests {
  private let canvas = CGSize(width: 390, height: 780)
  private let center = CGPoint(x: 195, y: 390)

  /// The eraser hit-tests outlines built once per gesture, so removing one
  /// stroke must not shift which outline belongs to the next.
  @Test func aSweepErasesExactlyTheStrokesItCrosses() {
    let strokes = (0..<20).map { index in
      let y = 0.05 + CGFloat(index) * 0.04
      var stroke = Markup.Stroke(kind: .pen, ink: .white, weight: .medium, start: CGPoint(x: 0.1, y: y))
      stroke.extend(to: CGPoint(x: 0.9, y: y))
      return Markup.stroke(stroke)
    }
    let sweep = (0...120).map { CGPoint(x: canvas.width / 2, y: canvas.height * (0.2 + 0.4 * CGFloat($0) / 120)) }
    var expected = strokes
    for point in sweep { expected.removeAll { $0.contains(point, in: canvas, tolerance: 10) } }
    #expect((5...15).contains(expected.count))

    let editor = MarkupEditor()
    editor.history.commit(strokes)
    editor.tool = .eraser
    editor.start(at: sweep[0], canvas: canvas)
    for point in sweep.dropFirst() { editor.drag(to: point, canvas: canvas) }
    #expect(editor.committedVisible == expected)
  }

  @Test func erasingUsesTheOutlineAndOneGestureIsOneUndoStep() {
    let editor = MarkupEditor()
    editor.tool = .brush(.rectangle)
    editor.start(at: CGPoint(x: 300, y: 600), canvas: canvas)
    editor.drag(to: CGPoint(x: 90, y: 180), canvas: canvas)
    editor.commit()
    let box = editor.history.items
    #expect(box.count == 1)
    editor.tool = .eraser
    #expect(editor.lastBrush == .rectangle)
    editor.start(at: center, canvas: canvas)
    #expect(editor.committedVisible == box)
    // Even a fast swipe that never samples the outline itself erases it.
    editor.drag(to: CGPoint(x: 20, y: 320), canvas: canvas)
    #expect(editor.committedVisible.isEmpty)
    editor.cancel()
    #expect(editor.committedVisible == box)

    editor.start(at: CGPoint(x: 90, y: 320), canvas: canvas)
    editor.commit()
    #expect(editor.history.items.isEmpty)
    editor.history.undo()
    #expect(editor.history.items == box)
    editor.history.redo()
    #expect(editor.history.items.isEmpty)
    editor.history.undo()
    editor.tool = .brush(.pen)
    editor.start(at: center, canvas: canvas)
    editor.drag(to: center, canvas: canvas)
    editor.commit()
    #expect(!editor.history.canRedo)
    #expect(editor.history.items.last?.contains(center, in: canvas, tolerance: 2) == true)
  }

  @Test func secondFingerCancelsDrawingWithoutMovingTheReview() {
    let editor = MarkupEditor()
    editor.active = true
    editor.start(at: center, canvas: canvas)
    editor.cancel()
    editor.drag(to: CGPoint(x: 250, y: 305), canvas: canvas)
    editor.commit()
    editor.finish()
    #expect(!editor.active)
    #expect(editor.history.items.isEmpty)
  }

  @Test func strokeWidthsScaleAndShapesKeepOnlyTheirEndpoint() {
    for kind in Markup.Stroke.Kind.allCases {
      var stroke = Markup.Stroke(kind: kind, ink: .red, weight: .medium, start: .zero)
      stroke.extend(to: CGPoint(x: 0.2, y: 0.2))
      stroke.extend(to: CGPoint(x: 1, y: 1))
      let weight: CGFloat = kind == .highlighter ? 15 : 5
      #expect(stroke.width(in: canvas) == weight)
      #expect(stroke.width(in: CGSize(width: 780, height: 1560)) == weight * 2)
      #expect(stroke.points.count == (kind == .pen || kind == .highlighter ? 2 : 1))
    }
  }

  /// RGBA bytes of `canvas` at 2x after `draw`.
  private func pixels(_ draw: (CGContext) -> Void) throws -> [UInt8] {
    let width = Int(canvas.width) * 2, height = Int(canvas.height) * 2
    let context = try #require(
      CGContext(
        data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
        space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
    context.translateBy(x: 0, y: CGFloat(height))
    context.scaleBy(x: 2, y: -2)
    draw(context)
    let data = try #require(context.data)
    return Array(UnsafeBufferPointer(start: data.assumingMemoryBound(to: UInt8.self), count: width * height * 4))
  }

  @Test func aLongSelfCrossingHighlighterLooksTheSameWhileDrawnAndCommitted() throws {
    let editor = MarkupEditor()
    editor.tool = .brush(.highlighter)
    editor.weight = .thick
    editor.ink = .yellow
    // Loops over itself many times, so a per-segment blend would darken.
    let points = (0...1200).map { i in
      CGPoint(
        x: canvas.width * (0.5 + 0.35 * sin(CGFloat(i) * 0.031)),
        y: canvas.height * (0.5 + 0.3 * sin(CGFloat(i) * 0.047)))
    }
    editor.start(at: points[0], canvas: canvas)
    for point in points.dropFirst() { editor.drag(to: point, canvas: canvas) }
    let active = try #require(editor.activeStroke)
    let segments = try #require(editor.activeSegments(in: canvas))
    #expect(segments.sealed.count == 1200 / ActiveSegments.samples)
    // As `ActiveMarkupLayer` composes it: opaque sealed tiles and tail, then the opacity once.
    let width = active.width(in: canvas)
    let tiles = editor.sealedTiles.update(
      stroke: editor.activeSerial, sealed: segments.sealed, canvas: canvas, scale: 2, ink: active.ink, width: width)
    let opaque = try pixels { context in
      for tile in tiles.tiles {
        let frame = CGRect(origin: tile.origin, size: CGSize(width: SealedTiles.side, height: SealedTiles.side))
        // UIKit's top-left image drawing, as SwiftUI places each tile.
        UIGraphicsPushContext(context)
        UIImage(cgImage: tile.image, scale: tiles.scale, orientation: .up).draw(in: frame)
        UIGraphicsPopContext()
      }
      Markup.Stroke.strokeOpaque(segments.tail, in: context, ink: active.ink, width: width)
    }
    editor.commit()
    let committed = try pixels { context in editor.history.items[0].draw(in: context, canvas: canvas) }
    var worst = 0, differing = 0, inked = 0
    for index in stride(from: 3, to: committed.count, by: 4) {
      let drawn = Int((Double(opaque[index]) * active.opacity).rounded())
      let difference = abs(drawn - Int(committed[index]))
      worst = max(worst, difference)
      if difference > 2 { differing += 1 }
      if committed[index] > 0 { inked += 1 }
    }
    // Identical coverage except antialiasing where parts meet.
    #expect(inked > 100_000)
    #expect(worst <= 40, "worst alpha difference \(worst)")
    #expect(Double(differing) / Double(inked) < 0.002, "\(differing) of \(inked) pixels differ")
  }

  @Test func aLongStrokeKeepsSealedPixelsBoundedByTheCanvas() throws {
    let editor = MarkupEditor()
    editor.tool = .brush(.highlighter)
    editor.weight = .thick
    // 20,000 samples looping over the whole canvas: hundreds of sealed parts.
    let points = (0...20_000).map { i in
      CGPoint(
        x: canvas.width * (0.5 + 0.48 * sin(CGFloat(i) * 0.0013)),
        y: canvas.height * (0.5 + 0.48 * sin(CGFloat(i) * 0.0021)))
    }
    editor.start(at: points[0], canvas: canvas)
    let width = try #require(editor.activeStroke).width(in: canvas)
    var snapshots = Set<Int>()
    var worstChanged = 0
    var previous: [SealedTiles.Key: CGImage] = [:]
    for point in points.dropFirst() {
      editor.drag(to: point, canvas: canvas)
      let segments = try #require(editor.activeSegments(in: canvas))
      let tiles = editor.sealedTiles.update(
        stroke: editor.activeSerial, sealed: segments.sealed, canvas: canvas, scale: 3, ink: .yellow, width: width)
      guard snapshots.insert(tiles.id).inserted else { continue }
      let current = Dictionary(uniqueKeysWithValues: tiles.tiles.map { ($0.id, $0.image) })
      worstChanged = max(worstChanged, current.filter { previous[$0.key] !== $0.value }.count)
      previous = current
    }
    let segments = try #require(editor.activeSegments(in: canvas))
    #expect(segments.sealed.count == 20_000 / ActiveSegments.samples)
    let columns = Int((canvas.width / SealedTiles.side).rounded(.up))
    let rows = Int((canvas.height / SealedTiles.side).rounded(.up))
    // At most one screen of tiles however long the stroke, versus a full-screen
    // backing per sealed part before.
    #expect(editor.sealedTiles.tileCount <= columns * rows)
    // Each seal re-snapshots only the tiles under its 64 samples, never the whole raster.
    #expect(worstChanged < columns * rows / 2, "\(worstChanged) tiles changed in one seal")
    editor.commit()
    #expect(editor.sealedTiles.tileCount == 0)
  }

  @Test func sealedTilesSkipSliversPastATileEdgeAndCoverEveryTileAPartCrosses() throws {
    let tiles = SealedTiles()
    // A part whose reach starts exactly on a tile edge that the canvas passes by less
    // than the tiles' 0.001 point tolerance: its clipped box is a sliver of column 1.
    let sliver = CGSize(width: SealedTiles.side + 0.0005, height: 300)
    let outside = CGMutablePath()
    outside.move(to: CGPoint(x: SealedTiles.side + 2, y: 10))
    outside.addLine(to: CGPoint(x: SealedTiles.side + 12, y: 10))
    let skipped = tiles.update(stroke: 1, sealed: [outside], canvas: sliver, scale: 2, ink: .yellow, width: 2)
    #expect(skipped.tiles.isEmpty)
    #expect(tiles.tileCount == 0)
    // A part crossing a tile corner fills all four tiles it touches.
    let crossing = CGMutablePath()
    crossing.move(to: CGPoint(x: SealedTiles.side - 20, y: SealedTiles.side - 20))
    crossing.addLine(to: CGPoint(x: SealedTiles.side + 20, y: SealedTiles.side + 20))
    let filled = tiles.update(
      stroke: 2, sealed: [crossing], canvas: canvas, scale: 2, ink: .yellow, width: 4)
    #expect(
      filled.tiles.map(\.id) == [
        SealedTiles.Key(row: 0, column: 0), SealedTiles.Key(row: 0, column: 1),
        SealedTiles.Key(row: 1, column: 0), SealedTiles.Key(row: 1, column: 1),
      ])
  }

  @Test func activeSegmentsRebuildForANewCanvasAndStroke() throws {
    let editor = MarkupEditor()
    editor.start(at: center, canvas: canvas)
    for i in 1...130 { editor.drag(to: CGPoint(x: 100 + CGFloat(i), y: 300), canvas: canvas) }
    let first = try #require(editor.activeSegments(in: canvas))
    #expect(first.sealed.count == 2)
    let doubled = CGSize(width: canvas.width * 2, height: canvas.height * 2)
    let resized = try #require(editor.activeSegments(in: doubled))
    #expect(resized.sealed.count == 2)
    #expect(resized.sealed[0].boundingBox.width > first.sealed[0].boundingBox.width * 1.9)
    let serial = editor.activeSerial
    editor.commit()
    #expect(editor.activeSegments(in: canvas) == nil)
    editor.start(at: center, canvas: canvas)
    #expect(editor.activeSerial != serial)
    #expect(try #require(editor.activeSegments(in: canvas)).sealed.isEmpty)
  }

  #if DEBUG
    @Test func animatedEmotesKeepTheirTimingOnPhotosAndVideos() async throws {
      // A black frame for 200 ms followed by white for 400 ms.
      let bytes = try #require(Data(base64Encoded:
        "UklGRoQAAABXRUJQVlA4WAoAAAACAAAABwAABwAAQU5JTQYAAAD/////AABBTk1GJgAAAAAAAAAAAAcAAAcAAMgAAABWUDhMDgAAAC8HwAEABxAR/Q9ERP8DQU5NRioAAAAAAAAAAAAHAAAHAACQAQAAVlA4TBEAAAAvB8ABAAfQ//73v/+BiOh/AAA="))
      let emote = try Emote.decode(bytes)
      #expect(abs(emote.duration - 0.6) < 0.001)
      #expect(emote.frame(at: 0.1) === emote.frame(at: 0.7))
      #expect(emote.frame(at: 0.1) !== emote.frame(at: 0.25))
      let stamp = Stamp(content: .emote(emote), center: CGPoint(x: 0.5, y: 0.25))
      let diamond = stamp.adjusted(rotation: .pi / 4, canvas: canvas)
      let overlay = try MotionOverlay(captions: [], canvas: canvas, size: canvas, markup: [.stamp(diamond)])
      let black = CIImage(color: .black).cropped(to: CGRect(origin: .zero, size: canvas))
      let turned = try #require(CIContext().createCGImage(overlay.composite(over: black, at: 0.3), from: black.extent))
      #expect(try brightness(turned, x: 255, y: 195) > 0.8)
      #expect(try brightness(turned, x: 242, y: 242) < 0.1)
      let edits = CaptureEdits(canvas: canvas, captions: [], markup: [.stamp(stamp)])
      let image = UIGraphicsImageRenderer(size: CGSize(width: 240, height: 320)).image { context in
        UIColor.gray.setFill()
        context.fill(CGRect(x: 0, y: 0, width: 240, height: 320))
      }
      let photo = try CaptureStore.save(try #require(image.pngData()), fileExtension: "png")
      defer { CaptureStore.remove(photo) }
      let video = try CaptureStore.newFile(extension: "mov")
      defer { CaptureStore.remove(video) }
      try await SampleArtwork.writeVideo(to: video, seed: 0)
      for source in [Capture(fileURL: photo, media: .photo(image)),
        Capture(fileURL: video, media: try await CaptureStore.videoMedia(video))]
      {
        let result = try await edits.render(source, for: .library)
        defer { CaptureStore.remove(result.fileURL) }
        #expect(result.kind == .video)
        let generator = AVAssetImageGenerator(asset: AVURLAsset(url: result.fileURL))
        generator.requestedTimeToleranceAfter = .zero
        generator.requestedTimeToleranceBefore = .zero
        for milliseconds in [100, 300, 700] {
          let time = CMTime(value: Int64(milliseconds), timescale: 1000)
          let frame = try await generator.image(at: time).image
          #expect(frame.height == frame.width * 2)
          let value = try brightness(frame, x: frame.width / 2, y: frame.height / 4)
          #expect(milliseconds == 300 ? value > 0.9 : value < 0.1)
        }
      }
    }

    /// Noise is the hardest photo to encode. The budget is what a second export
    /// with `AVAssetExportPreset1280x720` used to produce, plus 10%.
    @Test func animatedPhotoSendsStayWithinTheUploadBudget() async throws {
      let bytes = try #require(Data(base64Encoded:
        "UklGRoQAAABXRUJQVlA4WAoAAAACAAAABwAABwAAQU5JTQYAAAD/////AABBTk1GJgAAAAAAAAAAAAcAAAcAAMgAAABWUDhMDgAAAC8HwAEABxAR/Q9ERP8DQU5NRioAAAAAAAAAAAAHAAAHAACQAQAAVlA4TBEAAAAvB8ABAAfQ//73v/+BiOh/AAA="))
      let stamp = Stamp(content: .emote(try Emote.decode(bytes)), center: CGPoint(x: 0.5, y: 0.6))
      let canvas = CGSize(width: 390, height: 844)
      let edits = CaptureEdits(canvas: canvas, captions: [], markup: [.stamp(stamp), line])
      let format = UIGraphicsImageRendererFormat()
      format.scale = 1
      var generator = SystemRandomNumberGenerator()
      let noisy = UIGraphicsImageRenderer(size: CGSize(width: 1500, height: 2000), format: format).image { context in
        for row in stride(from: 0, to: 2000, by: 4) {
          for column in stride(from: 0, to: 1500, by: 4) {
            UIColor(
              hue: CGFloat(column) / 1500, saturation: 0.6,
              brightness: 0.3 + 0.7 * CGFloat.random(in: 0...1, using: &generator), alpha: 1
            ).setFill()
            context.fill(CGRect(x: column, y: row, width: 4, height: 4))
          }
        }
      }
      let source = try CaptureStore.save(try #require(noisy.jpegData(compressionQuality: 0.9)), fileExtension: "jpg")
      defer { CaptureStore.remove(source) }
      let capture = Capture(fileURL: source, media: .photo(noisy))
      let sent = try await edits.render(capture, for: .send)
      defer { CaptureStore.remove(sent.fileURL) }
      let size = try #require(try sent.fileURL.resourceValues(forKeys: [.fileSizeKey]).fileSize)
      #expect(size <= 3_100_000, "the send is \(size) bytes")
    }

    /// A send writes the movie once, in the send format, from a reduced decode.
    @Test func animatedPhotoSendsAreOneRegisteredNetworkMovieAtTheSendSize() async throws {
      let bytes = try #require(Data(base64Encoded:
        "UklGRoQAAABXRUJQVlA4WAoAAAACAAAABwAABwAAQU5JTQYAAAD/////AABBTk1GJgAAAAAAAAAAAAcAAAcAAMgAAABWUDhMDgAAAC8HwAEABxAR/Q9ERP8DQU5NRioAAAAAAAAAAAAHAAAHAACQAQAAVlA4TBEAAAAvB8ABAAfQ//73v/+BiOh/AAA="))
      let stamp = Stamp(content: .emote(try Emote.decode(bytes)), center: CGPoint(x: 0.5, y: 0.6))
      let canvas = CGSize(width: 390, height: 844)
      let edits = CaptureEdits(canvas: canvas, captions: [], markup: [.stamp(stamp), line])
      let source = try TestImages.jpeg(width: 3000, height: 4000, orientation: 1)
      defer { CaptureStore.remove(source) }
      let review = try #require(await CaptureStore.decodeForDisplay(source))
      let result = try await edits.render(Capture(fileURL: source, media: .photo(review)), for: .send)
      defer { CaptureStore.remove(result.fileURL) }
      #expect(result.kind == .video)
      #expect(result.fileURL.pathExtension == "mp4")
      #expect(SendArtifacts.shared.contains(result.fileURL, kind: .video))
      let asset = AVURLAsset(url: result.fileURL)
      #expect(try await asset.load(.metadata).isEmpty)
      let track = try #require(try await asset.loadTracks(withMediaType: .video).first)
      let size = try await track.load(.naturalSize)
      #expect(max(size.width, size.height) <= 1280 && min(size.width, size.height) <= 720)
      #expect(max(size.width, size.height) >= 1278)
      #expect(abs(size.width / size.height - canvas.width / canvas.height) < 0.01)
      // The compressor keeps the registered bytes instead of encoding again.
      let compressed = try CaptureStore.newFile(extension: "mp4")
      defer { CaptureStore.remove(compressed) }
      try await MediaCompressor.compress(.video, from: result.fileURL.path, to: compressed.path)
      #expect(try Data(contentsOf: compressed) == Data(contentsOf: result.fileURL))
      let generator = AVAssetImageGenerator(asset: asset)
      generator.requestedTimeToleranceAfter = .zero
      generator.requestedTimeToleranceBefore = .zero
      let emote = stamp.frame(in: canvas)
      for milliseconds in [100, 300, 700] {
        let frame = try await generator.image(at: CMTime(value: Int64(milliseconds), timescale: 1000)).image
        let value = try brightness(
          frame, x: Int(emote.midX / canvas.width * CGFloat(frame.width)),
          y: Int(emote.midY / canvas.height * CGFloat(frame.height)))
        #expect(milliseconds == 300 ? value > 0.9 : value < 0.1)
      }
    }

    /// Static runs between animated emotes cover only their own pixels, at
    /// the same place they would on a full-frame layer.
    @Test func motionOverlayStillRunsAreBoundedToTheirContent() throws {
      let bytes = try #require(Data(base64Encoded:
        "UklGRoQAAABXRUJQVlA4WAoAAAACAAAABwAABwAAQU5JTQYAAAD/////AABBTk1GJgAAAAAAAAAAAAcAAAcAAMgAAABWUDhMDgAAAC8HwAEABxAR/Q9ERP8DQU5NRioAAAAAAAAAAAAHAAAHAACQAQAAVlA4TBEAAAAvB8ABAAfQ//73v/+BiOh/AAA="))
      let emote = try Emote.decode(bytes)
      let size = CGSize(width: 720, height: 1440)
      var markup: [Markup] = []
      for index in 0..<6 {
        markup.append(.stamp(Stamp(content: .emote(emote), center: CGPoint(x: 0.5, y: 0.1 + 0.15 * CGFloat(index)))))
        var dash = Markup.Stroke(kind: .pen, ink: .red, weight: .thick, start: CGPoint(x: 0.2, y: 0.12 + 0.15 * CGFloat(index)))
        dash.extend(to: CGPoint(x: 0.3, y: 0.12 + 0.15 * CGFloat(index)))
        markup.append(.stroke(dash))
      }
      let overlay = try MotionOverlay(captions: [Caption(text: "bottom", y: 0.9)], canvas: canvas, size: size, markup: markup)
      #expect(overlay.stillPixels < Int(size.width * size.height) / 2, "\(overlay.stillPixels) pixels")
      // The same frame as one full-frame overlay of the static items.
      let context = CIContext()
      func frame(over color: CIColor) throws -> CGImage {
        let base = CIImage(color: color).cropped(to: CGRect(origin: .zero, size: size))
        return try #require(context.createCGImage(overlay.composite(over: base, at: 0.3), from: base.extent))
      }
      let dark = try frame(over: .black)
      for index in 0..<6 {
        let y = Int((0.12 + 0.15 * CGFloat(index)) * size.height)
        #expect(try brightness(dark, x: Int(0.25 * size.width), y: y) > 0.25, "dash \(index)")
        #expect(try brightness(dark, x: Int(0.25 * size.width), y: y + 40) < 0.05)
      }
      // The caption bar darkens the bottom of a light frame, and nothing else.
      let light = try frame(over: .white)
      #expect(try brightness(light, x: 5, y: Int(0.9 * size.height) + 4) < 0.8)
      #expect(try brightness(light, x: 5, y: Int(0.85 * size.height)) > 0.95)
    }

    @Test(arguments: Stamp.Style.allCases)
    func stylesReuseTheCaptionFieldAndKeepTheirPlacementAfterEditing(style: Stamp.Style) throws {
      let editor = MarkupEditor()
      var caption = Caption(text: "hello", y: 0.5)
      caption.style = style
      caption.ink = .yellow
      editor.finishText(caption)
      let stamp = try #require(editor.stamps.first)
      let moved = stamp.adjusted(by: CGSize(width: 20, height: 195), magnification: 1.5, canvas: canvas)
      #expect(moved.frame(in: canvas).midY == 585)
      #expect(moved.frame(in: canvas).height == stamp.frame(in: canvas).height * 1.5)
      editor.stamps = [moved]
      caption.text = "updated"
      editor.finishText(caption)
      #expect(editor.stamps.count == 1)
      #expect(editor.stamps.first?.center == moved.center)
      #expect(editor.stamps.first?.scale == 1.5)
      #expect(editor.stamps.first?.label == "updated")
      caption.style = nil
      editor.finishText(caption)
      #expect(editor.stamps.isEmpty)
    }

    @Test func pinchCanContinueWithEitherFingerAndOnlyMovingRearmsTrash() {
      let bin = CGPoint(x: 195, y: 680)
      for x in [140.0, 250.0] {
        var motion = StampMovement(id: UUID(), start: center)
        motion.rebase(at: center, span: CGVector(dx: 55, dy: 0))
        motion.move(to: center, span: CGVector(dx: 0, dy: 110), bin: bin)
        let remaining = CGPoint(x: x, y: 390)
        motion.rebase(at: remaining)
        #expect(motion.magnification == 2 && motion.delta == .zero)
        #expect(motion.trash == .hidden)
        motion.move(to: CGPoint(x: x, y: 430), bin: bin)
        #expect(motion.delta == CGSize(width: 0, height: 40))
        #expect(motion.magnification == 2 && motion.trash == .dragging)
        #expect(abs(motion.rotation - .pi / 2) < 0.001)
        motion.move(to: bin, bin: bin)
        #expect(motion.trash == .snapped)
        motion.rebase(at: bin, span: CGVector(dx: 30, dy: 0))
        motion.rebase(at: bin)
        motion.move(to: bin, bin: bin)
        #expect(motion.trash == .hidden)
        #expect(abs(motion.rotation - .pi / 2) < 0.001)
      }
    }

    @Test func twistRotatesStyledTextThroughEditingAndExport() throws {
      let editor = MarkupEditor()
      var caption = Caption(text: "MMMMMM", y: 0.5)
      caption.style = .bold
      editor.finishText(caption)
      editor.finishDrag(caption.id, delta: .zero, magnification: 1.25, rotation: .pi / 2,
        trash: .hidden, canvas: canvas)
      caption.text += "M"
      editor.finishText(caption)
      let turned = try #require(editor.stamps.first)
      #expect(turned.rotation == .pi / 2 && turned.scale == 1.25)
      #expect(turned.hit(CGPoint(x: 195, y: 460), in: canvas, pinching: false))
      #expect(!turned.hit(CGPoint(x: 265, y: 390), in: canvas, pinching: false))
      let overlay = try MotionOverlay(captions: [], canvas: canvas, size: canvas, markup: editor.export)
      let black = CIImage(color: .black).cropped(to: CGRect(origin: .zero, size: canvas))
      let image = try #require(CIContext().createCGImage(overlay.composite(over: black, at: 0), from: black.extent))
      let painted = try (450...490).contains { try brightness(image, x: 195, y: $0) > 0.8 }
      #expect(painted)
      #expect(try brightness(image, x: 265, y: 390) < 0.1)
      let edge = turned.adjusted(by: CGSize(width: 500, height: -500), rotation: .pi / 4, canvas: canvas)
      let bounds = edge.paintedBounds(in: canvas)
      #expect(bounds.minY >= -0.001 && bounds.maxX <= canvas.width + 0.001)
    }

    @Test func twistRotatesTheImageAndHitTargetAndKeepsCornersReachable() throws {
      let bitmap = UIGraphicsImageRenderer(size: CGSize(width: 100, height: 20)).image { context in
        UIColor.white.setFill()
        context.fill(CGRect(x: 50, y: 0, width: 50, height: 20))
      }
      let editor = MarkupEditor()
      let original = Stamp(content: .emote(Emote(still: bitmap)))
      editor.stamps = [original]
      editor.finishDrag(original.id, delta: .zero, rotation: .pi / 2, trash: .hidden, canvas: canvas)
      let turned = try #require(editor.stamps.first)
      let below = CGPoint(x: 195, y: 430)
      #expect(turned.hit(below, in: canvas, pinching: false))
      #expect(!turned.hit(CGPoint(x: 235, y: 390), in: canvas, pinching: false))
      #expect(Markup.stamp(turned).bounds(in: canvas).contains(below))
      let overlay = try MotionOverlay(captions: [], canvas: canvas, size: canvas, markup: [.stamp(turned)])
      let black = CIImage(color: .black).cropped(to: CGRect(origin: .zero, size: canvas))
      let image = try #require(CIContext().createCGImage(overlay.composite(over: black, at: 0), from: black.extent))
      #expect(try brightness(image, x: 195, y: 430) > 0.95)
      #expect(try brightness(image, x: 195, y: 350) < 0.05)
      let corner = turned.adjusted(by: CGSize(width: -900, height: -900), rotation: .pi / 4, canvas: canvas)
      #expect(corner.hit(.zero, in: canvas, pinching: false))
    }

    @Test func trashPullsThenSnapsAndOnlyRemovesTheGrabbedEmoteOnRelease() throws {
      let editor = MarkupEditor()
      let bitmap = UIGraphicsImageRenderer(size: CGSize(width: 100, height: 50)).image { _ in }
      let emote = Stamp(content: .emote(Emote(still: bitmap)))
      let other = Stamp(content: emote.content)
      editor.stamps = [other, emote]
      let bin = CGPoint(x: 195, y: 680)
      let near = EmoteTrash.hidden.moved(distance: 70)
      #expect(near == .dragging)
      let preview = near.preview(emote, distance: 70, target: bin, canvas: canvas)
      #expect(preview.center.y > emote.center.y && preview.center.y < bin.y / canvas.height)
      let snapped = near.moved(distance: 53)
      #expect(snapped == .snapped)
      #expect(snapped.moved(distance: 70) == .snapped)
      let small = snapped.preview(emote, distance: 53, target: bin, canvas: canvas)
      #expect(small.scale < emote.scale)
      #expect(abs(small.frame(in: canvas).midY - bin.y) < 0.001)
      #expect(editor.stamps == [other, emote])
      let pulledAway = snapped.moved(distance: 80)
      #expect(pulledAway == .dragging)
      editor.finishDrag(emote.id, delta: CGSize(width: 10, height: 210), trash: pulledAway, canvas: canvas)
      let kept = try #require(editor.stamps.last)
      #expect(kept.id == emote.id && kept.scale == 1)
      #expect(kept.frame(in: canvas).midY == 600)
      editor.finishDrag(emote.id, delta: CGSize(width: -10, height: 80), trash: snapped, canvas: canvas)
      #expect(editor.stamps == [other])
    }

    @Test func bitmapEmotesRescaleAndCropAtTheEdgesInPreviewAndExport() async throws {
      let editor = MarkupEditor()
      let bitmap = UIGraphicsImageRenderer(size: CGSize(width: 100, height: 50)).image { context in
        UIColor.white.setFill()
        context.fill(CGRect(x: 0, y: 0, width: 100, height: 50))
      }
      let emote = Stamp(content: .emote(Emote(still: bitmap)))
      let moved = emote.adjusted(by: CGSize(width: -195, height: -390), magnification: 2, canvas: canvas)
      #expect(moved.frame(in: canvas).midX == 0)
      #expect(moved.frame(in: canvas).midY == 0)
      let far = moved.adjusted(by: CGSize(width: -900, height: -900), canvas: canvas)
      #expect(far.frame(in: canvas).maxX > 0 && far.frame(in: canvas).maxY > 0)
      #expect(far.frame(in: canvas).midX < 0 && far.frame(in: canvas).midY < 0)
      #expect(moved.frame(in: canvas).width == moved.frame(in: canvas).height * 2)
      #expect(moved.frame(in: canvas).width == emote.frame(in: canvas).width * 2)
      editor.stamps = [moved]
      let edits = CaptureEdits(canvas: canvas, captions: [], markup: editor.export)
      let black = UIGraphicsImageRenderer(size: canvas).image { context in
        UIColor.black.setFill()
        context.fill(CGRect(origin: .zero, size: canvas))
      }
      let thumbnail = await edits.thumbnail(black)
      let small = try #require(thumbnail?.cgImage)
      #expect(try brightness(small, x: 20, y: 12) > 0.95)
      #expect(try brightness(small, x: 100, y: 12) < 0.05)
      let source = try CaptureStore.save(try #require(black.pngData()), fileExtension: "png")
      defer { CaptureStore.remove(source) }
      let photo = try await edits.render(Capture(fileURL: source, media: .photo(black)), for: .library)
      defer { CaptureStore.remove(photo.fileURL) }
      let result = try #require(UIImage(contentsOfFile: photo.fileURL.path)?.cgImage)
      #expect(try brightness(result, x: result.width / 8, y: result.height / 24) > 0.95)
      #expect(try brightness(result, x: result.width / 3, y: result.height / 24) < 0.05)
    }
  #endif

  private var line: Markup {
    var stroke = Markup.Stroke(kind: .pen, ink: .white, weight: .thick, start: CGPoint(x: 0.1, y: 0.25))
    stroke.extend(to: CGPoint(x: 0.9, y: 0.25))
    return .stroke(stroke)
  }

  @Test func highlighterIsTranslucentAndCaptionRendersAboveInk() throws {
    var marker = Markup.Stroke(kind: .highlighter, ink: .white, weight: .medium, start: CGPoint(x: 0.1, y: 0.5))
    marker.extend(to: CGPoint(x: 0.9, y: 0.5))
    let overlay = CaptionRenderer.overlay(
      [Caption(text: "top", y: 0.24)], canvas: canvas, pixelSize: canvas, markup: [line, .stroke(marker)])
    let image = try #require(overlay.cgImage)
    #expect(try brightness(image, x: 90, y: 195) < 0.6)
    #expect(try brightness(image, x: 90, y: 390) > 0.2)
    #expect(try brightness(image, x: 90, y: 390) < 0.6)
  }

  @Test func drawingAloneIsExportedEvenWhenThePhotoAlreadyFits() async throws {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let image = UIGraphicsImageRenderer(size: canvas, format: format).image { context in
      UIColor.black.setFill()
      context.fill(CGRect(origin: .zero, size: canvas))
    }
    let source = try CaptureStore.save(try #require(image.pngData()), fileExtension: "png")
    defer { CaptureStore.remove(source) }
    let capture = Capture(fileURL: source, media: .photo(image))
    let rendered = try await CaptionRenderer.render(capture, captions: [], canvas: canvas, markup: [line])
    defer { CaptureStore.remove(rendered.fileURL) }
    let frame = try #require(UIImage(contentsOfFile: rendered.fileURL.path)?.cgImage)
    #expect(try brightness(frame, x: 195, y: 195) > 0.9)
    #expect(try brightness(frame, x: 195, y: 585) < 0.1)
  }

  @Test func recipientThumbnailRespectsTheReviewedFrameAndInk() async throws {
    let image = UIGraphicsImageRenderer(size: CGSize(width: 400, height: 400)).image { context in
      UIColor.white.setFill()
      context.fill(CGRect(x: 0, y: 0, width: 400, height: 400))
      UIColor.black.setFill()
      context.fill(CGRect(x: 100, y: 0, width: 200, height: 400))
    }
    let edits = CaptureEdits(canvas: canvas, captions: [], markup: [line])
    let preview = await edits.thumbnail(image)
    let frame = try #require(preview?.cgImage)
    #expect(frame.width == 120 && frame.height == 240)
    #expect(try brightness(frame, x: 60, y: 60) > 0.9)
    #expect(try brightness(frame, x: 2, y: 60) < 0.1)
    #expect(try brightness(frame, x: 117, y: 60) < 0.1)
  }

  @Test func videoMarkupSurvivesRotationCroppingAndCompression() async throws {
    let source = try CaptureStore.newFile(extension: "mov")
    defer { CaptureStore.remove(source) }
    try await SampleArtwork.writeVideo(
      to: source, seed: 0, size: CGSize(width: 640, height: 360),
      transform: CGAffineTransform(a: 0, b: 1, c: -1, d: 0, tx: 360, ty: 0))
    let capture = Capture(fileURL: source, media: try await CaptureStore.videoMedia(source))
    let rendered = try await CaptionRenderer.render(capture, captions: [], canvas: canvas, markup: [line])
    defer { CaptureStore.remove(rendered.fileURL) }
    let compressed = try CaptureStore.newFile(extension: "mp4")
    defer { CaptureStore.remove(compressed) }
    try await MediaCompressor.compress(.video, from: rendered.fileURL.path, to: compressed.path)
    for url in [rendered.fileURL, compressed] {
      let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
      generator.appliesPreferredTrackTransform = true
      let frame = try await generator.image(at: .zero).image
      #expect(frame.width == 320 && frame.height == 640)
      #expect(try brightness(frame, x: 80, y: 160) > 0.90)
      #expect(try brightness(frame, x: 80, y: 480) < 0.80)
    }
  }

  private func brightness(_ image: CGImage, x: Int, y: Int) throws -> Double {
    let subimage = try #require(image.cropping(to: CGRect(x: x, y: y, width: 1, height: 1)))
    let context = try #require(
      CGContext(
        data: nil, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 1,
        space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue))
    context.draw(subimage, in: CGRect(x: 0, y: 0, width: 1, height: 1))
    return Double(try #require(context.data).load(as: UInt8.self)) / 255
  }
}

extension SnapshotTests {
  @Test func drawingOnCapture() async throws {
    let editor = MarkupEditor()
    editor.active = true
    let size = Self.phoneSize
    editor.start(at: CGPoint(x: 93, y: 345), canvas: size)
    for x in stride(from: 94, through: 308, by: 3) {
      let y = 345 + 28 * sin(CGFloat(x - 93) / 21)
      editor.drag(to: CGPoint(x: CGFloat(x), y: y), canvas: size)
    }
    editor.commit()
    editor.tool = .brush(.arrow)
    editor.ink = .yellow
    editor.start(at: CGPoint(x: 258, y: 449), canvas: size)
    editor.drag(to: CGPoint(x: 195, y: 558), canvas: size)
    editor.commit()
    try await render("camera-drawing") {
      ZStack {
        SampleArtwork.Scene(seed: 2)
          .overlay { MarkupLayer(editor: editor) }
          .ignoresSafeArea()
        MarkupControls(editor: editor, useArc: UIDevice.current.userInterfaceIdiom == .phone)
      }
      .environment(\.colorScheme, .dark)
    }
  }
}
