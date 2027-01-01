import SwiftUI
import WhispCore

extension FriendHistoryPage {
  /// Only a complete history can answer a direction filter locally.
  func filtered(by filter: HistoryFilter) -> Self {
    precondition(nextCursor == nil)
    guard filter != .all else { return self }
    return Self(
      sent: sent, received: received, entries: entries.filter { $0.sentByMe == (filter == .sent) },
      nextCursor: nil, observedAt: observedAt)
  }
}

struct FriendHistory: View {
  let friend: Friend
  @Environment(AppModel.self) private var model
  @Environment(\.scenePhase) private var phase
  @State private var history: HistoryModel
  @State private var showFilters: Bool
  @State private var expandedID: String?
  private let fade: CGFloat = 35
  @Environment(\.isStill) private var isStill

  init(friend: Friend, filter: HistoryFilter = .all) {
    self.friend = friend
    _history = State(initialValue: HistoryModel(filter: filter))
    _showFilters = State(initialValue: filter != .all)
  }

  private var page: FriendHistoryPage? { history.page }
  private var filter: HistoryFilter { history.filter }

  var body: some View {
    VStack(spacing: 0) {
      VStack(spacing: 8) {
        summary
        if showFilters {
          Picker("History", selection: Binding(get: { filter }, set: { select($0) })) {
            Text("All").tag(HistoryFilter.all)
            Text("Sent").tag(HistoryFilter.sent)
            Text("Received").tag(HistoryFilter.received)
          }
          .pickerStyle(.segmented).controlSize(.large)
        }
      }
      .padding(.top, 8)
      ScrollView {
        LazyVStack(spacing: 0) {
          olderReceipts.padding(.top, fade)
          if let entries = page?.entries {
            if entries.isEmpty {
              ContentUnavailableView(emptyTitle, systemImage: "clock")
            } else {
              // Delivery IDs stay stable when either end of the timeline grows.
              ForEach(entries.enumerated().reversed(), id: \.element.id) { i, entry in
                let older = i + 1 < entries.count ? entries[i + 1] : nil
                let heading = entry.heading(after: older)
                VStack(spacing: 0) {
                  if heading == .day { day(entry.sentAt) }
                  HistoryReceipt(
                    entry: entry, friendName: friend.name, showSender: heading != .none,
                    expanded: expandedID == entry.id
                  ) {
                    withAnimation(isStill ? nil : .snappy(duration: 0.2)) {
                      expandedID = expandedID == entry.id ? nil : entry.id
                    }
                  }
                }
              }
            }
          }
        }
        .padding(.bottom, 4)
      }
      .defaultScrollAnchor(.bottom)
      .defaultScrollAnchor(.top, for: .alignment)
      .onScrollGeometryChange(for: Bool.self) { geometry in
        geometry.contentSize.height > geometry.containerSize.height &&
          geometry.contentOffset.y + geometry.contentInsets.top < 240
      } action: { _, nearTop in
        if nearTop, page?.nextCursor != nil, history.problem == nil { history.fetchMore() }
      }
      .id(filter)
      .overlay(alignment: .top) {
        edgeFade(from: .top, to: .bottom).frame(height: fade)
      }
      .safeAreaInset(edge: .bottom, spacing: 0) {
        Button(action: model.router.composeFromHistory) {
          HStack(spacing: 9) {
            Image(systemName: "camera.fill").font(.title3)
            Text("Send whisp").font(.callout.weight(.semibold))
          }
          .foregroundStyle(Theme.onPrimary)
          .padding(.horizontal, 24)
          .frame(minHeight: 50)
          .background(Theme.primary, in: Capsule())
          .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .disabled(model.camera.capture != nil || model.camera.isCapturing)
        .shadow(color: .black.opacity(0.13), radius: 6, y: 3)
        .padding(.top, fade).padding(.bottom, 8)
        .frame(maxWidth: .infinity)
        .background { edgeFade(from: .bottom, to: .top) }
      }
    }
    .padding(.horizontal, 16)
    .frame(maxWidth: 580)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .background(Color(.systemBackground).ignoresSafeArea())
    .task(id: LoadKey(request: history.request, phase: phase, composing: model.router.isComposingFromHistory)) {
      guard phase != .background, !model.router.isComposingFromHistory else { return }
      await history.follow(friendID: friend.id, core: model.core, active: phase == .active)
    }
  }

  private func edgeFade(from start: UnitPoint, to end: UnitPoint) -> some View {
    let surface = Color(.systemBackground)
    return LinearGradient(colors: [surface, surface.opacity(0.68), surface.opacity(0)],
      startPoint: start, endPoint: end)
      .allowsHitTesting(false)
      .accessibilityHidden(true)
  }

  private struct LoadKey: Equatable {
    let request: Int
    let phase: ScenePhase
    let composing: Bool
  }

  private var emptyTitle: LocalizedStringKey {
    switch filter {
    case .all: "No whisps in the last 90 days"
    case .sent: "No whisps sent in the last 90 days"
    case .received: "No whisps received in the last 90 days"
    }
  }

  @ViewBuilder private var olderReceipts: some View {
    if history.loading {
      ProgressView()
    } else if let problem = history.problem {
      VStack {
        Text(problem.message).multilineTextAlignment(.center)
        Button("Try again", action: history.fetchMore)
      }
    } else if page?.nextCursor != nil {
      Button("Show older whisps", action: history.fetchMore)
    } else if page?.entries.isEmpty == false {
      Text("Last 90 days").font(.footnote).foregroundStyle(Theme.ash)
    }
  }

  private func select(_ selection: HistoryFilter) {
    guard selection != filter else { return }
    expandedID = nil
    history.select(selection)
  }

  private var summary: some View {
    HStack(spacing: 12) {
      Button {
        model.router.history.reset()
        model.router.friendsSheet = .profile(Person(friend))
      } label: {
        HStack(spacing: 10) {
          Avatar(Person(friend), size: 40)
            .overlay { if friend.unreadCount > 0 { Circle().stroke(Theme.signal, lineWidth: 2).padding(-3) } }
          VStack(alignment: .leading, spacing: 2) {
            Text(friend.name).font(.headline).lineLimit(1)
            if let totals = history.totals {
              Text("\(totals.sent.formatted()) sent · \(totals.received.formatted()) received")
                .font(.subheadline).foregroundStyle(Theme.ash).monospacedDigit()
            }
          }
        }
        .padding(.leading, 10).padding(.trailing, 20).padding(.vertical, 9)
        .contentShape(Capsule())
      }
      .buttonStyle(.plain)
      .glassEffect(.regular.interactive(), in: .capsule)
      .accessibilityHint("View profile")
      Spacer(minLength: 0)
      Button {
        showFilters.toggle()
        if !showFilters { select(.all) }
      } label: {
        Image(systemName: "line.3.horizontal.decrease")
          .frame(width: 46, height: 46).contentShape(Circle())
      }
      .buttonStyle(.plain)
      .glassEffect(.regular.interactive(), in: .circle)
      .accessibilityLabel(showFilters ? Text("Hide history filters") : Text("Show history filters"))
    }
  }

  private func day(_ date: Date) -> some View {
    let calendar = Calendar.current
    let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: date), to: calendar.startOfDay(for: AppClock.now)).day
    let label: Text = switch days {
    case 0: Text("Today")
    case 1: Text("Yesterday")
    default: Text(date, format: .dateTime.weekday(.wide))
    }
    let stamp = Text(date, format: .dateTime.month().day())
    return HStack(spacing: 12) {
      Color(uiColor: .separator).frame(height: 0.5).accessibilityHidden(true)
      Text("\(label), \(stamp)").font(.caption.weight(.semibold)).foregroundStyle(Theme.ash)
        .layoutPriority(1)
      Color(uiColor: .separator).frame(height: 0.5).accessibilityHidden(true)
    }
    .accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
    .padding(.top, 18)
  }
}

