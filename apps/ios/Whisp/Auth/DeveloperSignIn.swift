#if DEBUG
  import Foundation
  import SwiftUI

  /// Debug-only sign-in with a session token seeded by `tooling/native-dev`
  /// (`bun tooling/native-dev/cli.ts seed`). Compiled out of Release builds.
  /// The core enforces the same rule: it refuses unless the API is local and
  /// cleartext development transport is on.
  enum DeveloperSignIn {
    static let launchArgument = "-WhispDevSessionToken"

    /// True only for a local API origin with development transport.
    static func isAvailable(_ settings: BuildSettings) -> Bool {
      guard settings.transportSecurity == .allowCleartextForDevelopment,
        let host = URL(string: settings.apiBaseURL)?.host(percentEncoded: false)
      else { return false }
      return isLocal(host: host)
    }

    static func isLocal(host: String) -> Bool {
      let host = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
      if host == "localhost" || host == "::1" || host.hasSuffix(".localhost") { return true }
      if host.lowercased().hasPrefix("fc") || host.lowercased().hasPrefix("fd") { return host.contains(":") }
      let octets = host.split(separator: ".").compactMap { UInt8($0) }
      guard octets.count == 4 else { return false }
      switch (octets[0], octets[1]) {
      case (127, _), (10, _), (192, 168): return true
      case (172, 16...31): return true
      default: return false
      }
    }

    /// `-WhispDevSessionToken <token>` from the launch arguments.
    static func launchToken(arguments: [String] = ProcessInfo.processInfo.arguments) -> String? {
      guard let index = arguments.firstIndex(of: launchArgument), arguments.indices.contains(index + 1) else {
        return nil
      }
      let token = arguments[index + 1].trimmingCharacters(in: .whitespacesAndNewlines)
      return token.isEmpty ? nil : token
    }
  }

  /// Paste a seeded session token. Shown on the sign-in screen in Debug
  /// builds pointed at a local API.
  struct DeveloperSignInSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var token = ""

    var body: some View {
      NavigationStack {
        Form {
          Section {
            TextField("Session token", text: $token, axis: .vertical)
              .font(.body.monospaced())
              .lineLimit(3...6)
              .textInputAutocapitalization(.never)
              .autocorrectionDisabled()
              .accessibilityHint("Paste the sessionToken printed by the seed command")
            PasteButton(payloadType: String.self) { strings in
              if let first = strings.first { token = first }
            }
          } header: {
            Text("Seeded session")
          } footer: {
            Text(
              "Run `bun tooling/native-dev/cli.ts seed` and paste a sessionToken. You can also launch with \(DeveloperSignIn.launchArgument) <token>. Debug builds only."
            )
          }
          if let problem = model.signInProblem {
            Section {
              Label {
                VStack(alignment: .leading, spacing: 2) {
                  Text(problem.title).font(.subheadline.weight(.semibold))
                  Text(problem.message).font(.footnote).foregroundStyle(.secondary)
                }
              } icon: {
                Image(systemName: problem.systemImage).foregroundStyle(.red)
              }
            }
          }
          if let base = model.settings?.apiBaseURL {
            Section("Server") {
              LabeledContent("API", value: base)
            }
          }
        }
        .navigationTitle("Developer Sign-In")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button(role: .close) { dismiss() }
          }
          ToolbarItem(placement: .confirmationAction) {
            Button("Sign In", systemImage: "arrow.right") {
              Task {
                model.signInProblem = nil
                await model.signIn(devSessionToken: token)
                if model.account != nil { dismiss() }
              }
            }
            .font(.headline)
            .buttonStyle(.glassProminent)
            .disabled(token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.isSigningIn)
          }
        }
      }
      .presentationDetents([.medium, .large])
    }
  }
#endif
