import SwiftUI
import WhispCore

/// Find people by exact username and answer incoming requests
/// (Expo `add-friends-panel.tsx`).
struct AddFriendsSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.dismiss) private var dismiss
  @State private var query: String

  /// `initialQuery` starts a search right away (snapshots).
  init(initialQuery: String = "") {
    _query = State(initialValue: initialQuery)
  }
  @State private var search: Loadable<[UserSearchResult]>?
  @State private var pending: Set<String> = []
  @State private var problem: Problem?
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?
  @State private var accepted = 0
  @State private var requested = 0
  @State private var toast: Toast?
  @State private var showingCode = false
  @State private var scanning = false
  @FocusState private var fieldFocused: Bool

  /// What a request or an accept did, said back.
  enum Outcome {
    case requested(String)
    case accepted(String)

    var text: String {
      switch self {
      case .requested(let name): "Friend request sent to \(name)"
      case .accepted(let name): "You and \(name) are now friends"
      }
    }
  }

  /// The username typed, without spaces or a leading "@" (the field shows its own).
  nonisolated static func username(from text: String) -> String {
    let trimmed = text.trimmingCharacters(in: .whitespaces)
    return trimmed.hasPrefix("@") ? String(trimmed.dropFirst()).trimmingCharacters(in: .whitespaces) : trimmed
  }

  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    NavigationStack {
      List {
        fieldSection
        if trimmed.isEmpty {
          if !model.requests.isEmpty { requestsSection }
          introSection
        } else if isYourself {
          yourselfSection
        } else {
          searchSection
        }
      }
      .listStyle(.insetGrouped)
      .animation(.glass(reduceMotion: reduceMotion), value: model.requests.map(\.requestId))
      .navigationTitle("Add Friends")
      .navigationBarTitleDisplayMode(.inline)
      .task(id: trimmed) { await runSearch() }
      .overlay(alignment: .bottom) {
        ToastView(toast: $toast, edge: .bottom).padding(.horizontal, 16).padding(.bottom, 8)
      }
      .refreshable { await model.refreshRequests() }
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(role: .close) { dismiss() }
        }
        ToolbarItem(placement: .primaryAction) {
          Button("Scan Code", systemImage: "qrcode.viewfinder") { scanning = true }
        }
      }
    }
    .task { await model.refreshRequests() }
    .sheet(isPresented: $showingCode) {
      if let username = model.account?.discordUsername { FriendCodeSheet(username: username) }
    }
    .fullScreenCover(isPresented: $scanning) {
      FriendCodeScanner { username in query = username }
    }
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in
      Task { await runSearch() }
    }
    .sensoryFeedback(.success, trigger: accepted)
    .sensoryFeedback(.success, trigger: requested)
    .problemAlert($problem)
  }

  private var trimmed: String { Self.username(from: query) }

  /// Search never returns you, so your own @username gets its own answer.
  private var isYourself: Bool {
    guard let own = model.account?.discordUsername else { return false }
    return trimmed.caseInsensitiveCompare(own) == .orderedSame
  }

  /// "@" and the username, as on Discord.
  private var fieldSection: some View {
    Section {
      HStack(spacing: 2) {
        Text("@").foregroundStyle(.secondary).accessibilityHidden(true)
        TextField("username", text: $query)
          .textInputAutocapitalization(.never)
          .autocorrectionDisabled()
          .textContentType(.username)
          .submitLabel(.search)
          .focused($fieldFocused)
          .accessibilityLabel("Username")
        if !query.isEmpty {
          Button("Clear", systemImage: "xmark.circle.fill") { query = "" }
            .labelStyle(.iconOnly)
            .foregroundStyle(.tertiary)
            .buttonStyle(.plain)
        }
      }
      .font(.body.weight(.medium))
    } footer: {
      Text("Their @username, the same as on Discord.")
    }
  }

  /// Nothing typed yet: how adding works, and your own username to share.
  private var introSection: some View {
    Section {
      VStack(spacing: 4) {
        EmptyState(
          systemImage: "person.badge.plus", title: model.requests.isEmpty ? "Find your friends" : "Add someone new",
          message: "Type someone's @username to send a request. Once they accept, you can send each other whisps.",
          isWarm: true)
        if let username = model.account?.discordUsername {
          HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 1) {
              Text("Your username").font(.caption).foregroundStyle(.secondary)
              Text("@\(username)").font(.body.weight(.semibold)).foregroundStyle(.primary)
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 8)
            Button("My Code", systemImage: "qrcode") { showingCode = true }
              .labelStyle(.iconOnly)
              .font(.body.weight(.semibold))
              .foregroundStyle(.primary)
              .frame(width: 44, height: 44)
              .contentShape(.circle)
              .buttonStyle(.plain)
            ShareLink(item: "Add me on whisp: @\(username)") {
              Image(systemName: "square.and.arrow.up")
                .font(.body.weight(.semibold))
                .foregroundStyle(.primary)
                .frame(width: 44, height: 44)
                .contentShape(.circle)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Share your username, @\(username)")
          }
          .padding(.leading, 20)
          .padding(.trailing, 8)
          .padding(.vertical, 6)
          .frame(maxWidth: 360)
          .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 28))
        }
      }
      .frame(maxWidth: .infinity)
      .padding(.bottom, 12)
    }
    .listRowBackground(Color.clear)
    .listRowInsets(EdgeInsets())
  }

  /// Your own @username, typed or scanned.
  private var yourselfSection: some View {
    Section {
      EmptyState(
        systemImage: "qrcode", title: "That's you",
        message: "Show your code to a friend so they can add you."
      ) {
        Button("Show My Code") { showingCode = true }.buttonStyle(.glass)
      }
    }
    .listRowBackground(Color.clear)
  }

  @ViewBuilder
  private var searchSection: some View {
    switch search {
    case nil, .loading?:
      Section {
        ForEach(0..<2, id: \.self) { _ in
          SearchResultRow(
            user: UserSearchResult(id: "-", name: "Placeholder Name", imageUrl: nil, relationship: .none),
            isSending: false, add: {}, send: {})
        }
        .redacted(reason: .placeholder)
        .emberShimmer()
      }
      .accessibilityElement(children: .ignore)
      .accessibilityLabel("Searching for @\(trimmed)")
    case .failed(let problem)?:
      Section {
        EmptyState(systemImage: problem.systemImage, title: problem.title, message: problem.message) {
          Button("Try Again") { Task { await runSearch() } }.buttonStyle(.glass)
        }
      }
      .listRowBackground(Color.clear)
    case .loaded(let results)? where results.isEmpty:
      Section {
        EmptyState(
          systemImage: "person.fill.questionmark", title: "No one is @\(trimmed)",
          message: "Check the spelling with them. Display names don't work here, only the @username.")
      }
      .listRowBackground(Color.clear)
    case .loaded(let results)?:
      Section("Results") {
        ForEach(results, id: \.id) { user in
          SearchResultRow(user: user, isSending: pending.contains(user.id)) {
            Task { await sendRequest(to: user) }
          } send: {
            dismiss()
            router.compose(to: .friends([user.id]))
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

  private var requestsSection: some View {
    Section {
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
        .transition(.asymmetric(insertion: .opacity, removal: .move(edge: .leading).combined(with: .opacity)))
      }
    } header: {
      HStack(spacing: 6) {
        Text("Friend requests")
        CountBadge(count: model.requests.count)
      }
    }
  }

  private func runSearch() async {
    let trimmed = trimmed
    guard !trimmed.isEmpty, !isYourself else {
      search = nil
      return
    }
    // Results for the previous name must not be shown against this one.
    search = .loading
    // Usernames are exact: wait for a pause in typing, so "No one by that
    // name" never flashes up while the name is half typed.
    do { try await Task.sleep(for: .milliseconds(500)) } catch { return }
    do {
      let results = try await model.core.searchUsers(query: trimmed)
      guard !Task.isCancelled else { return }
      search = .loaded(results)
    } catch {
      guard !Task.isCancelled else { return }
      search = .failed(Problem(error, during: "search users"))
    }
  }

  private func sendRequest(to user: UserSearchResult) async {
    pending.insert(user.id)
    defer { pending.remove(user.id) }
    do {
      try await model.core.sendFriendRequest(userId: user.id)
      requested += 1
      toast = Toast(text: Outcome.requested(user.name).text, systemImage: "paperplane.fill")
      if case .loaded(var results)? = search, let index = results.firstIndex(where: { $0.id == user.id }) {
        results[index].relationship = .requestPending
        withAnimation(.glass(reduceMotion: reduceMotion)) { search = .loaded(results) }
      }
    } catch {
      let cause = Problem(error, during: "send friend request")
      problem = Problem(kind: cause.kind, title: "Couldn't send your request", message: cause.message)
    }
  }

  private func respond(to request: FriendRequest, accept: Bool) async {
    do {
      if accept {
        try await model.core.acceptFriendRequest(requestId: request.requestId)
        accepted += 1
        toast = Toast(text: Outcome.accepted(request.fromName).text, systemImage: "person.2.fill")
        await model.refreshFriends()
      } else {
        try await model.core.declineFriendRequest(requestId: request.requestId)
      }
    } catch CoreError.NotFound {
      // Already handled elsewhere; the core dropped it from the list.
      return
    } catch {
      problem = Problem(error, during: "update friend request")
    }
  }
}

/// A person found by username. Add morphs into Requested once the request
/// is out.
private struct SearchResultRow: View {
  let user: UserSearchResult
  let isSending: Bool
  let add: () -> Void
  /// Already friends: start a whisp to them on the camera.
  let send: () -> Void
  @Namespace private var glass
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    let layout =
      dynamicTypeSize.isAccessibilitySize
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: 10)) : AnyLayout(HStackLayout(spacing: 14))
    layout {
      HStack(spacing: 14) {
        Avatar(name: user.name, imageURL: user.imageUrl.flatMap(URL.init(string:)), size: 52)
        Text(user.name).font(.body.weight(.semibold))
      }
      if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 8) }
      GlassEffectContainer {
        switch user.relationship {
        case .friend:
          // Already friends: not a dead end, a way to send them something.
          Button(action: send) {
            Label("Send whisp", systemImage: "camera.fill")
              .font(.headline.bold())
              .foregroundStyle(Theme.onPrimary)
              .padding(.horizontal, 16)
              .frame(minHeight: 36)
              .contentShape(.capsule)
          }
          .buttonStyle(.plain)
          .glassEffect(.regular.tint(Theme.primary).interactive(), in: .capsule)
          .glassEffectID("state", in: glass)
          .accessibilityLabel("Send \(user.name) a whisp")
          .accessibilityHint("You're already friends")
        case .requestPending:
          Label("Requested", systemImage: "clock")
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 14)
            .frame(minHeight: 36)
            .glassEffect(.regular, in: .capsule)
            .glassEffectID("state", in: glass)
            .transition(.opacity)
        case .none:
          Button(action: add) {
            Group {
              if isSending { ProgressView().tint(Theme.onPrimary) } else { Label("Add", systemImage: "person.badge.plus") }
            }
            .font(.headline.bold())
            .foregroundStyle(Theme.onPrimary)
            .padding(.horizontal, 16)
            .frame(minHeight: 36)
            .contentShape(.capsule)
          }
          .buttonStyle(.plain)
          .glassEffect(.regular.tint(Theme.primary).interactive(), in: .capsule)
          .glassEffectID("state", in: glass)
          .disabled(isSending)
          .accessibilityLabel("Add \(user.name) as a friend")
        }
      }
    }
    .padding(.vertical, 4)
    .accessibilityElement(children: .combine)
  }
}

