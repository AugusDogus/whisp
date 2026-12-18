package whisp.chat.observability

import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import whisp.chat.core.CoreException
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientDelivery
import whisp.chat.core.RecipientStatus
import whisp.chat.observability.TelemetryRecord.Delivery.BREADCRUMB
import whisp.chat.observability.TelemetryRecord.Delivery.EVENT

class TelemetryRecordTest {
    @Test
    fun `network tags only use known transport categories`() {
        val known = TelemetryRecord.actionFailure(CoreException.Network("the connection failed"), "beginSignIn")
        assertEquals("connect", known.data["transport"])
        val unknown = TelemetryRecord.actionFailure(CoreException.Network("private"), "beginSignIn")
        assertFalse("transport" in unknown.data)
        assertFalse(unknown.toString().contains("private"))
    }

    @Test
    fun `direct action outages are reported once per burst`() {
        val offline = CoreException.Network("private")
        val failure = TelemetryRecord.actionFailure(offline, "sign in")
        assertEquals(EVENT, failure.delivery)
        assertEquals(BREADCRUMB, TelemetryRecord.coreError(offline).delivery)
        val welcome = TelemetryRecord.viewerFailure(CoreException.ProtocolFailure("Welcome validation", "private"))
        assertEquals("keys", welcome.data["stage"])
        val recent = RecentReports()
        assertTrue(recent.accept(failure, 0L))
        assertFalse(recent.accept(failure, 16_000_000_000L))
        assertTrue(recent.accept(welcome, 16_000_000_000L))
        assertTrue(recent.accept(failure, 30_000_000_000L))
        listOf("body", "messageId", "delivery_id", "jobId", "filePath", "search").forEach {
            assertTrue(TelemetryScrubber.isSensitive(it))
        }
    }

    @Test
    fun `viewer decryption and delivery failures stay distinct after Sentry scrubbing`() {
        val diagnostic = "https://example.org/private?signature=test"
        val decrypt = TelemetryRecord.viewerFailure(CoreException.ProtocolFailure("attachment authentication", diagnostic))
        val authorize = TelemetryRecord.viewerFailure(CoreException.Server("mls.delivery", 503u, diagnostic, null))
        assertEquals(EVENT, decrypt.delivery)
        assertEquals("decrypt", CrashReporting.scrub(CrashReporting.event(decrypt)).getTag("stage"))
        assertEquals("authorize", authorize.data["stage"])
        assertFalse(decrypt.fingerprint == authorize.fingerprint)
        assertFalse(decrypt.toString().contains("example.org"))
    }

    @Test
    fun `server errors keep operation, status and failure but never the reason text`() {
        val record = TelemetryRecord.coreError(
            CoreException.Server(
                operation = "mls.open",
                status = 409u,
                reason = "delivery 0b5e1f9a-1c2d-4e5f-8a9b-0c1d2e3f4a5b for ana@example.com was viewed",
                failure = FailureReason.ALREADY_VIEWED,
            ),
            action = "open whisp",
        )
        assertEquals(BREADCRUMB, record.delivery)
        assertEquals("CoreError.Server", record.message)
        assertEquals(
            mapOf(
                "action" to "open whisp",
                "operation" to "mls.open",
                "status" to "409",
                "failure" to "already_viewed",
                "error" to "Server",
            ),
            record.data,
        )
        val everything = record.data.values + record.message + record.fingerprint
        assertFalse(everything.any { it.contains("ana@") || it.contains("0b5e1f9a") })
    }

    @Test
    fun `unexpected server answers are events, outages and domain reasons are breadcrumbs`() {
        fun server(status: Int, failure: FailureReason? = null) =
            TelemetryRecord.coreError(CoreException.Server("friends.list", status.toUShort(), "x", failure)).delivery
        assertEquals(EVENT, server(400))
        assertEquals(EVENT, server(404))
        assertEquals(BREADCRUMB, server(503))
        assertEquals(BREADCRUMB, server(429))
        assertEquals(BREADCRUMB, server(409, FailureReason.RECIPIENT_UPDATE_REQUIRED))
    }

