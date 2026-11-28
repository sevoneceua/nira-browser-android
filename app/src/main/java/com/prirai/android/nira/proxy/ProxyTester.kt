package com.prirai.android.nira.proxy

import java.io.IOException

/** One-off connectivity test of a single proxy, used by the profile editor's "Test" button. */
object ProxyTester {
    sealed interface Result {
        data class Ok(val millis: Long) : Result
        data class Failed(val reason: String) : Result
    }

    /** Blocking; call off the main thread. */
    fun test(entry: ProxyEntry, probeHost: String = "cp.cloudflare.com", timeoutMs: Int = 10_000): Result {
        val upstream = try {
            UpstreamFactory.create(entry)
        } catch (e: IllegalArgumentException) {
            return Result.Failed(e.message ?: "invalid settings")
        } catch (e: UnsupportedOperationException) {
            return Result.Failed(e.message ?: "unsupported")
        }
        val start = System.nanoTime()
        return try {
            upstream.connect(probeHost, 80).use { t ->
                t.setReadTimeout(timeoutMs)
                t.output.write("HEAD /generate_204 HTTP/1.1\r\nHost: $probeHost\r\nConnection: close\r\n\r\n".toByteArray())
                t.output.flush()
                val buf = ByteArray(7)
                var got = 0
                while (got < buf.size) {
                    val n = t.input.read(buf, got, buf.size - got)
                    if (n < 0) break
                    got += n
                }
                if (got == buf.size && String(buf, Charsets.ISO_8859_1) == "HTTP/1.") {
                    Result.Ok((System.nanoTime() - start) / 1_000_000)
                } else {
                    Result.Failed("unexpected response")
                }
            }
        } catch (e: UpstreamException) {
            Result.Failed(e.message ?: e.kind.name)
        } catch (e: IOException) {
            Result.Failed(e.javaClass.simpleName)
        }
    }
}
