package whisp.chat.feature.camera.editor

import whisp.chat.observability.Observability
import whisp.chat.observability.TelemetryRecord

import android.content.Context
import android.content.SharedPreferences
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import whisp.chat.R
import whisp.chat.appContainer
import whisp.chat.data.StartupState
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt

internal fun prefetchEmotesOnLaunch(context: Context) {
    val app = context.appContainer
    app.applicationScope.launch(Dispatchers.IO) {
        app.bootstrapper.startup.first { it is StartupState.Ready }
        val prefs = context.getSharedPreferences("whisp.stickers", Context.MODE_PRIVATE)
        if (!claimEmotePrefetch(prefs)) return@launch
        SevenTV.installCache(context)
        SevenTV.prefetchPopularPreviews()
    }
}

// One attempt per install, including across activity recreation. If offline,
// the picker will load on demand as usual.
@Synchronized
internal fun claimEmotePrefetch(prefs: SharedPreferences): Boolean {
    val key = "prefetchAttempted"
    if (prefs.getBoolean(key, false)) return false
    prefs.edit { putBoolean(key, true) }
    return true
}

/**
 * Public 7TV catalog only. No whisp credentials, capture media, cookies or persisted search history.
 * Public CDN emote payloads and the anonymous default top catalog are cached in a bounded app cache
 * directory for instant reloads across launches.
 */
internal object SevenTV {
    const val PREVIEW_COUNT = 16

    suspend fun prefetchPopularPreviews() {
        val page = search("", 1) ?: return
        prefetchPreviews(page.emotes.take(PREVIEW_COUNT))
    }

    data class CatalogEmote(
        val id: String,
        val name: String,
        val animated: Boolean,
        val renditions: List<String> = defaultRenditions(id, animated),
        val previewRenditions: List<String> = defaultPreviewRenditions(id, animated),
    )

    data class Page(val emotes: List<CatalogEmote>, val pageCount: Int)

    private data class SearchKey(val query: String, val page: Int)
    private data class CachedPage(val page: Page, val storedAtMs: Long)

    private const val SEARCH_MEMORY_TTL_MS = 5 * 60 * 1000L
    private const val CATALOG_DISK_TTL_MS = 15 * 60 * 1000L
    private const val DISK_RETENTION_MS = 7L * 24 * 60 * 60 * 1000L
    private const val MAX_DISK_BYTES = 64L * 1024 * 1024L
    private const val MAX_JSON_BYTES = 1_048_576
    private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

