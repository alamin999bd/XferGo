package com.xfergo.app

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.RejectedExecutionException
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
            awaitRegistryEmpty(registry)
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

    @Test
    fun productionDispatcherReleasesSessionWhenExecutorRejectsWork() {
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newSingleThreadExecutor()
        workers.shutdownNow()
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept()
        try {
            assertFalse(
                "A stopped executor must reject the accepted receiver socket",
                dispatchAcceptedReceiverSocket(accepted, registry, workers) { _, _ ->
                    fail("Rejected work must never run")
                }
            )
            assertTrue("Rejected socket must be closed", accepted.isClosed)
            assertEquals("Rejected session must release its capacity permit", 0, registry.activeCount())
        } finally {
            runCatching { client.close() }
            runCatching { accepted.close() }
            runCatching { listener.close() }
            registry.close()
        }
    }

    @Test
    fun productionDispatcherReleasesPermitWhenHandlerThrows() {
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newSingleThreadExecutor()
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept()
        val entered = CountDownLatch(1)
        try {
            assertTrue(
                dispatchAcceptedReceiverSocket(accepted, registry, workers) { _, _ ->
                    entered.countDown()
                    throw IllegalStateException("simulated handler failure")
                }
            )
            assertTrue("Worker should start", entered.await(2, TimeUnit.SECONDS))
            awaitRegistryEmpty(registry)
            assertEquals("Worker failure must not leak the session permit", 0, registry.activeCount())
            awaitSocketClosed(accepted)
            assertTrue("Socket must be closed after handler failure", accepted.isClosed)
        } finally {
            runCatching { client.close() }
            runCatching { accepted.close() }
            runCatching { listener.close() }
            registry.close()
            workers.shutdownNow()
        }
    }

    @Test
    fun registryShutdownClosesAnActiveProductionDispatchedSocket() {
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newSingleThreadExecutor()
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept()
        val entered = CountDownLatch(1)
        val finished = CountDownLatch(1)
        try {
            assertTrue(
                dispatchAcceptedReceiverSocket(accepted, registry, workers) { socket, _ ->
                    entered.countDown()
                    try {
                        socket.getInputStream().read()
                    } finally {
                        finished.countDown()
                    }
                }
            )
            assertTrue("Worker should start", entered.await(2, TimeUnit.SECONDS))
            registry.close()
            assertTrue("Shutdown should unblock the active worker", finished.await(2, TimeUnit.SECONDS))
            awaitRegistryEmpty(registry)
            assertEquals(0, registry.activeCount())
            assertTrue(accepted.isClosed)
        } finally {
            runCatching { client.close() }
            runCatching { accepted.close() }
            runCatching { listener.close() }
            registry.close()
            workers.shutdownNow()
        }
    }


    @Test
    fun shutdownBetweenAdmissionAndWorkerSchedulingClosesSocketAndReleasesCapacity() {
        val registry = ReceiverSessionRegistry()
        val workers = object : AbstractExecutorService() {
            @Volatile private var stopped = false
            override fun shutdown() { stopped = true }
            override fun shutdownNow(): MutableList<Runnable> { stopped = true; return mutableListOf() }
            override fun isShutdown(): Boolean = stopped
            override fun isTerminated(): Boolean = stopped
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = stopped
            override fun execute(command: Runnable) {
                registry.close()
                throw RejectedExecutionException("simulated shutdown race")
            }
        }
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept()
        try {
            assertFalse(
                "Dispatcher must reject work if receiver shuts down after admission",
                dispatchAcceptedReceiverSocket(accepted, registry, workers) { _, _ ->
                    fail("A task rejected during shutdown must not execute")
                }
            )
            assertTrue("Socket must close after the shutdown race", accepted.isClosed)
            assertEquals("Shutdown race must not leak a session permit", 0, registry.activeCount())
        } finally {
            runCatching { client.close() }
            runCatching { accepted.close() }
            runCatching { listener.close() }
            registry.close()
            workers.shutdownNow()
        }
    }

    private fun awaitRegistryEmpty(registry: ReceiverSessionRegistry) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (registry.activeCount() != 0 && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
    }


    private fun awaitSocketClosed(socket: Socket) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!socket.isClosed && System.nanoTime() < deadline) Thread.sleep(10)
    }

    @Test
    fun receiverTaskStopClosesListenerActiveSocketAndWorkerPoolIdempotently() {
        val listener = javax.net.ssl.SSLServerSocketFactory.getDefault()
            .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as javax.net.ssl.SSLServerSocket
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newFixedThreadPool(2)
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept() as javax.net.ssl.SSLSocket
        val session = registry.open("active-stop-session")!!
        session.attachSocket(accepted)
        val receiverTask = LocalTransferEngine.ReceiverTask(listener, registry, workers)

        try {
            assertEquals(1, registry.activeCount())
            receiverTask.stop()
            receiverTask.stop()

            assertTrue("Stopping receiver must close the listening socket", listener.isClosed)
            awaitSocketClosed(accepted)
            assertTrue("Stopping receiver must close every active peer socket", accepted.isClosed)
            assertEquals("Stopping receiver must release all active sessions", 0, registry.activeCount())
            assertTrue("Stopping receiver must shut down its worker pool", workers.isShutdown)
            assertNull("A stopped receiver registry must reject new sessions", registry.open())
        } finally {
            runCatching { client.close() }
            runCatching { accepted.close() }
            runCatching { listener.close() }
            receiverTask.stop()
        }
    }


    @Test
    fun concurrentReceiverStopCallsCloseAllResourcesWithoutLeakingSessions() {
        val listener = javax.net.ssl.SSLServerSocketFactory.getDefault()
            .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as javax.net.ssl.SSLServerSocket
        val registry = ReceiverSessionRegistry()
        val workers = Executors.newFixedThreadPool(2)
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept() as javax.net.ssl.SSLSocket
        val session = registry.open("concurrent-stop-session")!!
        session.attachSocket(accepted)
        val receiverTask = LocalTransferEngine.ReceiverTask(listener, registry, workers)
        val stoppers = Executors.newFixedThreadPool(4)
        val ready = CountDownLatch(4)
        val start = CountDownLatch(1)
        val stopped = CountDownLatch(4)

        try {
            repeat(4) {
                stoppers.execute {
                    ready.countDown()
                    start.await()
                    receiverTask.stop()
                    stopped.countDown()
                }
            }
            assertTrue("All stop callers should be ready", ready.await(2, TimeUnit.SECONDS))
            start.countDown()
            assertTrue("Concurrent stop calls should all return", stopped.await(3, TimeUnit.SECONDS))
            assertTrue("Listener must be closed", listener.isClosed)
            awaitSocketClosed(accepted)
            assertTrue("Active socket must be closed", accepted.isClosed)
            assertEquals("All session permits must be released", 0, registry.activeCount())
            assertTrue("Worker pool must be shut down", workers.isShutdown)
            assertNull("Closed registry must reject new sessions", registry.open())
        } finally {
            start.countDown()
            stoppers.shutdownNow()
            runCatching { client.close() }
            runCatching { accepted.close() }
            runCatching { receiverTask.stop() }
            runCatching { listener.close() }
        }
    }

}
