import os

extension Logger {
  static let app = Logger(subsystem: "whisp.chat", category: "app")
  static let send = Logger(subsystem: "whisp.chat", category: "send")
  static let camera = Logger(subsystem: "whisp.chat", category: "camera")
  static let viewer = Logger(subsystem: "whisp.chat", category: "viewer")
  static let push = Logger(subsystem: "whisp.chat", category: "push")
  static let media = Logger(subsystem: "whisp.chat", category: "media")
}