/// Someone who wants to be friends: Decline and Accept side by side; report
/// and block from a long press or a swipe.
private struct RequestRow: View {
  let request: FriendRequest
  let accept: () -> Void
  let decline: () -> Void
  let report: () -> Void
  let block: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    // The face, then who and what, with Decline and Accept under the name so
    // the name keeps the row's width.
    HStack(alignment: .top, spacing: 14) {
      Avatar(name: request.fromName, imageURL: nil, size: 52)
      VStack(alignment: .leading, spacing: 8) {
        VStack(alignment: .leading, spacing: 2) {
          Text(request.fromName)
            .font(.body.weight(.semibold))
            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
          Text("Wants to be friends").font(.subheadline).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(request.fromName) wants to be friends")
        HStack(spacing: 8) {
          Button("Accept", action: accept)
            .font(.subheadline.bold())
            .buttonStyle(.glassProminent)
            .tint(Theme.primary)
            .foregroundStyle(Theme.onPrimary)
            .accessibilityLabel("Accept \(request.fromName)")
          Button("Decline", action: decline)
            .font(.subheadline.weight(.semibold))
            .buttonStyle(.glass)
            .accessibilityLabel("Decline \(request.fromName)")
        }
      }
      Spacer(minLength: 0)
    }
    .padding(.vertical, 4)
    .frame(minHeight: 52)
    .listRowInsets(FriendRowView.insets)
    .contextMenu {
      Button("Report", systemImage: "flag", action: report)
      Button("Block", systemImage: "hand.raised", role: .destructive, action: block)
    }
    .swipeActions {
      Button("Block", systemImage: "hand.raised", role: .destructive, action: block)
      Button("Report", systemImage: "flag", action: report).tint(.gray)
    }
    .accessibilityActions {
      Button("Report \(request.fromName)", action: report)
      Button("Block \(request.fromName)", action: block)
    }
  }
}

#if DEBUG
  #Preview {
    Color.clear.sheet(isPresented: .constant(true)) { AddFriendsSheet() }
      .previewEnvironment(.signedIn)
  }
#endif
