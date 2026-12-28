package com.nadim.bikepart

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.sync.*
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Real Android socket behavior, scaled deadlines, synthetic local Auth only.
 * The server retains only request-body digests, never headers/tokens. */
class PortableBackupHttpDeadlineTest {
    @Test fun longOperationsWaitButPauseCancelsSocketAndRetryKeepsCaptureIdentity(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authPort = requireNotNull(InstrumentationRegistry.getArguments().getString("liveAuthPort")?.toIntOrNull())
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setApiKey("local-emulator-api-key")
            .setProjectId("demo-bikepart-permissions").setApplicationId("1:123456789:android:123456789").build(), "portable-deadline-" + UUID.randomUUID())
        try {
            withTimeout(30_000) {
                val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", authPort) }
                val actor = requireNotNull(auth.signInAnonymously().awaitResult().user)
                actor.getIdToken(false).awaitResult()
                DelayedBackupSocket().use { server ->
                    val capture = JSONObject().put("captureId", UUID.randomUUID().toString())
                    val allowed = setOf("ListAccounts", "SealSnapshot", "OpenRestore")
                    val transport = ManagedPhotoHttpTransport(auth, actor.uid, "http://127.0.0.1:${server.port}/", allowed,
                        setOf("SealSnapshot", "OpenRestore"), ManagedCallableDeadlines(200, 10_000))
                    // A normal action must not accidentally inherit the long deadline.
                    assertTrue(runCatching { transport.call("ListAccounts", capture) }.exceptionOrNull() is IOException)
                    assertEquals("verified", (transport.call("SealSnapshot", capture) as JSONObject).getString("status"))
                    val interrupted = launch { transport.call("OpenRestore", capture); fail("first response must be interrupted") }
                    assertTrue(withContext(Dispatchers.IO) { server.firstOpen.await(5, TimeUnit.SECONDS) })
                    val started = SystemClock.elapsedRealtime()
                    interrupted.cancelAndJoin()
                    assertTrue("pause must cancel the current socket, not wait for the long response", SystemClock.elapsedRealtime() - started < 2_500)
                    assertEquals("verified", (transport.call("OpenRestore", capture) as JSONObject).getString("status"))
                    assertEquals(2, server.openBodies.size)
                    assertEquals(server.openBodies[0], server.openBodies[1])
                }
            }
        } finally { app.delete() }
    }
}

private class DelayedBackupSocket : AutoCloseable {
    private val listener = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool()
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val attempts = AtomicInteger()
    val port get() = listener.localPort
    val firstOpen = CountDownLatch(1)
    val openBodies = CopyOnWriteArrayList<String>()
    init {
        executor.execute {
            while (!listener.isClosed) {
                val socket = try { listener.accept() } catch (_: IOException) { break }
                sockets += socket
                executor.execute {
                    socket.use {
                        try {
                            socket.soTimeout = 5_000
                            val input = BufferedInputStream(socket.getInputStream())
                            fun line(): String {
                                val bytes = java.io.ByteArrayOutputStream()
                                while (bytes.size() < 16_384) {
                                    val b = input.read(); if (b < 0) throw IOException("request ended")
                                    if (b == 10) return bytes.toString(Charsets.UTF_8.name()).trimEnd('\r')
                                    bytes.write(b)
                                }
                                throw IOException("header too large")
                            }
                            val path = line().split(' ')[1]
                            var length = 0
                            while (true) {
                                val header = line(); if (header.isEmpty()) break
                                if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                            }
                            require(length in 1..4096)
                            val body = input.readNBytes(length); require(body.size == length)
                            when (path) {
                                "/ListAccounts", "/SealSnapshot" -> Thread.sleep(700)
                                "/OpenRestore" -> {
                                    openBodies += LocalBackup.hash(body)
                                    if (attempts.incrementAndGet() == 1) { firstOpen.countDown(); Thread.sleep(5_000) }
                                }
                                else -> throw IOException("unexpected method")
                            }
                            val reply = """{"result":{"status":"verified"}}""".encodeToByteArray()
                            socket.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
                                write(reply); flush()
                            }
                        } catch (_: IOException) { } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                    }
                    sockets.remove(socket)
                }
            }
        }
    }
    override fun close() {
        listener.close(); sockets.forEach { runCatching { it.close() } }; executor.shutdownNow()
    }
}