    private val idPattern = Regex("[0-9A-HJKMNP-TV-Z]{26}")
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Every transfer runs on this dispatcher ([download]), so it bounds concurrent downloads.
    private val http: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 12
        })
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val images = object : LruCache<String, Emote>(64 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Emote) = value.byteCount
    }
    private val pageCache = LruCache<SearchKey, CachedPage>(32)
    private val searchLoads = SharedLoads<SearchKey, Page>(backgroundScope)
    private val imageLoads = SharedLoads<String, Emote>(backgroundScope)

    private val decodeDispatcher = Dispatchers.Default.limitedParallelism(
        Runtime.getRuntime().availableProcessors().coerceIn(4, 8),
    )

    @Volatile
    private var diskCache: DiskCache = DiskCache(
        File(System.getProperty("java.io.tmpdir", "/tmp"), "whisp-seven-tv"),
    )

    /** Points the bounded device disk cache at the app's private cache directory. */
    fun installCache(context: Context) {
        val dir = File(context.applicationContext.cacheDir, "seven-tv")
        if (diskCache.directory != dir) {
            diskCache = DiskCache(dir)
            backgroundScope.launch { diskCache.pruneIfNeeded() }
        }
    }

    internal fun setCacheDirectoryForTest(dir: File) {
        diskCache = DiskCache(dir)
    }

    private val document = """
        query Emotes(${'$'}query: String, ${'$'}page: Int!) {
          emotes {
            search(query: ${'$'}query, page: ${'$'}page, perPage: 32, sort: {sortBy: TOP_ALL_TIME, order: DESCENDING}, filters: {nsfw: false}) {
              pageCount
              items {
                id defaultName deleted
                flags { publicListed private nsfw animated }
                images { scale width height frameCount size mime }
              }
            }
          }
        }
    """.trimIndent()

    private fun defaultRenditions(id: String, animated: Boolean): List<String> =
        (if (animated) listOf("3x.gif", "2x.gif", "1x.gif") else listOf("4x.webp"))
            .map { "https://cdn.7tv.app/emote/$id/$it" }

    private fun defaultPreviewRenditions(id: String, animated: Boolean): List<String> =
        (if (animated) listOf("1x.gif", "2x.gif") else listOf("2x.webp", "4x.webp"))
            .map { "https://cdn.7tv.app/emote/$id/$it" }

    fun decode(response: String): Page {
        val search = JSONObject(response).getJSONObject("data").getJSONObject("emotes").getJSONObject("search")
        val items = search.getJSONArray("items")
        val emotes = buildList(items.length()) {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                val flags = item.getJSONObject("flags")
                val id = item.getString("id")
                if (!idPattern.matches(id) || item.getBoolean("deleted") || !flags.getBoolean("publicListed") ||
                    flags.getBoolean("private") || flags.getBoolean("nsfw")
                ) continue
                val animated = flags.getBoolean("animated")
                val imagesArray = item.optJSONArray("images")
                val (renditions, previews) = if (imagesArray != null && imagesArray.length() > 0) {
                    selectRenditions(id, animated, imagesArray)
                } else {
                    defaultRenditions(id, animated) to defaultPreviewRenditions(id, animated)
                }
                add(CatalogEmote(id, item.getString("defaultName"), animated, renditions, previews))
            }
        }
        return Page(emotes.distinctBy { it.id }, search.getInt("pageCount"))
    }

    private fun selectRenditions(id: String, animated: Boolean, array: org.json.JSONArray): Pair<List<String>, List<String>> {
        val wantMime = if (animated) "image/gif" else "image/webp"
        val byScale = HashMap<Int, JSONObject>(4)
        for (i in 0 until array.length()) {
            val img = array.optJSONObject(i) ?: continue
            if (img.optString("mime") != wantMime) continue
            val fc = img.optInt("frameCount", 1)
            if (animated && fc <= 1) continue
            if (!animated && fc != 1) continue
            byScale[img.optInt("scale")] = img
        }
        fun fits(img: JSONObject): Boolean {
            val w = img.optInt("width", 0)
            val h = img.optInt("height", 0)
            val fc = img.optInt("frameCount", 1).coerceAtLeast(1)
            val size = img.optInt("size", 0)
            return w in 1..512 && h in 1..512 && fc <= 360 && w * h * fc <= Emote.MAX_PIXEL_BUDGET &&
                size in 1..MAX_IMAGE_BYTES && (!animated || fc in 2..360)
        }
        val base = "https://cdn.7tv.app/emote/$id/"
        val ext = if (animated) "gif" else "webp"
        val fullScales = (if (animated) listOf(3, 2, 1) else listOf(4, 3, 2, 1)).filter { s ->
            byScale[s]?.let(::fits) == true
        }
        val full = if (fullScales.isNotEmpty()) fullScales.map { "$base${it}x.$ext" } else defaultRenditions(id, animated)

        val previewScales = if (animated) {
            val m2 = byScale[2]
            val prefer2x = m2 != null && fits(m2) &&
                m2.optInt("size", Int.MAX_VALUE) <= 90_000 &&
                m2.optInt("width", 0) * m2.optInt("height", 0) * m2.optInt("frameCount", 1) <= 512_000
            (if (prefer2x) listOf(2, 1) else listOf(1, 2)).filter { s -> byScale[s]?.let(::fits) == true }
        } else {
            listOf(2, 4, 1).filter { s -> byScale[s]?.let(::fits) == true }
        }
        val preview = if (previewScales.isNotEmpty()) previewScales.map { "$base${it}x.$ext" } else defaultPreviewRenditions(id, animated)
        return full to preview
    }

    fun cachedSearch(query: String, page: Int): Page? {
        val hit = pageCache[SearchKey(query, page)] ?: return null
        return if (System.currentTimeMillis() - hit.storedAtMs < SEARCH_MEMORY_TTL_MS) hit.page else null
    }

    fun cachedImage(emote: CatalogEmote): Emote? = images[emote.id]

    fun cachedPreview(emote: CatalogEmote): Emote? {
        images[emote.id]?.let { return it }
        for (url in emote.previewRenditions) {
            images[url]?.let { return it }
        }
        return null
    }

    suspend fun search(query: String, page: Int): Page? {
        cachedSearch(query, page)?.let { return it }
        val key = SearchKey(query, page)

        // Default anonymous top catalog page 1 can load instantly from device disk cache.
        if (query.isEmpty() && page == 1) {
            val diskHit = withContext(Dispatchers.IO) { diskCache.readCatalog(CATALOG_DISK_TTL_MS) }
            if (diskHit != null) {
                val decoded = try {
                    decode(diskHit.first.decodeToString())
                } catch (_: JSONException) {
                    null
                }
                if (decoded != null) {
                    pageCache.put(key, CachedPage(decoded, System.currentTimeMillis()))
                    if (diskHit.second) {
                        // Revalidates even once every caller left, sharing any request already running.
                        backgroundScope.launch { searchLoads.load(key) { fetchSearchFromNetwork(query, page) } }
                    }
                    return decoded
                }
            }
        }

        return searchLoads.load(key) { fetchSearchFromNetwork(query, page) }
    }

    private val cdnPreconnected = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun preconnectCdnIfNeeded() {
        if (!cdnPreconnected.compareAndSet(false, true)) return
        backgroundScope.launch {
            try {
                val req = Request.Builder().url("https://cdn.7tv.app/").head().build()
                http.newCall(req).execute().close()
            } catch (_: IOException) {
            }
        }
    }

    private suspend fun fetchSearchFromNetwork(query: String, page: Int): Page? = withContext(Dispatchers.IO) {
        preconnectCdnIfNeeded()
        val variables = JSONObject().put("query", query).put("page", page)
        val body = JSONObject().put("query", document).put("variables", variables).toString()
        try {
            val raw = fetch("https://api.7tv.app/v4/gql", body, limit = MAX_JSON_BYTES)
            val decoded = decode(raw.decodeToString())
            pageCache.put(SearchKey(query, page), CachedPage(decoded, System.currentTimeMillis()))
            if (query.isEmpty() && page == 1) {
                backgroundScope.launch { diskCache.writeCatalog(raw) }
            }
            decoded
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    /** Full-resolution emote for canvas placement and export. */
    suspend fun image(emote: CatalogEmote): Emote? =
        load(cacheKey = emote.id, renditions = emote.renditions, animated = emote.animated, id = emote.id)

    /**
     * Lighter rendition for 64dp picker grid tiles; reuses full-res cache if already loaded.
     * [onFirstFrame] receives an animated preview's first frame as soon as it decodes,
     * before the remaining frames.
     */
    suspend fun preview(emote: CatalogEmote, onFirstFrame: ((Emote) -> Unit)? = null): Emote? {
        images[emote.id]?.let { return it }
        val key = emote.previewRenditions.firstOrNull() ?: emote.id
        return load(
            cacheKey = key, renditions = emote.previewRenditions, animated = emote.animated, id = emote.id,
            onFirstFrame = onFirstFrame,
        )
    }

    /** Every caller of one key shares one fetch and decode ([SharedLoads]). */
    private suspend fun load(
        cacheKey: String, renditions: List<String>, animated: Boolean, id: String,
        onFirstFrame: ((Emote) -> Unit)? = null,
    ): Emote? {
        images[cacheKey]?.let { return it }
        return imageLoads.load(cacheKey, onFirstFrame) { publishFirstFrame ->
            fetchAndDecode(cacheKey, renditions, animated, id, publishFirstFrame)
        }
    }

    private suspend fun fetchAndDecode(
        cacheKey: String, renditions: List<String>, animated: Boolean, id: String,
        publishFirstFrame: (Emote) -> Unit,
    ): Emote? {
        // The still is display-only: never cached, so exports always get every frame.
        // Check each quality in order so a cached preview cannot displace the export rendition.
        for (url in renditions) {
            currentCoroutineContext().ensureActive()
            val diskKey = diskKey(id, url.substringAfterLast('/'))
            val cachedBytes = withContext(Dispatchers.IO) { diskCache.readEmote(diskKey) }
            if (cachedBytes != null) {
                val decoded = withContext(decodeDispatcher) {
                    val context = coroutineContext
                    Emote.decode(cachedBytes, animated, context::ensureActive, publishFirstFrame)
                }
                if (decoded != null) {
                    images.put(cacheKey, decoded)
                    return decoded
                }
            }
            val bytes = try {
                fetch(url, limit = MAX_IMAGE_BYTES)
            } catch (_: OversizedResponse) {
                null
            } catch (_: IOException) {
                IO_FAILED
            }
            if (bytes === IO_FAILED) return null
            if (bytes == null) continue
            currentCoroutineContext().ensureActive()
            val emote = withContext(decodeDispatcher) {
                // Stops between frames once every caller left (SharedLoads cancels the load).
                val context = coroutineContext
                Emote.decode(bytes, animated, context::ensureActive, publishFirstFrame)
            } ?: continue
            images.put(cacheKey, emote)
            backgroundScope.launch { diskCache.writeEmote(diskKey, bytes) }
            return emote
        }
        return null
    }

    suspend fun prefetchPreviews(emotes: List<CatalogEmote>) = coroutineScope {
        emotes.filter { cachedPreview(it) == null }
            .map { emote -> async(Dispatchers.IO) { preview(emote) } }
            .awaitAll()
    }

    /** Clears only in-memory caches (keeping device disk cache intact — simulates fresh app launch). */
    internal fun clearMemoryCache() {
        images.evictAll()
        pageCache.evictAll()
    }

    /** Clears both memory and device disk caches (simulates cold first install). */
    internal fun clearAllCaches() {
        clearMemoryCache()
        diskCache.clearAll()
    }

    private fun diskKey(id: String, fileName: String) = "em_${id}_$fileName"

    private val IO_FAILED = ByteArray(0)

    /** Every catalog and emote transfer. Tests replace it to hold or count transfers. */
    @Volatile
    internal var transfer: suspend (Request, Int) -> ByteArray = { request, limit -> http.download(request, limit) }

    private suspend fun fetch(url: String, body: String? = null, limit: Int = MAX_JSON_BYTES): ByteArray {
        val builder = Request.Builder().url(url)
        if (body != null) {
            builder.post(body.toRequestBody(jsonMediaType))
        }
        return transfer(builder.build(), limit)
    }

    private class DiskCache(val directory: File) {
        private val writes = AtomicInteger(0)

        fun readCatalog(ttlMs: Long): Pair<ByteArray, Boolean>? {
            val file = File(directory, CATALOG_FILE)
            if (!file.isFile) return null
            val age = System.currentTimeMillis() - file.lastModified()
            if (age > DISK_RETENTION_MS) return null
            return try {
                file.readBytes() to (age > ttlMs)
            } catch (_: IOException) {
                null
            }
        }

        fun writeCatalog(bytes: ByteArray) {
            writeAtomically(File(directory, CATALOG_FILE), bytes)
        }

        fun readEmote(key: String): ByteArray? {
            val file = File(directory, key)
            if (!file.isFile) return null
            val now = System.currentTimeMillis()
            if (now - file.lastModified() > 86_400_000L) {
                file.setLastModified(now)
            }
            return try {
                file.readBytes()
            } catch (_: IOException) {
                null
            }
        }

        fun writeEmote(key: String, bytes: ByteArray) {
            writeAtomically(File(directory, key), bytes)
            if (writes.incrementAndGet() % 24 == 0) pruneIfNeeded()
        }

        fun clearAll() {
            directory.deleteRecursively()
        }

        fun pruneIfNeeded() {
            val files = directory.listFiles() ?: return
            val now = System.currentTimeMillis()
            val kept = ArrayList<File>(files.size)
            var total = 0L
            for (file in files) {
                if (!file.isFile) continue
                if (now - file.lastModified() > DISK_RETENTION_MS) {
                    file.delete()
                } else {
                    kept.add(file)
                    total += file.length()
                }
            }
            if (total <= MAX_DISK_BYTES) return
            kept.sortBy { it.lastModified() }
            val target = (MAX_DISK_BYTES * 3L) / 4L
            for (file in kept) {
                if (total <= target) break
                val len = file.length()
                if (file.delete()) total -= len
            }
        }

        private fun writeAtomically(target: File, bytes: ByteArray) {
            try {
                if (!directory.isDirectory) directory.mkdirs()
                val tmp = File(directory, "${target.name}.${Thread.currentThread().id}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                    tmp.delete()
                }
            } catch (_: IOException) {
            }
        }

        private companion object {
            const val CATALOG_FILE = "catalog_top_p1.json"
        }
    }
}

/**
 * Start reading and decoding on the tap, while Compose builds the sheet. The search lives
 * until the picker closes or its popular results leave; their previews prefetch in [Results].
 */
@Composable
internal fun rememberEmotePicker(onPick: (BitmapEmote) -> Unit): () -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf<Deferred<SevenTV.Page?>?>(null) }
    opening?.let { popular ->
        val close = { popular.cancel(); opening = null }
        SevenTVPicker(popular, onPick = { close(); onPick(it) }, onDismiss = close)
    }
    return remember(context, scope) {
        {
            if (opening == null) {
                opening = scope.async(Dispatchers.IO) {
                    SevenTV.installCache(context)
                    SevenTV.search("", 1)
                }
            }
        }
    }
}

