package whisp.chat.feature.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import whisp.chat.core.CoreException
import whisp.chat.core.GroupSendRequest
import whisp.chat.core.MediaKind
import whisp.chat.core.SafetyStatus
import whisp.chat.core.SendRequest
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.observability.Observability
import whisp.chat.data.inboxCountSnapshots
import whisp.chat.data.groupSnapshots
import whisp.chat.data.inboxSnapshots
import whisp.chat.data.friendSnapshots
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.feature.camera.editor.BitmapEmote
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.feature.friends.FriendCodeReader
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.RecipientPicker
import whisp.chat.feature.send.SendRefusal
import whisp.chat.feature.send.SendScheduling
import whisp.chat.feature.send.SendStart
import whisp.chat.feature.send.SendStatus
import whisp.chat.feature.send.SendTarget
import java.io.File
import java.time.Instant
import java.io.IOException

/** A photo or video waiting in [CaptureStore] for review. */
data class CapturedMedia(val file: File, val kind: MediaKind)

/**
 * What an export is for. Library saves keep the capture's resolution. Sends render
 * straight into the compressed send format, so the capture is decoded and encoded
 * once and the queued file needs no second, lossy pass.
 */
enum class ExportTarget { Library, Send }

/** Crops captures to the review frame and burns in markup and captions. */
fun interface CaptionBurner {
    /** Writes [media] with [marks] and [captions] drawn in to [output]. Throws [IOException] on failure. */
    suspend fun burn(media: CapturedMedia, captions: Captions, marks: List<Mark>, output: File, target: ExportTarget)
}

/** Saves a copy of a capture to the device's photo library (Expo's Save button). */
fun interface MediaGallery {
    /** Throws [IOException] when the copy could not be written. */
    suspend fun save(file: File, kind: MediaKind)
}

/** Someone whose unopened whisp waits, for the camera's hearth pill. */
data class HearthFace(val id: String, val name: String, val imageUrl: String?)

/**
 * The camera's hearth pill: how many whisps wait (the Friends badge's count,
 * direct and group whisps together), up to three faces of who is waiting (direct
 * senders, newest first, then groups), the direct whisps to open, and the groups
 * whose whisps a tap lists too. With nothing waiting it leads to Friends.
 */
data class Hearth(
    val count: Int = 0,
    val faces: List<HearthFace> = emptyList(),
    val direct: List<ViewerItem> = emptyList(),
    /** Groups with unopened whisps, newest first. */
    val groups: List<SendTarget.Group> = emptyList(),
    /** Friends by id, for the names and faces of group whisps listed on tap. */
    private val friends: Map<String, Friend> = emptyMap(),
) {
    /** [item] for the viewer, replying to [replyTo] (a friend for a friend's direct whisp). */
    fun viewerItem(item: InboxItem, replyTo: SendTarget?): ViewerItem {
        val friend = friends[item.senderId]
        return ViewerItem(
            deliveryId = item.deliveryId,
            senderId = item.senderId,
            senderName = friend?.name ?: item.senderName,
            replyTo = replyTo,
            senderImageUrl = friend?.imageUrl,
            receivedAtMillis = item.receivedAt.toEpochMilli(),
        )
    }

    companion object {
        /** [count] is the Friends badge's: `directUnread + groupUnread` from the core's inbox counts. */
        fun of(count: Int, inbox: List<InboxItem>, friends: List<Friend>, groups: List<GroupSummary> = emptyList()): Hearth {
            val byId = friends.associateBy { it.id }
            val direct = inbox.filter { it.groupId == null }.sortedBy { it.receivedAt }
            val people = direct.asReversed().distinctBy { it.senderId }.map { item ->
                val friend = byId[item.senderId]
                HearthFace(item.senderId, friend?.name ?: item.senderName.orEmpty(), friend?.imageUrl)
            }
            // Then groups, as on iOS: a group's face is its name's monogram.
            val waitingGroups = groups.filter { it.unreadCount > 0u }
                .sortedByDescending { it.lastMessageAt ?: Instant.MIN }
            val faces = (people + waitingGroups.map { HearthFace(it.id, it.name, imageUrl = null) }).take(3)
            val hearth = Hearth(
                count = count,
                faces = faces,
                groups = waitingGroups.map { SendTarget.Group(it.id, it.name) },
                friends = byId,
            )
            // Reply only where it can be delivered: friends, not strangers.
            return hearth.copy(
                direct = direct.map { hearth.viewerItem(it, byId[it.senderId]?.let { f -> SendTarget.Friend(f.id, f.name, f.imageUrl) }) },
            )
        }
    }
}

