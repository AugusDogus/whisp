@preconcurrency import AVFoundation
import os

/// How whisp uses the shared `AVAudioSession`. Recording takes the session
/// only while it runs; `end()` hands audio back to other
/// apps (music resumes) and returns to `.ambient`, which mixes with them.
enum AppAudioSession {
  /// Records the microphone while other apps keep playing. Returns false
  /// when the session refused; the video is then silent.
  static func beginRecording() -> Bool {
    do {
      let session = AVAudioSession.sharedInstance()
      try session.setCategory(.playAndRecord, mode: .videoRecording, options: [.mixWithOthers, .defaultToSpeaker])
      try session.setActive(true)
      return true
    } catch {
      Logger.media.error("Configuring audio for recording failed: \(error.localizedDescription, privacy: .public)")
      return false
    }
  }

  /// Deactivates whisp's audio so other apps resume, then restores `.ambient`.
  static func end() {
    let session = AVAudioSession.sharedInstance()
    do {
      try session.setActive(false, options: .notifyOthersOnDeactivation)
    } catch {
      Logger.media.notice("Deactivating audio failed: \(error.localizedDescription, privacy: .public)")
    }
    do {
      try session.setCategory(.ambient)
    } catch {
      Logger.media.notice("Restoring ambient audio failed: \(error.localizedDescription, privacy: .public)")
    }
  }
}
