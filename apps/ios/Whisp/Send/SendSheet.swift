import SwiftUI
import WhispCore

/// Pick friends for a capture. Selected friends become glass chips that morph
/// in and out next to the send button.
struct SendSheet: View {
  let capture: Capture
  let onSent: (_ summary: String) -> Void

  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Namespace private var chips
  @State private var selection: [String]
  @State private var query = ""
  @State private var isSending = false
  @State private var problem: Problem?

  init(capture: Capture, initialSelection: [String], onSent: @escaping (_ summary: String) -> Void) {
    self.capture = capture
    self.onSent = onSent
    _selection = State(initialValue: initialSelection)
  }

  var body: some View {
    NavigationStack {
      content
        .navigationTitle("Send to")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button(role: .close) { dismiss() }
          }
        }
        .safeAreaBar(edge: .bottom) { sendBar }
    }
    .presentationDetents([.medium, .large])
    .presentationDragIndicator(.visible)
    // Matches the camera it covers.
    .preferredColorScheme(.dark)
    .interactiveDismissDisabled(isSending)
    .sensoryFeedback(.selection, trigger: selection)
    .problemAlert($problem)
  }

  @ViewBuilder
  private var content: some View {
    switch model.friends {
    case .loading:
      ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
    case .failed(let problem):
      ContentUnavailableView {
        Label(problem.title, systemImage: problem.systemImage)
      } description: {
        Text(problem.message)
      } actions: {
        Button("Try Again") { Task { await model.refreshFriends() } }
          .buttonStyle(.glass)
      }
    case .loaded(let friends) where friends.isEmpty:
      ContentUnavailableView(
        "No friends yet", systemImage: "person.2",
        description: Text("Add friends on whisp to send them photos."))
    case .loaded(let friends):
      list(friends)
    }
  }

  private func list(_ friends: [Friend]) -> some View {
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    let visible = friends
      .filter { trimmed.isEmpty || $0.name.localizedStandardContains(trimmed) }
      .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    return List {
      ForEach(visible, id: \.id) { friend in
        SelectableFriendRow(friend: friend, isSelected: selection.contains(friend.id)) {
          toggle(friend.id)
        }
      }
    }
    .listStyle(.plain)
    .scrollContentBackground(.hidden)
    .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search friends")
    .overlay {
      if visible.isEmpty { ContentUnavailableView.search(text: trimmed) }
    }
  }

  private var selectedFriends: [Friend] {
    let byId = Dictionary((model.friends.value ?? []).map { ($0.id, $0) }) { first, _ in first }
    return selection.compactMap { byId[$0] }
  }

  private var sendBar: some View {
    GlassEffectContainer(spacing: 10) {
      HStack(spacing: 10) {
        if selection.isEmpty {
          Text("Choose who gets this whisp")
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 8)
        } else {
          ScrollView(.horizontal) {
            HStack(spacing: 8) {
              ForEach(selectedFriends, id: \.id) { friend in
                chip(friend)
              }
            }
            .padding(.vertical, 6)
            .padding(.horizontal, 2)
          }
          .scrollIndicators(.hidden)
          .scrollClipDisabled()
        }
        sendButton
      }
    }
    .padding(.horizontal, 16)
    .padding(.vertical, 10)
    .animation(.glass(reduceMotion: reduceMotion), value: selection)
  }

  private func chip(_ friend: Friend) -> some View {
    Button {
      toggle(friend.id)
    } label: {
      HStack(spacing: 6) {
        Avatar(name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)), size: 26)
        Text(friend.name.split(separator: " ").first.map(String.init) ?? friend.name)
          .font(.subheadline.weight(.semibold))
          .lineLimit(1)
        Image(systemName: "xmark")
          .font(.caption2.weight(.bold))
          .foregroundStyle(.secondary)
      }
      .padding(.leading, 5)
      .padding(.trailing, 12)
      .frame(minHeight: 38)
      .contentShape(.capsule)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .capsule)
    .glassEffectID(friend.id, in: chips)
    .accessibilityLabel("Remove \(friend.name)")
  }

  private var sendButton: some View {
    Button {
      Task { await send() }
    } label: {
      Group {
        if isSending {
          ProgressView().tint(.white)
        } else {
          Image(systemName: "paperplane.fill")
            .font(.title3.weight(.semibold))
        }
      }
      .frame(width: 40, height: 40)
    }
    .buttonStyle(.glassProminent)
    .buttonBorderShape(.circle)
    .tint(Theme.ember)
    .glassEffectID("send", in: chips)
    .disabled(selection.isEmpty || isSending)
    .accessibilityLabel(selection.isEmpty ? "Send" : "Send to \(summary)")
  }

  private var summary: String {
    RecipientSummary.text(selectedFriends.map(\.name))
  }

  private func toggle(_ id: String) {
    if let index = selection.firstIndex(of: id) {
      selection.remove(at: index)
    } else {
      selection.append(id)
    }
  }

  private func send() async {
    isSending = true
    defer { isSending = false }
    let summary = summary
    do {
      try await model.send(capture, to: selection)
      onSent(summary)
      dismiss()
    } catch {
      problem = Problem(error)
    }
  }
}

private struct SelectableFriendRow: View {
  let friend: Friend
  let isSelected: Bool
  let toggle: () -> Void

  var body: some View {
    Button(action: toggle) {
      HStack(spacing: 14) {
        Avatar(name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)), size: 44)
        VStack(alignment: .leading, spacing: 2) {
          Text(friend.name).font(.body.weight(.semibold))
          if friend.streak > 0 {
            StreakBadge(days: friend.streak).font(.caption.weight(.semibold))
          }
        }
        Spacer()
        Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
          .font(.title2)
          .foregroundStyle(isSelected ? AnyShapeStyle(Theme.ember) : AnyShapeStyle(.tertiary))
          .contentTransition(.symbolEffect(.replace))
          .accessibilityHidden(true)
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .listRowBackground(Color.clear)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(isSelected ? .isSelected : [])
  }
}

#if DEBUG
  #Preview("Send sheet") {
    Color.black
      .sheet(isPresented: .constant(true)) {
        SendSheet(capture: PreviewData.capture, initialSelection: [PreviewData.friends[1].id]) { _ in }
      }
      .previewEnvironment(.signedIn)
  }
#endif
