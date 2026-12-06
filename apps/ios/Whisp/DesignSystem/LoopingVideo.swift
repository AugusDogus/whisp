@preconcurrency import AVFoundation
import SwiftUI

/// A muted-by-choice, aspect-filled, looping video without controls, for the
/// capture review and the viewer. Reports when its first frame is on screen
/// and its playback progress.
struct LoopingVideo: UIViewRepresentable {
  let url: URL
  var isPlaying = true
  var onReadyForDisplay: @MainActor @Sendable () -> Void = {}
  var onProgress: @MainActor @Sendable (Double) -> Void = { _ in }

  func makeUIView(context: Context) -> PlayerView {
    let view = PlayerView()
    view.configure(url: url, onReady: onReadyForDisplay, onProgress: onProgress)
    view.isAccessibilityElement = false
    return view
  }

  func updateUIView(_ view: PlayerView, context: Context) {
    view.setPlaying(isPlaying)
  }

  static func dismantleUIView(_ view: PlayerView, coordinator: ()) {
    view.tearDown()
  }

  final class PlayerView: UIView {
    override static var layerClass: AnyClass { AVPlayerLayer.self }

    private var player: AVQueuePlayer?
    private var looper: AVPlayerLooper?
    private var readyObservation: NSKeyValueObservation?
    private var timeObserver: Any?

    private var playerLayer: AVPlayerLayer {
      guard let layer = layer as? AVPlayerLayer else {
        preconditionFailure("PlayerView.layerClass must be AVPlayerLayer")
      }
      return layer
    }

    func configure(
      url: URL, onReady: @escaping @MainActor @Sendable () -> Void,
      onProgress: @escaping @MainActor @Sendable (Double) -> Void
    ) {
      let item = AVPlayerItem(url: url)
      let player = AVQueuePlayer()
      player.preventsDisplaySleepDuringVideoPlayback = true
      looper = AVPlayerLooper(player: player, templateItem: item)
      playerLayer.videoGravity = .resizeAspectFill
      playerLayer.player = player
      readyObservation = playerLayer.observe(\.isReadyForDisplay, options: [.initial, .new]) { layer, _ in
        guard layer.isReadyForDisplay else { return }
        Task { @MainActor in onReady() }
      }
      timeObserver = player.addPeriodicTimeObserver(
        forInterval: CMTime(value: 1, timescale: 20), queue: .main
      ) { [weak player] time in
        MainActor.assumeIsolated {
          guard let duration = player?.currentItem?.duration.seconds, duration.isFinite, duration > 0 else { return }
          onProgress(min(1, max(0, time.seconds / duration)))
        }
      }
      self.player = player
      player.play()
    }

    func setPlaying(_ playing: Bool) {
      guard let player else { return }
      if playing, player.timeControlStatus != .playing { player.play() }
      if !playing, player.timeControlStatus != .paused { player.pause() }
    }

    func tearDown() {
      if let timeObserver { player?.removeTimeObserver(timeObserver) }
      timeObserver = nil
      readyObservation = nil
      player?.pause()
      looper?.disableLooping()
      player?.removeAllItems()
      playerLayer.player = nil
      player = nil
      looper = nil
    }
  }
}