/**
 * The popular page the tap started loading. Waiting results that leave (the query changed)
 * abandon it, so it never competes with the new query; an abandoned one searches again.
 */
private suspend fun awaitOpening(popular: Deferred<SevenTV.Page?>): SevenTV.Page? {
    if (popular.isCancelled) return SevenTV.search("", 1)
    try {
        return popular.await()
    } finally {
        popular.cancel()
    }
}

@Composable
private fun SevenTVPicker(popular: Deferred<SevenTV.Page?>, onPick: (BitmapEmote) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        var query by remember { mutableStateOf("") }
        val focus = LocalFocusManager.current
        Column(Modifier.fillMaxHeight(0.9f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.seven_tv_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, stringResource(android.R.string.cancel))
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(64) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.seven_tv_search)) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            )
            Text(stringResource(R.string.seven_tv_privacy), style = MaterialTheme.typography.bodySmall)
            key(query.trim()) { Results(query.trim(), popular, onPick) }
        }
    }
}

private enum class Phase { Loading, Failed, More, End }

@Composable
private fun Results(query: String, popular: Deferred<SevenTV.Page?>, onPick: (BitmapEmote) -> Unit) {
    val initial = remember(query) { SevenTV.cachedSearch(query, 1) }
    var page by remember { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var phase by remember {
        mutableStateOf(
            when {
                initial == null -> Phase.Loading
                1 < initial.pageCount -> Phase.More
                else -> Phase.End
            },
        )
    }
    var emotes by remember { mutableStateOf(initial?.emotes ?: emptyList()) }
    // One shared 30Hz clock read ONLY in draw phase drives every animated tile with zero recompositions.
    var clockMs by remember { mutableLongStateOf(0L) }
    val hasAnimated = remember(emotes) { emotes.any { it.animated } }
    if (hasAnimated) {
        LaunchedEffect(Unit) {
            val start = withFrameMillis { it } - clockMs
            while (true) {
                withFrameMillis { now ->
                    val next = now - start
                    if (next - clockMs >= 30L) clockMs = next
                }
            }
        }
    }
    LaunchedEffect(page, retry) {
        val cached = SevenTV.cachedSearch(query, page)
        if (cached == null) {
            phase = Phase.Loading
            if (page == 1 && query.isNotEmpty()) delay(180)
        }
        val opening = query.isEmpty() && page == 1 && retry == 0
        val result = if (opening) cached ?: awaitOpening(popular) else SevenTV.search(query, page)
        if (result == null) {
            Observability.record(TelemetryRecord.mediaFailure("search emotes"))
            phase = Phase.Failed
        } else {
            val combined = (emotes + result.emotes).distinctBy { it.id }
            emotes = combined
            phase = if (page < result.pageCount) Phase.More else Phase.End
            // Cancelled with these results; tiles still waiting keep their shared loads.
            launch(Dispatchers.IO) { SevenTV.prefetchPreviews(result.emotes.take(SevenTV.PREVIEW_COUNT)) }
        }
    }
    BoxWithConstraints {
        val columns = ((maxWidth + 8.dp) / 82.dp).toInt().coerceAtLeast(1)
        val count = gridCount(emotes.size, columns, phase == Phase.More || phase == Phase.Loading)
        val grid = rememberLazyGridState()
        // Carry incomplete rows forward. Fetch again while the viewport still
        // reaches the last two rows, even after a filtered or duplicate page.
        LaunchedEffect(phase, count, columns, page) {
            if (phase != Phase.More) return@LaunchedEffect
            snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                .first { it >= count - 2 * columns || count == 0 }
            phase = Phase.Loading
            page++
        }
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Fixed(columns),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(count, key = { emotes[it].id }) { Tile(emotes[it], clock = { clockMs }, onPick = onPick) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    when (phase) {
                        Phase.Loading -> LoadingIndicator()
                        Phase.Failed -> {
                            Text(stringResource(R.string.seven_tv_failure))
                            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.seven_tv_retry)) }
                        }
                        Phase.More -> Unit
                        Phase.End -> if (emotes.isEmpty()) Text(stringResource(R.string.seven_tv_empty))
                    }
                }
            }
        }
    }
}

