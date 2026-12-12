package whisp.chat.feature.friends

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.FriendRequest
import whisp.chat.core.Relationship
import whisp.chat.core.UserSearchResult
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class AddFriendsViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val bea = UserSearchResult("u7", "Bea", null, Relationship.NONE)
    private val core = FakeCore().apply {
        onFriendRequests = { emptyList() }
        onSearchUsers = { listOf(bea) }
        onFriends = { emptyList() }
    }

    @Test
    fun `searches once typing pauses, with the trimmed query`() = runTest(main.dispatcher) {
        val vm = AddFriendsViewModel(core)
        vm.setQuery("b")
        advanceTimeBy(100)
        vm.setQuery(" bea ")
        advanceUntilIdle()

        assertEquals(listOf("searchUsers:bea"), core.calls.filter { it.startsWith("search") })
        assertEquals(UserSearch.Results("bea", listOf(bea)), vm.state.value.search)
    }

    @Test
    fun `pull to refresh reloads requests and shows the spinner until they land`() = runTest(main.dispatcher) {
        var loads = 0
        core.onFriendRequests = { loads++; listOf(FriendRequest("r1", "u9", "Zoe")) }
        val vm = AddFriendsViewModel(core)
        advanceUntilIdle()
        vm.refresh()
        assertTrue(vm.state.value.refreshing)
        advanceUntilIdle()
        assertEquals(2, loads)
        assertFalse(vm.state.value.refreshing)
    }

    @Test
    fun `clearing the query clears results without searching`() = runTest(main.dispatcher) {
        val vm = AddFriendsViewModel(core)
        vm.setQuery("   ")
        advanceUntilIdle()

        assertEquals(UserSearch.Idle, vm.state.value.search)
        assertTrue(core.calls.none { it.startsWith("search") })
    }

    @Test
    fun `sending a request marks the result as requested`() = runTest(main.dispatcher) {
        core.onSendFriendRequest = {}
        val vm = AddFriendsViewModel(core)
        vm.setQuery("bea")
        advanceUntilIdle()

        vm.sendRequest(bea)
        advanceUntilIdle()

        val results = vm.state.value.search as UserSearch.Results
        assertEquals(Relationship.REQUEST_PENDING, results.users.single().relationship)
        assertEquals(AddFriendsMessage.RequestSent("Bea"), vm.messages.first())
    }

    @Test
    fun `accepting a request confirms and refreshes friends`() = runTest(main.dispatcher) {
        core.onAcceptFriendRequest = {}
        val vm = AddFriendsViewModel(core)
        advanceUntilIdle()
        core.publishRequests(listOf(FriendRequest("r1", "u9", "Zoe")))
        advanceUntilIdle()

        vm.accept(vm.state.value.requests.single())
        advanceUntilIdle()

        assertTrue("acceptFriendRequest:r1" in core.calls)
        assertEquals(AddFriendsMessage.Accepted("Zoe"), vm.messages.first())
        assertTrue(vm.state.value.busyIds.isEmpty())
    }

    @Test
    fun `a friend link fills the field and searches without waiting for typing to pause`() = runTest(main.dispatcher) {
        val vm = AddFriendsViewModel(core, ownUsername = "maya", linkedUsername = "bea")
        runCurrent()

        assertEquals("bea", vm.state.value.query)
        assertEquals(UserSearch.Results("bea", listOf(bea)), vm.state.value.search)
        assertEquals(listOf("searchUsers:bea"), core.calls.filter { it.startsWith("search") })
    }

    @Test
    fun `your own username says it's you without searching`() = runTest(main.dispatcher) {
        val vm = AddFriendsViewModel(core, ownUsername = "maya")
        vm.searchNow("Maya")
        runCurrent()
        assertEquals(UserSearch.Yourself("Maya"), vm.state.value.search)

        vm.setQuery("@maya ")
        advanceUntilIdle()
        assertEquals(UserSearch.Yourself("@maya"), vm.state.value.search)
        assertTrue(core.calls.none { it.startsWith("search") })
    }
}
