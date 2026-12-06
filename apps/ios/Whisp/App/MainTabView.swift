import SwiftUI
import WhispCore

/// Signed-in shell: friends, camera, and profile on a Liquid Glass tab bar,
/// plus the view-once viewer over everything.
struct MainTabView: View {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router

  var body: some View {
    @Bindable var router = router
    @Bindable var model = model
    TabView(selection: $router.tab) {
      Tab("Friends", systemImage: "person.2.fill", value: AppTab.friends) {
        FriendsScreen()
      }
      .badge(model.unreadCount)
      Tab("Camera", systemImage: "camera.fill", value: AppTab.camera) {
        CameraScreen()
      }
      Tab("Profile", systemImage: "person.crop.circle.fill", value: AppTab.profile) {
        ProfileScreen()
      }
    }
    .tabBarMinimizeBehavior(.onScrollDown)
    .modifier(OutboxAccessory())
    .overlay(alignment: .top) { ToastView(toast: $model.sendNotice).padding(.horizontal, 16) }
    .fullScreenCover(item: $router.viewer, onDismiss: { Task { await model.refresh() } }) { request in
      ViewerScreen(model: ViewerModel(request: request, core: model.core))
    }
    .sensoryFeedback(.selection, trigger: router.tab)
  }
}

/// While whisps are sending, shows their progress above the tab bar.
private struct OutboxAccessory: ViewModifier {
  @Environment(AppModel.self) private var model
  @Environment(Router.self) private var router

  func body(content: Content) -> some View {
    if #available(iOS 26.1, *) {
      content.tabViewBottomAccessory(isEnabled: model.activeSends > 0 && router.tab != .camera) {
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
      router.tab = .profile
      router.profilePath = [.outbox]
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
