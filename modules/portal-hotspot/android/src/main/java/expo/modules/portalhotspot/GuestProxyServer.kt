package expo.modules.portalhotspot

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.SocketFactory

/**
 * GuestProxyServer — authenticated HTTP & HTTPS CONNECT proxy for Non-Rooted Mode.
 *
 * Enforces:
 * - Captive gating: unauthenticated clients get 302 -> Portal (HTTP) or 403 (CONNECT).
 * - Shared per-username token-bucket bandwidth throttling (Mbps).
 * - Exact per-username & per-device byte accounting and automatic cut-off at quota.
 * - Instant connection termination on revocation / kick / quota exhaustion.
 *
 * Pure JVM (no android.* imports) so it can be tested directly alongside GuestServer.
 */
class GuestProxyServer(
  private val guestServer: GuestServer,
  private val port: Int = DEFAULT_PORT,
  private val socketFactoryProvider: () -> SocketFactory = { SocketFactory.getDefault() },
  private val portalHostProvider: () -> String = { "127.0.0.1" },
) {
  companion object {
    const val DEFAULT_PORT = 8888
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 45000
    private const val IO_BUF = 8192
  }

  @Volatile private var running = false
  private var serverSocket: ServerSocket? = null
  private var acceptThread: Thread? = null
  private val pool: ExecutorService = Executors.newCachedThreadPool()

  private val activeSocketsByIp = ConcurrentHashMap<String, CopyOnWriteArrayList<Socket>>()
  private val buckets = ConcurrentHashMap<String, TokenBucket>()

  fun start() {
    if (running) return
    val ss = ServerSocket()
    ss.reuseAddress = true
    ss.bind(InetSocketAddress("0.0.0.0", port), 64)
    serverSocket = ss
    running = true
    acceptThread = Thread({
      while (running) {
        try {
          val client = ss.accept()
          pool.execute { handleClient(client) }
        } catch (_: Exception) {
          if (!running) break
        }
      }
    }, "pf-proxy-accept").apply {
      isDaemon = true
      start()
    }
  }

  fun stop() {
    running = false
    runCatching { serverSocket?.close() }
    serverSocket = null
    activeSocketsByIp.values.forEach { list ->
      list.forEach { runCatching { it.close() } }
    }
    activeSocketsByIp.clear()
    pool.shutdownNow()
  }

  fun closeClientSockets(ip: String) {
    activeSocketsByIp.remove(ip)?.forEach { s -> runCatching { s.close() } }
  }

  private fun registerSocket(ip: String, s: Socket) {
    activeSocketsByIp.computeIfAbsent(ip) { CopyOnWriteArrayList() }.add(s)
  }

  private fun unregisterSocket(ip: String, s: Socket) {
    activeSocketsByIp[ip]?.remove(s)
  }

  private fun handleClient(client: Socket) {
    val ip = client.inetAddress?.hostAddress ?: "unknown"
    registerSocket(ip, client)
    var upstream: Socket? = null
    try {
      client.soTimeout = READ_TIMEOUT_MS
      val cin = BufferedInputStream(client.getInputStream(), 16384)
      val cout = client.getOutputStream()

      val req = readHttpHead(cin) ?: return
      val parts = req.requestLine.split(' ', limit = 3)
      if (parts.size < 3) return
      val method = parts[0].uppercase()
      val target = parts[1]
      val version = parts[2]

      guestServer.observeHttpClient(ip, req.headers, isProbe = false)

      val auth = guestServer.authorizeClient(ip)
      if (!auth.allowed || auth.username == null) {
        if (method == "CONNECT") {
          writeSimple(cout, "HTTP/1.1 403 Forbidden", "Captive portal login required.")
        } else {
          val portalUrl = "http://${portalHostProvider()}:${guestServer.listeningPort}/"
          val resp = "HTTP/1.1 302 Found\r\n" +
            "Location: $portalUrl\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n" +
            "Content-Length: 0\r\n\r\n"
          cout.write(resp.toByteArray(Charsets.ISO_8859_1))
          cout.flush()
        }
        return
      }

      val username = auth.username
      val bucket = buckets.computeIfAbsent(username) { TokenBucket(auth.bandwidthMbps) }
      bucket.setRateMbps(auth.bandwidthMbps)

      if (method == "CONNECT") {
        val hostPort = target.split(':')
        val host = hostPort[0]
        val portNum = hostPort.getOrNull(1)?.toIntOrNull() ?: 443
        upstream = connectUpstream(host, portNum)
        registerSocket(ip, upstream)
        cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        cout.flush()
        relayBidirectional(ip, username, bucket, cin, cout, upstream.getInputStream(), upstream.getOutputStream())
      } else {
        val uri = URI(target)
        val hostHeader = req.headers.entries.firstOrNull { it.key.equals("host", true) }?.value
        val host = uri.host ?: hostHeader?.substringBefore(':') ?: return
        val portNum = if (uri.port > 0) uri.port else hostHeader?.substringAfter(':', "")?.toIntOrNull() ?: 80
        val path = buildString {
          append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
          if (!uri.rawQuery.isNullOrEmpty()) append("?").append(uri.rawQuery)
        }

        upstream = connectUpstream(host, portNum)
        registerSocket(ip, upstream)
        val uout = upstream.getOutputStream()
        val uin = upstream.getInputStream()

        val headBuf = StringBuilder()
        headBuf.append("$method $path $version\r\n")
        for ((k, v) in req.headers) {
          if (k.equals("proxy-connection", true) || k.equals("connection", true)) continue
          headBuf.append("$k: $v\r\n")
        }
        if (req.headers.keys.none { it.equals("host", true) }) {
          headBuf.append("Host: $host").append(if (portNum != 80) ":$portNum" else "").append("\r\n")
        }
        headBuf.append("Connection: close\r\n\r\n")
        val headBytes = headBuf.toString().toByteArray(Charsets.ISO_8859_1)
        uout.write(headBytes)
        uout.flush()
        if (guestServer.recordExternalTraffic(ip, username, 0L, headBytes.size.toLong())) {
          return
        }

        relayBidirectional(ip, username, bucket, cin, cout, uin, uout)
      }
    } catch (_: Exception) {
      // Connection closed or reset
    } finally {
      upstream?.let {
        unregisterSocket(ip, it)
        runCatching { it.close() }
      }
      unregisterSocket(ip, client)
      runCatching { client.close() }
    }
  }

  private fun connectUpstream(host: String, port: Int): Socket {
    val factory = socketFactoryProvider()
    val s = factory.createSocket()
    s.soTimeout = READ_TIMEOUT_MS
    val addr = InetSocketAddress(InetAddress.getByName(host), port)
    s.connect(addr, CONNECT_TIMEOUT_MS)
    return s
  }

  private fun relayBidirectional(
    ip: String,
    username: String,
    bucket: TokenBucket,
    cin: InputStream,
    cout: OutputStream,
    uin: InputStream,
    uout: OutputStream,
  ) {
    val upThread = Thread({
      pipeStream(ip, username, bucket, cin, uout, isDownload = false)
      runCatching { uout.close() }
    }, "pf-proxy-up").apply {
      isDaemon = true
      start()
    }
    try {
      pipeStream(ip, username, bucket, uin, cout, isDownload = true)
    } finally {
      runCatching { upThread.join(1500) }
    }
  }

  private fun pipeStream(
    ip: String,
    username: String,
    bucket: TokenBucket,
    input: InputStream,
    output: OutputStream,
    isDownload: Boolean,
  ) {
    val buf = ByteArray(IO_BUF)
    while (running) {
      val read = try {
        input.read(buf)
      } catch (_: Exception) {
        -1
      }
      if (read <= 0) break

      val auth = guestServer.authorizeClient(ip)
      if (!auth.allowed || auth.remainingBytes <= 0L) {
        closeClientSockets(ip)
        break
      }
      bucket.setRateMbps(auth.bandwidthMbps)

      val allowedCount = read.toLong().coerceAtMost(auth.remainingBytes).toInt()
      if (allowedCount <= 0) {
        closeClientSockets(ip)
        break
      }

      bucket.consume(allowedCount)
      try {
        output.write(buf, 0, allowedCount)
        output.flush()
      } catch (_: Exception) {
        break
      }

      val quotaHit = if (isDownload) {
        guestServer.recordExternalTraffic(ip, username, allowedCount.toLong(), 0L)
      } else {
        guestServer.recordExternalTraffic(ip, username, 0L, allowedCount.toLong())
      }
      if (quotaHit || allowedCount < read) {
        closeClientSockets(ip)
        break
      }
    }
  }

  private fun writeSimple(out: OutputStream, statusLine: String, body: String) {
    val bodyBytes = body.toByteArray(Charsets.UTF_8)
    val msg = "$statusLine\r\nContent-Type: text/plain; charset=utf-8\r\n" +
      "Content-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
    out.write(msg.toByteArray(Charsets.ISO_8859_1))
    out.write(bodyBytes)
    out.flush()
  }

  private data class HttpHead(val requestLine: String, val headers: LinkedHashMap<String, String>)

  private fun readHttpHead(input: InputStream): HttpHead? {
    val baos = ByteArrayOutputStream()
    var prev3 = -1
    var prev2 = -1
    var prev1 = -1
    var count = 0
    while (count < 32768) {
      val b = input.read()
      if (b < 0) return null
      baos.write(b)
      count++
      if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
        break
      }
      prev3 = prev2
      prev2 = prev1
      prev1 = b
    }
    val raw = baos.toString(Charsets.ISO_8859_1.name())
    val lines = raw.split("\r\n").filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    val headers = LinkedHashMap<String, String>()
    for (i in 1 until lines.size) {
      val idx = lines[i].indexOf(':')
      if (idx > 0) {
        headers[lines[i].substring(0, idx).trim()] = lines[i].substring(idx + 1).trim()
      }
    }
    return HttpHead(lines[0], headers)
  }

  /** Thread-safe token bucket limiter for shared per-user Mbps control. */
  private class TokenBucket(initialMbps: Double) {
    @Volatile private var bytesPerSec: Double = mbpsToBps(initialMbps)
    private var tokens: Double = bytesPerSec
    private var lastNs: Long = System.nanoTime()

    fun setRateMbps(mbps: Double) {
      bytesPerSec = mbpsToBps(mbps)
    }

    fun consume(bytes: Int) {
      while (true) {
        var waitMs = 0L
        synchronized(this) {
          val now = System.nanoTime()
          val elapsed = ((now - lastNs).coerceAtLeast(0L)) / 1_000_000_000.0
          lastNs = now
          val rate = bytesPerSec
          val maxBurst = (rate * 0.5).coerceAtLeast(16384.0)
          tokens = (tokens + elapsed * rate).coerceAtMost(maxBurst)
          if (tokens >= bytes) {
            tokens -= bytes
            return
          }
          val deficit = bytes - tokens
          waitMs = ((deficit / rate) * 1000.0).toLong().coerceIn(5L, 500L)
        }
        Thread.sleep(waitMs)
      }
    }

    private fun mbpsToBps(mbps: Double): Double =
      ((if (mbps > 0) mbps else 1.0) * 1_000_000.0 / 8.0).coerceAtLeast(1024.0)
  }
}
