package com.xfergo.app

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class ReceiverSessionDispatcherTest {
    @Test
    fun productionDispatcherKeepsSecondTransferAliveWhenFirstIsCancelled() {
        val listener = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newFixedThreadPool(2)
        val entered = CountDownLatch(2)
        val finished = CountDownLatch(2)
        val sessionsByClientPort = ConcurrentHashMap<Int, ReceiverSessionRegistry.Session>()
        val unexpectedFailure = AtomicReference<Throwable?>(null)
        val acceptor = Thread {
            try {
                repeat(2) {
                    val accepted = listener.accept()
                    dispatchAcceptedReceiverSocket(accepted, registry, workers) { socket, session ->
                        sessionsByClientPort[socket.port] = session
                        entered.countDown()
                        try {
                            val value = socket.getInputStream().read()
                            if (value >= 0) {
                                socket.getOutputStream().write(value)
                                socket.getOutputStream().flush()
                            }
                        } catch (error: Exception) {
                            if (!session.isCancelled()) unexpectedFailure.compareAndSet(null, error)
                        } finally {
                            finished.countDown()
                        }
                    }
                }
            } catch (error: Exception) {
                if (!listener.isClosed) unexpectedFailure.compareAndSet(null, error)
            }
        }.apply { isDaemon = true; start() }

        val first = Socket("127.0.0.1", listener.localPort)
        val second = Socket("127.0.0.1", listener.localPort)
        try {
            first.soTimeout = 3_000
            second.soTimeout = 3_000
            assertTrue("Both production-dispatched sessions should start", entered.await(3, TimeUnit.SECONDS))
            val firstSession = requireNotNull(sessionsByClientPort[first.localPort]) {
                "First client session was not registered"
            }
            val secondSession = requireNotNull(sessionsByClientPort[second.localPort]) {
                "Second client session was not registered"
            }
            assertNotEquals("Each accepted socket must own a separate session", firstSession.id, secondSession.id)

            assertTrue("First transfer should cancel", firstSession.cancel())
            first.close()

            second.getOutputStream().write('Z'.code)
            second.getOutputStream().flush()
            assertEquals("Second transfer must finish unaffected", 'Z'.code, second.getInputStream().read())
            assertTrue("Both session workers should finish", finished.await(3, TimeUnit.SECONDS))
            assertNull("Cancellation must not create a failure in the unaffected transfer", unexpectedFailure.get())
            assertEquals("Worker completion must release all session permits", 0, registry.activeCount())
        } finally {
            runCatching { first.close() }
            runCatching { second.close() }
            runCatching { listener.close() }
            registry.close()
            workers.shutdownNow()
            acceptor.join(3_000)
        }
    }

    @Test
    fun productionDispatcherClosesSocketWhenSessionCapacityIsFull() {
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newFixedThreadPool(1)
        val first = registry.open("one")!!
        val second = registry.open("two")!!
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept()
        try {
            assertFalse(
                "Third accepted socket must be rejected when receiver capacity is full",
                dispatchAcceptedReceiverSocket(accepted, registry, workers) { _, _ ->
                    fail("Rejected session must never reach a worker")
                }
            )
            assertTrue("Rejected socket must be closed", accepted.isClosed)
            assertEquals(2, registry.activeCount())
        } finally {
            runCatching { client.close() }
            runCatching { accepted.close() }
            runCatching { listener.close() }
            registry.finish(first.id)
            registry.finish(second.id)
            registry.close()
            workers.shutdownNow()
        }
    }
}
