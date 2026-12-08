package whisp.chat.testing

import org.json.JSONArray
import org.json.JSONObject
import whisp.chat.core.Account
import whisp.chat.core.BlockedUser
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.DiscordCosmetics
import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.FriendRequest
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupMember
import whisp.chat.core.GroupMemberAvatar
import whisp.chat.core.GroupSummary
import whisp.chat.core.GuildTag
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.PendingSendState
import whisp.chat.core.RecipientDelivery
import whisp.chat.core.RecipientStatus
import whisp.chat.core.RegisteredDevice
import whisp.chat.core.Relationship
import whisp.chat.core.UserSearchResult
import java.io.File
import java.time.Instant

/**
 * The shared snapshot fixture (content-contract.md section 14), read from
 * docs/native/fixtures.json, the same file iOS PreviewData mirrors: one fake
 * account, roster, groups and clock, so both apps' renders of a screen show the
 * same content. Robolectric tests only (it uses the platform's org.json).
 */
object Fixture {
    private val json: JSONObject by lazy {
        // Unit tests run from the app module; the fixture lives at the repo root.
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/native/fixtures.json") }
            .first { it.isFile }
        JSONObject(file.readText())
    }

    val now: Instant by lazy { Instant.parse(json.getString("clock")) }

    private fun at(seconds: Long): Instant = now.plusSeconds(seconds)

    val account: Account by lazy {
        val a = json.getJSONObject("account")
        Account(a.getString("id"), a.getString("name"), null, a.getString("username"))
    }

    val friends: List<Friend> by lazy {
        json.getJSONArray("friends").objects().map { f ->
            Friend(
                id = f.getString("id"),
                name = f.getString("name"),
                imageUrl = null,
                streak = f.getInt("streak").toUInt(),
                streakExpiresAt = f.optLongOrNull("streakEndsAt")?.let(::at),
                unreadCount = f.optInt("unread", 0).toUInt(),
                activity = f.optJSONObject("activity")?.let(::activity),
                encryptionReady = f.optBoolean("encryptionReady", true),
            )
        }
    }

    private fun activity(a: JSONObject): FriendActivity = when (val kind = a.getString("kind")) {
        "received" -> FriendActivity.Received(media(a), at(a.getLong("at")), a.getBoolean("unread"))
        "sent" -> FriendActivity.Sent(media(a), at(a.getLong("at")), a.getBoolean("opened"))
        "sending" -> FriendActivity.Sending(media(a) ?: MediaKind.PHOTO, pending(a.getString("state")))
        "failed" -> FriendActivity.SendFailed(media(a) ?: MediaKind.PHOTO, failure(a.getString("failure")))
        else -> error("fixtures.json: unknown activity kind '$kind'")
    }

    private fun pending(state: String) = when (state) {
        "uploading" -> PendingSendState.UPLOADING
        "retrying" -> PendingSendState.RETRYING
        "blocked" -> PendingSendState.BLOCKED
        else -> error("fixtures.json: unknown sending state '$state'")
    }

    private fun media(o: JSONObject): MediaKind? = when (o.optString("media")) {
        "photo" -> MediaKind.PHOTO
        "video" -> MediaKind.VIDEO
        else -> null
    }

    /** "deviceUnavailable" to DEVICE_UNAVAILABLE. */
    private fun failure(name: String): FailureReason =
        FailureReason.valueOf(name.replace(Regex("([A-Z])"), "_$1").uppercase())

    fun nameOf(id: String): String? = friends.firstOrNull { it.id == id }?.name
        ?: account.name.takeIf { id == account.id }

    val inbox: List<InboxItem> by lazy {
        json.getJSONArray("inbox").objects().map { i ->
            val id = i.getString("deliveryId")
            InboxItem(id, "m$id", i.getString("senderId"), nameOf(i.getString("senderId")), at(i.getLong("at")), media(i))
        }
    }

    val outbox: List<OutboxItem> by lazy {
        json.getJSONArray("outbox").objects().map { o ->
            val to = o.optJSONArray("to")?.strings().orEmpty()
            val skipped = o.optJSONArray("skipped")?.strings().orEmpty()
            val status = when (val s = o.getString("status")) {
                "sending" -> OutboxStatus.Sending(null)
                "paused" -> OutboxStatus.Blocked("fixture", failure(o.getString("failure")))
                "failed" -> OutboxStatus.Failed("fixture", failure(o.getString("failure")))
                "sent" -> OutboxStatus.Sent
                else -> error("fixtures.json: unknown outbox status '$s'")
            }
            OutboxItem(
                o.getString("jobId"), media(o) ?: MediaKind.PHOTO, to, at(o.getLong("at")), status,
                groupId = o.optString("group").ifEmpty { null },
                recipients = if (status == OutboxStatus.Sent) {
                    to.map { RecipientDelivery(it, if (it in skipped) RecipientStatus.SKIPPED else RecipientStatus.DELIVERED) }
                } else {
                    emptyList()
                },
            )
        }
    }

