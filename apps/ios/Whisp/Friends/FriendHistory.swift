import SwiftUI
import WhispCore

extension FriendHistoryPage {
  /// Only a complete history can answer a direction filter locally.
  func filtered(by filter: HistoryFilter) -> Self {
    precondition(nextCursor == nil)
    guard filter != .all else { return self }
    return Self(
      sent: sent, received: received, entries: entries.filter { $0.sentByMe == (filter == .sent) },
      nextCursor: nil)
  }
}

/// The page owns its receipts. Closing it drops all three filters' pages.
struct FriendHistory: View {
  let friend: Friend
  @Environment(AppModel.self) private var model
  let dismiss: () -> Void
  @State private var pages: [HistoryFilter: FriendHistoryPage] = [:]
  @State private var filter: HistoryFilter
  @State private var showFilters: Bool
  @State private var expandedID: String?
  @State private var problem: Problem?
  @State private var request = 0
  @State private var loading = true

  init(friend: Friend, filter: HistoryFilter = .all, dismiss: @escaping () -> Void) {
    self.dismiss = dismiss
    self.friend = friend
    _filter = State(initialValue: filter)
    _showFilters = State(initialValue: filter != .all)
  }

  private var page: FriendHistoryPage? { pages[filter] }

  var body: some View {
    VStack(spacing: 0) {
      summary
      if showFilters {
        Picker("History", selection: Binding(get: { filter }, set: { select($0) })) {
          Text("All").tag(HistoryFilter.all)
          Text("Sent").tag(HistoryFilter.sent)
          Text("Received").tag(HistoryFilter.received)
        }
        .pickerStyle(.segmented).controlSize(.large)
        .padding(.bottom, 4)
      }
      ScrollView {
        LazyVStack(spacing: 0) {
          olderReceipts.padding(.top, 12)
          if let entries = page?.entries {
            if entries.isEmpty {
              ContentUnavailableView(emptyTitle, systemImage: "clock")
            } else {
              // Keep the server's newest-first indices stable when older pages arrive above.
              ForEach(entries.indices.reversed(), id: \.self) { i in
                let entry = entries[i]
                let older = i + 1 < entries.count ? entries[i + 1] : nil
                let startsDay = older.map { !Calendar.current.isDate(entry.sentAt, inSameDayAs: $0.sentAt) } ?? true
                VStack(spacing: 0) {
                  if startsDay { day(entry.sentAt) }
                  HistoryReceipt(
                    entry: entry, friendName: friend.name, showSender: startsDay || older?.sentByMe != entry.sentByMe,
                    expanded: expandedID == entry.id
                  ) {
                    expandedID = expandedID == entry.id ? nil : entry.id
                  }
                }
              }
            }
          }
        }
        .padding(.bottom, 24)
      }
      .defaultScrollAnchor(page?.entries.isEmpty == false ? .bottom : .top)
      .id(filter)
    }
    .padding(.horizontal, 18)
    .frame(maxWidth: 580)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .background(Color(.systemBackground).ignoresSafeArea())
    .task(id: request) { await load() }
  }

  private var emptyTitle: LocalizedStringKey {
    switch filter {
    case .all: "No whisps in the last 90 days"
    case .sent: "No whisps sent in the last 90 days"
    case .received: "No whisps received in the last 90 days"
    }
  }

  @ViewBuilder private var olderReceipts: some View {
    if loading {
      ProgressView()
    } else if let problem {
      VStack {
        Text(problem.message).multilineTextAlignment(.center)
        Button("Try again", action: fetchMore)
      }
    } else if page?.nextCursor != nil {
      Button("Show older whisps", action: fetchMore)
    } else if page?.entries.isEmpty == false {
      Text("Last 90 days").font(.footnote).foregroundStyle(Theme.ash)
    }
  }

  private func select(_ selection: HistoryFilter) {
    guard selection != filter else { return }
    expandedID = nil
    filter = selection
    problem = nil
    loading = page == nil
    request += 1
  }

  private func fetchMore() {
    loading = true
    problem = nil
    request += 1
  }

  private func load() async {
    guard loading else { return }
    let selection = filter
    let previous = page
    do {
      let next = try await model.core.friendHistory(friendId: friend.id, filter: selection, cursor: previous?.nextCursor)
      try Task.checkCancellation()
      guard selection == filter else { return }
      pages[selection] = FriendHistoryPage(
        sent: next.sent, received: next.received, entries: (previous?.entries ?? []) + next.entries,
        nextCursor: next.nextCursor)
      if selection == .all, previous == nil, next.nextCursor == nil {
        pages[.sent] = next.filtered(by: .sent)
        pages[.received] = next.filtered(by: .received)
      }
    } catch {
      guard !Task.isCancelled, selection == filter else { return }
      problem = Problem(error, during: "friendHistory")
    }
    loading = false
  }

