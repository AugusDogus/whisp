import SwiftUI
import WhispCore

struct FriendActionsSheet: View {
  let row: FriendRows.Row
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router
  @Environment(\.isStill) private var isStill
  @Environment(\.dynamicTypeSize) private var typeSize
  @State private var height: CGFloat = 260
  @State private var problem: Problem?

  private var friend: Friend { row.friend }

  var body: some View {
    ScrollView {
      VStack(spacing: 14) {
        if row.isFriend {
          Button { router.friendsSheet = .profile(Person(friend)) } label: {
            header
          }
          .buttonStyle(.plain)
        } else {
          header
        }
        if friend.unreadCount > 0 || model.inbox.contains(where: { $0.senderId == friend.id && $0.groupId == nil }) {
          Button {
            router.friendsSheet = nil
            model.openWhisps(from: friend.id, source: "row-\(friend.id)")
          } label: {
            Label("View whisps", systemImage: "eye").frame(maxWidth: .infinity)
          }
          .buttonStyle(.glass)
        }
        if row.isFriend {
          let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout()) : AnyLayout(HStackLayout())
          layout {
            Button {
              router.friendsSheet = nil
              router.history.open(friend, animated: !isStill)
            } label: {
              Label("History", systemImage: "clock.arrow.circlepath").frame(maxWidth: .infinity)
            }
            .buttonStyle(.glass)
            Button { router.compose(to: .friends([friend.id])) } label: {
              Label("Send whisp", systemImage: "camera.fill").frame(maxWidth: .infinity)
            }
            .buttonStyle(.glassProminent)
            .tint(Theme.primary)
            .foregroundStyle(Theme.onPrimary)
          }
        }
        if FriendStatus(friend).isPaused {
          Button("Retry sending", systemImage: "arrow.clockwise") {
            Task {
              do {
                try await model.retryPausedSends(to: friend.id)
                router.friendsSheet = nil
              } catch { problem = Problem(error, during: "retry sending") }
            }
          }
        }
        FriendshipManagement(person: Person(friend), isFriend: row.isFriend)
      }
      .controlSize(.large)
      .padding(.horizontal, 20)
      .padding(.top, 32)
      .padding(.bottom, 12)
      .onGeometryChange(for: CGFloat.self, of: \.size.height) { height = $0 }
    }
    .scrollBounceBehavior(.basedOnSize)
    .presentationDetents([.height(height)])
    .presentationDragIndicator(.visible)
    .problemAlert($problem)
  }

  private var header: some View {
    HStack(spacing: 14) {
      Avatar(Person(friend), size: 54)
      VStack(alignment: .leading, spacing: 3) {
        Text(friend.name).font(.title3.weight(.semibold))
        if row.isFriend { Text("View profile").font(.subheadline).foregroundStyle(.secondary) }
      }
      Spacer()
      if row.isFriend { Image(systemName: "chevron.right").foregroundStyle(.secondary) }
    }
    .contentShape(.rect)
  }
}

/// Keep safety actions directly accessible for senders outside the friends list.
struct FriendshipManagement: View {
  let person: Person
  let isFriend: Bool
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @Environment(\.isStill) private var isStill
  @State private var expanded = false
  @State private var reporting: SafetySubject?
  @State private var blocking: SafetySubject?
  @State private var confirmingRemove = false
  @State private var problem: Problem?

  var body: some View {
    VStack(spacing: 0) {
      if isFriend {
        Button {
          withAnimation(isStill ? nil : .snappy) { expanded.toggle() }
        } label: {
          HStack {
            Label("Manage friendship", systemImage: "shield")
            Spacer()
            Image(systemName: "chevron.down").rotationEffect(.degrees(expanded ? 180 : 0))
          }
          .foregroundStyle(.secondary)
          .frame(minHeight: 48)
          .contentShape(.rect)
        }
        .accessibilityValue(expanded ? "Expanded" : "Collapsed")
      }
      if !isFriend || expanded {
        let subject = SafetySubject(id: person.id, name: person.name)
        if isFriend { Divider() }
        action("Report", "flag") { reporting = subject }
        if isFriend {
          action("Remove friend", "person.badge.minus", destructive: true) { confirmingRemove = true }
        }
        action("Block", "hand.raised", destructive: true) { blocking = subject }
      }
    }
    .buttonStyle(.plain)
    .confirmationDialog("Remove \(person.name)?", isPresented: $confirmingRemove, titleVisibility: .visible) {
      Button("Remove Friend", role: .destructive) {
        Task {
          do {
            try await model.removeFriend(person.id)
            dismiss()
          } catch { problem = Problem(error) }
        }
      }
    } message: {
      Text("You'll stop seeing each other's whisps and your streak ends. You can add them again later.")
    }
    .safetyActions(reporting: $reporting, blocking: $blocking) { _ in dismiss() }
    .problemAlert($problem)
  }

  private func action(_ title: String, _ icon: String, destructive: Bool = false, perform: @escaping () -> Void) -> some View {
    Button(role: destructive ? .destructive : nil, action: perform) {
      Label(title, systemImage: icon)
        .foregroundStyle(destructive ? Color.red : Color.primary)
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        .contentShape(.rect)
    }
  }
}
