package com.hippo.ehviewer.spider

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.exception.QuotaExceededException
import com.hippo.network.StatusCodeException
import com.hippo.unifile.UniFile
import java.io.EOFException
import java.io.File
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferTest {
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() }
    private val den = SpiderDen(BaseGalleryInfo()).apply { downloadDir = UniFile.fromFile(root) }
    private val saved = File(root, "00000001.jpg")
    private val bytes = ByteArray(512 * 1024 + 13) { it.toByte() }

    @After fun cleanup() {
        root.deleteRecursively()
    }

    private fun response(
        data: ByteArray = bytes,
        length: Long = data.size.toLong(),
        code: Int = 200,
        type: String = "image/jpeg",
        path: String = "page",
    ) = Response.Builder()
        .request(Request.Builder().url("https://example.invalid/$path").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("fixture")
        .body(Buffer().write(data).asResponseBody(type.toMediaType(), length))
        .build()

    @Test fun slowButProgressing() = runBlocking {
        // Each gap is below the read timeout, but the full body takes longer than that timeout.
        withServer(stall = false) { client, url ->
            assertTrue(client.makeHttpCallAndSaveImage(0, url, null) { _, _, _ -> })
            assertArrayEquals(ByteArray(6) { it.toByte() }, File(root, "00000001.png").readBytes())
        }
    }

    @Test fun jumpBackKeepsSlowBodyAndCommitsOnce() = runBlocking {
        val continueBody = CompletableDeferred<Unit>()
        withServer(stall = false, timeoutSeconds = 5, continueBody = continueBody) { client, url ->
            withTimeout(8000) {
                val firstByte = CompletableDeferred<Unit>()
                val requests = AtomicInteger()
                val state = IntArray(2)
                val queue = PageFetchQueue(this, 2, true, { 2 }, state::get, { _, t -> throw t }) { i, _, _, receiving ->
                    if (i == 0) {
                        requests.incrementAndGet()
                        withContext(Dispatchers.IO) {
                            assertTrue(client.makeHttpCallAndSaveImage(i, url, null, receiving) { _, _, _ -> firstByte.complete(Unit) })
                        }
                    }
                    state[i] = SpiderQueen.STATE_FINISHED
                }
                queue.updateRAList(listOf(0), 0 to 1)
                firstByte.await()
                queue.launch(1)
                queue.updateRAList(emptyList(), 1 to 1)
                queue.await(1)
                queue.cancelRequest(1)
                queue.launch(0)
                queue.updateRAList(emptyList(), 0 to 0)
                continueBody.complete(Unit)
                queue.await(0)
                assertEquals(1, requests.get())
                assertArrayEquals(ByteArray(6) { it.toByte() }, File(root, "00000001.png").readBytes())
                assertEquals(1, root.listFiles()!!.size)
            }
        }
    }

    @Test fun stalledBodyTimesOut() = runBlocking {
        withServer(stall = true) { client, url ->
            val failure = runCatching { client.makeHttpCallAndSaveImage(0, url, null) { _, _, _ -> } }.exceptionOrNull()
            assertTrue("Expected timeout, got $failure", failure is SocketTimeoutException)
            assertEquals(0, root.listFiles()!!.size)
        }
    }

    @Test fun cancellingBlockedReadReleasesSlot() = runBlocking {
        withServer(stall = true, timeoutSeconds = 15) { client, url ->
            val started = CompletableDeferred<Unit>()
            val task = async(Dispatchers.IO) {
                client.makeHttpCallAndSaveImage(0, url, null) { _, _, _ -> started.complete(Unit) }
            }
            withTimeout(5000) { started.await() }
            withTimeout(2500) { task.cancelAndJoin() }
            assertEquals(0, root.listFiles()!!.size)
        }
    }

    private suspend fun withServer(
        stall: Boolean,
        timeoutSeconds: Long = 1,
        continueBody: CompletableDeferred<Unit>? = null,
        block: suspend (SpiderDen, String) -> Unit,
    ) = coroutineScope {
        val host = "127.0.0.1"
        val cert = HeldCertificate.Builder().addSubjectAlternativeName(host).build()
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
        val local = SpiderDen(BaseGalleryInfo(), client).apply { downloadDir = UniFile.fromFile(root) }
        tls.sslContext().serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName(host)).use { server ->
            server.soTimeout = 5000
            val sender = launch(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val request = socket.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) Unit
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: 6\r\nConnection: close\r\n\r\n".toByteArray())
                    repeat(6) { part ->
                        if (part == 1) continueBody?.await()
                        if (part > 0) delay(if (stall) 20000L else 300L)
                        out.write(part)
                        out.flush()
                    }
                }
            }
            try {
                block(local, "https://$host:${server.localPort}/page")
            } finally {
                sender.cancelAndJoin()
            }
        }
    }

    @Test fun unknownLengthAndMergedProgress() = runBlocking {
        var total = 0L
        var events = 0
        response(length = -1).use {
            assertTrue(den.saveFromHttpResponse(0, it) { length, received, delta ->
                total += delta
                events++
                assertEquals(-1L, length)
                assertEquals(total, received)
            })
        }
        assertEquals(bytes.size.toLong(), total)
        assertTrue(events in 1 until bytes.size / 8192)
        assertArrayEquals(bytes, saved.readBytes())
    }

    @Test fun streamingHashIncludesFinalPartialChunkAndRejectsCorruption() = runBlocking {
        val hash = java.security.MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        response(path = "h/$hash/page", length = -1).use {
            assertTrue(den.saveFromHttpResponse(0, it) { _, _, _ -> })
        }
        val damaged = bytes.clone().apply { this[lastIndex] = (last() + 1).toByte() }
        val failure = runCatching {
            response(damaged, path = "h/$hash/page").use { den.saveFromHttpResponse(0, it) { _, _, _ -> } }
        }.exceptionOrNull()
        assertEquals("Image checksum mismatch", failure?.message)
        assertArrayEquals(bytes, saved.readBytes())
        assertEquals(1, root.listFiles()!!.size)
    }

    @Test fun failedReplacementKeepsExistingFile() = runBlocking {
        saved.writeText("original")
        for (bad in listOf(response(length = bytes.size + 1L), response(byteArrayOf()), response(type = "text/html"), response(code = 206))) {
            val failure = runCatching { bad.use { den.saveFromHttpResponse(0, it) { _, _, _ -> } } }.exceptionOrNull()
            assertTrue(failure != null)
            assertEquals("original", saved.readText())
            assertEquals(1, root.listFiles()!!.size)
        }
    }

    @Test fun cancellationDoesNotLeavePartialFiles() = runBlocking {
        val failure = runCatching {
            response().use { den.saveFromHttpResponse(0, it) { _, _, _ -> throw CancellationException() } }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertFalse(SpiderQueen.shouldRetryTransfer(failure!!))
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun rateAndQuotaFailuresAreNotRetried() = runBlocking {
        for (status in listOf(429, 509)) {
            val failure = runCatching {
                response(code = status).use { den.saveFromHttpResponse(0, it) { _, _, _ -> } }
            }.exceptionOrNull()
            if (status == 509) assertTrue(failure is QuotaExceededException) else assertTrue(failure is StatusCodeException)
            assertFalse(SpiderQueen.shouldRetryTransfer(failure!!))
        }
        assertTrue(SpiderQueen.shouldRetryTransfer(EOFException()))
        assertTrue(SpiderQueen.shouldRetryTransfer(SocketTimeoutException()))
        assertTrue(SpiderQueen.shouldRetryTransfer(StatusCodeException(503)))
        assertEquals(0, root.listFiles()!!.size)
    }
}
