package whisp.chat.observability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TelemetryScrubberTest {
    private fun assertLeaksNothing(text: String, vararg secrets: String) {
        for (secret in secrets) assertFalse("'$secret' leaked in: $text", text.contains(secret))
    }

    @Test
    fun `emails are replaced`() {
        assertEquals("sent by [email] today", TelemetryScrubber.scrub("sent by ana.b+x@example.co.uk today"))
    }

    @Test
    fun `bearer tokens, cookies and key-value secrets are redacted`() {
        val text = TelemetryScrubber.scrub(
            "Authorization: Bearer abc.DEF-123_xyz Cookie: __Secure-better-auth.session_token=s3cr3tValue; " +
                "token=\"quoted secret\" api_key: phc_live",
        )
        assertLeaksNothing(text, "abc.DEF-123_xyz", "s3cr3tValue", "quoted secret", "phc_live")
        assertEquals("upload with Bearer [redacted]", TelemetryScrubber.scrub("upload with Bearer abc.DEF"))
    }

    @Test
    fun `signed URLs keep only their origin`() {
        val text = TelemetryScrubber.scrub(
            "PUT https://ufs.sh:8443/f/7f1c2d3e?X-Amz-Signature=deadbeef&expires=1 failed",
        )
        assertEquals("PUT https://ufs.sh:8443/[redacted] failed", text)
        assertEquals("https://whisp.chat", TelemetryScrubber.scrubUrl("https://whisp.chat"))
        assertEquals("whisp://[redacted]", TelemetryScrubber.scrubUrl("whisp://auth callback?code=x"))
    }

    @Test
    fun `ids are replaced and ordinary words survive`() {
        val text = TelemetryScrubber.scrub(
            "message 0b5e1f9a-1c2d-4e5f-8a9b-0c1d2e3f4a5b from user Xk29dLmQ81vB0pRz7Wq2 discord 123456789012345678",
        )
        assertEquals("message [id] from user [id] discord [id]", text)
        assertEquals(
            "The whisp server could not complete mls.publish (HTTP 503).",
            TelemetryScrubber.scrub("The whisp server could not complete mls.publish (HTTP 503)."),
        )
    }

    @Test
    fun `maps drop sensitive keys and scrub the rest recursively`() {
        val scrubbed = TelemetryScrubber.scrubMap(
            mapOf(
                "session_token" to "abc",
                "Cookie" to "a=b",
                "name" to "Ana",
                "url" to "https://x.example/a/b?c=d",
                "nested" to mapOf("email" to "a@b.co", "note" to listOf("mail a@b.co")),
                "count" to 3,
            ),
        )
        assertEquals(TelemetryScrubber.REDACTED, scrubbed["session_token"])
        assertEquals(TelemetryScrubber.REDACTED, scrubbed["Cookie"])
        assertEquals(TelemetryScrubber.REDACTED, scrubbed["name"])
        assertEquals("https://x.example/[redacted]", scrubbed["url"])
        assertEquals(mapOf("email" to TelemetryScrubber.REDACTED, "note" to listOf("mail [email]")), scrubbed["nested"])
        assertEquals(3, scrubbed["count"])
    }
}
