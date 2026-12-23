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
  @State private var compact = false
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
      ScrollView {
        LazyVStack(spacing: 0) {
          olderReceipts.padding(.top, 12)
          if let entries = page?.entries {
            if entries.isEmpty {
              ContentUnavailableView(emptyTitle, systemImage: "clock")
            } else {
              let runs = HistoryRun.group(entries)
              ForEach(runs.enumerated().reversed(), id: \.element.id) { index, run in
                let first = index == runs.count - 1 || runs[index + 1].day != run.day
                let last = index == 0 || runs[index - 1].day != run.day
                VStack(spacing: 0) {
                  if first { day(run.day) }
                  HistoryReceipt(
                    run: run, friendName: friend.name, first: first, last: last,
                    expanded: expandedID == run.id
                  ) {
                    withAnimation(isStill ? nil : .snappy(duration: 0.2)) {
                      expandedID = expandedID == run.id ? nil : run.id
                    }
                  }
                }
              }
            }
          }
        }
        .padding(.bottom, 4)
      }
      .defaultScrollAnchor(page?.entries.isEmpty == false ? .bottom : .top)
      .onScrollGeometryChange(for: Bool.self) { geometry in
        geometry.contentSize.height > geometry.containerSize.height &&
          geometry.contentOffset.y + geometry.contentInsets.top < 240
      } action: { _, nearTop in
        if nearTop, page?.nextCursor != nil, history.problem == nil { history.fetchMore() }
      }
      .onScrollGeometryChange(for: Bool.self) { geometry in
        geometry.contentSize.height - geometry.visibleRect.maxY > 56
      } action: { _, scrolled in
        compact = scrolled
      }
      .id(filter)
      .safeAreaBar(edge: .top, spacing: 0) {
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
        .padding(.vertical, 8)
      }
      .safeAreaInset(edge: .bottom, spacing: 0) {
        let surface = Color(.systemBackground)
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
        .padding(.top, 35).padding(.bottom, 8)
        .frame(maxWidth: .infinity)
        .background {
          LinearGradient(colors: [surface.opacity(0), surface.opacity(0.68), surface],
            startPoint: .top, endPoint: .bottom)
            .allowsHitTesting(false)
        }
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
    let totals = history.totals
    return VStack(alignment: .leading, spacing: 8) {
      HStack(spacing: 12) {
        Button {
          model.router.history.reset()
          model.router.friendsSheet = .profile(Person(friend))
        } label: {
          HStack(spacing: 10) {
            Avatar(Person(friend), size: compact ? 30 : 40)
              .overlay { if friend.unreadCount > 0 { Circle().stroke(Theme.signal, lineWidth: 2).padding(-3) } }
            Text(friend.name).font(compact ? .headline : .title3.bold()).lineLimit(1)
          }
          .padding(.leading, 8).padding(.trailing, 16)
          .frame(minHeight: compact ? 46 : 58)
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
      if !compact, let totals {
        Text("\(totals.sent.formatted()) sent · \(totals.received.formatted()) received")
          .font(.subheadline).foregroundStyle(Theme.ash).monospacedDigit()
          .padding(.leading, 6)
      }
    }
    .animation(isStill ? nil : .snappy(duration: 0.22), value: compact)
  }

  private func day(_ date: Date) -> some View {
    let calendar = Calendar.current
    let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: date), to: calendar.startOfDay(for: AppClock.now)).day
    let label: Text = switch days {
    case 0: Text("Today")
    case 1: Text("Yesterday")
    default: Text(date, format: .dateTime.weekday(.abbreviated))
    }
    let stamp = Text(date, format: .dateTime.month().day())
    return Text("\(label), \(stamp)").font(.subheadline.weight(.medium)).foregroundStyle(Theme.ash)
      .frame(maxWidth: .infinity, alignment: .leading)
      .accessibilityAddTraits(.isHeader)
      .padding(.leading, 6).padding(.top, 18).padding(.bottom, 8)
  }
}

private struct HistoryReceipt: View {
  let run: HistoryRun
  let friendName: String
  let first: Bool
  let last: Bool
  let expanded: Bool
  let toggle: () -> Void

