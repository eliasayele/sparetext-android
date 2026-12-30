package dev.sparetext.gateway

import java.time.Instant
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayTest {
    @Test
    fun `a long text is sent and delivered only when every part is`() {
        var p = Progress(parts = 2)
        p = p.after(Answer.PartSent)
        assertEquals("sending", p.status)
        p = p.after(Answer.PartSent)
        assertEquals("sent", p.status)
        p = p.after(Answer.PartDelivered)
        assertEquals("sent", p.status)
        assertEquals("delivered", p.after(Answer.PartDelivered).status)
    }

    @Test
    fun `one failed part fails the text and a later answer doesn't bring it back`() {
        val p = Progress(parts = 2).after(Answer.PartSent).after(Answer.Failed("RESULT_ERROR_NO_SERVICE"))
        assertEquals("failed", p.status)
        assertEquals("RESULT_ERROR_NO_SERVICE", p.error)
        assertEquals("failed", p.after(Answer.PartSent).after(Answer.PartDelivered).after(Answer.PartDelivered).status)
    }

    @Test
    fun `a delivery report that overtakes the sent one still counts`() {
        val p = Progress(parts = 1).after(Answer.PartDelivered)
        assertEquals("delivered", p.status)
        assertEquals("delivered", p.after(Answer.PartSent).status)
    }

    @Test
    fun `carrier status codes read as arrived, still trying or failed`() {
        assertEquals(Answer.PartDelivered, Sms.readStatus(0x00, "3gpp"))
        assertNull(Sms.readStatus(0x30, "3gpp"))
        assertEquals(Answer.Failed("DELIVERY_FAILED: TP-Status 0x41"), Sms.readStatus(0x41, "3gpp"))
        assertEquals(Answer.PartDelivered, Sms.readStatus(0, "3gpp2"))
        assertNull(Sms.readStatus(0x02 shl 24, "3gpp2"))
    }

    @Test
    fun `the QR code gives the server and the code`() {
        assertEquals(PairLink("https://sparetext.dev", "K7Q4M2"), Pairing.parse("sparetext://pair?server=https%3A%2F%2Fsparetext.dev&code=k7q4m2"))
        assertNull(Pairing.parse("sparetext://other?code=K7Q4M2"))
        assertNull(Pairing.parse("sparetext://pair?server=http%3A%2F%2Fexample.com&code=K7Q4M2"))
        assertNull(Pairing.parse("not a link"))
    }

    @Test
    fun `server addresses are cleaned and plain http is refused outside this machine`() {
        assertEquals("https://sms.example.com", Pairing.cleanServer(" sms.example.com/ "))
        assertEquals("https://sms.example.com:8443", Pairing.cleanServer("https://sms.example.com:8443/path"))
        assertEquals("http://10.0.2.2:8888", Pairing.cleanServer("http://10.0.2.2:8888"))
        assertNull(Pairing.cleanServer("http://sms.example.com"))
        assertNull(Pairing.cleanServer(""))
    }

    @Test
    fun `an answer with fields this app doesn't know still reads`() {
        val r = wire.decodeFromString<SyncResponse>(
            """{"jobs":[{"id":"msg_1","to":"+12025550123","text":"Hi","createdAt":"2026-12-30T10:00:00Z","attempt":1}],
               "acked":{"results":0,"received":0},"config":{"pollSeconds":60,"sendIntervalMs":1500,"maxBatch":10,"receiveEnabled":true,"new":[1]},
               "device":{"id":"dev_1","name":"Pixel 8","enabled":true},"serverTime":"2026-12-30T10:00:00Z"}""",
        )
        assertEquals("msg_1", r.jobs.single().id)
        assertEquals(1500, r.config.sendIntervalMs)
    }

    @Test
    fun `a sync says only what it knows`() {
        val json = wire.encodeToString(SyncRequest(Status(appVersion = "1.0.0"), listOf(Result("msg_1", "sent", "2026-12-30T10:00:00Z")), want = 5))
        assertTrue(json.contains("\"want\":5"))
        assertFalse(json.contains("null"))
    }

    @Test
    fun `a text past its time is late`() {
        val now = Instant.parse("2026-12-30T10:00:00Z")
        assertTrue(Gateway.isLate("2026-12-30T09:59:59Z", now))
        assertFalse(Gateway.isLate("2026-12-30T10:05:00Z", now))
        assertFalse(Gateway.isLate(null, now))
    }
}
