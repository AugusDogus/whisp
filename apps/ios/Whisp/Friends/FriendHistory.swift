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
  @State private var problem: Problem?
  @State private var request = 0
  @State private var loading = true

  init(friend: Friend, filter: HistoryFilter = .all, dismiss: @escaping () -> Void) {
    self.dismiss = dismiss
    self.friend = friend
    _filter = State(initialValue: filter)
  }

  private var page: FriendHistoryPage? { pages[filter] }

  var body: some View {
    VStack(spacing: 0) {
      summary
      Picker("History", selection: Binding(get: { filter }, set: { select($0) })) {
        Text("All").tag(HistoryFilter.all)
        Text("Sent").tag(HistoryFilter.sent)
        Text("Received").tag(HistoryFilter.received)
      }
      .pickerStyle(.segmented).controlSize(.large)
      .padding(.bottom, 4)
      ScrollView {
        LazyVStack(spacing: 0) {
          if let entries = page?.entries {
            if entries.isEmpty {
              ContentUnavailableView(emptyTitle, systemImage: "clock")
            } else {
              ForEach(entries.indices, id: \.self) { i in
                let entry = entries[i]
                let first = i == 0 || !Calendar.current.isDate(entry.sentAt, inSameDayAs: entries[i - 1].sentAt)
                let last = i == entries.count - 1 || !Calendar.current.isDate(entry.sentAt, inSameDayAs: entries[i + 1].sentAt)
                if first { day(entry.sentAt) }
                HistoryReceipt(entry: entry, first: first, last: last)
              }
            }
          }
          footer.padding(.vertical, 16)
        }
      }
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

  @ViewBuilder private var footer: some View {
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
      Button("Back to Friends", systemImage: "chevron.forward", action: dismiss)
        .labelStyle(.iconOnly).controlSize(.large).buttonStyle(.glass).buttonBorderShape(.circle)
        .foregroundStyle(.primary).frame(minWidth: 44, minHeight: 44)
    }
    .padding(.leading, 4).padding(.top, 12).padding(.bottom, 20)
  }

  private func day(_ date: Date) -> some View {
    let calendar = Calendar.current
    let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: date), to: calendar.startOfDay(for: AppClock.now)).day
    return HStack(alignment: .firstTextBaseline) {
      Group {
        switch days {
        case 0: Text("Today")
        case 1: Text("Yesterday")
        default: Text(date, format: .dateTime.weekday(.wide))
        }
      }.font(.headline)
      Spacer()
      Text(date, format: .dateTime.month().day()).font(.footnote).foregroundStyle(Theme.ash)
    }
    .accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
    .padding(.horizontal, 3).padding(.top, 20).padding(.bottom, 10)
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
    .frame(width: 26, height: 26)
    .accessibilityHidden(true)
  }
}

private struct HistoryReceipt: View {
  let entry: FriendHistoryEntry
  let first: Bool
  let last: Bool

  private var unseen: Bool { !entry.sentByMe && entry.openedAt == nil }

  private var unopened: Bool { entry.openedAt == nil }

  var body: some View {
    HStack(spacing: 12) {
      ReceiptGlyph(entry: entry).frame(width: 36, height: 36)
      VStack(alignment: .leading, spacing: 3) {
        Text(entry.sentByMe ? "Sent" : "Received").font(.subheadline.weight(.semibold))
        status
          .font(.footnote.weight(unopened ? .semibold : .regular))
          .foregroundStyle(unseen ? Theme.signalInk : unopened ? Theme.primary : Theme.ash)
      }
      Spacer(minLength: 0)
      Text(entry.sentAt, style: .time).font(.footnote).foregroundStyle(Theme.ash).monospacedDigit()
    }
    .accessibilityElement(children: .combine)
    .padding(.horizontal, 14).padding(.vertical, 10)
    .frame(minHeight: 62)
    .overlay(alignment: .bottom) {
      if !last { Divider().padding(.leading, 62).padding(.trailing, 14) }
    }
    .background(Color(.secondarySystemBackground), in: UnevenRoundedRectangle(
      topLeadingRadius: first ? 22 : 0, bottomLeadingRadius: last ? 22 : 0,
      bottomTrailingRadius: last ? 22 : 0, topTrailingRadius: first ? 22 : 0))
  }

  private var status: Text {
    guard let opened = entry.openedAt else { return Text("Unopened") }
    let sameDay = Calendar.current.isDate(opened, inSameDayAs: entry.sentAt)
    let stamp = sameDay ? opened.formatted(date: .omitted, time: .shortened)
      : opened.formatted(.dateTime.month().day().hour().minute())
    return Text("Opened \(stamp)")
  }
}