    val requests: List<FriendRequest> by lazy {
        json.getJSONArray("requests").objects().map { FriendRequest(it.getString("requestId"), it.getString("fromUserId"), it.getString("fromName")) }
    }

    val directory: List<UserSearchResult> by lazy {
        json.getJSONArray("directory").objects().map { u ->
            val relationship = when (val r = u.getString("relationship")) {
                "none" -> Relationship.NONE
                "friend" -> Relationship.FRIEND
                "requestPending" -> Relationship.REQUEST_PENDING
                else -> error("fixtures.json: unknown relationship '$r'")
            }
            UserSearchResult(u.getString("id"), u.getString("name"), null, relationship)
        }
    }

    private val groupJson: List<JSONObject> by lazy { json.getJSONArray("groups").objects() }

    val groups: List<GroupSummary> by lazy {
        groupJson.map { g ->
            val members = g.getJSONArray("members").strings()
            GroupSummary(
                g.getString("id"), g.getString("name"), members.size.toUInt(),
                members.map { GroupMemberAvatar(it, null, nameOf(it)) },
                g.optLongOrNull("lastMessageAt")?.let(::at), g.getBoolean("lastSentByMe"), g.optInt("unread", 0).toUInt(),
            )
        }
    }

    val groupDetails: Map<String, GroupDetails> by lazy {
        groupJson.associate { g ->
            val members = g.getJSONArray("members").strings().map { GroupMember(it, nameOf(it).orEmpty(), null, null) }
            g.getString("id") to GroupDetails(g.getString("id"), g.getString("name"), g.getString("createdBy"), members)
        }
    }

    /** How each group is protected; groups without an entry are post-quantum. */
    fun groupEncryption(groupId: String): ConversationEncryption {
        val e = groupJson.first { it.getString("id") == groupId }.optJSONObject("encryption") ?: return ConversationEncryption.PostQuantum
        return when (val kind = e.getString("kind")) {
            "downgraded" -> ConversationEncryption.Downgraded(e.getJSONArray("classical").strings())
            else -> error("fixtures.json: unknown encryption '$kind'")
        }
    }

    val groupInbox: List<InboxItem> by lazy {
        json.getJSONArray("groupInbox").objects().map { i ->
            val id = i.getString("deliveryId")
            InboxItem(id, "m$id", i.getString("senderId"), nameOf(i.getString("senderId")), at(i.getLong("at")), media(i), i.getString("groupId"))
        }
    }

    val blocked: List<BlockedUser> by lazy {
        json.getJSONArray("blocked").objects().map { BlockedUser(it.getString("id"), it.getString("name"), null) }
    }

    val devices: List<RegisteredDevice> by lazy {
        json.getJSONArray("devices").objects().map { d ->
            RegisteredDevice(d.getString("id"), d.optString("name").ifEmpty { null }, at(d.getLong("at")), d.getBoolean("current"))
        }
    }

    /** The viewer state both apps render: the sender and the deliveries queued from them. */
    val viewerSender: String by lazy { json.getJSONObject("viewer").getString("sender") }
    val viewerDeliveries: List<String> by lazy { json.getJSONObject("viewer").getJSONArray("deliveries").strings() }

    /** Discord cosmetics for the account and u-maya (Profile, friend profile), as iOS PreviewData has them. */
    fun cosmetics(userId: String): DiscordCosmetics {
        val c = json.getJSONObject("cosmetics").getJSONObject(userId)
        return DiscordCosmetics(
            bannerUrl = null,
            accentColor = c.getString("accentColor").removePrefix("#").toUInt(16),
            avatarDecorationUrl = null,
            guildTag = GuildTag(c.getString("guildTag"), null),
            nameplateUrl = null,
            badges = c.getJSONArray("badges").strings(),
            lastSyncedAt = now,
        )
    }

    /** The caption editor's captions: text and height (0 top to 1 bottom). */
    val cameraCaptions: List<Pair<String, Float>> by lazy {
        json.getJSONObject("camera").getJSONArray("captions").objects().map { it.getString("text") to it.getDouble("y").toFloat() }
    }

    /** The group the camera replies to. */
    val cameraReplyTarget: String by lazy { json.getJSONObject("camera").getString("replyTarget") }

    val notificationPreferences: NotificationPreferences by lazy {
        val n = json.getJSONObject("notificationPrefs")
        NotificationPreferences(messages = n.getBoolean("messages"), friendActivity = n.getBoolean("friendActivity"))
    }

    fun friend(id: String): Friend = friends.first { it.id == id }

    fun group(id: String): GroupSummary = groups.first { it.id == id }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    private fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) getLong(key) else null
}
