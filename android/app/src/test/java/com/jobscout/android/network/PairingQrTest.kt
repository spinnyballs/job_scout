package com.jobscout.android.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingQrTest {

    @Test
    fun readsWhatThePcDraws() {
        // Same string as desktop/tests/test_pairing_qr.py expects the PC to draw.
        val qr = PairingQr.parse("jobscout://pair?v=1&code=012345&port=8765&hosts=192.168.1.50,10.0.0.2")
        assertEquals("012345", qr.code)
        assertEquals(listOf("http://192.168.1.50:8765", "http://10.0.0.2:8765"), qr.urls)
    }

    @Test
    fun toleratesSpacesCaseAndEncoding() {
        val qr = PairingQr.parse("  JOBSCOUT://PAIR/?code=123456&hosts=192.168.1.50%2C%20pc.lan&port=9000 \n")
        assertEquals("123456", qr.code)
        assertEquals(listOf("http://192.168.1.50:9000", "http://pc.lan:9000"), qr.urls)
    }

    @Test
    fun fallsBackToTheDefaultPort() {
        assertEquals(listOf("http://192.168.1.50:8765"), PairingQr.parse("jobscout://pair?code=123456&hosts=192.168.1.50").urls)
        assertEquals(
            listOf("http://192.168.1.50:8765"),
            PairingQr.parse("jobscout://pair?code=123456&port=99999&hosts=192.168.1.50").urls
        )
    }

    @Test
    fun dropsAddressesThatCouldRedirectTheRequest() {
        val qr = PairingQr.parse("jobscout://pair?code=123456&hosts=evil.example/x?,user@host,192.168.1.50,192.168.1.50")
        assertEquals(listOf("http://192.168.1.50:8765"), qr.urls)
    }

    @Test
    fun refusesOtherCodesWithAHelpfulMessage() {
        val notOurs = assertThrows(IllegalArgumentException::class.java) { PairingQr.parse("https://example.com") }
        assertTrue(notOurs.message!!.contains("isn't from Job Scout"))
        assertThrows(IllegalArgumentException::class.java) { PairingQr.parse(null) }
        assertThrows(IllegalArgumentException::class.java) { PairingQr.parse("jobscout://pair") }
        assertThrows(IllegalArgumentException::class.java) { PairingQr.parse("jobscout://pair?code=12345&hosts=10.0.0.2") }
        assertThrows(IllegalArgumentException::class.java) { PairingQr.parse("jobscout://pair?code=123456&hosts=") }
        assertThrows(IllegalArgumentException::class.java) { PairingQr.parse("jobscout://pair?code=%zz&hosts=10.0.0.2") }
        val newer = assertThrows(IllegalArgumentException::class.java) {
            PairingQr.parse("jobscout://pair?v=2&code=123456&hosts=10.0.0.2")
        }
        assertTrue(newer.message!!.contains("newer Job Scout"))
    }
}
