package com.blindassist.app

import com.blindassist.app.ask.AiServerClient
import com.blindassist.app.ask.AiServerClient.StreamEvent
import com.blindassist.app.ask.SentenceQueue
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64

/** The answer arriving one sentence at a time (BlindAssistDevice SharedProtocol/API.md). */
class StreamAnswerTest {

    private fun String.ln() = (this + "\n").toByteArray()

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    // --- Parsing one line -----------------------------------------------------------------------

    @Test
    fun audioLineGivesTheSentenceAndItsWav() {
        val wav = byteArrayOf(82, 73, 70, 70, 1, 2, 3)
        val line = """{"type":"audio","index":2,"text":"前方有一張椅子。","contentType":"audio/wav","audio":"${b64(wav)}"}"""
        val event = AiServerClient.parseStreamEvent(line) as StreamEvent.Audio
        assertEquals(2, event.sentence.index)
        assertEquals("前方有一張椅子。", event.sentence.text)
        assertArrayEquals(wav, event.sentence.wav)
    }

    @Test
    fun doneAndErrorLines() {
        assertTrue(AiServerClient.parseStreamEvent("""{"type":"done","sentenceCount":3}""") is StreamEvent.Done)
        val error = AiServerClient.parseStreamEvent("""{"type":"error","error":"Ollama \"timeout\""}""")
        assertEquals("Ollama \"timeout\"", (error as StreamEvent.Error).message)
    }

    @Test
    fun blankBrokenAndUnknownLinesAreSkipped() {
        assertNull(AiServerClient.parseStreamEvent(""))
        assertNull(AiServerClient.parseStreamEvent("""{"type":"audio","index":1,"text":"x","audio":"!!!not base64"}"""))
        assertNull(AiServerClient.parseStreamEvent("""{"type":"audio","index":1,"text":"x","audio":""}"""))
        assertNull(AiServerClient.parseStreamEvent("""{"type":"progress"}"""))
    }

    @Test
    fun contentTypeKeyIsNotMistakenForType() {
        // "contentType" comes after "type" here; the parser must still find the real "type".
        val line = """{"contentType":"audio/wav","type":"done"}"""
        assertTrue(AiServerClient.parseStreamEvent(line) is StreamEvent.Done)
    }

    @Test
    fun jsonEscapesAreUndone() {
        assertEquals("a\"b\\c\nd中", AiServerClient.jsonString("""{"text":"a\"b\\c\nd中"}""", "text"))
    }

    // --- Order of playback ----------------------------------------------------------------------

    @Test
    fun sentencesPlayInOrderThenFinish() {
        val q = SentenceQueue()
        val a = byteArrayOf(1); val b = byteArrayOf(2)
        q.add(a)
        assertArrayEquals(a, (q.next() as SentenceQueue.Next.Play).wav)
        assertTrue(q.next() is SentenceQueue.Next.Wait)      // the next one is still coming
        q.add(b)
        q.end()
        assertArrayEquals(b, (q.next() as SentenceQueue.Next.Play).wav)
        assertTrue(q.next() is SentenceQueue.Next.Finished)
    }

    @Test
    fun resetDropsTheOldAnswer() {
        val q = SentenceQueue()
        q.add(byteArrayOf(1)); q.end()
        q.reset()
        assertTrue(q.next() is SentenceQueue.Next.Wait)
    }

    // --- Against a real HTTP server -------------------------------------------------------------

    private fun withServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit, test: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/recognize") { ex ->
            ex.requestBody.readBytes()
            handler(ex)
            ex.close()
        }
        server.start()
        try { test("127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }

    @Test
    fun streamingServerSentencesArriveOneByOne() {
        var accept = ""
        val s1 = byteArrayOf(1, 1); val s2 = byteArrayOf(2, 2, 2)
        withServer({ ex ->
            accept = ex.requestHeaders.getFirst("Accept").orEmpty()
            ex.responseHeaders.add("Content-Type", "application/x-ndjson; charset=utf-8")
            ex.sendResponseHeaders(200, 0)   // chunked, like unified_server.py
            val out = ex.responseBody
            out.write("""{"type":"audio","index":1,"text":"一。","contentType":"audio/wav","audio":"${b64(s1)}"}""".ln())
            out.flush()
            out.write("""{"type":"audio","index":2,"text":"二。","contentType":"audio/wav","audio":"${b64(s2)}"}""".ln())
            out.write("""{"type":"done","sentenceCount":2}""".ln())
            out.close()
        }) { url ->
            val got = mutableListOf<AiServerClient.Sentence>()
            val n = AiServerClient(url).askStreaming(byteArrayOf(0)) { got += it }
            assertTrue(accept.contains("application/x-ndjson"))
            assertEquals(2, n)
            assertEquals(listOf("一。", "二。"), got.map { it.text })
            assertArrayEquals(s2, got[1].wav)
        }
    }

    @Test
    fun olderServerWholeWavStillWorks() {
        val whole = byteArrayOf(9, 8, 7, 6)
        withServer({ ex ->
            ex.responseHeaders.add("Content-Type", "audio/wav")
            ex.sendResponseHeaders(200, whole.size.toLong())
            ex.responseBody.write(whole)
        }) { url ->
            val got = mutableListOf<AiServerClient.Sentence>()
            assertEquals(1, AiServerClient(url).askStreaming(byteArrayOf(0)) { got += it })
            assertArrayEquals(whole, got.single().wav)
        }
    }

    @Test
    fun errorBeforeAnySentenceIsAFailure() {
        withServer({ ex ->
            ex.responseHeaders.add("Content-Type", "application/x-ndjson")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write("""{"type":"error","error":"boom"}""".ln())
        }) { url ->
            try {
                AiServerClient(url).askStreaming(byteArrayOf(0)) {}
                fail("expected a failure")
            } catch (e: AiServerClient.AiServerException) {
                assertEquals(AiServerClient.MSG_FAILED, e.userMessage)
            }
        }
    }

    @Test
    fun errorAfterSomeSentencesKeepsThem() {
        withServer({ ex ->
            ex.responseHeaders.add("Content-Type", "application/x-ndjson")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write("""{"type":"audio","index":1,"text":"一。","audio":"${b64(byteArrayOf(1))}"}""".ln())
            ex.responseBody.write("""{"type":"error","error":"boom"}""".ln())
        }) { url ->
            assertEquals(1, AiServerClient(url).askStreaming(byteArrayOf(0)) {})
        }
    }
}
