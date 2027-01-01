package whisp.chat.feature.camera

import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNull
import whisp.chat.core.CoreException
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import java.time.Instant
import whisp.chat.core.GroupSendRequest
import whisp.chat.core.GroupSummary
import whisp.chat.core.SafetyStatus
import whisp.chat.feature.send.SendRefusal
import whisp.chat.feature.send.SendTarget
import java.io.File
import whisp.chat.core.MediaKind
import whisp.chat.core.SendRequest
import whisp.chat.data.UiError
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.SendStart
import whisp.chat.feature.send.SendStatus
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class CameraViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val core = FakeCore().apply {
        onSafetyStatus = { SafetyStatus.Allowed }
        onGroups = { emptyList() }
    }
    private val scheduled = mutableListOf<Pair<String, SendStart>>()
    private val captureDir by lazy { folder.newFolder("captures") }
    private val captures by lazy { CaptureStore(captureDir) }
    private val target = MutableStateFlow<SendTarget?>(null)

    /** The username each photo's whisp code reads as, by file. */
    private val codes = mutableMapOf<File, String>()

    private fun viewModel(
        autoSave: () -> Boolean = { false },
        gallery: MediaGallery = MediaGallery { _, _ -> error("Unexpected gallery save") },
    ) = CameraViewModel(
        autoSave = autoSave,
        gallery = gallery,
        core = core,
        captures = captures,
        sends = { id, start -> scheduled += id to start },
        target = target,
        clearTarget = { target.value = null },
        captionBurner = { _, _, _, output, _ -> output.writeText("framed") },
        friendCodes = { photo -> codes[photo] },
    )

    private fun CameraViewModel.review() = stage.value as CaptureStage.Review

    private fun CameraViewModel.capturePhoto(): File =
        newCaptureFile(MediaKind.PHOTO).apply { writeText("jpeg") }.also {
            onCaptured(it, MediaKind.PHOTO)
            setCaptionViewport(0.5f)
        }

    @Test
    fun `capturing loads friends, sorted by streak`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 1u), Friend("r", "Riley", null, 9u)) }
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()

        val friends = vm.review().picker.friends as FriendsState.Loaded
        assertEquals(listOf("r", "a"), friends.friends.map { it.id })
    }

    @Test
    fun `the picker shows the known friends and groups while fresh ones load`() = runTest(main.dispatcher) {
        val fetched = CompletableDeferred<List<Friend>>()
        val climbing = GroupSummary("g", "Climbing", 3u, emptyList(), null, false, 0u)
        core.onFriends = { fetched.await() }
        core.onGroups = { listOf(climbing) }
        target.value = SendTarget.Group("g", "Climbing")
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()
        assertEquals(FriendsState.Loading, vm.review().picker.friends)

        core.publishFriends(listOf(Friend("a", "Avery", null, 1u), Friend("r", "Riley", null, 9u)))
        advanceUntilIdle()
        // Groups are not known yet: showing none would drop the preselected one.
        assertEquals(FriendsState.Loading, vm.review().picker.friends)

        core.publishGroups(listOf(climbing))
        advanceUntilIdle()
        val known = vm.review().picker.friends as FriendsState.Loaded
        assertEquals(listOf("r", "a"), known.friends.map { it.id })
        assertEquals("g", vm.review().picker.selectedGroupId)

        fetched.complete(listOf(Friend("s", "Sam", null, 2u)))
        advanceUntilIdle()
        assertEquals(listOf("s"), (vm.review().picker.friends as FriendsState.Loaded).friends.map { it.id })
    }

    @Test
    fun `a failed refresh keeps the known friends and groups`() = runTest(main.dispatcher) {
        val climbing = GroupSummary("g", "Climbing", 3u, emptyList(), null, false, 0u)
        val fetched = CompletableDeferred<List<Friend>>()
        core.onFriends = { fetched.await() }
        core.onGroups = { throw CoreException.Network("offline") }
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()
        core.publishFriends(listOf(Friend("a", "Avery", null, 1u)))
        core.publishGroups(listOf(climbing))
        advanceUntilIdle()

        fetched.completeExceptionally(CoreException.Network("offline"))
        advanceUntilIdle()

        val kept = vm.review().picker.friends as FriendsState.Loaded
        assertEquals(listOf("a"), kept.friends.map { it.id })
        assertEquals(listOf(climbing), kept.groups)
    }

    @Test
    fun `fresh friends keep the known groups when groups fail to load`() = runTest(main.dispatcher) {
        val climbing = GroupSummary("g", "Climbing", 3u, emptyList(), null, false, 0u)
        val fetched = CompletableDeferred<List<Friend>>()
        core.onFriends = { fetched.await() }
        core.onGroups = { throw CoreException.Network("offline") }
        target.value = SendTarget.Group("g", "Climbing")
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()
        core.publishFriends(emptyList())
        core.publishGroups(listOf(climbing))
        advanceUntilIdle()

        fetched.complete(listOf(Friend("s", "Sam", null, 2u)))
        advanceUntilIdle()

        val shown = vm.review().picker.friends as FriendsState.Loaded
        assertEquals(listOf("s"), shown.friends.map { it.id })
        assertEquals(listOf(climbing), shown.groups)
        assertEquals("g", vm.review().picker.selectedGroupId)
    }

    @Test
    fun `a photo of someone's whisp code offers to add them, and other captures don't`() = runTest(main.dispatcher) {
        val vm = viewModel()
        val photo = vm.newCaptureFile(MediaKind.PHOTO).apply { writeText("jpeg") }
        codes[photo] = "maya.chen"
        vm.onCaptured(photo, MediaKind.PHOTO)
        advanceUntilIdle()

        assertEquals("maya.chen", vm.review().friendCode)

        vm.discard()
        vm.capturePhoto()
        advanceUntilIdle()

        assertNull(vm.review().friendCode)
    }

    @Test
    fun `sending enqueues a durable job, schedules it and drops the capture`() = runTest(main.dispatcher) {
        var request: SendRequest? = null
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = {
            assertEquals("framed", File(it.sourcePath).readText())
            request = it
            "job-1"
        }
        val vm = viewModel()
        val photo = vm.capturePhoto()
        advanceUntilIdle()

        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        val exported = requireNotNull(request).sourcePath
        assertTrue(exported != photo.absolutePath)
        assertEquals(SendRequest(exported, MediaKind.PHOTO, listOf("a")), request)
        assertFalse(File(exported).exists())
        assertEquals(listOf("job-1" to SendStart.New), scheduled)
        assertFalse(photo.exists())
        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
    }

    @Test
    fun `friends who need to update whisp cannot be picked, even when the camera was opened for them`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u, encryptionReady = false), Friend("r", "Riley", null, 0u)) }
        target.value = SendTarget.Friend("a", "Avery")
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), vm.review().picker.selectedIds)

        vm.toggle("a")
        vm.toggle("r")

        assertEquals(listOf("r"), vm.review().picker.selectedIds)
    }

    @Test
    fun `every caption is burned in, including the one still being typed, and blank ones are not`() = runTest(main.dispatcher) {
        var burned: Captions? = null
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = { "job-1" }
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { id, start -> scheduled += id to start },
            captionBurner = { _, captions, _, output, _ -> burned = captions; output.writeText("burned") },
        )
        vm.capturePhoto()
        advanceUntilIdle()

        vm.addCaption(0.2f)
        vm.setCaptionText(1, "top")
        vm.addCaption(0.5f)
        vm.addCaption(0.8f)
        vm.setCaptionText(3, "bottom")
        vm.setCaptionViewport(0.5f)
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        assertEquals(listOf(Caption(1, "top", 0.2f), Caption(3, "bottom", 0.8f)), burned?.items)
        assertEquals(0.5f, burned?.viewportAspect)
        assertEquals(listOf("job-1" to SendStart.New), scheduled)
    }

    @Test
    fun `saves export at library quality and sends export in the send format`() = runTest(main.dispatcher) {
        val targets = mutableListOf<ExportTarget>()
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = { "job-1" }
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { _, _ -> },
            captionBurner = { _, _, _, output, target -> targets += target; output.writeText("framed") },
            gallery = { _, _ -> },
        )
        vm.capturePhoto()
        advanceUntilIdle()
        vm.setCaptionViewport(0.5f)
        vm.save()
        advanceUntilIdle()
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        assertEquals(listOf(ExportTarget.Library, ExportTarget.Send), targets)
    }

    @Test
    fun animatedPhotoSavesAndQueuesAsVideoAndUndoRestoresPhoto() = runTest(main.dispatcher) {
        val saved = mutableListOf<MediaKind>()
        val queued = mutableListOf<MediaKind>()
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = {
            assertEquals("mp4", File(it.sourcePath).extension)
            queued += it.mediaKind
            "job-1"
        }
        val vm = CameraViewModel(
            core = core, captures = captures, sends = { _, _ -> },
            captionBurner = { _, _, _, output, _ -> output.writeText("rendered") },
            gallery = { _, kind -> saved += kind },
        )
        val original = vm.capturePhoto()
        advanceUntilIdle()
        val media = vm.review().media
        val animation = object : Mark {
            override val durationMs = 600L
            override fun prepare(size: androidx.compose.ui.geometry.Size) = error("No rendering in this test")
        }
        val edited = Markup().edit(listOf(animation))
        vm.setMarkup(media, edited)
        vm.save()
        advanceUntilIdle()
        vm.setMarkup(media, edited.undo())
        vm.save()
        advanceUntilIdle()
        assertEquals("jpeg", original.readText())
        vm.setMarkup(media, edited)
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()
        assertEquals(listOf(MediaKind.VIDEO, MediaKind.PHOTO), saved)
        assertEquals(listOf(MediaKind.VIDEO), queued)
    }

    @Test
    fun markupRemainsEditableAfterSavingAndSendingUsesLatestMarks() = runTest(main.dispatcher) {
        val exports = mutableListOf<List<Mark>>()
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = { "job-1" }
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { _, _ -> },
            captionBurner = { _, _, marks, output, _ ->
                exports += marks
                output.writeText("rendered")
            },
            gallery = { _, _ -> },
        )
        vm.capturePhoto()
        advanceUntilIdle()
        val media = vm.review().media
        val first = Ink(InkBrush(), listOf(Offset(0.1f, 0.3f)))
        val second = Ink(InkBrush(), listOf(Offset(0.6f, 0.7f)))
        vm.setMarkup(media, Markup().edit(listOf(first)))
        vm.save()
        advanceUntilIdle()
        vm.setMarkup(media, vm.review().markup.edit(listOf(first, second)))
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()
        assertEquals(listOf(listOf(first), listOf(first, second)), exports)
        vm.capturePhoto()
        vm.setMarkup(media, Markup().edit(listOf(second)))
        assertTrue(vm.review().markup.marks.isEmpty())
    }

    @Test
    fun `uncaptioned videos use the reviewed crop for saving and sending`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        val exports = mutableListOf<String>()
        core.onEnqueueSend = {
            exports += File(it.sourcePath).readText()
            "video"
        }
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { _, _ -> },
            captionBurner = { _, captions, _, output, _ ->
                assertEquals(0.5f, captions.viewportAspect)
                assertTrue(captions.burned.isEmpty())
                output.writeText("cropped")
            },
            gallery = { file, _ -> exports += file.readText() },
        )
        val original = vm.newCaptureFile(MediaKind.VIDEO).apply { writeText("full") }
        vm.onCaptured(original, MediaKind.VIDEO)
        vm.setCaptionViewport(0.5f)
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        assertEquals("full", original.readText())
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()
        assertEquals(listOf("cropped", "cropped"), exports)
        assertTrue(captureDir.list().isNullOrEmpty())
    }

    @Test
    fun `a failed crop never saves or sends the original and removes the partial copy`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = { error("An unframed photo reached the outbox") }
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { _, _ -> error("Unexpected send") },
            captionBurner = { _, _, _, output, _ ->
                output.writeText("partial")
                throw java.io.IOException("Crop failed")
            },
            gallery = { _, _ -> error("An unframed photo reached the gallery") },
        )
        val photo = vm.capturePhoto()
        advanceUntilIdle()
        vm.save()
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        assertEquals(SendStatus.Idle, vm.review().picker.send)
        assertEquals(listOf("a"), vm.review().picker.selectedIds)
        assertEquals(listOf(photo.name), captureDir.list()?.toList())
        assertEquals("jpeg", photo.readText())
    }

    @Test
    fun `a failed enqueue keeps the photo and the selection`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        val vm = viewModel()
        val photo = vm.capturePhoto()
        advanceUntilIdle()

        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        val picker = vm.review().picker
        assertEquals(SendStatus.Failed(UiError.NotAvailableYet), picker.send)
        assertEquals(listOf("a"), picker.selectedIds)
        assertTrue(photo.exists())
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun `discarding deletes the capture`() = runTest(main.dispatcher) {
        val vm = viewModel()
        val photo = vm.capturePhoto()

        vm.discard()

        assertFalse(photo.exists())
        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
    }

    @Test
    fun `a take that finishes after its screen is gone still reaches review`() = runTest(main.dispatcher) {
        val finalized = CompletableDeferred<Boolean>()
        val vm = viewModel()
        val screen = launch {
            vm.capture(MediaKind.VIDEO) { file -> finalized.await().also { file.writeText("clip") } }
        }
        runCurrent()

        screen.cancel()
        runCurrent()
        finalized.complete(true)
        advanceUntilIdle()

        assertEquals(MediaKind.VIDEO, vm.review().media.kind)
        assertEquals("clip", vm.review().media.file.readText())
    }

    @Test
    fun `a take that fails after its screen is gone says so and leaves no file`() = runTest(main.dispatcher) {
        val finalized = CompletableDeferred<Boolean>()
        val vm = viewModel()
        val messages = mutableListOf<CameraMessage>()
        val collecting = launch { vm.messages.collect { messages += it } }
        val screen = launch {
            vm.capture(MediaKind.VIDEO) { file -> finalized.await().also { file.writeText("broken") } }
        }
        runCurrent()

        screen.cancel()
        runCurrent()
        finalized.complete(false)
        advanceUntilIdle()

        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
        assertEquals(listOf<CameraMessage>(CameraMessage.CaptureFailed), messages)
        assertTrue(captureDir.list().isNullOrEmpty())
        collecting.cancel()
    }

    @Test
    fun `a take that finishes after the camera is closed for good leaves no file`() = runTest(main.dispatcher) {
        val finalized = CompletableDeferred<Boolean>()
        val vm = viewModel()
        launch { vm.capture(MediaKind.VIDEO) { file -> finalized.await().also { file.writeText("clip") } } }
        runCurrent()

        vm.viewModelScope.cancel()
        runCurrent()
        finalized.complete(true)
        advanceUntilIdle()

        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
        assertTrue(captureDir.list().isNullOrEmpty())
    }

    @Test
    fun `a late take never replaces the one in review`() = runTest(main.dispatcher) {
        val finalized = CompletableDeferred<Boolean>()
        val vm = viewModel()
        launch { vm.capture(MediaKind.VIDEO) { file -> finalized.await().also { file.writeText("late") } } }
        runCurrent()
        val photo = vm.capturePhoto()

        finalized.complete(true)
        advanceUntilIdle()

        assertEquals(photo, vm.review().media.file)
        assertEquals(listOf(photo.name), captureDir.list()?.toList())
    }

    @Test
    fun `discarding during a save still saves, then deletes the capture`() = runTest(main.dispatcher) {
        val ready = CompletableDeferred<Unit>()
        val saved = mutableListOf<String>()
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { _, _ -> },
            captionBurner = { media, _, _, output, _ -> ready.await(); media.file.copyTo(output) },
            gallery = { file, _ -> saved += file.readText() },
        )
        val messages = mutableListOf<CameraMessage>()
        val collecting = launch { vm.messages.collect { messages += it } }
        vm.capturePhoto()
        vm.save()
        runCurrent()

        vm.discard()
        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
        ready.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("jpeg"), saved)
        assertEquals(listOf<CameraMessage>(CameraMessage.Saved), messages)
        assertTrue(captureDir.list().isNullOrEmpty())
        collecting.cancel()
    }

    @Test
    fun `a save that fails or is cut off after a discard still deletes the capture`() = runTest(main.dispatcher) {
        for (cutOff in listOf(false, true)) {
            val ready = CompletableDeferred<Unit>()
            val vm = CameraViewModel(
                core = core,
                captures = captures,
                sends = { _, _ -> },
                captionBurner = { _, _, _, _, _ -> ready.await(); throw java.io.IOException("Export failed") },
            )
            val photo = vm.capturePhoto()
            vm.save()
            runCurrent()
            vm.discard()
            assertTrue("the save still needs it", photo.exists())

            if (cutOff) vm.viewModelScope.cancel() else ready.complete(Unit)
            advanceUntilIdle()

            assertTrue(captureDir.list().isNullOrEmpty())
        }
    }

    @Test
    fun `search filters by name without losing the selection`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u), Friend("r", "Riley", null, 0u)) }
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()

        vm.toggle("a")
        vm.setQuery("ril")

        val picker = vm.review().picker
        assertEquals(listOf("r"), picker.visibleFriends.map { it.id })
        assertEquals(listOf("a"), picker.selectedFriends.map { it.id })
    }

    @Test
    fun `sending needs the content policy accepted first`() = runTest(main.dispatcher) {
        var accepted = false
        core.onSafetyStatus = { if (accepted) SafetyStatus.Allowed else SafetyStatus.AcceptanceRequired("2026-09-21.1") }
        core.onAcceptContentPolicy = { accepted = true }
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = { "job-1" }
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()
        vm.toggle("a")

        vm.send()
        advanceUntilIdle()
        assertEquals(SendStatus.TermsRequired(), vm.review().picker.send)
        assertTrue(scheduled.isEmpty())

        vm.acceptTerms()
        advanceUntilIdle()

        assertEquals(listOf("safetyStatus", "acceptContentPolicy", "safetyStatus"), core.calls.filter { it.startsWith("safety") || it.startsWith("accept") })
        assertEquals(listOf("job-1" to SendStart.New), scheduled)
        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
    }

    @Test
    fun `declining the terms sends nothing and keeps the capture`() = runTest(main.dispatcher) {
        core.onSafetyStatus = { SafetyStatus.AcceptanceRequired("v") }
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        val vm = viewModel()
        val photo = vm.capturePhoto()
        advanceUntilIdle()
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        vm.dismissTerms()

        assertEquals(SendStatus.Idle, vm.review().picker.send)
        assertTrue(photo.exists())
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun `a suspended account cannot send`() = runTest(main.dispatcher) {
        core.onSafetyStatus = { SafetyStatus.Suspended }
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()
        vm.toggle("a")

        vm.send()
        advanceUntilIdle()

        assertEquals(SendStatus.Refused(SendRefusal.Suspended), vm.review().picker.send)
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun `picking a group sends to the group alone`() = runTest(main.dispatcher) {
        var request: GroupSendRequest? = null
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onGroups = { listOf(GroupSummary("g1", "climbers", 3u, emptyList(), null, false, 0u)) }
        core.onEnqueueGroupSend = {
            assertEquals("framed", File(it.sourcePath).readText())
            request = it
            "job-g"
        }
        val vm = viewModel()
        val photo = vm.capturePhoto()
        advanceUntilIdle()

        vm.toggle("a")
        vm.toggleGroup("g1")
        assertEquals(emptyList<String>(), vm.review().picker.selectedIds)
        vm.send()
        advanceUntilIdle()

        val exported = requireNotNull(request).sourcePath
        assertTrue(exported != photo.absolutePath)
        assertEquals(GroupSendRequest(exported, MediaKind.PHOTO, "g1"), request)
        assertEquals(listOf("job-g" to SendStart.New), scheduled)
    }

    @Test
    fun `a camera opened for a friend preselects them and forgets them after sending`() = runTest(main.dispatcher) {
        target.value = SendTarget.Friend("a", "Avery")
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u), Friend("b", "Bea", null, 0u)) }
        core.onEnqueueSend = { "job-1" }
        val vm = viewModel()
        vm.capturePhoto()
        advanceUntilIdle()

        assertEquals(listOf("a"), vm.review().picker.selectedIds)
        val messages = mutableListOf<CameraMessage>()
        val collecting = launch { vm.messages.collect { messages += it } }
        vm.send()
        advanceUntilIdle()

        assertNull(target.value)
        // The confirmation names who it went to, not a count.
        assertEquals(listOf(CameraMessage.Queued(listOf("Avery"))), messages)
        collecting.cancel()
    }

    @Test
    fun `auto save follows the current choice and only copies successful sends once`() = runTest(main.dispatcher) {
        val saved = mutableListOf<Pair<String, MediaKind>>()
        var enabled = true
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u), Friend("b", "Bea", null, 0u)) }
        val vm = viewModel({ enabled }) { file, kind -> saved += file.readText() to kind }
        vm.capturePhoto()
        advanceUntilIdle()
        vm.toggle("a")
        vm.toggle("b")
        vm.send()
        advanceUntilIdle()
        assertTrue(saved.isEmpty()) // enqueue failed

        core.onEnqueueSend = { "job" }
        vm.send()
        advanceUntilIdle()
        assertEquals(listOf("framed" to MediaKind.PHOTO), saved)
        enabled = false
        vm.capturePhoto()
        advanceUntilIdle()
        vm.toggle("a")
        vm.send()
        advanceUntilIdle()
        assertEquals(1, saved.size)
        assertTrue(captureDir.list().isNullOrEmpty())
    }

    @Test
    fun `a manual save overlapping send avoids duplicates but later edits get saved`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = { "job" }
        var copies = 0
        val vm = viewModel({ true }) { _, _ -> kotlinx.coroutines.delay(50); copies++ }
        for (edit in listOf(false, true)) {
            vm.capturePhoto()
            advanceUntilIdle()
            vm.toggle("a")
            vm.save()
            if (edit) {
                vm.addCaption(0.5f)
                vm.setCaptionText(1, "later")
                vm.finishCaption()
            }
            vm.send()
            advanceUntilIdle()
            assertEquals(if (edit) 3 else 1, copies)
        }
    }

    @Test
    fun `gallery failure never retries or blocks a group video send`() = runTest(main.dispatcher) {
        core.onFriends = { emptyList() }
        core.onGroups = { listOf(GroupSummary("g", "climbers", 3u, emptyList(), null, false, 0u)) }
        core.onEnqueueGroupSend = { "group" }
        val vm = viewModel({ true }) { _, kind ->
            assertEquals(MediaKind.VIDEO, kind)
            throw java.io.IOException("full")
        }
        val messages = mutableListOf<CameraMessage>()
        val collecting = launch { vm.messages.collect { messages += it } }
        vm.onCaptured(vm.newCaptureFile(MediaKind.VIDEO).apply { writeText("clip") }, MediaKind.VIDEO)
        advanceUntilIdle()
        vm.toggleGroup("g")
        vm.send()
        advanceUntilIdle()
        assertEquals(listOf("group" to SendStart.New), scheduled)
        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
        assertEquals(listOf(CameraMessage.QueuedToGroup("climbers"), CameraMessage.AutoSaveFailed), messages)
        assertTrue(captureDir.list().isNullOrEmpty())
        collecting.cancel()
    }

    @Test
    fun `saving keeps the capture for review and saves captions burned in`() = runTest(main.dispatcher) {
        val saved = mutableListOf<Pair<String, MediaKind>>()
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { _, _ -> },
            captionBurner = { _, captions, _, output, _ -> output.writeText(if (captions.burned.isEmpty()) "framed" else "burned") },
            gallery = { file, kind -> saved += file.readText() to kind },
        )
        val messages = mutableListOf<CameraMessage>()
        val collecting = launch { vm.messages.collect { messages += it } }
        val photo = vm.capturePhoto()
        advanceUntilIdle()

        vm.save()
        assertEquals(GallerySave.Saving, vm.review().gallerySave)
        vm.save()
        advanceUntilIdle()
        assertEquals(GallerySave.Saved, vm.review().gallerySave)
        vm.addCaption(0.5f)
        vm.setCaptionText(1, "hi")
        assertEquals(GallerySave.Ready, vm.review().gallerySave)
        vm.save()
        advanceUntilIdle()

        assertEquals(listOf("framed" to MediaKind.PHOTO, "burned" to MediaKind.PHOTO), saved)
        assertTrue("still reviewing", photo.exists())
        assertEquals(listOf(CameraMessage.Saved, CameraMessage.Saved), messages)
        assertEquals("burned copies are removed", listOf(photo.name), captureDir.list()?.toList())
        collecting.cancel()
    }

    @Test
    fun `a failed save says so and keeps the capture`() = runTest(main.dispatcher) {
        val vm = CameraViewModel(
            core = core,
            captures = captures,
            sends = { _, _ -> },
            captionBurner = { _, _, _, output, _ -> output.writeText("framed") },
            gallery = { _, _ -> throw java.io.IOException("full") },
        )
        val messages = mutableListOf<CameraMessage>()
        val collecting = launch { vm.messages.collect { messages += it } }
        val photo = vm.capturePhoto()
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()

        assertEquals(listOf(CameraMessage.SaveFailed), messages)
        assertEquals(GallerySave.Ready, vm.review().gallerySave)
        assertTrue(photo.exists())
        collecting.cancel()
    }

    @Test
    fun `the hearth pill opens every waiting whisp, direct and group, oldest first`() = runTest(main.dispatcher) {
        val now = Instant.parse("2026-12-05T12:00:00Z")
        val maya = Friend("u1", "maya", "https://cdn.example/m.png", 0u)
        val hike = GroupSummary("g1", "sunday hike", 5u, emptyList(), now, false, 1u)
        val crew = GroupSummary("g2", "crew", 3u, emptyList(), now, false, 2u)
        core.onGroupInbox = { id ->
            when (id) {
                "g1" -> listOf(InboxItem("h1", "mh", "u1", "maya", now.minusSeconds(90), MediaKind.VIDEO, groupId = "g1"))
                else -> throw CoreException.Network("offline")
            }
        }
        val hearth = Hearth.of(
            count = 4,
            inbox = listOf(
                InboxItem("d2", "m2", "u1", "maya", now, MediaKind.PHOTO),
                InboxItem("d1", "m1", "u1", "maya", now.minusSeconds(120), MediaKind.PHOTO),
            ),
            friends = listOf(maya),
            groups = listOf(hike, crew),
        )

        val items = viewModel().hearthWhisps(hearth)

        // crew could not be listed: it stays for its own screen, everything else opens.
        assertEquals(listOf("d1", "h1", "d2"), items.map { it.deliveryId })
        assertEquals(SendTarget.Group("g1", "sunday hike"), items[1].replyTo)
        assertEquals("https://cdn.example/m.png", items[1].senderImageUrl)
    }
}
