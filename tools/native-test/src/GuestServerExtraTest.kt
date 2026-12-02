package expo.modules.portalhotspot

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Extended integrity tests for GuestServer beyond the user's contract test:
 * metering floors, policy parser strictness, per-visitor device records via
 * X-Forwarded-For, quota persistence across re-authentication, hot-reload of
 * the HTML template, and logout cookie revocation.
 *
 * Run with: gradle guestExtraTest   (pure JVM, no Android required)
 */
fun main() {
  val password = "extra-test-password"
  val salt = "extra-salt-00000000"
  val hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
    .generateSecret(PBEKeySpec(password.toCharArray(), salt.toByteArray(), 60000, 256))
    .encoded.joinToString("") { "%02x".format(it) }

  fun makeConfig(quota: Double = 5.0, bandwidth: Double = 100.0, rules: List<String> = listOf("user.enabled", "user.within_quota")): JSONObject {
    val account = JSONObject()
      .put("name", "alice")
      .put("hash", hash)
      .put("salt", salt)
      .put("enabled", true)
      .put("quota", quota)
      .put("bandwidth", bandwidth)
    return JSONObject()
      .put("html", "<h1>Integrity portal</h1>")
      .put("rules", JSONArray(rules))
      .put("users", JSONArray().put(account))
  }

  data class Result(val status: Int, val body: String, val cookie: String?, val ms: Long)

  fun request(path: String, body: String? = null, cookie: String? = null, forward: String? = null, ua: String = "JUnit-Agent/1.0"): Result {
    val conn = URL("http://127.0.0.1:8080$path").openConnection() as HttpURLConnection
    conn.connectTimeout = 3000
    conn.readTimeout = 8000
    if (cookie != null) conn.setRequestProperty("Cookie", cookie)
    if (forward != null) conn.setRequestProperty("X-Forwarded-For", forward)
    conn.setRequestProperty("User-Agent", ua)
    val start = System.currentTimeMillis()
    if (body != null) {
      conn.requestMethod = "POST"
      conn.doOutput = true
      conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
      conn.outputStream.use { it.write(body.toByteArray()) }
    }
    val status = conn.responseCode
    val content = (if (status >= 400) conn.errorStream else conn.inputStream)
      ?.bufferedReader()?.use { it.readText() } ?: ""
    val elapsed = System.currentTimeMillis() - start
    val result = Result(status, content, conn.getHeaderField("Set-Cookie")?.substringBefore(';'), elapsed)
    conn.disconnect()
    return result
  }

  val server = GuestServer("127.0.0.1", makeConfig())
  server.start(3000, true)
  try {
    // --- HTML template hot-reload -----------------------------------------
    val page = request("/")
    check(page.status == 200 && page.body.contains("Integrity portal")) { "template render" }
    check(page.body.contains("name=\"password\"")) { "login form present" }
    println("PASS portal template + injected secure login form")

    // --- authentication ----------------------------------------------------
    check(request("/login", "username=alice&password=nope").status == 401) { "bad password" }
    check(request("/login", "username=ghost&password=nope").status == 401) { "unknown user" }
    val login = request("/login", "username=alice&password=$password")
    check(login.status == 200 && login.cookie != null && login.body.contains("Access granted")) { "login ok" }
    println("PASS credentials rejected/accepted correctly")

    // --- metering floor ----------------------------------------------------
    check(login.ms >= 50) { "metered login floor, was ${login.ms}ms" }
    println("PASS metered response floor (${login.ms}ms >= 50ms)")

    // --- authenticated page + ledger --------------------------------------
    val authed = request("/", cookie = login.cookie)
    check(authed.status == 200 && authed.body.contains("Access granted")) { "authed page" }
    val usage = server.usage()
    check(usage.getLong("alice") > 0) { "usage ledger" }
    println("PASS authenticated page, byte ledger = ${usage.getLong("alice")} B")

    // --- multi-visitor device records (X-Forwarded-For) --------------------
    request("/", forward = "10.0.0.2", ua = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)")
    request("/", forward = "10.0.0.3", ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
    val snap = server.snapshot()
    check(snap.length() == 3) { "expected 3 visitors, got ${snap.length()}" }
    val ips = (0 until snap.length()).map { snap.getJSONObject(it).getString("ip") }.toSet()
    check(ips == setOf("127.0.0.1", "10.0.0.2", "10.0.0.3")) { "visitor ips: $ips" }
    val iphone = (0 until snap.length()).map { snap.getJSONObject(it) }.first { it.getString("ip") == "10.0.0.2" }
    check(iphone.getString("kind") == "phone-portrait-outline") { "ua device kind" }
    check(iphone.isNull("user")) { "unauth visitor" }
    val win = (0 until snap.length()).map { snap.getJSONObject(it) }.first { it.getString("ip") == "10.0.0.3" }
    check(win.getString("kind") == "laptop-outline") { "windows kind" }
    check(snap.getJSONObject(0).getJSONArray("history").length() >= 1) { "history samples" }
    println("PASS per-device records: auth state, UA classification, history")

    // --- logout revokes only that session ---------------------------------
    request("/logout", "logout=1", cookie = login.cookie)
    check(!request("/", cookie = login.cookie).body.contains("Access granted")) { "logout revokes" }
    check(request("/", cookie = "pf_session=deadbeef").status == 200) { "bogus cookie falls back to gate" }
    println("PASS logout revocation + bogus cookie handling")

    // --- policy strictness -------------------------------------------------
    var rejected = false
    try {
      server.update(makeConfig(rules = listOf("user.enabled", "__import__('os')")))
    } catch (e: IllegalArgumentException) {
      rejected = true
    }
    check(rejected) { "unsupported policy must be rejected" }
    println("PASS unsupported Python subset rejected on hot-reload")

    // --- username + bandwidth policy enforced at login ---------------------
    server.update(makeConfig(rules = listOf("user.username == \"bob\"")))
    check(request("/login", "username=alice&password=$password").status == 401) { "username rule" }
    server.update(makeConfig(rules = listOf("user.bandwidth_mbps >= 1000")))
    check(request("/login", "username=alice&password=$password").status == 401) { "bandwidth rule" }
    server.update(makeConfig(rules = listOf("user.bandwidth_mbps <= 1000")))
    check(request("/login", "username=alice&password=$password").status == 200) { "bandwidth rule allows" }
    println("PASS username and bandwidth policy comparisons")

    // --- quota persists across reauthentication ----------------------------
    server.update(makeConfig(quota = 0.0000001)) // ~107 bytes; ledger already larger
    check(request("/login", "username=alice&password=$password").status == 401) { "quota deny" }
    server.update(makeConfig(quota = 5.0))
    check(request("/login", "username=alice&password=$password").status == 200) { "quota restore" }
    println("PASS quota enforcement survives reauthentication")

    // --- template update mid-flight ---------------------------------------
    server.update(makeConfig().put("html", "<h1>Rotated template</h1>"))
    check(request("/").body.contains("Rotated template")) { "template rotation" }
    println("PASS HTML template hot-rotation")

    // --- metering math -----------------------------------------------------
    check(GuestServer.meterDelayMs(100, 100.0) >= 50) { "floor" }
    val slow = GuestServer.meterDelayMs(125_000, 1.0) // 125 KB at 1 Mbps = 1000ms
    check(slow >= 990) { "bandwidth-proportional delay, got $slow" }
    println("PASS metering: floor and bandwidth-proportional delay ($slow ms)")

    // --- parser rejects garbage -------------------------------------------
    for (bad in listOf("", "import os", "user.enabled or True", "open('x')", "user.username == \"x y\"")) {
      var threw = false
      try { GuestServer.parseRules(listOf(bad)) } catch (e: IllegalArgumentException) { threw = true }
      check(threw) { "must reject: $bad" }
    }
    println("PASS policy parser rejects unsupported Python")

    // --- password verifier interop ----------------------------------------
    check(GuestServer.pbkdf2(password, salt) == hash) { "pbkdf2 interop" }
    println("PASS PBKDF2-HMAC-SHA256 60k interop")

    // --- captive portal probes & /capport API -----------------------------
    request("/logout", "logout=1", cookie = login.cookie)
    server.revokeIp("127.0.0.1")
    val capUnauth = request("/capport")
    check(capUnauth.status == 200 && JSONObject(capUnauth.body).getBoolean("captive")) { "capport unauth: ${capUnauth.body}" }
    val probeConn = URL("http://127.0.0.1:8080/generate_204").openConnection() as HttpURLConnection
    probeConn.instanceFollowRedirects = false
    check(probeConn.responseCode == 302 && (probeConn.getHeaderField("Location") ?: "").contains("8080")) {
      "probe redirect failed: ${probeConn.responseCode}"
    }
    probeConn.disconnect()
    println("PASS captive probe 302 redirect & /capport captive=true")

    // --- proxy server: unauthenticated redirect, auth tunnel, rate limit, quota cutoff ---
    val dummyOrigin = ServerSocket(0)
    val originPort = dummyOrigin.localPort
    val originThread = Thread {
      while (!dummyOrigin.isClosed) {
        try {
          val s = dummyOrigin.accept()
          Thread {
            s.use { sock ->
              val buf = ByteArray(1024)
              sock.getInputStream().read(buf)
              val payload = "A".repeat(40_000)
              val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${payload.length}\r\nConnection: close\r\n\r\n$payload"
              sock.getOutputStream().write(resp.toByteArray())
              sock.getOutputStream().flush()
            }
          }.start()
        } catch (_: Exception) { break }
      }
    }.apply { isDaemon = true; start() }

    val proxyPort = 18888
    val proxy = GuestProxyServer(server, port = proxyPort)
    proxy.start()
    try {
      // Unauthenticated HTTP via proxy must return 302 to portal
      val unauthProxyConn = URL("http://127.0.0.1:$originPort/hello").openConnection(
        Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort)),
      ) as HttpURLConnection
      unauthProxyConn.instanceFollowRedirects = false
      check(unauthProxyConn.responseCode == 302) { "unauth proxy must redirect, got ${unauthProxyConn.responseCode}" }
      unauthProxyConn.disconnect()
      println("PASS unauthenticated proxy request blocked & redirected to portal")

      // Authenticate, verify /generate_204 -> 204 and /capport -> captive=false
      server.update(makeConfig(quota = 0.0001, bandwidth = 0.5)) // ~107 KB quota, 0.5 Mbps
      val okLogin = request("/login", "username=alice&password=$password")
      check(okLogin.status == 200) { "relogin ok" }
      val probeAuthed = URL("http://127.0.0.1:8080/generate_204").openConnection() as HttpURLConnection
      probeAuthed.instanceFollowRedirects = false
      check(probeAuthed.responseCode == 204) { "authed probe expected 204, got ${probeAuthed.responseCode}" }
      probeAuthed.disconnect()
      val capAuth = request("/capport")
      check(!JSONObject(capAuth.body).getBoolean("captive")) { "capport auth" }
      println("PASS authenticated captive probe 204 & /capport captive=false")

      // Fetch 40KB through proxy at 0.5 Mbps (~640ms expected); then hit ~107KB quota
      val t0 = System.currentTimeMillis()
      val p1 = URL("http://127.0.0.1:$originPort/1").openConnection(
        Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort)),
      ) as HttpURLConnection
      val b1 = p1.inputStream.readBytes()
      p1.disconnect()
      val elapsed = System.currentTimeMillis() - t0
      check(b1.size == 40_000) { "expected 40000 bytes, got ${b1.size}" }
      println("PASS authenticated proxy download (${b1.size} B in ${elapsed}ms at 0.5 Mbps)")

      // Exhaust small quota on subsequent requests
      for (k in 2..4) {
        try {
          val pk = URL("http://127.0.0.1:$originPort/$k").openConnection(
            Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort)),
          ) as HttpURLConnection
          pk.inputStream.readBytes()
          pk.disconnect()
        } catch (_: Exception) {}
      }
      check(!server.authorizeClient("127.0.0.1").allowed) { "quota must revoke client automatically" }
      println("PASS proxy byte accounting & automatic quota cutoff")
    } finally {
      proxy.stop()
      dummyOrigin.close()
      originThread.interrupt()
    }

    println("ALL EXTRA INTEGRITY TESTS PASSED")
  } finally {
    server.stop()
  }
}
