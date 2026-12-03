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

      // --- shared per-username cap revokes ALL logged-in devices -----------
      val sharedEvents = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
      val sharedCfg = JSONObject()
        .put("html", "<h1>Shared cap portal</h1>")
        .put("rules", JSONArray(listOf("user.enabled", "user.within_quota")))
        .put(
          "users",
          JSONArray().put(
            JSONObject()
              .put("name", "shareduser")
              .put("hash", hash)
              .put("salt", salt)
              .put("enabled", true)
              .put("quota", 0.0001) // ~107 KB total across ALL devices
              .put("bandwidth", 10.0),
          ),
        )
      val multiServer = GuestServer("127.0.0.1", sharedCfg, port = 18082)
      multiServer.listener = object : GuestServer.Listener {
        override fun onClientAuthenticated(ip: String, username: String) {}
        override fun onClientRevoked(ip: String, reason: String) {
          sharedEvents.add(ip to reason)
        }
        override fun onClientKicked(ip: String) {}
      }
      multiServer.start(3000, true)
      try {
        fun reqMulti(
          path: String,
          body: String? = null,
          forward: String? = null,
          ua: String = "",
          extraHeaders: Map<String, String> = emptyMap(),
        ): Int {
          val conn = URL("http://127.0.0.1:18082$path").openConnection() as HttpURLConnection
          conn.instanceFollowRedirects = false
          if (forward != null) conn.setRequestProperty("X-Forwarded-For", forward)
          if (ua.isNotEmpty()) conn.setRequestProperty("User-Agent", ua)
          extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
          if (body != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(body.toByteArray()) }
          }
          val code = conn.responseCode
          conn.disconnect()
          return code
        }

        // Log in two different IPs under the exact same username
        check(reqMulti("/login", "username=shareduser&password=$password", forward = "10.10.0.11") == 200)
        check(reqMulti("/login", "username=shareduser&password=$password", forward = "10.10.0.12") == 200)
        check(multiServer.isIpAuthorized("10.10.0.11") && multiServer.isIpAuthorized("10.10.0.12"))

        // Device 1 consumes 60 KB -> both still authorized
        check(!multiServer.recordExternalTraffic("10.10.0.11", null, 60_000L, 0L))
        check(multiServer.isIpAuthorized("10.10.0.11") && multiServer.isIpAuthorized("10.10.0.12"))

        // Device 2 consumes 60 KB -> combined > 107 KB -> BOTH devices MUST be revoked!
        check(multiServer.recordExternalTraffic("10.10.0.12", null, 60_000L, 0L))
        check(!multiServer.isIpAuthorized("10.10.0.11")) { "Device 1 must lose access when shared cap reached" }
        check(!multiServer.isIpAuthorized("10.10.0.12")) { "Device 2 must lose access when shared cap reached" }
        val revokedSet = sharedEvents.filter { it.second == "quota" }.map { it.first }.toSet()
        check(revokedSet.containsAll(setOf("10.10.0.11", "10.10.0.12"))) {
          "Both IPs must receive onClientRevoked('quota'), got $sharedEvents"
        }
        println("PASS shared per-username cap revokes ALL devices ($revokedSet)")

        // --- device identification + captive portal UA/Client-Hints backup ---
        // 1. AOSP NetworkMonitor /generate_204 probe spoofs X11; Linux x86_64
        reqMulti(
          "/generate_204",
          forward = "10.30.0.21",
          ua = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.32 Safari/537.36",
        )
        // 2. Samsung CaptivePortalLogin / browser subsequently opens / and posts /client-info
        reqMulti(
          "/",
          forward = "10.30.0.21",
          ua = "Mozilla/5.0 (Linux; Android 13; SM-A217F Build/TP1A.220624.014) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
        )
        reqMulti(
          "/client-info",
          body = "client_ua=Mozilla%2F5.0+(Linux%3B+Android+13%3B+SM-A217F)+Mobile&client_platform=Android&client_model=SM-A217F&client_mobile=true&client_touch=5",
          forward = "10.30.0.21",
        )
        // 3. Genuine Linux desktop laptop connects cleanly
        reqMulti(
          "/",
          forward = "10.30.0.22",
          ua = "Mozilla/5.0 (X11; Linux x86_64; rv:131.0) Gecko/20100101 Firefox/131.0",
        )
        reqMulti(
          "/client-info",
          body = "client_ua=Mozilla%2F5.0+(X11%3B+Linux+x86_64)+Firefox%2F131.0&client_platform=Linux&client_mobile=false&client_touch=0",
          forward = "10.30.0.22",
        )
        // 4. Desktop-mode browser on Android with Sec-CH-UA-Platform header
        // (Use a raw Socket because JDK HttpURLConnection strips Sec-* restricted headers by default.)
        Socket("127.0.0.1", 18082).use { chSock ->
          val rawReq = (
            "GET / HTTP/1.1\r\n" +
              "Host: 127.0.0.1:18082\r\n" +
              "X-Forwarded-For: 10.30.0.23\r\n" +
              "User-Agent: Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36\r\n" +
              "Sec-CH-UA-Platform: \"Android\"\r\n" +
              "Sec-CH-UA-Model: \"Pixel 8\"\r\n" +
              "Sec-CH-UA-Mobile: ?1\r\n" +
              "Connection: close\r\n\r\n"
            ).toByteArray()
          chSock.getOutputStream().write(rawReq)
          chSock.getOutputStream().flush()
          chSock.getInputStream().readBytes()
        }

        val multiSnap = multiServer.snapshot()
        val devByIp = (0 until multiSnap.length())
          .map { multiSnap.getJSONObject(it) }
          .associateBy { it.getString("ip") }
        val androidDev = devByIp.getValue("10.30.0.21")
        val linuxDev = devByIp.getValue("10.30.0.22")
        val chAndroidDev = devByIp.getValue("10.30.0.23")
        check(androidDev.getString("name").contains("Android") && androidDev.getString("name").contains("SM-A217F")) {
          "Expected Samsung Android name, got ${androidDev.getString("name")}"
        }
        check(androidDev.getString("kind") == "phone-portrait-outline") {
          "Expected phone icon for Android, got ${androidDev.getString("kind")}"
        }
        check(linuxDev.getString("name") == "Linux device" && linuxDev.getString("kind") == "laptop-outline") {
          "Expected Linux laptop classification, got $linuxDev"
        }
        check(chAndroidDev.getString("name").contains("Android") && chAndroidDev.getString("kind") == "phone-portrait-outline") {
          "Expected Client-Hints Android classification, got $chAndroidDev"
        }
        println("PASS device identification distinguishes Android vs Linux after probe + portal UA/Client-Hints")

        // --- quota reset + top-up unblocks capped account mid-session ---
        check(reqMulti("/login", "username=shareduser&password=$password", forward = "10.10.0.11") == 401)
        multiServer.resetUserUsage("shareduser")
        check(reqMulti("/login", "username=shareduser&password=$password", forward = "10.10.0.11") == 200) {
          "resetUserUsage must immediately allow re-login"
        }
        println("PASS resetUserUsage clears ledger and unlocks account immediately")
      } finally {
        multiServer.stop()
      }

      // --- custom fields, per-user rules, directory DB lookup & HTTP webhook verification ---
      val mockHook = ServerSocket(0)
      val hookPort = mockHook.localPort
      val hookThread = Thread {
        while (!mockHook.isClosed) {
          try {
            val s = mockHook.accept()
            Thread {
              s.use { sock ->
                val raw = ByteArrayOutputStream()
                val ins = sock.getInputStream()
                val buf = ByteArray(4096)
                val n = ins.read(buf)
                if (n > 0) raw.write(buf, 0, n)
                val reqText = raw.toString()
                val jsonBody = if (reqText.contains("\"ROLL-DENY\"")) {
                  """{"allowed":false,"message":"Rejected by external DB"}"""
                } else {
                  """{"allowed":true}"""
                }
                val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${jsonBody.length}\r\nConnection: close\r\n\r\n$jsonBody"
                sock.getOutputStream().write(resp.toByteArray())
                sock.getOutputStream().flush()
              }
            }.start()
          } catch (_: Exception) { break }
        }
      }.apply { isDaemon = true; start() }

      val customUsers = JSONArray()
        .put(
          JSONObject()
            .put("name", "alice")
            .put("hash", hash)
            .put("salt", salt)
            .put("enabled", true)
            .put("quota", 2.0)
            .put("bandwidth", 10.0)
            .put("meta", JSONObject().put("roll_no", "CS101"))
            .put("customRule", JSONArray(listOf("form.roll_no == user.meta.roll_no"))),
        )
        .put(
          JSONObject()
            .put("name", "bob")
            .put("hash", hash)
            .put("salt", salt)
            .put("enabled", true)
            .put("quota", 2.0)
            .put("bandwidth", 10.0)
            .put("meta", JSONObject().put("roll_no", "ROLL-DENY")),
        )
      val customCfg = JSONObject()
        .put("html", "<h1>College Wi-Fi</h1>")
        .put(
          "rules",
          JSONArray(
            listOf(
              "user.enabled",
              "user.within_quota",
              """form.roll_no matches "^(CS[0-9]{3}|ROLL-DENY)$"""",
              """db.match("roll_no", user)""",
            ),
          ),
        )
        .put("denialMessage", "Invalid college roll number")
        .put(
          "fields",
          JSONArray().put(
            JSONObject()
              .put("key", "roll_no")
              .put("label", "Roll Number")
              .put("type", "text")
              .put("required", true),
          ),
        )
        .put(
          "directory",
          JSONArray()
            .put(JSONObject().put("roll_no", "CS101").put("username", "alice"))
            .put(JSONObject().put("roll_no", "ROLL-DENY").put("username", "bob")),
        )
        .put(
          "webhook",
          JSONObject()
            .put("enabled", true)
            .put("url", "http://127.0.0.1:$hookPort/verify")
            .put("timeoutMs", 2500)
            .put("failOpen", false),
        )
        .put("users", customUsers)

      val customServer = GuestServer("127.0.0.1", customCfg, port = 18083)
      customServer.start(3000, true)
      try {
        fun reqCustom(path: String, body: String? = null, ip: String = "10.40.0.5"): Pair<Int, String> {
          val conn = URL("http://127.0.0.1:18083$path").openConnection() as HttpURLConnection
          conn.setRequestProperty("X-Forwarded-For", ip)
          if (body != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(body.toByteArray()) }
          }
          val status = conn.responseCode
          val text = (if (status >= 400) conn.errorStream else conn.inputStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
          conn.disconnect()
          return status to text
        }

        val (pCode, pHtml) = reqCustom("/")
        check(pCode == 200 && pHtml.contains("""name="roll_no"""")) { "Portal must inject custom roll_no input" }
        val (mCode, mBody) = reqCustom("/login", "username=alice&password=$password")
        check(mCode == 401 && mBody.contains("Roll Number is required")) { "Missing required custom field must fail" }
        val (wCode, wBody) = reqCustom("/login", "username=alice&password=$password&roll_no=CS999")
        check(wCode == 401 && wBody.contains("Invalid college roll number")) { "Directory/meta mismatch must fail with custom message" }
        val (hkCode, hkBody) = reqCustom("/login", "username=bob&password=$password&roll_no=ROLL-DENY")
        check(hkCode == 401 && hkBody.contains("Rejected by external DB")) { "Webhook denial message must propagate" }
        val (okCode, okBody) = reqCustom("/login", "username=alice&password=$password&roll_no=CS101")
        check(okCode == 200 && okBody.contains("Access granted")) { "Valid roll_no + directory + webhook must succeed" }

        val customSnap = customServer.snapshot()
        val devFields = (0 until customSnap.length())
          .map { customSnap.getJSONObject(it) }
          .first { it.getString("ip") == "10.40.0.5" }
          .getJSONObject("fields")
        check(devFields.getString("roll_no") == "CS101") { "Submitted portal fields must be recorded on device" }
        println("PASS custom portal fields, per-user rule, CSV directory match, and webhook verification")
      } finally {
        customServer.stop()
        mockHook.close()
        hookThread.interrupt()
      }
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