internal fun gridCount(available: Int, columns: Int, hasMore: Boolean): Int =
    if (hasMore) available - available % columns else available

/** The review owns the load, so closing the picker never cancels a selection.
 * Moving, resizing and undo share the result without editing the markup history. */
internal class EmoteUpgrade(val item: SevenTV.CatalogEmote, private val tile: TileImage) {
    var resolved by mutableStateOf<Emote?>(null)
        private set

    suspend fun resolve(): Emote? {
        resolved?.let { return it }
        val full = SevenTV.image(item)
        val complete = tile.placement(full) ?: SevenTV.preview(item)
        if (complete != null) resolved = complete
        return complete
    }
}

/** What a picker tile shows. Only [Ready] may stand in for a full image that failed to load. */
internal sealed interface TileImage {
    data object Loading : TileImage
    data object Failed : TileImage

    /** An animated emote's first frame is temporary and never used for export. */
    data class FirstFrame(val still: Emote) : TileImage

    /** A complete preview: animated emotes keep every frame. */
    data class Ready(val preview: Emote) : TileImage

    val shown: Emote?
        get() = when (this) {
            is FirstFrame -> still
            is Ready -> preview
            Loading, Failed -> null
        }

    /** Only complete animations are eligible for export. */
    fun placement(full: Emote?): Emote? = full ?: (this as? Ready)?.preview
}

