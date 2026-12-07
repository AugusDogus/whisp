import SwiftUI
import WhispCore

/// Find people by exact username and answer incoming requests
/// (Expo `add-friends-panel.tsx`).
struct AddFriendsSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @State private var query = ""
  @State private var search: Loadable<[UserSearchResult]>?
  @State private var pending: Set<String> = []
  @State private var problem: Problem?
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?
  @State private var accepted = 0

  var body: some View {
    NavigationStack {
      List {
        searchSection
        requestsSection
      }
      .listStyle(.insetGrouped)
      .navigationTitle("Add Friends")
      .navigationBarTitleDisplayMode(.inline)
      .searchable(
        text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Username")
      .textInputAutocapitalization(.never)
      .autocorrectionDisabled()
      .task(id: query) { await runSearch() }
      .refreshable { await model.refreshRequests() }
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(role: .close) { dismiss() }
        }
      }
    }
    .task { await model.refreshRequests() }
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in
      Task { await runSearch() }
    }
    .sensoryFeedback(.success, trigger: accepted)
    .problemAlert($problem)
  }

  @ViewBuilder
  private var searchSection: some View {
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    if trimmed.isEmpty {
      Section {
        Label(
          "Enter their username exactly as it appears on their profile.", systemImage: "magnifyingglass"
        )
        .font(.subheadline)
        .foregroundStyle(.secondary)
      }
    } else {
      Section("Results") {
        switch search {
        case nil, .loading?:
          HStack {
            ProgressView()
            Text("Searching…").foregroundStyle(.secondary)
          }
        case .failed(let problem)?:
          Label(problem.message, systemImage: problem.systemImage).foregroundStyle(.secondary)
        case .loaded(let results)? where results.isEmpty:
          Text("No one has that username.").foregroundStyle(.secondary)
        case .loaded(let results)?:
          ForEach(results, id: \.id) { user in
            SearchResultRow(user: user, isSending: pending.contains(user.id)) {
              Task { await sendRequest(to: user) }
            }
            .contextMenu {
              if user.id != model.account?.id {
                Button("Report", systemImage: "flag") { reporting = SafetySubject(id: user.id, name: user.name) }
                Button("Block", systemImage: "hand.raised", role: .destructive) {
                  blocking = SafetySubject(id: user.id, name: user.name)
                }
              }
            }
          }
        }
      }
    }
  }

  private var requestsSection: some View {
    Section {
      if model.requests.isEmpty {
        Text("No requests right now.").foregroundStyle(.secondary)
      } else {
        ForEach(model.requests, id: \.requestId) { request in
          RequestRow(request: request) {
            Task { await respond(to: request, accept: true) }
          } decline: {
            Task { await respond(to: request, accept: false) }
          } report: {
            reporting = SafetySubject(id: request.fromUserId, name: request.fromName)
          } block: {
            blocking = SafetySubject(id: request.fromUserId, name: request.fromName)
          }
        }
      }
    } header: {
      Text("Friend requests")
    }
  }

  private func runSearch() async {
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    guard !trimmed.isEmpty else {
      search = nil
      return
    }
    // Debounce typing.
    do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
    search = .loading
    do {
      let results = try await model.core.searchUsers(query: trimmed)
      guard !Task.isCancelled else { return }
      search = .loaded(results)
    } catch {
      guard !Task.isCancelled else { return }
      search = .failed(Problem(error))
    }
  }

  private func sendRequest(to user: UserSearchResult) async {
    pending.insert(user.id)
    defer { pending.remove(user.id) }
    do {
      try await model.core.sendFriendRequest(userId: user.id)
      if case .loaded(var results)? = search, let index = results.firstIndex(where: { $0.id == user.id }) {
        results[index].relationship = .requestPending
        search = .loaded(results)
      }
    } catch {
      problem = Problem(
        kind: Problem(error).kind, title: "Couldn't send your request", message: Problem(error).message)
    }
  }

  private func respond(to request: FriendRequest, accept: Bool) async {
    do {
      if accept {
        try await model.core.acceptFriendRequest(requestId: request.requestId)
        accepted += 1
        await model.refreshFriends()
      } else {
        try await model.core.declineFriendRequest(requestId: request.requestId)
      }
    } catch CoreError.NotFound {
      // Already handled elsewhere; the core dropped it from the list.
      return
    } catch {
      problem = Problem(error)
    }
  }
}

private struct SearchResultRow: View {
  let user: UserSearchResult
  let isSending: Bool
  let add: () -> Void

  var body: some View {
    HStack(spacing: 14) {
      Avatar(name: user.name, imageURL: user.imageUrl.flatMap(URL.init(string:)), size: 52)
      Text(user.name).font(.headline)
      Spacer(minLength: 8)
      switch user.relationship {
      case .friend:
        Label("Friends", systemImage: "checkmark").labelStyle(.titleAndIcon).font(.subheadline).foregroundStyle(.secondary)
      case .requestPending:
        Text("Requested").font(.subheadline).foregroundStyle(.secondary)
      case .none:
        Button(action: add) {
          if isSending { ProgressView() } else { Text("Add") }
        }
        .font(.headline)
        .buttonStyle(.glassProminent)
        .disabled(isSending)
        .accessibilityLabel("Add \(user.name) as a friend")
      }
    }
    .padding(.vertical, 4)
  }
}

private struct RequestRow: View {
  let request: FriendRequest
  let accept: () -> Void
  let decline: () -> Void
  let report: () -> Void
  let block: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    let layout = dynamicTypeSize.isAccessibilitySize
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: 10)) : AnyLayout(HStackLayout(spacing: 12))
    layout {
      HStack(spacing: 12) {
        Avatar(name: request.fromName, imageURL: nil, size: 40)
        Text(request.fromName).font(.body.weight(.semibold))
      }
      if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 4) }
      HStack(spacing: 8) {
        Button("Decline", systemImage: "xmark", action: decline)
          .labelStyle(.iconOnly)
          .buttonStyle(.glass)
          .buttonBorderShape(.circle)
          .accessibilityLabel("Decline \(request.fromName)")
        Button("Accept", systemImage: "checkmark", action: accept)
          .labelStyle(.iconOnly)
          .font(.headline)
          .buttonStyle(.glassProminent)
          .buttonBorderShape(.circle)
          .accessibilityLabel("Accept \(request.fromName)")
        Menu {
          Button("Report", systemImage: "flag", action: report)
          Button("Block", systemImage: "hand.raised", role: .destructive, action: block)
        } label: {
          Image(systemName: "ellipsis").frame(width: 24, height: 24)
        }
        .buttonStyle(.glass)
        .buttonBorderShape(.circle)
        .accessibilityLabel("More options for \(request.fromName)")
      }
      .controlSize(.regular)
      .fixedSize()
    }
    .padding(.vertical, 2)
  }
}

#if DEBUG
  #Preview {
    Color.clear.sheet(isPresented: .constant(true)) { AddFriendsSheet() }
      .previewEnvironment(.signedIn)
  }
#endif
