package com.xfergo.app

import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

/**
 * Production boundary between the receiver accept loop and an independently owned session.
 * The worker always releases its registry permit; rejected work closes both session and socket.
 */
internal fun dispatchAcceptedReceiverSocket(
    socket: Socket,
    registry: ReceiverSessionRegistry,
    workers: ExecutorService,
    handle: (Socket, ReceiverSessionRegistry.Session) -> Unit
): Boolean {
    val session = registry.open()
    if (session == null) {
        runCatching { socket.close() }
        return false
    }
    session.attachSocket(socket)
    return try {
        workers.execute {
            socket.use { activeSocket ->
                try {
                    handle(activeSocket, session)
                } finally {
                    registry.finish(session.id)
                }
            }
        }
        true
    } catch (_: RejectedExecutionException) {
        registry.finish(session.id)
        runCatching { socket.close() }
        false
    }
}
