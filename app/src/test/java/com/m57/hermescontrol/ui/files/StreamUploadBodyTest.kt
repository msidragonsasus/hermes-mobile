package com.m57.hermescontrol.ui.files

import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class StreamUploadBodyTest {
    @Test
    fun opensLazilyAndClosesEachUploadAttempt() {
        var opens = 0
        var closes = 0
        val mime = "application/octet-stream".toMediaType()
        val body =
            StreamUploadBody(mime) {
                opens++
                object : ByteArrayInputStream("example".encodeToByteArray()) {
                    override fun close() {
                        closes++
                        super.close()
                    }
                }
            }
        assertEquals(mime, body.contentType())
        assertEquals(0, opens)
        repeat(2) {
            val sink = Buffer()
            body.writeTo(sink)
            assertEquals("example", sink.readUtf8())
        }
        assertEquals(2, opens)
        assertEquals(2, closes)
    }
}
