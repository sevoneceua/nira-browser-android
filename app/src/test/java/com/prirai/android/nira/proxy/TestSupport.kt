package com.prirai.android.nira.proxy

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Echo server on loopback; every accepted connection echoes bytes back. */
class EchoServer : AutoCloseable {
    val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port get() = socket.localPort

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val c = try { socket.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) {
                    try { c.getInputStream().copyTo(c.getOutputStream()) } catch (_: Exception) {} finally { c.close() }
                }
            }
        }
    }

    override fun close() = socket.close()
}

/** Test upstream that connects directly (only used inside tests) and records requested hosts. */
class DirectTestUpstream(override val id: String = "direct", private val failWith: UpstreamException.Kind? = null) : Upstream {
    override val label get() = id
    val requested = java.util.concurrent.CopyOnWriteArrayList<String>()

    override fun connect(host: String, port: Int): Tunnel {
        requested += "$host:$port"
        failWith?.let { throw UpstreamException(it, "test failure") }
        val s = Socket()
        s.connect(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 3000)
        return Tunnel(s.getInputStream(), s.getOutputStream(), s)
    }
}

fun InputStream.readExactly(n: Int): ByteArray {
    val out = ByteArray(n)
    var got = 0
    while (got < n) {
        val r = read(out, got, n - got)
        if (r < 0) throw java.io.EOFException("got $got of $n")
        got += r
    }
    return out
}

fun OutputStream.writeAndFlush(b: ByteArray) { write(b); flush() }
