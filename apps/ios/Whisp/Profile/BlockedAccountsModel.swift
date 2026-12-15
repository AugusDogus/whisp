import Observation
import WhispCore

/// The accounts you blocked. Unblocking is immediate, with an Undo right
/// after that blocks them again.
@Observable @MainActor
final class BlockedAccountsModel {
  /// The last unblock, which Undo reverses.
  struct Undo: Equatable {
    let user: BlockedUser
  }

  private(set) var users: Loadable<[BlockedUser]> = .loading
  private(set) var undo: Undo?

  @ObservationIgnored private let core: any WhispCoreProtocol

  init(core: any WhispCoreProtocol) {
    self.core = core
  }

  func load() async {
    do {
      users = .loaded(try await core.blockedUsers())
    } catch {
      if users.value == nil { users = .failed(Problem(error)) }
    }
  }

  func unblock(_ user: BlockedUser) async throws(Problem) {
    do { try await core.unblockUser(userId: user.id) } catch { throw Problem(error, during: "unblock user") }
    undo = Undo(user: user)
    await load()
  }

  /// Blocks the last unblocked account again.
  func undoUnblock() async throws(Problem) {
    guard let undo else { return }
    self.undo = nil
    do { try await core.blockUser(userId: undo.user.id) } catch { throw Problem(error, during: "block user") }
    await load()
  }

  /// The Undo offer timed out.
  func forgetUndo() {
    undo = nil
  }
}
