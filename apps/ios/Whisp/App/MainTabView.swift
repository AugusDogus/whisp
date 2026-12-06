import SwiftUI
import WhispCore

/// Signed-in shell: camera and friends tabs on a Liquid Glass tab bar, plus
/// the one-time viewer and profile sheet.
struct MainTabView: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router

  var body: some View {
    @Bindable var router = router
    TabView(selection: $router.tab) {
      Tab("Camera", systemImage: "camera.fill", value: AppTab.camera) {
        CameraScreen()
      }
      Tab("Friends", systemImage: "person.2.fill", value: AppTab.friends) {
        FriendsScreen()
      }
      .badge(model.unreadCount)
    }
    .tabBarMinimizeBehavior(.onScrollDown)
    .modifier(OutboxAccessory())
    .fullScreenCover(item: $router.viewer, onDismiss: { Task { await model.refreshInbox() } }) { request in
      ViewerScreen(model: ViewerModel(request: request, core: model.core))
    }
    .sheet(isPresented: $router.showingProfile) {
      ProfileSheet()
    }
  }
}

/// While whisps are sending, shows their progress above the tab bar.
private struct OutboxAccessory: ViewModifier {
  @Environment(AppModel.self) private var model

  func body(content: Content) -> some View {
    if #available(iOS 26.1, *) {
      content.tabViewBottomAccessory(isEnabled: model.activeSends > 0) {
        OutboxAccessoryView()
      }
    } else {
      content
    }
  }
}

private struct OutboxAccessoryView: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router

  var body: some View {
    Button {
      router.showingProfile = true
    } label: {
      HStack(spacing: 10) {
        ProgressView().controlSize(.small)
        Text(model.activeSends == 1 ? "Sending 1 whisp" : "Sending \(model.activeSends) whisps")
          .font(.subheadline.weight(.semibold))
          .lineLimit(1)
        Spacer(minLength: 0)
      }
      .padding(.horizontal, 16)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
  }
}

extension AppModel {
  var activeSends: Int {
    outbox.count { if case .sending = $0.status { true } else { false } }
  }
}
