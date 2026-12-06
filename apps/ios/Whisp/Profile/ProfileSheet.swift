import SwiftUI
import WhispCore

/// Account, queued sends, and sign out.
struct ProfileSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @State private var problem: Problem?
  @State private var confirmingSignOut = false

  var body: some View {
    NavigationStack {
      List {
        if let account = model.account {
          Section {
            VStack(spacing: 10) {
              Avatar(name: account.name, imageURL: account.imageUrl.flatMap(URL.init(string:)), size: 84)
              Text(account.name).font(.title2.weight(.bold))
              if let username = account.discordUsername {
                Text("@\(username)").font(.subheadline).foregroundStyle(.secondary)
              }
            }
            .frame(maxWidth: .infinity)
            .listRowBackground(Color.clear)
            .accessibilityElement(children: .combine)
          }
        }

        if !model.outbox.isEmpty {
          Section("Sending") {
            ForEach(model.outbox, id: \.jobId) { item in
              OutboxRow(item: item, recipients: RecipientSummary.text(item.recipientIds.map(model.name(for:))))
                .swipeActions {
                  if item.canDismiss {
                    Button("Dismiss", systemImage: "xmark") { perform { try await model.dismissSend(item) } }
                  }
                  if item.canRetry {
                    Button("Retry", systemImage: "arrow.clockwise") { perform { try await model.retrySend(item) } }
                      .tint(Theme.ember)
                  }
                }
            }
          }
        }

        Section {
          LabeledContent("Version", value: Self.appVersion)
          LabeledContent("Core", value: coreVersion())
        } footer: {
          Text("Photos are end-to-end encrypted with MLS. Only your friends' devices can open them.")
        }

        Section {
          Button("Sign Out", role: .destructive) { confirmingSignOut = true }
            .frame(maxWidth: .infinity)
        }
      }
      .navigationTitle("Profile")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .topBarTrailing) {
          Button(role: .close) { dismiss() }
        }
      }
      .confirmationDialog("Sign out of whisp?", isPresented: $confirmingSignOut, titleVisibility: .visible) {
        Button("Sign Out", role: .destructive) {
          perform {
            try await model.signOut()
            dismiss()
          }
        }
      } message: {
        Text("Whisps you queued stay on this iPhone and send when you sign back in.")
      }
    }
    .presentationDetents([.medium, .large])
    .problemAlert($problem)
  }

  private func perform(_ action: @escaping @MainActor () async throws -> Void) {
    Task {
      do { try await action() } catch { problem = Problem(error) }
    }
  }

  private static var appVersion: String {
    let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
    let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"
    return "\(version) (\(build))"
  }
}

private struct OutboxRow: View {
  let item: OutboxItem
  let recipients: String

  var body: some View {
    HStack(spacing: 12) {
      icon
        .font(.title3)
        .frame(width: 32)
      VStack(alignment: .leading, spacing: 2) {
        Text(item.mediaKind == .photo ? "Photo to \(recipients)" : "Video to \(recipients)")
          .font(.subheadline.weight(.semibold))
        Text(status)
          .font(.footnote)
          .foregroundStyle(.secondary)
          .lineLimit(2)
      }
      Spacer()
      Text(item.createdAt, format: .relative(presentation: .numeric, unitsStyle: .abbreviated))
        .font(.caption)
        .foregroundStyle(.tertiary)
    }
    .accessibilityElement(children: .combine)
  }

  @ViewBuilder
  private var icon: some View {
    switch item.status {
    case .sending: ProgressView()
    case .sent: Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
    case .blocked: Image(systemName: "pause.circle.fill").foregroundStyle(.orange)
    case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
    }
  }

  private var status: String {
    switch item.status {
    case .sending(let lastError): lastError.map { "Retrying: \($0)" } ?? "Sending…"
    case .sent: "Delivered"
    case .blocked(let reason): "\(reason) Swipe to retry."
    case .failed(let reason): reason
    }
  }
}

extension OutboxItem {
  var canRetry: Bool {
    if case .blocked = status { true } else { false }
  }

  var canDismiss: Bool {
    switch status {
    case .sent, .failed: true
    case .sending, .blocked: false
    }
  }
}

#if DEBUG
  #Preview {
    Color.clear
      .sheet(isPresented: .constant(true)) { ProfileSheet() }
      .previewEnvironment(.signedIn)
  }
#endif