@Composable
private fun Tile(emote: SevenTV.CatalogEmote, clock: () -> Long, onPick: (BitmapEmote) -> Unit) {
    var image by remember(emote.id) {
        mutableStateOf<TileImage>(SevenTV.cachedPreview(emote)?.let(TileImage::Ready) ?: TileImage.Loading)
    }
    var retry by remember(emote.id) { mutableIntStateOf(0) }
    LaunchedEffect(emote.id, retry) {
        if (image is TileImage.Ready) return@LaunchedEffect
        if (image is TileImage.Failed) image = TileImage.Loading
        val loaded = SevenTV.preview(emote) { still ->
            if (image == TileImage.Loading) image = TileImage.FirstFrame(still)
        }
        // A first frame already shown stays visible if the rest fails, but stays a still.
        image = loaded?.let(TileImage::Ready) ?: image.takeIf { it is TileImage.FirstFrame } ?: TileImage.Failed
    }
    val placeholderColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(role = Role.Button, enabled = image != TileImage.Loading) {
            if (image == TileImage.Failed) {
                retry++
                return@clickable
            }
            val cached = SevenTV.cachedImage(emote)
            val shown = cached ?: image.shown ?: return@clickable
            onPick(BitmapEmote(shown, upgrade = if (cached == null) EmoteUpgrade(emote, image) else null))
        },
    ) {
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            val current = image.shown
            val failed = image == TileImage.Failed
            if (current != null) {
                // Draw-only frame updates: reading `clock()` here invalidates draw, never composition.
                Canvas(Modifier.size(64.dp)) {
                    val img = current.imageBitmap(if (current.animated) clock() else 0L)
                    val scale = min(size.width / img.width, size.height / img.height)
                    val dstW = (img.width * scale).roundToInt().coerceAtLeast(1)
                    val dstH = (img.height * scale).roundToInt().coerceAtLeast(1)
                    val left = ((size.width - dstW) / 2f).roundToInt()
                    val top = ((size.height - dstH) / 2f).roundToInt()
                    drawImage(img, dstOffset = IntOffset(left, top), dstSize = IntSize(dstW, dstH))
                }
            } else if (failed) {
                Icon(Icons.Rounded.Refresh, stringResource(R.string.seven_tv_retry))
            } else {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(placeholderColor))
            }
        }
        Text(emote.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
    }
}