  private var summary: some View {
    let totals = page ?? pages[.all] ?? pages[.sent] ?? pages[.received]
    return HStack(spacing: 13) {
      Avatar(Person(friend), size: 46)
        .overlay { if friend.unreadCount > 0 { Circle().stroke(Theme.signal, lineWidth: 2).padding(-3) } }
      VStack(alignment: .leading, spacing: 3) {
        Text(friend.name).font(.title3.bold()).lineLimit(2).accessibilityAddTraits(.isHeader)
        if let totals {
          Text("\(totals.sent.formatted()) sent · \(totals.received.formatted()) received")
            .font(.subheadline).foregroundStyle(Theme.ash).monospacedDigit()
        }
      }
      Spacer(minLength: 0)
      Button {
        showFilters.toggle()
        if !showFilters { select(.all) }
      } label: {
        Image(systemName: "line.3.horizontal.decrease")
          .frame(width: 44, height: 44).contentShape(Rectangle())
      }
      .buttonStyle(.plain)
      .accessibilityLabel(showFilters ? Text("Hide history filters") : Text("Show history filters"))
      Button("Back to Friends", systemImage: "chevron.forward", action: dismiss)
        .labelStyle(.iconOnly).controlSize(.large).buttonStyle(.glass).buttonBorderShape(.circle)
        .foregroundStyle(.primary).frame(minWidth: 44, minHeight: 44)
    }
    .padding(.leading, 4).padding(.top, 12).padding(.bottom, 20)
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

/// Direction is the silhouette. Opening a whisp removes only the fill.
private struct ReceiptGlyph: View {
  let entry: FriendHistoryEntry

  private static let sent = Path { path in
    path.move(to: CGPoint(x: 4.1, y: 4.9))
    path.addQuadCurve(to: CGPoint(x: 6, y: 3.2), control: CGPoint(x: 3.1, y: 2.1))
    path.addLine(to: CGPoint(x: 24, y: 12.65))
    path.addQuadCurve(to: CGPoint(x: 24, y: 15.35), control: CGPoint(x: 26.5, y: 14))
    path.addLine(to: CGPoint(x: 6, y: 24.8))
    path.addQuadCurve(to: CGPoint(x: 4.1, y: 23.1), control: CGPoint(x: 3.1, y: 25.9))
    path.addLine(to: CGPoint(x: 8.2, y: 15.2))
    path.addQuadCurve(to: CGPoint(x: 8.2, y: 12.8), control: CGPoint(x: 8.8, y: 14))
    path.closeSubpath()
  }

  private static let received = Path { path in
    path.move(to: CGPoint(x: 14, y: 2.1))
    path.addQuadCurve(to: CGPoint(x: 17.75, y: 3.9), control: CGPoint(x: 15.95, y: 2.1))
    path.addLine(to: CGPoint(x: 24.1, y: 10.25))
    path.addQuadCurve(to: CGPoint(x: 24.1, y: 17.75), control: CGPoint(x: 27.85, y: 14))
    path.addLine(to: CGPoint(x: 17.75, y: 24.1))
    path.addQuadCurve(to: CGPoint(x: 10.25, y: 24.1), control: CGPoint(x: 14, y: 27.85))
    path.addLine(to: CGPoint(x: 3.9, y: 17.75))
    path.addQuadCurve(to: CGPoint(x: 3.9, y: 10.25), control: CGPoint(x: 0.15, y: 14))
    path.addLine(to: CGPoint(x: 10.25, y: 3.9))
    path.addQuadCurve(to: CGPoint(x: 14, y: 2.1), control: CGPoint(x: 12.05, y: 2.1))
    path.closeSubpath()
  }

  var body: some View {
    let path = entry.sentByMe ? Self.sent : Self.received
    let ink = GraphicsContext.Shading.color(Theme.signal)
    Canvas { context, size in
      context.scaleBy(x: size.width / 28, y: size.height / 28)
      if entry.openedAt == nil { context.fill(path, with: ink) }
      context.stroke(path, with: ink, style: StrokeStyle(lineWidth: 2.85, lineJoin: .round))
    }
    .frame(width: 18, height: 18)
    .accessibilityHidden(true)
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
    let sent = Text(entry.sentAt, style: .time)
    let status = unopened ? Text("Unopened") : Text("Opened")
    Button(action: toggle) {
      VStack(alignment: .leading, spacing: 2) {
        if showSender {
          HStack {
            name.foregroundStyle(sender).lineLimit(1)
            Spacer(minLength: 0)
            sent.foregroundStyle(Theme.ash).monospacedDigit().layoutPriority(1)
          }
          .font(.caption2.weight(.medium))
        }
        VStack(alignment: .leading, spacing: 0) {
          HStack(spacing: 6) {
            ReceiptGlyph(entry: entry)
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
    .accessibilityLabel(expanded ? Text("\(name), \(status), \(details)") : Text("\(name), \(sent), \(status)"))
    .accessibilityHint(expanded ? Text("Hide times") : Text("Show times"))
  }

  private var details: Text {
    let sent = Text(entry.sentAt, style: .time)
    guard let opened = entry.openedAt else { return Text("Sent \(sent)") }
    let sameDay = Calendar.current.isDate(opened, inSameDayAs: entry.sentAt)
    let stamp = sameDay ? opened.formatted(date: .omitted, time: .shortened)
      : opened.formatted(.dateTime.month().day().hour().minute())
    return Text("Sent \(sent) · Opened \(stamp)")
  }
}