enum class GallerySave { Ready, Saving, Saved }

sealed interface CaptureStage {
    data object Viewfinder : CaptureStage

    data class Review(
        val media: CapturedMedia,
        val captions: Captions = Captions(),
        val picker: RecipientPicker = RecipientPicker(),
        /** The username of a whisp code in the photo, once it has been read. */
        val friendCode: String? = null,
        val markup: Markup = Markup(),
        val gallerySave: GallerySave = GallerySave.Ready,
    ) : CaptureStage {
        fun sameArtwork(other: Review): Boolean =
            media == other.media && captions.burned == other.captions.burned &&
                captions.viewportAspect == other.captions.viewportAspect && markup.marks == other.markup.marks

        val exportKind: MediaKind
            get() = if (markup.marks.any { if (it is BitmapEmote) it.animated else it.durationMs > 0 }) MediaKind.VIDEO else media.kind
    }
}

sealed interface CameraMessage {
    /** Queued to friends; [names] are who, in the order they were picked. */
    data class Queued(val names: List<String>) : CameraMessage

    data class QueuedToGroup(val name: String) : CameraMessage

    data object CaptureFailed : CameraMessage

    data object PreparationFailed : CameraMessage

    data object Saved : CameraMessage

    data object SaveFailed : CameraMessage

    data object AutoSaveFailed : CameraMessage
}