private struct HistoryReceipt: View {
  let entry: FriendHistoryEntry
  let friendName: String
  let showSender: Bool
  let expanded: Bool
  let toggle: () -> Void

  var body: some View {
    let name = entry.sentByMe ? Text("You") : Text(friendName)
    let sender = entry.sentByMe ? Accent.current.historyYou : Accent.current.historyFriend
    let unopened = entry.openedAt == nil
    let replayed = entry.replayedAt != nil
    let sent = Text(entry.sentAt, style: .time)
    let status = replayed ? Text("Replayed") : unopened ? Text("Unopened") : Text("Opened")
    let summary = kind.map { Text("\($0), \(status)") } ?? status
    Button(action: toggle) {
      VStack(alignment: .leading, spacing: 2) {
        if showSender {
          HStack {
            name.font(.caption.weight(.semibold)).foregroundStyle(sender).lineLimit(1)
            Spacer(minLength: 0)
            sent.foregroundStyle(Theme.ash).monospacedDigit().layoutPriority(1)
          }
          .font(.caption2.weight(.medium))
        }
        VStack(alignment: .leading, spacing: 0) {
          HStack(spacing: 6) {
            if replayed {
              Image(systemName: "arrow.counterclockwise")
                .font(.caption.weight(.semibold))
                .foregroundStyle(entry.mediaKind?.receiptInk ?? Theme.signal)
                .frame(width: 18, height: 18)
                .accessibilityHidden(true)
            } else {
              ReceiptGlyph(entry).frame(width: 18, height: 18)
            }
            status.font(.subheadline.weight(unopened ? .semibold : .regular)).foregroundStyle(Theme.primary)
          }
          .frame(minHeight: showSender ? 32 : 44)
          if expanded {
            details.font(.caption).foregroundStyle(Theme.ash).padding(.bottom, 8)
          }
        }
        .padding(.leading, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay(alignment: .leading) { sender.frame(width: 1).accessibilityHidden(true) }
      }
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .padding(.top, showSender ? 9 : 0)
    .accessibilityLabel(expanded ? Text("\(name), \(status), \(details)") : Text("\(name), \(sent), \(summary)"))
    .accessibilityHint(expanded ? Text("Hide times") : Text("Show times"))
  }

  private var kind: Text? {
    switch entry.mediaKind {
    case .photo: Text("Photo")
    case .video: Text("Video")
    case nil: nil
    }
  }

  private var details: Text {
    if let kind { return Text("\(kind) · \(times)") }
    return times
  }

  private var times: Text {
    let sent = Text(entry.sentAt, style: .time)
    if let replayed = entry.replayedAt {
      let sameDay = Calendar.current.isDate(replayed, inSameDayAs: entry.sentAt)
      let stamp = sameDay ? replayed.formatted(date: .omitted, time: .shortened)
        : replayed.formatted(.dateTime.month().day().hour().minute())
      return Text("Sent \(sent) · Replayed \(stamp)")
    }
    guard let opened = entry.openedAt else { return Text("Sent \(sent)") }
    let sameDay = Calendar.current.isDate(opened, inSameDayAs: entry.sentAt)
    let stamp = sameDay ? opened.formatted(date: .omitted, time: .shortened)
      : opened.formatted(.dateTime.month().day().hour().minute())
    return Text("Sent \(sent) · Opened \(stamp)")
  }
}
