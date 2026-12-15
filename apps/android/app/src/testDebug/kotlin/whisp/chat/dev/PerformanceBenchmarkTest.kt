package whisp.chat.dev

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialShapes
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.createBitmap
import androidx.graphics.shapes.Morph
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.DeviceInfo
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.SessionState
import whisp.chat.data.EncryptedFileStore
import whisp.chat.data.SessionBootstrapper
import whisp.chat.data.StartupState
import whisp.chat.data.ValueCipher
import whisp.chat.feature.camera.Ink
import whisp.chat.feature.camera.InkBrush
import whisp.chat.feature.camera.InkTool
import whisp.chat.feature.camera.InkWidth
import whisp.chat.feature.camera.ToolArc
import whisp.chat.feature.friends.FriendsUiState
import whisp.chat.testing.FakeCore
import whisp.chat.ui.app.HomePager
import whisp.chat.ui.app.TopLevel
import whisp.chat.ui.components.MorphShape
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.system.measureNanoTime

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PerformanceBenchmarkTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun benchmarkStartupBootstrap() = runBlocking {
        // Orchestration only: FakeCore answers after fixed sleeps (5ms local, 40ms
        // per "round trip"). Real Rust, Keystore and network costs are not measured
        // here; whisp-core's `BENCH_CORE|session_*` test counts secure store reads.
        val core = FakeCore()
        core.session = SessionState.SignedIn(Account("me", "Augie", null, "augie"))
        val maintenance = CompletableDeferred<Unit>()
        val inbox = CompletableDeferred<Unit>()
        val requests = CompletableDeferred<Unit>()
        val groups = CompletableDeferred<Unit>()
        val push = CompletableDeferred<Unit>()
        core.onPurgePlaintext = { Thread.sleep(5) }
        core.onOutbox = {
            delay(5)
            emptyList()
        }
        core.onPrepareDevice = {
            delay(40)
            DeviceInfo("dev-1")
        }
        core.onReshareSentKeys = {
            delay(40)
            maintenance.complete(Unit)
            0u
        }
        core.onRefreshInbox = {
            delay(40)
            inbox.complete(Unit)
            emptyList()
        }
        core.onFriendRequests = {
            delay(40)
            requests.complete(Unit)
            emptyList()
        }
        core.onGroups = {
            delay(40)
            groups.complete(Unit)
            emptyList()
        }

        val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
        try {
            val start = System.nanoTime()
            val bootstrapper = SessionBootstrapper(
                core = core,
                sends = { _, _ -> },
                scope = appScope,
                registerPush = {
                    delay(40)
                    push.complete(Unit)
                },
                beforeRestore = { delay(5) },
            )
            bootstrapper.onForeground()
            withTimeout(5000) { bootstrapper.startup.first { it is StartupState.Ready } }
            val readyMs = (System.nanoTime() - start) / 1_000_000.0
            withTimeout(5000) { awaitAll(inbox, requests, groups) }
            val listsFreshMs = (System.nanoTime() - start) / 1_000_000.0
            withTimeout(5000) { awaitAll(maintenance, inbox, requests, groups, push) }
            val totalMs = (System.nanoTime() - start) / 1_000_000.0
            bootstrapper.onBackground()
            println("BENCH_ANDROID|startup_mock_core_bootstrap_ready_ms|%.2f".format(readyMs))
            println("BENCH_ANDROID|startup_mock_core_bootstrap_lists_fresh_ms|%.2f".format(listsFreshMs))
            println("BENCH_ANDROID|startup_mock_core_bootstrap_total_ms|%.2f".format(totalMs))
        } finally {
            appScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun benchmarkSecureStoreReads() {
        val dir = Files.createTempDirectory("whisp-bench-store").toFile()
        try {
            // Software AES-256-GCM, so each read pays real authenticated decryption.
            // A JVM test cannot reach the hardware-backed Android Keystore, whose
            // IPC dominates on phones; this measures the file and GCM work only.
            val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cipher = object : ValueCipher {
                override fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                    val gcm = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                    gcm.init(javax.crypto.Cipher.ENCRYPT_MODE, key)
                    gcm.updateAAD(associatedData)
                    return gcm.iv + gcm.doFinal(plaintext)
                }

                override fun open(sealed: ByteArray, associatedData: ByteArray): ByteArray {
                    val gcm = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                    gcm.init(
                        javax.crypto.Cipher.DECRYPT_MODE,
                        key,
                        javax.crypto.spec.GCMParameterSpec(128, sealed, 0, 12),
                    )
                    gcm.updateAAD(associatedData)
                    return gcm.doFinal(sealed, 12, sealed.size - 12)
                }
            }
            val store = EncryptedFileStore(dir, cipher)
            store.set("session", """{"version":1,"account":{"id":"u1","name":"Augie"}}""".toByteArray())
            // Warm up
            repeat(10) { store.get("session") }
            val nanos = measureNanoTime {
                repeat(500) { store.get("session") }
            }
            println("BENCH_ANDROID|secure_store_file_aes_gcm_500_reads_ms|%.2f".format(nanos / 1_000_000.0))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun benchmarkPageSwapCompositionAndFriendsState() {
        // 1) Measure whether Friends & Profile are already composed when resting on Camera
        //    before the user initiates a swipe.
        lateinit var pager: PagerState
        var friendsComposed = 0
        var profileComposed = 0
        var friendsComposedAtSwipe = 0
        compose.setContent {
            pager = rememberPagerState(initialPage = TopLevel.Camera.ordinal) { TopLevel.entries.size }
            HomePager(pager, swipeable = true, onBack = null) { tab ->
                when (tab) {
                    TopLevel.Friends -> {
                        SideEffect { friendsComposed++ }
                        Box(Modifier.fillMaxSize())
                    }
                    TopLevel.Camera -> Box(Modifier.fillMaxSize())
                    TopLevel.Profile -> {
                        SideEffect { profileComposed++ }
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
        compose.waitForIdle()
        val precomposedNeighbors = (if (friendsComposed > 0) 1 else 0) + (if (profileComposed > 0) 1 else 0)
        val beforeSwipe = friendsComposed
        val swipeNanos = measureNanoTime {
            compose.runOnIdle { pager.requestScrollToPage(TopLevel.Friends.ordinal, 0.25f) }
            compose.waitForIdle()
        }
        friendsComposedAtSwipe = friendsComposed - beforeSwipe
        println("BENCH_ANDROID|page_swap_precomposed_neighbors|$precomposedNeighbors")
        println("BENCH_ANDROID|page_swap_first_drag_new_compositions|$friendsComposedAtSwipe")
        println("BENCH_ANDROID|page_swap_first_drag_ms|%.2f".format(swipeNanos / 1_000_000.0))

        // 2) FriendsUiState derived calculations over realistic large account (150 friends, 60 inbox, 20 groups)
        val now = Instant.now()
        val friends = List(150) { i ->
            Friend(
                id = "u-$i",
                name = "Friend $i",
                imageUrl = null,
                streak = (i % 15).toUInt(),
                streakExpiresAt = null,
                unreadCount = if (i < 25) ((i % 3) + 1).toUInt() else 0u,
                activity = FriendActivity.Received(MediaKind.PHOTO, now.minusSeconds(i.toLong() * 60), i < 25),
                encryptionReady = true,
            )
        }
        val inbox = List(60) { i ->
            InboxItem(
                deliveryId = "del-$i",
                messageId = "msg-$i",
                senderId = if (i < 50) "u-${i % 25}" else "stranger-$i",
                senderName = "Sender $i",
                receivedAt = now.minusSeconds(i.toLong() * 30),
                mediaKind = if (i % 2 == 0) MediaKind.PHOTO else MediaKind.VIDEO,
                groupId = null,
            )
        }
        val groups = List(20) { i ->
            GroupSummary(
                id = "g-$i",
                name = "Group $i",
                memberCount = 5u,
                memberAvatars = emptyList(),
                lastMessageAt = now.minusSeconds(i.toLong() * 120),
                lastSentByMe = false,
                unreadCount = if (i < 5) 2u else 0u,
            )
        }
        val outbox = List(10) { i ->
            OutboxItem(
                jobId = "job-$i",
                mediaKind = MediaKind.PHOTO,
                recipientIds = listOf("u-$i"),
                createdAt = now.minusSeconds(i.toLong() * 10),
                status = if (i == 0) OutboxStatus.Failed("offline", whisp.chat.core.FailureReason.DEVICE_UNAVAILABLE) else OutboxStatus.Sent,
                groupId = null,
            )
        }
        val state = FriendsUiState(friends = friends, groups = groups, inbox = inbox, outbox = outbox, loading = false)
        val initial = state.visibleFriends.size + state.totalUnread + state.newRail.size + state.needsAttention.size
        var sink = 0
        val stateNanos = measureNanoTime {
            repeat(500) {
                sink += state.visibleFriends.size + state.totalUnread + state.newRail.size + state.needsAttention.size
            }
        }
        check(sink == initial * 500)
        println("BENCH_ANDROID|friends_state_500_evals_ms|%.2f|sink=$sink".format(stateNanos / 1_000_000.0))

        // 3) Per-row unread lookup in FriendsScreen across 150 friends x 100 list passes:
        //    compare O(1) newestDirectUnread(id) (new) vs O(F*I log I) unreadFrom(id).lastOrNull (old).
        var oldRowSink = 0
        val oldRowNanos = measureNanoTime {
            repeat(100) {
                for (f in friends) {
                    if (state.unreadFrom(f.id).lastOrNull { it.groupId == null } != null) oldRowSink++
                }
            }
        }
        var newRowSink = 0
        val newRowNanos = measureNanoTime {
            repeat(100) {
                for (f in friends) {
                    if (state.newestDirectUnread(f.id) != null) newRowSink++
                }
            }
        }
        check(oldRowSink == newRowSink)
        println("BENCH_ANDROID|friends_row_unread_old_ms|%.2f|sink=$oldRowSink".format(oldRowNanos / 1_000_000.0))
        println("BENCH_ANDROID|friends_row_unread_new_ms|%.2f|sink=$newRowSink".format(newRowNanos / 1_000_000.0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun benchmarkAnimationsAndDrawing() {
        // 1) ToolArc 60-frame fold & bend sweep x 500 (allocation-free static slotX/slotY used in ArcTools)
        var arcSink = 0f
        val arcNanos = measureNanoTime {
            repeat(500) {
                for (frame in 0 until 60) {
                    val p = frame / 59f
                    val b = 1f - p * 0.5f
                    for (slot in 0 until 5) {
                        arcSink += ToolArc.slotX(p, slot) + ToolArc.slotY(p, b, slot)
                    }
                }
            }
        }
        println("BENCH_ANDROID|anim_tool_arc_30k_frames_ms|%.2f|sink=%.1f".format(arcNanos / 1_000_000.0, arcSink))

        // 2) Freehand markup drawing: 20 existing strokes cached on base layer + 150-point incremental active stroke
        val size = Size(1080f, 1920f)
        val bitmap = createBitmap(270, 480)
        val canvas = Canvas(bitmap)
        val existing = List(20) { s ->
            val pts = List(40) { i -> Offset(0.1f + (i / 40f) * 0.8f, 0.05f + (s / 25f) + (i % 3) * 0.01f) }
            Ink(InkBrush(InkTool.Pen, Color.White, InkWidth.Medium), pts)
        }
        // Committed layer drawn once, active stroke drawn incrementally per sample (as MarkupCanvas now does).
        val preparedExisting = existing.map { it.prepare(size) }
        val drawNanos = measureNanoTime {
            preparedExisting.forEach { it.draw(canvas) }
            val startPt = Offset(0.1f, 0.5f)
            val incremental = whisp.chat.feature.camera.IncrementalFreehandInk(
                InkBrush(InkTool.Pen, Color.Red, InkWidth.Thick), size, startPt,
            )
            for (i in 0 until 150) {
                incremental.append(Offset(0.1f + (i / 150f) * 0.8f, 0.5f + kotlin.math.sin(i * 0.15f) * 0.2f))
                incremental.draw(canvas)
            }
        }
        bitmap.recycle()
        println("BENCH_ANDROID|anim_markup_150_samples_ms|%.2f".format(drawNanos / 1_000_000.0))

        // 3) Emote.imageBitmap (cached wrapper) x 5000 ticks
        val gifBytes = syntheticGif(width = 64, height = 64, frames = 48)
        val emote = requireNotNull(Emote.decode(gifBytes, animated = true))
        var frameSink = 0
        val emoteFrameNanos = measureNanoTime {
            repeat(5000) { i ->
                val bmp = emote.imageBitmap(i * 33L)
                frameSink += bmp.width
            }
        }
        println("BENCH_ANDROID|anim_emote_5k_frames_ms|%.2f|sink=$frameSink".format(emoteFrameNanos / 1_000_000.0))

        // 4) Emote.decode throughput (20 decodes of a 48-frame 64x64 GIF)
        val decodeNanos = measureNanoTime {
            repeat(20) {
                requireNotNull(Emote.decode(gifBytes, animated = true))
            }
        }
        println("BENCH_ANDROID|emote_decode_20x_gif_ms|%.2f".format(decodeNanos / 1_000_000.0))

        // 4b) Picker tiles show an animated preview's first frame before the rest decode.
        val firstNanos = measureNanoTime {
            repeat(20) {
                val still = requireNotNull(Emote.decodeFirstFrame(gifBytes))
                assertFalse(still.animated)
            }
        }
        val full = requireNotNull(Emote.decode(gifBytes, animated = true))
        assertTrue(full.animated)
        val first = requireNotNull(Emote.decodeFirstFrame(gifBytes))
        assertTrue(first.frame(0).sameAs(full.frame(0)))
        println("BENCH_ANDROID|emote_first_frame_20x_gif_ms|%.2f".format(firstNanos / 1_000_000.0))

        // 5) EmberAvatar unread rotation: cached static outline reused across 600 rotation frames
        val morph = Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided)
        val density = Density(3f)
        val avatarSize = Size(168f, 168f)
        var morphSink = 0
        val morphNanos = measureNanoTime {
            val cachedOutline = MorphShape(morph, 1f).createOutline(avatarSize, LayoutDirection.Ltr, density)
            repeat(600) {
                morphSink += cachedOutline.bounds.width.toInt()
            }
        }
        println("BENCH_ANDROID|anim_morph_600_frames_ms|%.2f|sink=$morphSink".format(morphNanos / 1_000_000.0))

        // 6) EmberAvatar Morph construction across 150 friend rows: uncached (old) vs CachedShapes.morph (new)
        var uncachedMorphSink = 0
        val uncachedMorphNanos = measureNanoTime {
            repeat(150) {
                val m1 = Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided)
                val m2 = Morph(MaterialShapes.Circle, MaterialShapes.SoftBurst)
                uncachedMorphSink += m1.hashCode() and 1
                uncachedMorphSink += m2.hashCode() and 1
            }
        }
        var cachedMorphSink = 0
        val cachedMorphNanos = measureNanoTime {
            repeat(150) {
                val m1 = whisp.chat.ui.components.CachedShapes.morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided)
                val m2 = whisp.chat.ui.components.CachedShapes.morph(MaterialShapes.Circle, MaterialShapes.SoftBurst)
                cachedMorphSink += m1.hashCode() and 1
                cachedMorphSink += m2.hashCode() and 1
            }
        }
        println("BENCH_ANDROID|anim_avatar_morph_init_150_old_ms|%.2f|sink=$uncachedMorphSink".format(uncachedMorphNanos / 1_000_000.0))
        println("BENCH_ANDROID|anim_avatar_morph_init_150_new_ms|%.2f|sink=$cachedMorphSink".format(cachedMorphNanos / 1_000_000.0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun benchmarkSevenTVLiveNetworkAndCache() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("WHISP_BENCH_LIVE") == "1")
        val cacheDir = Files.createTempDirectory("whisp-bench-7tv").toFile()
        SevenTV.setCacheDirectoryForTest(cacheDir)
        SevenTV.clearAllCaches()
        try {
            // 1) COLD cache: picker previews (what SevenTVPicker actually loads for 16 tiles)
            val coldSearchStart = System.nanoTime()
            val page = SevenTV.search("", 1)
            val coldSearchMs = (System.nanoTime() - coldSearchStart) / 1_000_000.0
            checkNotNull(page) { "Could not load the live 7TV catalog" }
            val sample = page.stickers.take(16)
            val coldPreviewStart = System.nanoTime()
            val previews = withContext(Dispatchers.IO) {
                sample.map { sticker -> async { SevenTV.preview(sticker) } }.awaitAll()
            }
            val coldPreviewMs = (System.nanoTime() - coldPreviewStart) / 1_000_000.0

            // Wait briefly for async disk cache writes to flush before testing warm disk reload.
            delay(250)

            // 2) WARM DISK cache (fresh app launch: memory cleared, device disk cache populated)
            SevenTV.clearMemoryCache()
            val warmDiskStart = System.nanoTime()
            val diskPage = SevenTV.search("", 1)
            val diskPreviews = withContext(Dispatchers.IO) {
                (diskPage?.stickers ?: sample).take(16).map { sticker -> async { SevenTV.preview(sticker) } }.awaitAll()
            }
            val warmDiskMs = (System.nanoTime() - warmDiskStart) / 1_000_000.0

            // 3) WARM MEMORY cache (re-open picker / scroll back)
            val warmMemStart = System.nanoTime()
            val memPage = SevenTV.search("", 1)
            val memPreviews = withContext(Dispatchers.IO) {
                (memPage?.stickers ?: sample).take(16).map { sticker -> async { SevenTV.preview(sticker) } }.awaitAll()
            }
            val warmMemMs = (System.nanoTime() - warmMemStart) / 1_000_000.0

            // 4) COLD full-res image() (3x/4x) for apples-to-apples full-res comparison
            SevenTV.clearAllCaches()
            val coldFullStart = System.nanoTime()
            val fullLoaded = withContext(Dispatchers.IO) {
                sample.map { sticker -> async { SevenTV.image(sticker) } }.awaitAll()
            }
            val coldFullMs = (System.nanoTime() - coldFullStart) / 1_000_000.0

            for (batch in listOf(previews, diskPreviews, memPreviews, fullLoaded)) {
                check(batch.count { it != null } == 16) { "Incomplete 7TV benchmark batch" }
            }
            println("BENCH_ANDROID|seventv_cold_search_ms|%.2f|count=${page.stickers.size}".format(coldSearchMs))
            println("BENCH_ANDROID|seventv_cold_16_previews_ms|%.2f|ok=${previews.count { it != null }}/16".format(coldPreviewMs))
            println("BENCH_ANDROID|seventv_cold_16_full_images_ms|%.2f|ok=${fullLoaded.count { it != null }}/16".format(coldFullMs))
            println("BENCH_ANDROID|seventv_cold_picker_total_ms|%.2f".format(coldSearchMs + coldPreviewMs))
            println("BENCH_ANDROID|seventv_warm_disk_relaunch_ms|%.2f|ok=${diskPreviews.count { it != null }}/16".format(warmDiskMs))
            println("BENCH_ANDROID|seventv_warm_memory_reopen_ms|%.2f|ok=${memPreviews.count { it != null }}/16".format(warmMemMs))
        } finally {
            SevenTV.clearAllCaches()
            cacheDir.deleteRecursively()
        }
    }

}

/** Generates a minimal valid multi-frame GIF89a with distinct frames for deterministic decode benchmarks. */
internal fun syntheticGif(width: Int, height: Int, frames: Int): ByteArray {
    val out = ByteArrayOutputStream()
    // Header
    out.write("GIF89a".toByteArray())
    // Logical Screen Descriptor (2-color global color table: packed = 0x80)
    fun writeLE16(v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }
    writeLE16(width)
    writeLE16(height)
    out.write(0x80) // Global color table flag=1, size=0 (2 colors)
    out.write(0)
    out.write(0)
    // Global Color Table (2 RGB entries)
    out.write(byteArrayOf(0x10, 0x20, 0x30, 0xE0.toByte(), 0x80.toByte(), 0x40))
    // NETSCAPE2.0 looping extension
    out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
    out.write("NETSCAPE2.0".toByteArray())
    out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
    // Build LZW-compressed uncompressed-code stream for a solid frame of color index c
    fun writeFrame(colorIndex: Int) {
        // Graphics Control Extension (delay = 50ms = 5 centiseconds)
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x00, 0x05, 0x00, 0x00, 0x00))
        // Image Descriptor
        out.write(0x2C)
        writeLE16(0)
        writeLE16(0)
        writeLE16(width)
        writeLE16(height)
        out.write(0x00)
        // LZW minimum code size = 2 (clear=4, eoi=5, literals=0..1)
        out.write(0x02)
        // Emit 3-bit codes: CLEAR, pixel, CLEAR, pixel... (simple valid LZW with no table overflow)
        val sub = ByteArrayOutputStream()
        var bitBuf = 0
        var bitCount = 0
        fun emit(code: Int) {
            bitBuf = bitBuf or (code shl bitCount)
            bitCount += 3
            while (bitCount >= 8) {
                sub.write(bitBuf and 0xFF)
                bitBuf = bitBuf ushr 8
                bitCount -= 8
            }
        }
        emit(4) // CLEAR
        val pixels = width * height
        for (p in 0 until pixels) {
            emit((colorIndex + (p and 1)) and 1)
            if ((p and 1) == 1) emit(4) // keep code size at 3 bits
        }
        emit(5) // EOI
        if (bitCount > 0) sub.write(bitBuf and 0xFF)
        val data = sub.toByteArray()
        var offset = 0
        while (offset < data.size) {
            val chunk = minOf(255, data.size - offset)
            out.write(chunk)
            out.write(data, offset, chunk)
            offset += chunk
        }
        out.write(0x00) // Block terminator
    }
    for (f in 0 until frames) writeFrame(f and 1)
    out.write(0x3B) // Trailer
    return out.toByteArray()
}