  private var entry: FriendHistoryEntry { run.newest }
  private var many: Bool { run.entries.count > 1 }
  private var unopened: Bool { entry.openedAt == nil }
  private var status: Text {
    if many { return Text("\(run.entries.count) opened") }
    return unopened ? Text("Unopened") : Text("Opened")
  }

  private var time: String {
    let end = entry.sentAt.formatted(date: .omitted, time: .shortened)
    guard many, let oldest = run.entries.last else { return end }
    let start = oldest.sentAt.formatted(date: .omitted, time: .shortened)
    return start == end ? end : "\(start)–\(end)"
  }

  var body: some View {
    let name = entry.sentByMe ? Text("You") : Text(friendName)
    let uniform = run.entries.allSatisfy { $0.mediaKind == entry.mediaKind }
    let glyph: ReceiptGlyph = uniform ? ReceiptGlyph(entry)
      : entry.sentByMe ? .sent(opened: true, video: false) : .received(unread: false, video: false)
    let summary = uniform ? kind(entry).map { Text("\($0), \(status)") } ?? status : status
    VStack(alignment: .leading, spacing: 0) {
      Button(action: toggle) {
        HStack(spacing: 10) {
          glyph.frame(width: 20, height: 20)
          ViewThatFits(in: .horizontal) {
            HStack(spacing: 6) {
              name.font(.body.weight(.medium))
              Text("·").foregroundStyle(Theme.ash)
              statusLabel
              Spacer(minLength: 4)
              stamp
            }.fixedSize(horizontal: false, vertical: true)
            VStack(alignment: .leading, spacing: 3) {
              name.font(.body.weight(.medium)).lineLimit(2)
              statusLabel
              stamp
            }
          }
        }
        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
        .padding(.horizontal, 14).padding(.vertical, 1)
        .contentShape(Rectangle())
      }
      .buttonStyle(.plain)
      .accessibilityLabel(Text("\(name), \(time), \(summary)"))
      .accessibilityHint(expanded ? Text("Hide times") : Text("Show times"))
      if expanded {
        ForEach(run.entries.reversed(), id: \.id) { item in
          details(item).font(.footnote).foregroundStyle(Theme.ash)
            .padding(.leading, 44).padding(.trailing, 12).padding(.bottom, 12)
        }
      }
    }
    .background(Color(uiColor: expanded ? .tertiarySystemFill : .secondarySystemBackground),
      in: UnevenRoundedRectangle(
        topLeadingRadius: first ? 22 : 5, bottomLeadingRadius: last ? 22 : 5,
        bottomTrailingRadius: last ? 22 : 5, topTrailingRadius: first ? 22 : 5))
    .padding(.top, first ? 0 : 2)
  }

  private var statusLabel: some View {
    status.font(.subheadline.weight(unopened ? .semibold : .regular))
      .foregroundStyle(unopened ? Theme.signalInk : Theme.ash)
  }

  private var stamp: some View {
    HStack(spacing: 4) {
      Text(time).monospacedDigit()
      if many {
        Image(systemName: expanded ? "chevron.up" : "chevron.down").font(.caption2.weight(.semibold))
      }
    }
    .font(.footnote).foregroundStyle(Theme.ash)
  }

  private func kind(_ entry: FriendHistoryEntry) -> Text? {
    switch entry.mediaKind {
    case .photo: Text("Photo")
    case .video: Text("Video")
    case nil: nil
    }
  }

  private func details(_ entry: FriendHistoryEntry) -> Text {
    let sent = Text(entry.sentAt, style: .time)
    var times = Text("Sent \(sent)")
    if let opened = entry.openedAt {
      let sameDay = Calendar.current.isDate(opened, inSameDayAs: entry.sentAt)
      let stamp = sameDay ? opened.formatted(date: .omitted, time: .shortened)
        : opened.formatted(.dateTime.month().day().hour().minute())
      times = Text("Sent \(sent) · Opened \(stamp)")
    }
    if let kind = kind(entry) { return Text("\(kind) · \(times)") }
    return times
  }
}
