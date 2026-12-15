import SwiftUI
import WhispCore

/// Who a safety action is about.
struct SafetySubject: Identifiable, Hashable {
  let id: String
  let name: String
}

/// Report and block for one account (Expo `safety-actions.tsx`). Attach to a
/// view, then set `reporting` / `blocking` from a menu.
struct SafetyActions: ViewModifier {
  @Binding var reporting: SafetySubject?
  @Binding var blocking: SafetySubject?
  var onBlocked: (SafetySubject) -> Void = { _ in }

  @Environment(AppModel.self) private var model
  @State private var problem: Problem?
  @State private var isBlocking = false

  func body(content: Content) -> some View {
    content
      .sheet(item: $reporting) { subject in
        ReportSheet(subject: subject)
      }
      .confirmationDialog(
        blocking.map { "Block \($0.name)?" } ?? "", isPresented: isPresented($blocking), titleVisibility: .visible,
        presenting: blocking
      ) { subject in
        Button("Block", role: .destructive) {
          Task { await block(subject) }
        }
      } message: { _ in
        Text(
          "They won't be able to send you whisps or friend requests, and you won't see each other's whisps in shared groups. This also removes your friendship. Unblocking later won't restore it. You can unblock them from Profile."
        )
      }
      .problemAlert($problem)
      .sensoryFeedback(.success, trigger: isBlocking) { old, new in old && !new && problem == nil }
  }

  private func block(_ subject: SafetySubject) async {
    isBlocking = true
    defer { isBlocking = false }
    do {
      try await model.block(subject.id)
      onBlocked(subject)
    } catch {
      problem = Problem(
        kind: error.kind, title: "Couldn't block \(subject.name)", message: error.message)
    }
  }
}

extension View {
  func safetyActions(
    reporting: Binding<SafetySubject?>, blocking: Binding<SafetySubject?>,
    onBlocked: @escaping (SafetySubject) -> Void = { _ in }
  ) -> some View {
    modifier(SafetyActions(reporting: reporting, blocking: blocking, onBlocked: onBlocked))
  }
}

/// `Binding<Bool>` for "an item is presented"; setting false clears it.
func isPresented<Value>(_ item: Binding<Value?>) -> Binding<Bool> {
  item.isPresent
}

extension Optional {
  fileprivate var isPresent: Bool {
    get { self != nil }
    set { if !newValue { self = nil } }
  }
}

extension ReportReason: @retroactive CaseIterable {
  public static var allCases: [ReportReason] { [.spam, .harassment, .sexualContent, .childSafety, .violence, .other] }

  var label: String {
    switch self {
    case .spam: "Spam or scams"
    case .harassment: "Harassment or bullying"
    case .sexualContent: "Sexual or non-consensual content"
    case .childSafety: "Child safety"
    case .violence: "Violence or threats"
    case .other: "Something else"
    }
  }

  var symbol: String {
    switch self {
    case .spam: "envelope.badge.fill"
    case .harassment: "bubble.left.and.exclamationmark.bubble.right.fill"
    case .sexualContent: "eye.slash.fill"
    case .childSafety: "figure.and.child.holdinghands"
    case .violence: "exclamationmark.triangle.fill"
    case .other: "ellipsis.circle.fill"
    }
  }
}

/// Report an account to the whisp team.
struct ReportSheet: View {
  let subject: SafetySubject

  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @State private var reason: ReportReason?
  @State private var details = ""
  @State private var phase = Phase.editing

  enum Phase: Equatable {
    case editing
    case sending
    case failed(String)
    case sent
  }

  var body: some View {
    NavigationStack {
      Group {
        if phase == .sent {
          sent
        } else {
          form
        }
      }
      .navigationTitle("Report")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(role: .close) { dismiss() }.disabled(phase == .sending)
        }
        if phase != .sent {
          ToolbarItem(placement: .confirmationAction) {
            Button("Submit", systemImage: "paperplane") { Task { await submit() } }
              .font(.headline)
              .buttonStyle(.glassProminent)
              .disabled(reason == nil || phase == .sending)
          }
        }
      }
    }
    .interactiveDismissDisabled(phase == .sending)
    .sensoryFeedback(.success, trigger: phase) { _, new in new == .sent }
  }

  private var form: some View {
    Form {
      Section {
        VStack(spacing: 10) {
          SettingsTile(systemImage: "flag.fill", color: .red)
            .scaleEffect(1.6)
            .frame(height: 52)
          Text("Report \(subject.name)")
            .font(.system(.title3, design: .rounded, weight: .bold))
            .multilineTextAlignment(.center)
            .accessibilityAddTraits(.isHeader)
          Text("What's going on? Pick the closest reason.")
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
      }
      .listRowBackground(Color.clear)
      Section {
        ForEach(ReportReason.allCases, id: \.self) { option in
          Button {
            withAnimation(.snappy(duration: 0.2)) { reason = option }
          } label: {
            HStack(spacing: 14) {
              Image(systemName: option.symbol)
                .font(.body)
                .foregroundStyle(reason == option ? AnyShapeStyle(Theme.primary) : AnyShapeStyle(.secondary))
                .frame(width: 28)
                .accessibilityHidden(true)
              Text(option.label).foregroundStyle(.primary)
              Spacer(minLength: 8)
              if reason == option {
                Image(systemName: "checkmark")
                  .font(.body.weight(.semibold))
                  .foregroundStyle(Theme.primary)
                  .transition(.scale.combined(with: .opacity))
                  .accessibilityHidden(true)
              }
            }
            .contentShape(.rect)
          }
          .buttonStyle(.plain)
          .accessibilityAddTraits(reason == option ? .isSelected : [])
        }
      } footer: {
        Text("Only the whisp team sees reports. Photos and videos aren't attached or saved.")
      }
      Section {
        TextField(
          "What happened? Don't include passwords or sensitive images.", text: $details, axis: .vertical
        )
        .lineLimit(4...10)
        .onChange(of: details) { _, text in
          if text.count > 2000 { details = String(text.prefix(2000)) }
        }
      } header: {
        Text("Details (optional)")
      }
      if case .failed(let message) = phase {
        Section {
          Label(message, systemImage: "exclamationmark.triangle.fill")
            .foregroundStyle(.red)
            .font(.footnote)
        }
      }
    }
    .disabled(phase == .sending)
  }

  private var sent: some View {
    EmptyState(
      systemImage: "checkmark.seal.fill", title: "Thanks for letting us know",
      message: "The whisp team will review your report. \(subject.name) won't see it."
    ) {
      Button("Done") { dismiss() }.font(.headline).buttonStyle(.glassProminent).controlSize(.large)
    }
    .frame(maxHeight: .infinity)
  }

  private func submit() async {
    guard let reason else { return }
    phase = .sending
    do {
      try await model.core.reportUser(report: ReportRequest(userId: subject.id, reason: reason, details: details))
      phase = .sent
    } catch {
      let problem = Problem(error, during: "report user")
      if case CoreError.Server(_, 429, _, _) = error {
        phase = .failed("You've sent the maximum number of reports for today. Try again tomorrow.")
      } else {
        phase = .failed(problem.message)
      }
    }
  }
}