class CameraViewModel(
    private val core: WhispCoreInterface,
    private val captures: CaptureStore,
    private val sends: SendScheduling,
    /** Set when the camera was opened for a friend or group. */
    val target: StateFlow<SendTarget?> = MutableStateFlow(null),
    private val clearTarget: () -> Unit = {},
    private val captionBurner: CaptionBurner,
    private val gallery: MediaGallery = MediaGallery { _, _ -> throw IOException("No photo library") },
    private val friendCodes: FriendCodeReader = FriendCodeReader { null },
    private val autoSave: () -> Boolean = { false },
) : ViewModel() {
    private val _stage = MutableStateFlow<CaptureStage>(CaptureStage.Viewfinder)
    val stage: StateFlow<CaptureStage> = _stage.asStateFlow()

    /** Unopened direct and group whisps, for the friends button badge. */
    val unreadCount: StateFlow<Int> = core.inboxCountSnapshots()
        .map { (it.directUnread + it.groupUnread).toInt() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** The hearth pill: unread count with the faces of who is waiting. */
    val hearth: StateFlow<Hearth> = combine(
        unreadCount,
        core.inboxSnapshots().onStart { emit(emptyList()) },
        core.friendSnapshots().onStart { emit(emptyList()) },
        core.groupSnapshots().onStart { emit(emptyList()) },
    ) { count, inbox, friends, groups -> Hearth.of(count, inbox, friends, groups) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Hearth())

    /**
     * Every whisp [hearth] waits on, direct and from groups, oldest first: what
     * the pill opens (as on iOS). A group whose whisps cannot be listed right now
     * is left for its own screen; everything else still opens.
     */
    suspend fun hearthWhisps(hearth: Hearth): List<ViewerItem> {
        val fromGroups = hearth.groups.flatMap { group ->
            try {
                core.groupInbox(group.id).map { hearth.viewerItem(it, replyTo = group) }
            } catch (e: CoreException) {
                Observability.record(e, "list group inbox for the hearth pill")
                emptyList()
            }
        }
        return (hearth.direct + fromGroups).sortedBy { it.receivedAtMillis }
    }

    private val _messages = Channel<CameraMessage>(Channel.BUFFERED)
    val messages: Flow<CameraMessage> = _messages.receiveAsFlow()

    init {
        captures.clear()
    }

    fun newCaptureFile(kind: MediaKind): File = captures.newFile(kind)

    /**
     * Has [take] write a photo or video to a new file, then opens it for review.
     * [take] returns whether the file is good. It runs here, not in the screen's
     * scope, so a take cut short by a recreated activity still reaches review.
     * Returns whether it did.
     */
    suspend fun capture(kind: MediaKind, take: suspend (File) -> Boolean): Boolean = viewModelScope.async {
        val file = newCaptureFile(kind)
        var reviewing = false
        try {
            // The camera writes until it finishes the file: deleting it before then could leave a copy.
            val taken = withContext(NonCancellable) { take(file) }
            ensureActive()
            if (!taken) {
                _messages.trySend(CameraMessage.CaptureFailed)
            } else if (_stage.value == CaptureStage.Viewfinder) {
                // Otherwise a recreated screen's next take is already in review, and stays.
                onCaptured(file, kind)
                reviewing = true
            }
        } finally {
            if (!reviewing) captures.delete(file)
        }
        reviewing
    }.await()

    fun onCaptured(file: File, kind: MediaKind) {
        val preset = target.value
        _stage.value = CaptureStage.Review(
            media = CapturedMedia(file, kind),
            picker = RecipientPicker(
                selectedIds = listOfNotNull((preset as? SendTarget.Friend)?.id),
                selectedGroupId = (preset as? SendTarget.Group)?.id,
            ),
        )
        loadFriends()
        if (kind == MediaKind.PHOTO) viewModelScope.launch {
            val username = friendCodes.username(file) ?: return@launch
            updateReview { review -> if (review.media.file == file) review.copy(friendCode = username) else review }
        }
    }

    fun discard() {
        val review = _stage.value as? CaptureStage.Review ?: return
        if (review.picker.busy) return
        closeReview()
    }

    /** Back to the viewfinder. A running [save] may still read the capture, and deletes it when it ends. */
    private fun closeReview() {
        val review = _stage.value as? CaptureStage.Review ?: return
        if (review.gallerySave != GallerySave.Saving) captures.delete(review.media.file)
        _stage.value = CaptureStage.Viewfinder
    }

    fun forgetTarget() = clearTarget()

    /** Starts a caption at [position] (fraction of the visible height), or a free spot. */
    fun addCaption(position: Float? = null) = updateCaptions { it.add(position) }

    fun editCaption(id: Int) = updateCaptions { it.edit(id) }

    fun setCaptionText(id: Int, text: String) = updateCaptions { it.setText(id, text) }

    fun styleCaption(id: Int, style: CaptionStyle?) = updateCaptions { it.style(id, style) }

    fun moveCaption(id: Int, position: Float) = updateCaptions { it.move(id, position) }

    fun finishCaption() = updateCaptions { it.finishEditing() }

    fun setMarkup(media: CapturedMedia, markup: Markup) = updateReview { review ->
        if (review.media == media && !review.picker.busy) review.copy(markup = markup) else review
    }

    /** The review viewport determines the crop and caption placement. */
    fun setCaptionViewport(aspect: Float) = updateCaptions { it.copy(viewportAspect = aspect) }

    /** Never fall back to the uncropped capture, even without captions. */
    private suspend fun <T> withExport(review: CaptureStage.Review, target: ExportTarget, use: suspend (File) -> T): T {
        val media = review.media
        val captions = review.captions.finishEditing()
        val copy = captures.newFile(review.exportKind)
        try {
            val marks = review.markup.marks.map { if (it is BitmapEmote) it.forExport() else it }
            captionBurner.burn(media, captions, marks, copy, target)
            return use(copy)
        } finally {
            captures.delete(copy)
        }
    }

    /** Saves the capture, captions burned in, to the photo library; review continues. */
    fun save() {
        val review = _stage.value as? CaptureStage.Review ?: return
        if (review.gallerySave != GallerySave.Ready || review.picker.busy) return
        _stage.value = review.copy(gallerySave = GallerySave.Saving)
        viewModelScope.launch {
            val saved = try {
                withExport(review, ExportTarget.Library) { gallery.save(it, review.exportKind) }
                true
            } catch (e: IOException) {
                Observability.actionFailed(e, "save media")
                false
            } finally {
                // Discarded or sent meanwhile: this save was the last to need the capture.
                if ((_stage.value as? CaptureStage.Review)?.media != review.media) captures.delete(review.media.file)
            }
            updateReview { current ->
                if (current.media != review.media) current
                else current.copy(gallerySave = if (saved && current.sameArtwork(review)) GallerySave.Saved else GallerySave.Ready)
            }
            _messages.trySend(if (saved) CameraMessage.Saved else CameraMessage.SaveFailed)
        }
    }

    /**
     * Shows the friends and groups the core already has, then replaces them with
     * fresh ones. Both lists must be known first, or a preselected group would be
     * dropped. A failed refresh matters only when there was nothing to show.
     */
    fun loadFriends() {
        updatePicker { it.copy(friends = FriendsState.Loading) }
        viewModelScope.launch {
            val known = launch {
                val lists = combine(core.friendSnapshots(), core.groupSnapshots(), ::Pair).first()
                showRecipients(lists.first, lists.second)
            }
            val friends = async { CoreOutcome.of("friends") { core.friends() } }
            val groups = async { CoreOutcome.of("groups") { core.groups() } }
            when (val outcome = friends.await()) {
                is CoreOutcome.Success -> {
                    val fresh = (groups.await() as? CoreOutcome.Success)?.value
                    known.cancelAndJoin()
                    showRecipients(outcome.value, fresh)
                }
                is CoreOutcome.Failure -> {
                    known.cancelAndJoin()
                    updatePicker {
                        if (it.friends is FriendsState.Loaded) it else it.copy(friends = FriendsState.Failed(outcome.error))
                    }
                }
            }
        }
    }

    /** Groups are optional: when they failed to load ([groups] null), any already shown stay. */
    private fun showRecipients(friends: List<Friend>, groups: List<GroupSummary>?) = updatePicker { picker ->
        val shownGroups = groups ?: (picker.friends as? FriendsState.Loaded)?.groups.orEmpty()
        // A friend who needs to update whisp cannot be preselected (Expo's reply case).
        val friendIds = friends.filter { it.encryptionReady }.map { it.id }.toSet()
        val groupIds = shownGroups.map { it.id }.toSet()
        picker.copy(
            friends = FriendsState.Loaded(friends.sortedByDescending { it.streak }, shownGroups),
            selectedIds = picker.selectedIds.filter(friendIds::contains),
            selectedGroupId = picker.selectedGroupId?.takeIf(groupIds::contains),
        )
    }

    fun setQuery(query: String) = updatePicker { it.copy(query = query) }

    fun toggle(friendId: String) = updatePicker { it.toggleFriend(friendId) }

    fun toggleGroup(groupId: String) = updatePicker { it.toggleGroup(groupId) }

    /** Checks sharing permission (Expo `useSendWithTerms`), then enqueues. */
    fun send() {
        val review = _stage.value as? CaptureStage.Review ?: return
        if (!review.picker.hasRecipients || review.picker.busy) return
        updatePicker { it.copy(send = SendStatus.Enqueueing) }
        viewModelScope.launch { checkThenEnqueue() }
    }

    fun acceptTerms() {
        val review = _stage.value as? CaptureStage.Review ?: return
        val terms = review.picker.send as? SendStatus.TermsRequired ?: return
        if (terms.saving) return
        updatePicker { it.copy(send = SendStatus.TermsRequired(saving = true)) }
        viewModelScope.launch {
            when (val outcome = CoreOutcome.action("acceptContentPolicy") { core.acceptContentPolicy() }) {
                // Recheck: a suspension imposed meanwhile wins over the acceptance.
                is CoreOutcome.Success -> {
                    updatePicker { it.copy(send = SendStatus.Enqueueing) }
                    checkThenEnqueue()
                }
                is CoreOutcome.Failure -> updatePicker { it.copy(send = SendStatus.TermsRequired(error = outcome.error)) }
            }
        }
    }

    /** A refused send whose account could not be verified: the session listener shows sign-in. */
    fun signOut() {
        viewModelScope.launch {
            val outcome = CoreOutcome.action("signOut") { core.signOut() }
            if (outcome is CoreOutcome.Failure) updatePicker { it.copy(send = SendStatus.Failed(outcome.error)) }
        }
    }

    fun dismissTerms() = updatePicker { picker ->
        val terms = picker.send as? SendStatus.TermsRequired
        if (terms != null && !terms.saving) picker.copy(send = SendStatus.Idle) else picker
    }

    private suspend fun checkThenEnqueue() {
        when (val status = CoreOutcome.of("safetyStatus") { core.safetyStatus() }) {
            is CoreOutcome.Failure -> updatePicker { it.copy(send = SendStatus.Failed(status.error)) }
            is CoreOutcome.Success -> when (status.value) {
                SafetyStatus.Allowed -> enqueue()
                is SafetyStatus.AcceptanceRequired -> updatePicker { it.copy(send = SendStatus.TermsRequired()) }
                SafetyStatus.Suspended -> updatePicker { it.copy(send = SendStatus.Refused(SendRefusal.Suspended)) }
                SafetyStatus.Unavailable -> updatePicker { it.copy(send = SendStatus.Refused(SendRefusal.Unverified)) }
            }
        }
    }

    private suspend fun enqueue() {
        // Don't delete the source under a manual save. Its result tells us whether
        // the exact artwork we're about to send is already in the library.
        val review = stage.first { it !is CaptureStage.Review || it.gallerySave != GallerySave.Saving }
            as? CaptureStage.Review ?: return
        val picker = review.picker
        val group = picker.selectedGroup
        try {
            withExport(review, ExportTarget.Send) { source ->
                val outcome = CoreOutcome.action("enqueueSend") {
                    if (group != null) {
                        core.enqueueGroupSend(GroupSendRequest(source.absolutePath, review.exportKind, group.id))
                    } else {
                        core.enqueueSend(SendRequest(source.absolutePath, review.exportKind, picker.selectedIds))
                    }
                }
                when (outcome) {
                    is CoreOutcome.Failure -> updatePicker { it.copy(send = SendStatus.Failed(outcome.error)) }
                    is CoreOutcome.Success -> finishEnqueue(outcome.value, review, source)
                }
            }
        } catch (e: IOException) {
            Observability.actionFailed(e, "export send")
            updatePicker { it.copy(send = SendStatus.Idle) }
            _messages.trySend(CameraMessage.PreparationFailed)
        }
    }

    private suspend fun finishEnqueue(jobId: String, review: CaptureStage.Review, source: File) {
        sends.enqueue(jobId, SendStart.New)
        closeReview()
        clearTarget()
        val picker = review.picker
        val group = picker.selectedGroup
        _messages.trySend(
            if (group != null) CameraMessage.QueuedToGroup(group.name) else CameraMessage.Queued(picker.selectedFriends.map { it.name }),
        )

        // Copy the finished send once, regardless of recipients or delivery retries.
        if (review.gallerySave == GallerySave.Saved || !autoSave()) return
        try {
            gallery.save(source, review.exportKind)
        } catch (e: IOException) {
            Observability.actionFailed(e, "auto-save sent media")
            _messages.trySend(CameraMessage.AutoSaveFailed)
        }
    }

    override fun onCleared() {
        (_stage.value as? CaptureStage.Review)?.let { captures.delete(it.media.file) }
    }

    private fun updateReview(transform: (CaptureStage.Review) -> CaptureStage.Review) {
        _stage.update { stage ->
            if (stage !is CaptureStage.Review) return@update stage
            val next = transform(stage)
            if (stage.gallerySave == GallerySave.Saved && !stage.sameArtwork(next)) next.copy(gallerySave = GallerySave.Ready)
            else next
        }
    }

    private fun updateCaptions(transform: (Captions) -> Captions) =
        updateReview { it.copy(captions = transform(it.captions)) }

    private fun updatePicker(transform: (RecipientPicker) -> RecipientPicker) =
        updateReview { it.copy(picker = transform(it.picker)) }
}
