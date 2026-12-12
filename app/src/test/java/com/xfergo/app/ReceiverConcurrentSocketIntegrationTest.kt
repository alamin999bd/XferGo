package com.xfergo.app

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/**
 * Loopback test for concurrent session socket ownership and failure isolation.
 * This exercises the same registry/worker boundary used by the receiver, not Android TLS/Keystore.
 */
class ReceiverConcurrentSocketIntegrationTest {
    @Test
    fun cancellingOneOfTwoConcurrentSocketsDoesNotInterruptTheOther() {
        val listener = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newFixedThreadPool(2)
        val accepted = CountDownLatch(2)
        val sessions = java.util.concurrent.ConcurrentHashMap<String, ReceiverSessionRegistry.Session>()
        val serverFailure = AtomicReference<Throwable?>(null)
        val acceptor = Thread {
            try {
                repeat(2) {
                    val socket = listener.accept()
                    val session = registry.open() ?: error("Session capacity unexpectedly exhausted")
                    sessions[socket.inetAddress.hostAddress + ":" + socket.port] = session
                    session.attachSocket(socket)
                    accepted.countDown()
                    workers.execute {
                        socket.use { peer ->
                            try {
                                val value = peer.getInputStream().read()
                                if (value >= 0) {
                                    peer.getOutputStream().write(value)
                                    peer.getOutputStream().flush()
                                }
                            } catch (error: Exception) {
                                if (!session.isCancelled()) serverFailure.compareAndSet(null, error)
                            } finally {
                                registry.finish(session.id)
                            }
                        }
                    }
                }
            } catch (error: Throwable) {
                serverFailure.set(error)
            }
        }.apply { isDaemon = true; start() }

        val first = Socket("127.0.0.1", listener.localPort)
        val second = Socket("127.0.0.1", listener.localPort)
        try {
            first.soTimeout = 3_000
            second.soTimeout = 3_000
            assertTrue("Both connections should be admitted", accepted.await(3, TimeUnit.SECONDS))
            val firstSession = sessions[first.inetAddress.hostAddress + ":" + first.localPort]
                ?: sessions.values.first()
            val secondSession = sessions[second.inetAddress.hostAddress + ":" + second.localPort]
                ?: error("Second connection session was not registered")
            assertNotEquals("Connections must own distinct sessions", firstSession.id, secondSession.id)

            assertTrue("First session should cancel independently", firstSession.cancel())
            // Closing the accepted server-side socket is the cancellation contract.
            // TCP may still allow a final client write during the close race, so do not
            // assert a particular client-side read exception/EOF outcome here.
            first.close()

            second.getOutputStream().write('Y'.code)
            second.getOutputStream().flush()
            assertEquals("Second peer should still complete its exchange", 'Y'.code, second.getInputStream().read())

            assertNull("One session failure must not poison the other", serverFailure.get())
        } finally {
            runCatching { first.close() }
            runCatching { second.close() }
            runCatching { listener.close() }
            registry.close()
            workers.shutdownNow()
            acceptor.join(3_000)
        }
    }
}