    @Test
    fun `every core error case maps to a fixed kind without its free text`() {
        val secret = "token=abc ana@example.com"
        val cases = mapOf(
            CoreException.NotSignedIn() to ("NotSignedIn" to BREADCRUMB),
            CoreException.Unauthorized() to ("Unauthorized" to BREADCRUMB),
            CoreException.Network(secret) to ("Network" to BREADCRUMB),
            CoreException.SignInFailed(secret) to ("SignInFailed" to EVENT),
            CoreException.ProtocolFailure("mls.process", secret) to ("ProtocolFailure" to EVENT),
            CoreException.Storage("send journal", secret) to ("Storage" to EVENT),
            CoreException.ProtectedDataUnavailable() to ("ProtectedDataUnavailable" to BREADCRUMB),
            CoreException.AccountChanged("refresh inbox") to ("AccountChanged" to BREADCRUMB),
            CoreException.InvalidInput("recipientIds", secret) to ("InvalidInput" to EVENT),
            CoreException.NotFound(secret) to ("NotFound" to BREADCRUMB),
            CoreException.NotImplemented("groups.rename") to ("NotImplemented" to EVENT),
        )
        for ((error, expected) in cases) {
            val record = TelemetryRecord.coreError(error)
            assertEquals("CoreError.${expected.first}", record.message)
            assertEquals(expected.second, record.delivery)
            assertEquals(expected.first, record.data["error"])
            assertFalse(record.toString(), record.toString().contains("abc") || record.toString().contains("ana@"))
        }
    }

    @Test
    fun `the pending import refusal is a warning breadcrumb, other protocol failures stay events`() {
        // The expected "Finishing your upgrade" state, not a bug: it must not file an error event.
        val record = TelemetryRecord.coreError(CoreException.ProtocolFailure("encryption setup", "x"), action = "send whisp")
        assertEquals(BREADCRUMB, record.delivery)
        assertEquals(TelemetryRecord.Level.WARNING, record.level)
        assertEquals("encryption setup", record.data["operation"])
        assertEquals(EVENT, TelemetryRecord.coreError(CoreException.ProtocolFailure("mls.process", "x")).delivery)
    }

    @Test
    fun `operation names are scrubbed in case one embeds a value`() {
        val record = TelemetryRecord.coreError(CoreException.Storage("write ana@example.com", "x"))
        assertEquals("write [email]", record.data["operation"])
    }

    @Test
    fun `other errors keep only their class`() {
        val record = TelemetryRecord.error(IOException("/data/user/0/whisp.chat/cache/ana.jpg"), "compress")
        assertEquals(EVENT, record.delivery)
        assertEquals(mapOf("error" to "java.io.IOException", "action" to "compress"), record.data)
        assertFalse(record.toString().contains("ana.jpg"))
    }

    private fun item(
        id: String,
        status: OutboxStatus,
        recipients: List<RecipientDelivery> = emptyList(),
        groupId: String? = null,
    ) = OutboxItem(id, MediaKind.VIDEO, listOf("u1", "u2"), Instant.EPOCH, status, groupId, recipients)

    @Test
    fun `outbox telemetry reports each new failure once and ignores the first snapshot`() {
        val telemetry = OutboxTelemetry()
        val oldFailure = item("old", OutboxStatus.Failed("x", FailureReason.EXPIRED))
        assertTrue(telemetry.records(listOf(oldFailure)).isEmpty())

        val sending = item("job", OutboxStatus.Sending(null))
        assertTrue(telemetry.records(listOf(oldFailure, sending)).isEmpty())

        val failed = item("job", OutboxStatus.Failed("disk full at /data/x", FailureReason.STORAGE))
        val records = telemetry.records(listOf(oldFailure, failed))
        assertEquals(1, records.size)
        val record = records.single()
        assertEquals(EVENT, record.delivery)
        assertEquals("Send failed", record.message)
        assertEquals(
            mapOf("media_kind" to "video", "target" to "friends", "recipient_count" to "2", "failure" to "storage"),
            record.data,
        )
        assertFalse(record.toString().contains("job") || record.toString().contains("/data"))

        assertTrue(telemetry.records(listOf(oldFailure, failed)).isEmpty())
    }

    @Test
    fun `blocked sends and skipped recipients are breadcrumbs`() {
        val telemetry = OutboxTelemetry()
        telemetry.records(emptyList())
        val records = telemetry.records(
            listOf(
                item("a", OutboxStatus.Blocked("x", FailureReason.SHARING_RESTRICTED), groupId = "g"),
                item(
                    "b",
                    OutboxStatus.Sent,
                    listOf(
                        RecipientDelivery("u1", RecipientStatus.DELIVERED),
                        RecipientDelivery("u2", RecipientStatus.SKIPPED),
                    ),
                ),
                item("c", OutboxStatus.Sent, listOf(RecipientDelivery("u1", RecipientStatus.DELIVERED))),
                item("d", OutboxStatus.Failed("x", FailureReason.RECIPIENT_UPDATE_REQUIRED)),
            ),
        )
        assertEquals(listOf("Send blocked", "Send skipped recipients", "Send failed"), records.map { it.message })
        assertTrue(records.all { it.delivery == BREADCRUMB })
        assertEquals("group", records[0].data["target"])
        assertEquals("1", records[1].data["skipped_count"])
        assertEquals("recipient_update_required", records[2].data["failure"])
    }
}
