package expo.modules.portalhotspot

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * GuestServer — captive-portal HTTP service for both Rooted Open Gateway
 * mode and Non-Rooted Local Hotspot + Proxy mode.
 *
 * Pure Kotlin + NanoHTTPD + org.json (no android.* imports) so the exact same
 * file compiles in the JVM test harness and inside the Android app.
 */
class GuestServer(
  hostname: String,
  config: JSONObject,
  port: Int = PORT,
) : NanoHTTPD(hostname, port) {

  interface Listener {
    fun onClientAuthenticated(ip: String, username: String)
    fun onClientRevoked(ip: String, reason: String)
    fun onClientKicked(ip: String)
  }

  data class ProxyAuthResult(
    val allowed: Boolean,
    val username: String?,
    val bandwidthMbps: Double,
    val remainingBytes: Long,
    val reason: String?,
  )

  @Volatile var listener: Listener? = null
  @Volatile var portalHostProvider: (() -> String)? = null
  @Volatile var proxyPort: Int = 0
  @Volatile var engineMode: String = "gateway"

  private val lock = Any()

  private var html: String = DEFAULT_HTML
  private var rules: List<Rule> = parseRules(DEFAULT_RULES)
  private var users: Map<String, Account> = emptyMap()

  /** username -> total bytes served/forwarded (survives reauthentication) */
  private val usage = LinkedHashMap<String, Long>()

  /** session token -> username */
  private val sessions = HashMap<String, String>()

  /** session token -> client ip */
  private val sessionIps = HashMap<String, String>()

  /** remote ip -> authenticated username */
  private val authorizedIps = HashMap<String, String>()

  /** remote ip -> visitor */
  private val devices = LinkedHashMap<String, Device>()

  private val random = SecureRandom()

  init {
    applyConfig(config)
  }

  // ------------------------------------------------------------- public API

  /** Hot-reload html / rules / users. Visitors, sessions, ledgers persist. */
  fun update(config: JSONObject) {
    val revoked = ArrayList<Pair<String, String>>()
    synchronized(lock) {
      applyConfig(config)
      val iter = authorizedIps.entries.iterator()
      while (iter.hasNext()) {
        val (ip, uname) = iter.next()
        val acct = users[uname]
        val reason = when {
          acct == null -> "removed"
          !acct.enabled -> "paused"
          quotaExceededLocked(acct, uname) -> "quota"
          !policyAllowsLocked(acct) -> "policy"
          else -> null
        }
        if (reason != null) {
          iter.remove()
          devices[ip]?.let {
            it.user = null
            it.down = 0.0
            it.up = 0.0
          }
          revoked.add(ip to reason)
        }
      }
    }
    revoked.forEach { (ip, reason) -> listener?.onClientRevoked(ip, reason) }
  }

  /** Devices seen on the portal/network recently, newest activity first. */
  fun snapshot(): JSONArray {
    synchronized(lock) {
      val now = System.currentTimeMillis()
      refreshRatesLocked(now)
      val out = JSONArray()
      devices.values
        .filter { now - it.lastSeen <= DEVICE_KEEP_MS }
        .sortedByDescending { it.lastSeen }
        .forEach { out.put(it.toJson()) }
      return out
    }
  }

  /** username -> bytes served/forwarded (every configured user present). */
  fun usage(): JSONObject {
    synchronized(lock) {
      val out = JSONObject()
      users.keys.forEach { name -> out.put(name, usage[name] ?: 0L) }
      usage.keys.forEach { name -> if (!out.has(name)) out.put(name, usage[name] ?: 0L) }
      return out
    }
  }

  fun authorizedClients(): Map<String, Account> = synchronized(lock) {
    val out = LinkedHashMap<String, Account>()
    authorizedIps.forEach { (ip, uname) ->
      users[uname]?.let { out[ip] = it }
    }
    out
  }

  fun authorizeClient(ip: String): ProxyAuthResult {
    var revokedReason: String? = null
    val result = synchronized(lock) {
      val uname = authorizedIps[ip]
      val acct = uname?.let { users[it] }
      when {
        uname == null || acct == null ->
          ProxyAuthResult(false, null, 0.0, 0L, "unauthenticated")
        !acct.enabled -> {
          authorizedIps.remove(ip)
          devices[ip]?.user = null
          revokedReason = "paused"
          ProxyAuthResult(false, null, 0.0, 0L, "paused")
        }
        quotaExceededLocked(acct, uname) -> {
          authorizedIps.remove(ip)
          devices[ip]?.user = null
          revokedReason = "quota"
          ProxyAuthResult(false, null, 0.0, 0L, "quota")
        }
        !policyAllowsLocked(acct) -> {
          authorizedIps.remove(ip)
          devices[ip]?.user = null
          revokedReason = "policy"
          ProxyAuthResult(false, null, 0.0, 0L, "policy")
        }
        else -> {
          val capBytes = quotaBytesLocked(acct)
          val used = usage[uname] ?: 0L
          val remaining = (capBytes - used).coerceAtLeast(0L)
          ProxyAuthResult(true, uname, acct.bandwidthMbps, remaining, null)
        }
      }
    }
    revokedReason?.let { listener?.onClientRevoked(ip, it) }
    return result
  }

  /**
   * Record real internet traffic (from proxy or kernel iptables counters).
   * Returns true if the user hit their data quota on this update.
   */
  fun recordExternalTraffic(
    ip: String,
    username: String?,
    downBytes: Long,
    upBytes: Long,
  ): Boolean {
    if (downBytes <= 0L && upBytes <= 0L) return false
    var quotaHit = false
    synchronized(lock) {
      val now = System.currentTimeMillis()
      val d = devices[ip] ?: deviceLocked(ip, "")
      d.lastSeen = now
      d.downBytesWindow += downBytes
      d.upBytesWindow += upBytes
      d.totalBytes += (downBytes + upBytes)

      val uname = username ?: authorizedIps[ip]
      if (uname != null) {
        usage[uname] = (usage[uname] ?: 0L) + downBytes + upBytes
        val acct = users[uname]
        if (acct != null && quotaExceededLocked(acct, uname)) {
          quotaHit = true
          val ipsToRevoke = authorizedIps.filterValues { it == uname }.keys.toList()
          ipsToRevoke.forEach { targetIp ->
            authorizedIps.remove(targetIp)
            devices[targetIp]?.let {
              it.user = null
              it.down = 0.0
              it.up = 0.0
            }
          }
          sessions.entries.removeIf { it.value == uname }
        }
      }
    }
    if (quotaHit) {
      listener?.onClientRevoked(ip, "quota")
    }
    return quotaHit
  }

  fun upsertNeighborDevice(ip: String, mac: String?, nameHint: String? = null) {
    synchronized(lock) {
      val d = devices.getOrPut(ip) {
        Device(
          id = "dev-" + ip.replace('.', '-').replace(':', '-'),
          name = nameHint?.takeIf { it.isNotBlank() } ?: "Wi-Fi client",
          ip = ip,
          kind = "phone-portrait-outline",
          createdAt = System.currentTimeMillis(),
        )
      }
      if (!mac.isNullOrBlank()) d.mac = mac
      if (!nameHint.isNullOrBlank() && (d.name == "Unknown device" || d.name == "Wi-Fi client")) {
        d.name = nameHint
      }
      d.lastSeen = System.currentTimeMillis()
    }
  }

  fun revokeIp(ip: String) {
    val changed: Boolean
    synchronized(lock) {
      changed = authorizedIps.remove(ip) != null
      val tokens = sessionIps.filterValues { it == ip }.keys.toList()
      tokens.forEach { t ->
        sessions.remove(t)
        sessionIps.remove(t)
      }
      devices[ip]?.let {
        it.user = null
        it.down = 0.0
        it.up = 0.0
      }
    }
    if (changed) listener?.onClientRevoked(ip, "admin")
  }

  fun kickIp(ip: String) {
    synchronized(lock) {
      authorizedIps.remove(ip)
      val tokens = sessionIps.filterValues { it == ip }.keys.toList()
      tokens.forEach { t ->
        sessions.remove(t)
        sessionIps.remove(t)
      }
      devices.remove(ip)
    }
    listener?.onClientKicked(ip)
  }

  // -------------------------------------------------------------- serve()

  override fun serve(session: IHTTPSession): Response {
    val ip = remoteIp(session)
    val uri = session.uri.substringBefore('?')
    return try {
      when {
        session.method == Method.GET && (uri == "/capport" || uri == "/capport-api") ->
          handleCapport(ip, session)
        session.method == Method.GET && uri == "/proxy.pac" ->
          handleProxyPac(session)
        session.method == Method.GET && isCaptiveProbeUri(uri) ->
          handleCaptiveProbe(uri, ip, session)
        session.method == Method.POST && uri == "/login" ->
          handleLogin(session, ip)
        session.method == Method.POST && uri == "/logout" ->
          handleLogout(session, ip)
        session.method == Method.GET && uri == "/" ->
          handlePage(session, ip)
        session.method == Method.GET && isForeignHost(session) && !authorizeClient(ip).allowed ->
          redirectToPortal(session)
        else ->
          htmlResponse(Response.Status.NOT_FOUND, "<!doctype html><p>Not found</p>")
      }
    } catch (_: Exception) {
      htmlResponse(Response.Status.INTERNAL_ERROR, "<!doctype html><p>Portal error</p>")
    }
  }

  // ------------------------------------------------------------- routes

  private fun handleCapport(ip: String, session: IHTTPSession): Response {
    val auth = authorizeClient(ip)
    val json = JSONObject()
    if (auth.allowed) {
      json.put("captive", false)
      json.put("seconds-remaining", 3600)
      if (auth.remainingBytes < Long.MAX_VALUE / 2) {
        json.put("bytes-remaining", auth.remainingBytes)
      }
    } else {
      json.put("captive", true)
      json.put("user-portal-url", portalBaseUrl(session))
      json.put("venue-info-url", portalBaseUrl(session))
    }
    val resp = newFixedLengthResponse(Response.Status.OK, "application/captive+json", json.toString())
    resp.addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
    return resp
  }

  private fun handleProxyPac(session: IHTTPSession): Response {
    val host = portalHost(session)
    val p = proxyPort
    val pac = if (p > 0) {
      "function FindProxyForURL(url, host) {" +
        " if (isPlainHostName(host) || shExpMatch(host, \"192.168.*\") || shExpMatch(host, \"10.*\") || shExpMatch(host, \"127.*\")) return \"DIRECT\";" +
        " return \"PROXY $host:$p; DIRECT\";" +
        "}"
    } else {
      "function FindProxyForURL(url, host) { return \"DIRECT\"; }"
    }
    val resp = newFixedLengthResponse(Response.Status.OK, "application/x-ns-proxy-autoconfig", pac)
    resp.addHeader("Cache-Control", "no-store")
    return resp
  }

  private fun handleCaptiveProbe(uri: String, ip: String, session: IHTTPSession): Response {
    val ua = session.headers["user-agent"] ?: ""
    synchronized(lock) {
      val d = deviceLocked(ip, ua)
      d.lastSeen = System.currentTimeMillis()
    }
    if (!authorizeClient(ip).allowed) {
      return redirectToPortal(session)
    }
    return when {
      uri == "/generate_204" || uri == "/gen_204" || uri == "/mobile/status.php" ->
        newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "")
      uri == "/hotspot-detect.html" || uri == "/library/test/success.html" ->
        htmlResponse(Response.Status.OK, "<HTML><HEAD><TITLE>Success</TITLE></HEAD><BODY>Success</BODY></HTML>")
      uri == "/connecttest.txt" ->
        newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "Microsoft Connect Test")
      uri == "/ncsi.txt" ->
        newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "Microsoft NCSI")
      else ->
        newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "success")
    }
  }

  private fun redirectToPortal(session: IHTTPSession): Response {
    val target = portalBaseUrl(session)
    val body = "<!doctype html><html><head><meta http-equiv=\"refresh\" content=\"0;url=$target\"></head>" +
      "<body><p>Redirecting to <a href=\"$target\">Guest Portal</a>...</p></body></html>"
    val status302 = object : Response.IStatus {
      override fun getRequestStatus(): Int = 302
      override fun getDescription(): String = "302 Found"
    }
    val resp = newFixedLengthResponse(status302, "text/html; charset=utf-8", body)
    resp.addHeader("Location", target)
    resp.addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
    resp.addHeader("Pragma", "no-cache")
    return resp
  }

  private fun handlePage(session: IHTTPSession, ip: String): Response {
    val token = cookieToken(session)
    val ua = session.headers["user-agent"] ?: ""
    var revokedReason: String? = null
    val plan = synchronized(lock) {
      val device = deviceLocked(ip, ua)
      device.lastSeen = System.currentTimeMillis()
      val username = token?.let { sessions[it] } ?: authorizedIps[ip]
      val account = username?.let { users[it] }
      when {
        username == null || account == null ->
          Plan(pageLocked(renderGate(null)), Response.Status.OK, null)
        !account.enabled -> {
          token?.let { sessions.remove(it); sessionIps.remove(it) }
          if (authorizedIps.remove(ip) != null) revokedReason = "paused"
          device.user = null
          Plan(pageLocked(renderGate(MSG_PAUSED)), Response.Status.OK, null)
        }
        quotaExceededLocked(account, username) -> {
          token?.let { sessions.remove(it); sessionIps.remove(it) }
          if (authorizedIps.remove(ip) != null) revokedReason = "quota"
          device.user = null
          Plan(pageLocked(renderGate(MSG_QUOTA)), Response.Status.OK, null)
        }
        !policyAllowsLocked(account) -> {
          token?.let { sessions.remove(it); sessionIps.remove(it) }
          if (authorizedIps.remove(ip) != null) revokedReason = "policy"
          device.user = null
          Plan(pageLocked(renderGate(MSG_POLICY)), Response.Status.OK, null)
        }
        else -> {
          device.user = username
          authorizedIps[ip] = username
          Plan(pageLocked(renderGranted(username, account, portalHost(session))), Response.Status.OK, username)
        }
      }
    }
    revokedReason?.let { listener?.onClientRevoked(ip, it) }
    return finalize(plan, ip, session)
  }

  private fun handleLogin(session: IHTTPSession, ip: String): Response {
    val params = HashMap<String, String>()
    session.parseBody(params)
    session.parameters.forEach { (k, v) -> params.putIfAbsent(k, v.firstOrNull() ?: return@forEach) }
    val username = params["username"]?.trim() ?: ""
    val password = params["password"] ?: ""
    val ua = session.headers["user-agent"] ?: ""

    val result: LoginResult = synchronized(lock) {
      val device = deviceLocked(ip, ua)
      device.lastSeen = System.currentTimeMillis()
      val account = users[username]
      val failure = when {
        account == null -> {
          pbkdf2(password, DUMMY_SALT)
          MSG_CREDENTIALS
        }
        !constantTimeEquals(pbkdf2(password, account.salt), account.hash) -> MSG_CREDENTIALS
        !account.enabled -> MSG_PAUSED
        quotaExceededLocked(account, username) -> MSG_QUOTA
        !policyAllowsLocked(account) -> MSG_POLICY
        else -> null
      }
      if (failure == null) {
        val token = newToken()
        sessions[token] = username
        sessionIps[token] = ip
        authorizedIps[ip] = username
        device.user = username
        LoginResult(
          Plan(pageLocked(renderGranted(username, account!!, portalHost(session))), Response.Status.OK, username),
          token,
        )
      } else {
        LoginResult(Plan(pageLocked(renderGate(failure)), Response.Status.UNAUTHORIZED, null), null)
      }
    }
    if (result.cookie != null) {
      listener?.onClientAuthenticated(ip, username)
    }
    return finalize(result.plan, ip, session, result.cookie)
  }

  private fun handleLogout(session: IHTTPSession, ip: String): Response {
    val params = HashMap<String, String>()
    try {
      session.parseBody(params)
    } catch (_: Exception) {
    }
    val token = cookieToken(session)
    val wasAuthed: Boolean
    val plan = synchronized(lock) {
      token?.let {
        sessions.remove(it)
        sessionIps.remove(it)
      }
      wasAuthed = authorizedIps.remove(ip) != null
      devices[ip]?.let {
        it.user = null
        it.down = 0.0
        it.up = 0.0
        it.lastSeen = System.currentTimeMillis()
      }
      Plan(pageLocked(renderGate(null)), Response.Status.OK, null)
    }
    if (wasAuthed) {
      listener?.onClientRevoked(ip, "logout")
    }
    return finalize(plan, ip, session)
  }

  // ------------------------------------------------------------- rendering

  private fun pageLocked(content: String): String = buildString {
    append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
    append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
    append("<title>Guest portal</title><style>")
    append(
      "body{margin:0;font:15px/1.55 system-ui,-apple-system,sans-serif;background:#0e1017;" +
        "color:#f1f1f8;display:flex;min-height:100vh;align-items:center;justify-content:center}" +
        ".card{width:min(420px,92vw);background:#171a25;" +
        "border:1px solid #2a2d3a;border-radius:14px;padding:26px;box-sizing:border-box}" +
        "h1{font-size:24px;letter-spacing:-.5px;margin:8px 0 6px}h2{margin:0 0 6px;font-size:18px}" +
        "p{color:#a1a5b6;margin:6px 0;font-size:14px}" +
        ".eyebrow{color:#b6a3f5;font-size:11px;letter-spacing:2px;font-weight:700;text-transform:uppercase}" +
        "form{display:flex;flex-direction:column;gap:10px;margin-top:16px}" +
        "input{padding:12px;border-radius:8px;border:1px solid #2a2d3a;background:#11141d;" +
        "color:#f1f1f8;font-size:14px;min-height:44px;box-sizing:border-box}" +
        "input:focus{outline:none;border-color:#9e83f0}" +
        "button{padding:12px;border-radius:8px;border:0;background:#b7a1ee;color:#21182e;" +
        "font-weight:700;font-size:14px;min-height:44px;cursor:pointer}" +
        "button.alt{background:#1d202e;color:#f1f1f8;border:1px solid #2a2d3a}" +
        ".err{background:#3f2630;color:#ffb8bd;padding:10px;border-radius:8px;font-size:13px}" +
        ".ok{background:#203832;color:#90e8c5;padding:10px;border-radius:8px;font-size:13px}" +
        ".meta{background:#11141d;border:1px solid #2a2d3a;border-radius:8px;padding:10px;margin-top:10px;font-size:12px;color:#c2bed2}" +
        "</style></head><body><main class=\"card\">",
    )
    append(content)
    append("</main></body></html>")
  }

  private fun renderGate(error: String?): String = buildString {
    append("<p class=\"eyebrow\">Guest network</p>")
    append(html)
    if (error != null) append("<div class=\"err\">$error</div>")
    append("<form method=\"post\" action=\"/login\">")
    append("<input type=\"text\" name=\"username\" placeholder=\"Username\" autocomplete=\"username\" required>")
    append("<input type=\"password\" name=\"password\" placeholder=\"Password\" autocomplete=\"current-password\" required>")
    append("<button type=\"submit\">Sign in</button>")
    append("</form>")
  }

  private fun renderGranted(username: String, account: Account, host: String): String = buildString {
    append("<p class=\"eyebrow\">Guest network</p>")
    append(html)
    append("<div class=\"ok\">Access granted</div>")
    append("<h2>Signed in as ${escape(username)}</h2>")
    val used = usage[username] ?: 0L
    append(
      "<p>${formatBytes(used)} of ${formatBytes(quotaBytesLocked(account))} used · " +
        "${trimRate(account.bandwidthMbps)} Mbps limit</p>",
    )
    if (proxyPort > 0) {
      append(
        "<div class=\"meta\">Wi-Fi HTTP Proxy: <b>${escape(host)}:$proxyPort</b>" +
          "<br>Keep this setting configured on your device to browse the internet.</div>",
      )
    }
    append(
      "<form method=\"post\" action=\"/logout\">" +
        "<input type=\"hidden\" name=\"logout\" value=\"1\">" +
        "<button class=\"alt\" type=\"submit\">Sign out</button></form>",
    )
  }

  // ----------------------------------------------------------- finalization

  private data class Plan(val body: String, val status: Response.Status, val user: String?)
  private data class LoginResult(val plan: Plan, val cookie: String?)

  private fun finalize(plan: Plan, ip: String, session: IHTTPSession, cookie: String? = null): Response {
    val bytes = plan.body.toByteArray(Charsets.UTF_8).size.toLong()
    val delayMs: Long = synchronized(lock) {
      val token = cookie ?: cookieToken(session)
      val username = plan.user ?: token?.let { sessions[it] }
      devices[ip]?.let {
        it.downBytesWindow += bytes
        it.totalBytes += bytes
        it.lastSeen = System.currentTimeMillis()
      }
      if (username != null) {
        usage[username] = (usage[username] ?: 0L) + bytes
        meterDelayMs(bytes, users[username]?.bandwidthMbps ?: DEFAULT_BANDWIDTH_MBPS)
      } else {
        meterDelayMs(bytes, DEFAULT_BANDWIDTH_MBPS)
      }
    }
    if (delayMs > 0) {
      try {
        Thread.sleep(delayMs)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
    }
    val resp = htmlResponse(plan.status, plan.body)
    resp.addHeader("Cache-Control", "no-store")
    if (cookie != null) {
      resp.addHeader("Set-Cookie", "$COOKIE_NAME=$cookie; Path=/; HttpOnly; SameSite=Lax")
    }
    return resp
  }

  private fun htmlResponse(status: Response.Status, body: String): Response =
    newFixedLengthResponse(status, "text/html; charset=utf-8", body)

  // --------------------------------------------------------------- config

  private fun applyConfig(config: JSONObject) {
    html = config.optString("html", DEFAULT_HTML).ifBlank { DEFAULT_HTML }
    val rawRules = config.optJSONArray("rules") ?: JSONArray(DEFAULT_RULES.toList())
    val parts = (0 until rawRules.length()).map { rawRules.getString(it) }
    rules = parseRules(parts)
    val rawUsers = config.optJSONArray("users") ?: JSONArray()
    val map = LinkedHashMap<String, Account>()
    for (i in 0 until rawUsers.length()) {
      val u = rawUsers.getJSONObject(i)
      val name = u.getString("name")
      map[name] = Account(
        name = name,
        hash = u.getString("hash").lowercase(Locale.ROOT),
        salt = u.getString("salt"),
        enabled = u.optBoolean("enabled", true),
        quotaGB = u.optDouble("quota", Double.MAX_VALUE),
        bandwidthMbps = u.optDouble("bandwidth", DEFAULT_BANDWIDTH_MBPS),
      )
    }
    users = map
    sessions.entries.removeIf { it.value !in map }
    sessionIps.entries.removeIf { it.key !in sessions }
    devices.values.forEach { d -> if (d.user != null && d.user !in map) d.user = null }
  }

  // --------------------------------------------------------------- policy

  private fun policyAllowsLocked(account: Account): Boolean = rules.all { rule ->
    when (rule) {
      Rule.True -> true
      Rule.False -> false
      Rule.Enabled -> account.enabled
      Rule.WithinQuota -> !quotaExceededLocked(account, account.name)
      Rule.SessionActive -> true
      is Rule.UsernameEq -> account.name == rule.value
      is Rule.UsernameNe -> account.name != rule.value
      is Rule.BandwidthCmp -> when (rule.op) {
        "<" -> account.bandwidthMbps < rule.value
        "<=" -> account.bandwidthMbps <= rule.value
        ">" -> account.bandwidthMbps > rule.value
        else -> account.bandwidthMbps >= rule.value
      }
    }
  }

  private fun quotaBytesLocked(account: Account): Long =
    if (account.quotaGB >= 1_000_000.0) Long.MAX_VALUE / 2
    else (account.quotaGB * GB).toLong().coerceAtLeast(1L)

  private fun quotaExceededLocked(account: Account, username: String): Boolean =
    (usage[username] ?: 0L) >= quotaBytesLocked(account)

  // --------------------------------------------------------------- devices

  private fun deviceLocked(ip: String, ua: String): Device =
    devices.getOrPut(ip) {
      Device(
        id = "dev-" + ip.replace('.', '-').replace(':', '-'),
        name = guessName(ua),
        ip = ip,
        kind = guessKind(ua),
        createdAt = System.currentTimeMillis(),
      )
    }.also { d ->
      if (ua.isNotBlank() && (d.name == "Unknown device" || d.name == "Wi-Fi client")) {
        d.name = guessName(ua)
        d.kind = guessKind(ua)
      }
    }

  private fun refreshRatesLocked(now: Long) {
    devices.values.forEach { d ->
      val elapsedSec = ((now - d.lastRateAt).coerceAtLeast(1L)) / 1000.0
      val downMbps = (d.downBytesWindow * 8.0) / (elapsedSec * 1_000_000.0)
      val upMbps = (d.upBytesWindow * 8.0) / (elapsedSec * 1_000_000.0)
      d.down = downMbps
      d.up = upMbps
      d.downBytesWindow = 0
      d.upBytesWindow = 0
      d.lastRateAt = now
      val totalMbps = downMbps + upMbps
      d.history.add(Math.round(totalMbps * 10.0) / 10.0)
      while (d.history.size > HISTORY_LEN) d.history.removeAt(0)
      d.connected = now - d.lastSeen <= DEVICE_ONLINE_MS
    }
  }

  // --------------------------------------------------------------- helpers

  private fun portalHost(session: IHTTPSession): String {
    portalHostProvider?.invoke()?.takeIf { it.isNotBlank() }?.let { return it }
    val hdr = session.headers["host"]?.substringBefore(':')?.trim()
    if (!hdr.isNullOrBlank() && (hdr.startsWith("192.168.") || hdr.startsWith("10.") || hdr == "127.0.0.1")) {
      return hdr
    }
    return "127.0.0.1"
  }

  private fun portalBaseUrl(session: IHTTPSession): String =
    "http://${portalHost(session)}:$listeningPort/"

  private fun isForeignHost(session: IHTTPSession): Boolean {
    val hdr = session.headers["host"]?.substringBefore(':')?.trim()?.lowercase(Locale.ROOT) ?: return false
    if (hdr.isEmpty() || hdr == "127.0.0.1" || hdr == "localhost") return false
    val local = portalHostProvider?.invoke()?.lowercase(Locale.ROOT)
    return local == null || hdr != local
  }

  private fun isCaptiveProbeUri(uri: String): Boolean = uri in CAPTIVE_PROBE_URIS

  private fun newToken(): String {
    val bytes = ByteArray(24)
    random.nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
  }

  private fun cookieToken(session: IHTTPSession): String? {
    val cookie = session.headers["cookie"] ?: return null
    return cookie.split(';')
      .map { it.trim() }
      .firstOrNull { it.startsWith("$COOKIE_NAME=") }
      ?.substring(COOKIE_NAME.length + 1)
      ?.takeIf { it.isNotEmpty() }
  }

  private fun remoteIp(session: IHTTPSession): String {
    val forwarded = session.headers["x-forwarded-for"]?.split(',')?.firstOrNull()?.trim()
    if (!forwarded.isNullOrEmpty()) return forwarded
    return session.remoteIpAddress ?: "unknown"
  }

  // ------------------------------------------------------------ companion

  companion object {
    const val PORT = 8080
    const val COOKIE_NAME = "pf_session"
    private const val GB = 1024L * 1024L * 1024L
    private const val MIN_METER_MS = 50L
    private const val DEFAULT_BANDWIDTH_MBPS = 10.0
    private const val HISTORY_LEN = 25
    private const val DEVICE_ONLINE_MS = 5 * 60_000L
    private const val DEVICE_KEEP_MS = 10 * 60_000L
    private const val DUMMY_SALT = "portalforge-timing-equalizer"

    private val CAPTIVE_PROBE_URIS = setOf(
      "/generate_204",
      "/gen_204",
      "/mobile/status.php",
      "/hotspot-detect.html",
      "/library/test/success.html",
      "/connecttest.txt",
      "/ncsi.txt",
      "/canonical.html",
      "/success.txt",
      "/redirect",
      "/kindle-wifi/wifistub.html",
    )

    private const val MSG_CREDENTIALS = "The username or password is incorrect."
    private const val MSG_PAUSED = "This account is paused."
    private const val MSG_QUOTA = "This account has reached its data quota."
    private const val MSG_POLICY = "Access denied by the saved authentication policy."

    val DEFAULT_HTML =
      "<section><h1>Welcome</h1><p>Sign in to access this local workspace.</p></section>"
    val DEFAULT_RULES = listOf("user.enabled", "user.within_quota")

    /** delay = max(50 ms floor, bits / user-bandwidth) */
    fun meterDelayMs(bytes: Long, mbps: Double): Long {
      val rate = if (mbps > 0) mbps else DEFAULT_BANDWIDTH_MBPS
      val ideal = (bytes * 8.0) / (rate * 1_000_000.0) * 1000.0
      return kotlin.math.max(MIN_METER_MS, ideal.toLong())
    }

    fun pbkdf2(password: String, salt: String): String {
      val spec = PBEKeySpec(password.toCharArray(), salt.toByteArray(Charsets.UTF_8), 60_000, 256)
      val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
      return factory.generateSecret(spec).encoded.joinToString("") { "%02x".format(it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
      MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    fun parseRules(parts: List<String>): List<Rule> = parts.map { raw ->
      val part = raw.trim()
      when {
        part == "True" -> Rule.True
        part == "False" -> Rule.False
        part == "user.enabled" -> Rule.Enabled
        part == "user.within_quota" -> Rule.WithinQuota
        part == "session.active" -> Rule.SessionActive
        USERNAME_EQ.matches(part) ->
          Rule.UsernameEq(part.substringAfter("== ").trim().trim('"', '\''))
        USERNAME_NE.matches(part) ->
          Rule.UsernameNe(part.substringAfter("!= ").trim().trim('"', '\''))
        BANDWIDTH.matches(part) -> {
          val op = part.substringAfter("user.bandwidth_mbps ").substringBefore(' ')
          val value = part.substringAfterLast(' ').toDouble()
          Rule.BandwidthCmp(op, value)
        }
        else -> throw IllegalArgumentException(
          "Use documented user conditions, username comparisons, or bandwidth comparisons joined with and.",
        )
      }
    }

    private val USERNAME_EQ = Regex("""^user\.username == ["'][a-zA-Z0-9_.\-]{2,32}["']$""")
    private val USERNAME_NE = Regex("""^user\.username != ["'][a-zA-Z0-9_.\-]{2,32}["']$""")
    private val BANDWIDTH = Regex("""^user\.bandwidth_mbps (<=|>=|<|>) \d+(\.\d+)?$""")

    fun guessKind(ua: String): String = when {
      ua.contains("iPad", true) || ua.contains("Tablet", true) -> "tablet-portrait-outline"
      ua.contains("Android", true) && !ua.contains("Mobile", true) -> "tablet-portrait-outline"
      ua.contains("iPhone", true) || ua.contains("Mobile", true) || ua.contains("Android", true) ->
        "phone-portrait-outline"
      else -> "laptop-outline"
    }

    fun guessName(ua: String): String = when {
      ua.isEmpty() -> "Unknown device"
      ua.contains("iPhone", true) -> "iPhone"
      ua.contains("iPad", true) -> "iPad"
      ua.contains("Android", true) && ua.contains("Mobile", true) -> "Android phone"
      ua.contains("Android", true) -> "Android tablet"
      ua.contains("Windows", true) -> "Windows laptop"
      ua.contains("Macintosh", true) || ua.contains("Mac OS", true) -> "Mac"
      ua.contains("CrOS", true) -> "Chromebook"
      ua.contains("Linux", true) -> "Linux device"
      else -> "Guest device"
    }

    fun escape(s: String): String = s
      .replace("&", "&amp;")
      .replace("<", "&lt;")
      .replace(">", "&gt;")
      .replace("\"", "&quot;")

    fun formatBytes(bytes: Long): String = when {
      bytes >= GB -> String.format(Locale.US, "%.2f GB", bytes / GB.toDouble())
      bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
      bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
      else -> "$bytes B"
    }

    fun trimRate(mbps: Double): String =
      if (mbps == mbps.toLong().toDouble()) "${mbps.toLong()}" else "$mbps"
  }

  // --------------------------------------------------------------- models

  sealed class Rule {
    object True : Rule()
    object False : Rule()
    object Enabled : Rule()
    object WithinQuota : Rule()
    object SessionActive : Rule()
    data class UsernameEq(val value: String) : Rule()
    data class UsernameNe(val value: String) : Rule()
    data class BandwidthCmp(val op: String, val value: Double) : Rule()
  }

  data class Account(
    val name: String,
    val hash: String,
    val salt: String,
    val enabled: Boolean,
    val quotaGB: Double,
    val bandwidthMbps: Double,
  )

  class Device(
    val id: String,
    var name: String,
    val ip: String,
    var kind: String,
    val createdAt: Long,
  ) {
    var mac: String? = null
    var user: String? = null
    var down: Double = 0.0
    var up: Double = 0.0
    var connected: Boolean = true
    var lastSeen: Long = createdAt
    var lastRateAt: Long = createdAt
    var downBytesWindow: Long = 0
    var upBytesWindow: Long = 0
    var totalBytes: Long = 0
    val history: MutableList<Double> = mutableListOf()

    fun toJson(): JSONObject = JSONObject()
      .put("id", id)
      .put("name", name)
      .put("ip", ip)
      .put("mac", mac ?: JSONObject.NULL)
      .put("kind", kind)
      .put("user", user ?: JSONObject.NULL)
      .put("down", Math.round(down * 10.0) / 10.0)
      .put("up", Math.round(up * 10.0) / 10.0)
      .put("used", totalBytes)
      .put("history", JSONArray(history))
      .put("connected", connected)
  }
}
