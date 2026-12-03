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
  @Volatile var webhookVerifier: ((username: String, ip: String, fields: Map<String, String>) -> WebhookDecision)? = null

  private val lock = Any()

  private var html: String = DEFAULT_HTML
  private var rules: List<Rule> = parseRules(DEFAULT_RULES)
  private var users: Map<String, Account> = emptyMap()
  private var fields: List<PortalField> = emptyList()
  private var directory: List<Map<String, String>> = emptyList()
  private var denialMessage: String = ""
  private var webhook: WebhookSettings = WebhookSettings()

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
      val activeUsers = authorizedIps.entries.map { it.value }
      val processedUsers = HashSet<String>()
      for (uname in activeUsers) {
        val acct = users[uname]
        val reason = when {
          acct == null -> "removed"
          !acct.enabled -> "paused"
          quotaExceededLocked(acct, uname) -> "quota"
          !policyAllowsLocked(acct) -> "policy"
          else -> null
        }
        if (reason != null && processedUsers.add(uname)) {
          val targets = revokeUserLocked(uname)
          targets.forEach { targetIp -> revoked.add(targetIp to reason) }
        }
      }
    }
    revoked.distinctBy { it.first }.forEach { (ip, reason) -> listener?.onClientRevoked(ip, reason) }
  }

  /** Reset accumulated transfer ledger for a user so they can reconnect immediately. */
  fun resetUserUsage(username: String) {
    synchronized(lock) {
      usage[username] = 0L
    }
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

  fun isIpAuthorized(ip: String): Boolean = synchronized(lock) {
    val uname = authorizedIps[ip] ?: return@synchronized false
    val acct = users[uname] ?: return@synchronized false
    acct.enabled && !quotaExceededLocked(acct, uname) && policyAllowsLocked(acct)
  }

  fun authorizeClient(ip: String): ProxyAuthResult {
    val revokedIps = ArrayList<String>()
    var revokedReason: String? = null
    val result = synchronized(lock) {
      val uname = authorizedIps[ip]
      val acct = uname?.let { users[it] }
      when {
        uname == null || acct == null ->
          ProxyAuthResult(false, null, 0.0, 0L, "unauthenticated")
        !acct.enabled -> {
          revokedIps.addAll(revokeUserLocked(uname))
          revokedReason = "paused"
          ProxyAuthResult(false, null, 0.0, 0L, "paused")
        }
        quotaExceededLocked(acct, uname) -> {
          revokedIps.addAll(revokeUserLocked(uname))
          revokedReason = "quota"
          ProxyAuthResult(false, null, 0.0, 0L, "quota")
        }
        !policyAllowsLocked(acct) -> {
          revokedIps.addAll(revokeUserLocked(uname))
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
    val reason = revokedReason
    if (reason != null) {
      if (ip !in revokedIps) revokedIps.add(ip)
      revokedIps.forEach { targetIp -> listener?.onClientRevoked(targetIp, reason) }
    }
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
    val revokedIps = ArrayList<String>()
    synchronized(lock) {
      val now = System.currentTimeMillis()
      val d = devices[ip] ?: deviceLocked(ip, ClientSignal())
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
          revokedIps.addAll(revokeUserLocked(uname))
          if (ip !in revokedIps) revokedIps.add(ip)
        }
      }
    }
    if (quotaHit) {
      revokedIps.forEach { targetIp -> listener?.onClientRevoked(targetIp, "quota") }
    }
    return quotaHit
  }

  /** Observe HTTP headers (e.g. from proxy requests) to refine device identification. */
  fun observeHttpClient(ip: String, headers: Map<String, String>, isProbe: Boolean = false) {
    val sig = signalFromHeaders(headers, isProbe = isProbe)
    synchronized(lock) {
      val d = deviceLocked(ip, sig)
      d.lastSeen = System.currentTimeMillis()
    }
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
        session.method == Method.POST && uri == "/client-info" ->
          handleClientInfo(session, ip)
        session.method == Method.POST && uri == "/login" ->
          handleLogin(session, ip)
        session.method == Method.POST && uri == "/logout" ->
          handleLogout(session, ip)
        session.method == Method.GET && uri == "/" ->
          handlePage(session, ip)
        session.method == Method.GET && isForeignHost(session) && !authorizeClient(ip).allowed -> {
          observeHttpClient(ip, session.headers, isProbe = false)
          redirectToPortal(session)
        }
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
    val sig = signalFromHeaders(session.headers, isProbe = true)
    synchronized(lock) {
      val d = deviceLocked(ip, sig)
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

  private fun handleClientInfo(session: IHTTPSession, ip: String): Response {
    val params = HashMap<String, String>()
    try {
      session.parseBody(params)
    } catch (_: Exception) {
    }
    session.parameters.forEach { (k, v) -> params.putIfAbsent(k, v.firstOrNull() ?: return@forEach) }
    val sig = signalFromHeadersAndParams(session.headers, params, isProbe = false)
    synchronized(lock) {
      val d = deviceLocked(ip, sig)
      d.lastSeen = System.currentTimeMillis()
    }
    return newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "").apply {
      addHeader("Cache-Control", "no-store")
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
    val sig = signalFromHeaders(session.headers, isProbe = false)
    val revokedIps = ArrayList<String>()
    var revokedReason: String? = null
    val plan = synchronized(lock) {
      val device = deviceLocked(ip, sig)
      device.lastSeen = System.currentTimeMillis()
      val username = token?.let { sessions[it] } ?: authorizedIps[ip]
      val account = username?.let { users[it] }
      when {
        username == null || account == null ->
          Plan(pageLocked(renderGate(null)), Response.Status.OK, null)
        !account.enabled -> {
          revokedIps.addAll(revokeUserLocked(username))
          revokedReason = "paused"
          Plan(pageLocked(renderGate(MSG_PAUSED)), Response.Status.OK, null)
        }
        quotaExceededLocked(account, username) -> {
          revokedIps.addAll(revokeUserLocked(username))
          revokedReason = "quota"
          Plan(pageLocked(renderGate(MSG_QUOTA)), Response.Status.OK, null)
        }
        !policyAllowsLocked(account) -> {
          revokedIps.addAll(revokeUserLocked(username))
          revokedReason = "policy"
          Plan(pageLocked(renderGate(MSG_POLICY)), Response.Status.OK, null)
        }
        else -> {
          device.user = username
          authorizedIps[ip] = username
          Plan(pageLocked(renderGranted(username, account, portalHost(session))), Response.Status.OK, username)
        }
      }
    }
    val reason = revokedReason
    if (reason != null) {
      if (ip !in revokedIps) revokedIps.add(ip)
      revokedIps.forEach { targetIp -> listener?.onClientRevoked(targetIp, reason) }
    }
    return finalize(plan, ip, session)
  }

  private fun handleLogin(session: IHTTPSession, ip: String): Response {
    val params = HashMap<String, String>()
    session.parseBody(params)
    session.parameters.forEach { (k, v) -> params.putIfAbsent(k, v.firstOrNull() ?: return@forEach) }
    val username = params["username"]?.trim() ?: ""
    val password = params["password"] ?: ""
    val sig = signalFromHeadersAndParams(session.headers, params, isProbe = false)

    val result: LoginResult = synchronized(lock) {
      val device = deviceLocked(ip, sig)
      device.lastSeen = System.currentTimeMillis()
      val submittedFields = LinkedHashMap<String, String>()
      fields.forEach { f ->
        submittedFields[f.key] = (params[f.key] ?: "").trim()
      }
      val account = users[username]
      val missingField = if (account != null) {
        fields.firstOrNull { it.required && submittedFields[it.key].isNullOrEmpty() }
      } else null

      val localFailure = when {
        account == null -> {
          pbkdf2(password, DUMMY_SALT)
          MSG_CREDENTIALS
        }
        !constantTimeEquals(pbkdf2(password, account.salt), account.hash) -> MSG_CREDENTIALS
        !account.enabled -> MSG_PAUSED
        quotaExceededLocked(account, username) -> MSG_QUOTA
        missingField != null -> "${missingField.label} is required."
        !policyAllowsLocked(account, submittedFields) ->
          denialMessage.ifBlank { MSG_POLICY }
        else -> null
      }
      if (localFailure != null) {
        LoginResult(Plan(pageLocked(renderGate(localFailure)), Response.Status.UNAUTHORIZED, null), null)
      } else {
        LoginResult(Plan(Plan.PENDING_BODY, Response.Status.OK, username), null)
      }
    }

    if (result.plan.status != Response.Status.OK) {
      return finalize(result.plan, ip, session, null)
    }

    val whDecision = verifyWebhookIfEnabled(username, ip, params)
    if (!whDecision.allowed) {
      val msg = whDecision.message.ifBlank { denialMessage.ifBlank { MSG_POLICY } }
      return finalize(Plan(pageLocked(renderGate(msg)), Response.Status.UNAUTHORIZED, null), ip, session, null)
    }

    val grantedResult: LoginResult = synchronized(lock) {
      val device = deviceLocked(ip, sig)
      val account = users[username]
      if (account == null || !account.enabled || quotaExceededLocked(account, username)) {
        LoginResult(Plan(pageLocked(renderGate(MSG_QUOTA)), Response.Status.UNAUTHORIZED, null), null)
      } else {
        val token = newToken()
        sessions[token] = username
        sessionIps[token] = ip
        authorizedIps[ip] = username
        device.user = username
        fields.forEach { f ->
          val valStr = (params[f.key] ?: "").trim()
          if (valStr.isNotEmpty()) device.submittedFields[f.key] = valStr
        }
        LoginResult(
          Plan(pageLocked(renderGranted(username, account, portalHost(session))), Response.Status.OK, username),
          token,
        )
      }
    }
    if (grantedResult.cookie != null) {
      listener?.onClientAuthenticated(ip, username)
    }
    return finalize(grantedResult.plan, ip, session, grantedResult.cookie)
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
    append("<script>(function(){try{")
    append("var u=navigator.userAgent||'',pl=navigator.platform||'',t=String(navigator.maxTouchPoints||0),m='',mo='';")
    append("function send(p){")
    append("var f=document.querySelector('form[action=\"/login\"]');")
    append("if(f){Object.keys(p).forEach(function(k){var el=f.querySelector('input[name=\"'+k+'\"]');if(el)el.value=p[k];});}")
    append("if(window.fetch&&!window.__pfSent){window.__pfSent=1;var b=Object.keys(p).map(function(k){return encodeURIComponent(k)+'='+encodeURIComponent(p[k]);}).join('&');")
    append("fetch('/client-info',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:b}).catch(function(){});}")
    append("}")
    append("var base={client_ua:u,client_platform:pl,client_touch:t,client_mobile:m,client_model:mo};send(base);")
    append("if(navigator.userAgentData){base.client_mobile=navigator.userAgentData.mobile?'true':'false';")
    append("if(navigator.userAgentData.platform)base.client_platform=navigator.userAgentData.platform;")
    append("if(navigator.userAgentData.getHighEntropyValues){navigator.userAgentData.getHighEntropyValues(['platform','model','mobile']).then(function(h){")
    append("window.__pfSent=0;send({client_ua:u,client_platform:h.platform||base.client_platform,client_model:h.model||'',client_mobile:(h.mobile===true||h.mobile===false)?String(h.mobile):base.client_mobile,client_touch:t});")
    append("}).catch(function(){});}}")
    append("}catch(_){}})();</script>")
    append("</main></body></html>")
  }

  private fun renderGate(error: String?): String = buildString {
    append("<p class=\"eyebrow\">Guest network</p>")
    append(html)
    if (error != null) append("<div class=\"err\">$error</div>")
    append("<form method=\"post\" action=\"/login\">")
    append("<input type=\"hidden\" name=\"client_ua\" value=\"\">")
    append("<input type=\"hidden\" name=\"client_platform\" value=\"\">")
    append("<input type=\"hidden\" name=\"client_model\" value=\"\">")
    append("<input type=\"hidden\" name=\"client_mobile\" value=\"\">")
    append("<input type=\"hidden\" name=\"client_touch\" value=\"\">")
    append("<input type=\"text\" name=\"username\" placeholder=\"Username\" autocomplete=\"username\" required>")
    append("<input type=\"password\" name=\"password\" placeholder=\"Password\" autocomplete=\"current-password\" required>")
    for (f in fields) {
      val htmlType = if (f.type == "number") "text\" inputmode=\"decimal" else "text"
      val ph = escape(f.placeholder.ifBlank { f.label })
      val req = if (f.required) " required" else ""
      append("<input type=\"$htmlType\" name=\"${escape(f.key)}\" placeholder=\"$ph\"$req>")
    }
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

  private data class Plan(val body: String, val status: Response.Status, val user: String?) {
    companion object {
      const val PENDING_BODY = ""
    }
  }
  private data class LoginResult(val plan: Plan, val cookie: String?)

  private fun finalize(plan: Plan, ip: String, session: IHTTPSession, cookie: String? = null): Response {
    val bytes = plan.body.toByteArray(Charsets.UTF_8).size.toLong()
    val revokedIps = ArrayList<String>()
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
        val acct = users[username]
        if (acct != null && quotaExceededLocked(acct, username)) {
          revokedIps.addAll(revokeUserLocked(username))
          if (ip !in revokedIps) revokedIps.add(ip)
        }
        meterDelayMs(bytes, acct?.bandwidthMbps ?: DEFAULT_BANDWIDTH_MBPS)
      } else {
        meterDelayMs(bytes, DEFAULT_BANDWIDTH_MBPS)
      }
    }
    revokedIps.forEach { targetIp -> listener?.onClientRevoked(targetIp, "quota") }
    if (delayMs > 0) {
      try {
        Thread.sleep(delayMs)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
    }
    val resp = htmlResponse(plan.status, plan.body)
    resp.addHeader("Cache-Control", "no-store")
    resp.addHeader("Accept-CH", "Sec-CH-UA-Platform, Sec-CH-UA-Model, Sec-CH-UA-Mobile")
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
    denialMessage = config.optString("denialMessage", "").trim()
    val rawRules = config.optJSONArray("rules") ?: JSONArray(DEFAULT_RULES.toList())
    val parts = (0 until rawRules.length()).map { rawRules.getString(it) }
    rules = parseRules(parts)

    val rawFields = config.optJSONArray("fields") ?: JSONArray()
    val parsedFields = ArrayList<PortalField>()
    for (i in 0 until rawFields.length()) {
      val f = rawFields.optJSONObject(i) ?: continue
      val key = f.optString("key", "").trim()
      if (!VALID_IDENT.matches(key)) continue
      parsedFields.add(
        PortalField(
          key = key,
          label = f.optString("label", key).ifBlank { key },
          placeholder = f.optString("placeholder", ""),
          type = if (f.optString("type") == "number") "number" else "text",
          required = f.optBoolean("required", false),
        ),
      )
    }
    fields = parsedFields

    val rawDir = config.optJSONArray("directory") ?: JSONArray()
    val parsedDir = ArrayList<Map<String, String>>()
    for (i in 0 until rawDir.length()) {
      val row = rawDir.optJSONObject(i) ?: continue
      val rowMap = LinkedHashMap<String, String>()
      val keys = row.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        rowMap[k.lowercase(Locale.ROOT)] = row.optString(k, "").trim()
      }
      if (rowMap.isNotEmpty()) parsedDir.add(rowMap)
    }
    directory = parsedDir

    val wh = config.optJSONObject("webhook")
    webhook = if (wh != null && wh.optBoolean("enabled", false) && wh.optString("url", "").isNotBlank()) {
      WebhookSettings(
        enabled = true,
        url = wh.optString("url", "").trim(),
        secret = wh.optString("secret", ""),
        timeoutMs = wh.optInt("timeoutMs", 3000).coerceIn(500, 15000),
        failOpen = wh.optBoolean("failOpen", false),
      )
    } else {
      WebhookSettings()
    }

    val rawUsers = config.optJSONArray("users") ?: JSONArray()
    val map = LinkedHashMap<String, Account>()
    for (i in 0 until rawUsers.length()) {
      val u = rawUsers.getJSONObject(i)
      val name = u.getString("name")
      val metaObj = u.optJSONObject("meta")
      val metaMap = LinkedHashMap<String, String>()
      if (metaObj != null) {
        val mKeys = metaObj.keys()
        while (mKeys.hasNext()) {
          val k = mKeys.next()
          metaMap[k] = metaObj.optString(k, "").trim()
        }
      }
      val rawCustom = u.optJSONArray("customRule")
      val customList = if (rawCustom != null) {
        val cParts = (0 until rawCustom.length()).map { rawCustom.optString(it, "") }.filter { it.isNotBlank() }
        if (cParts.isEmpty()) emptyList() else runCatching { parseRules(cParts) }.getOrDefault(emptyList())
      } else {
        emptyList()
      }
      map[name] = Account(
        name = name,
        hash = u.getString("hash").lowercase(Locale.ROOT),
        salt = u.getString("salt"),
        enabled = u.optBoolean("enabled", true),
        quotaGB = u.optDouble("quota", Double.MAX_VALUE),
        bandwidthMbps = u.optDouble("bandwidth", DEFAULT_BANDWIDTH_MBPS),
        meta = metaMap,
        customRules = customList,
      )
    }
    users = map
    sessions.entries.removeIf { it.value !in map }
    sessionIps.entries.removeIf { it.key !in sessions }
    devices.values.forEach { d -> if (d.user != null && d.user !in map) d.user = null }
  }

  // --------------------------------------------------------------- policy

  private fun evaluateRulesLocked(
    ruleList: List<Rule>,
    account: Account,
    formValues: Map<String, String>,
    allowStaticOnly: Boolean,
  ): Boolean = ruleList.all { rule ->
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
      is Rule.FormCmp -> if (allowStaticOnly) true else {
        val submitted = (formValues[rule.field] ?: "").trim()
        when (rule.op) {
          "==" -> submitted == rule.literal
          "!=" -> submitted != rule.literal
          else -> submitted.equals(rule.literal, ignoreCase = true)
        }
      }
      is Rule.FormRegex -> if (allowStaticOnly) true else {
        val submitted = (formValues[rule.field] ?: "").trim()
        rule.regex.containsMatchIn(submitted)
      }
      is Rule.FormMetaCmp -> if (allowStaticOnly) true else {
        val submitted = (formValues[rule.field] ?: "").trim()
        val expected = (account.meta[rule.metaKey] ?: "").trim()
        expected.isNotEmpty() && when (rule.op) {
          "==" -> submitted == expected
          "!=" -> submitted != expected
          else -> submitted.equals(expected, ignoreCase = true)
        }
      }
      is Rule.FormInDb -> if (allowStaticOnly) true else {
        val submitted = (formValues[rule.field] ?: "").trim()
        val col = rule.column.lowercase(Locale.ROOT)
        val hit = submitted.isNotEmpty() && directory.any { (it[col] ?: "").trim() == submitted }
        if (rule.negated) !hit else hit
      }
      is Rule.DbMatch -> if (allowStaticOnly) true else {
        val col = rule.column.lowercase(Locale.ROOT)
        val submitted = (formValues[rule.column] ?: formValues[col] ?: "").trim()
        submitted.isNotEmpty() && directory.any { row ->
          if ((row[col] ?: "").trim() != submitted) false
          else if (!rule.bindUsername) true
          else {
            val rowUser = (row["username"] ?: row["user"] ?: "").trim()
            rowUser.isEmpty() || rowUser == account.name
          }
        }
      }
    }
  }

  private fun policyAllowsLocked(account: Account, formValues: Map<String, String>? = null): Boolean {
    val staticOnly = formValues == null
    val vals = formValues ?: emptyMap()
    if (!evaluateRulesLocked(rules, account, vals, staticOnly)) return false
    if (account.customRules.isNotEmpty() && !evaluateRulesLocked(account.customRules, account, vals, staticOnly)) {
      return false
    }
    return true
  }

  private fun verifyWebhookIfEnabled(username: String, ip: String, params: Map<String, String>): WebhookDecision {
    val cfg: WebhookSettings
    val formPayload = JSONObject()
    val formMap = LinkedHashMap<String, String>()
    synchronized(lock) {
      cfg = webhook
      if (!cfg.enabled || cfg.url.isBlank()) return WebhookDecision(true, "")
      fields.forEach { f ->
        val v = (params[f.key] ?: "").trim()
        formPayload.put(f.key, v)
        formMap[f.key] = v
      }
    }
    webhookVerifier?.let { verifier ->
      return try {
        verifier(username, ip, formMap)
      } catch (_: Throwable) {
        if (cfg.failOpen) WebhookDecision(true, "") else WebhookDecision(false, "External verification failed.")
      }
    }
    return try {
      val conn = java.net.URL(cfg.url).openConnection() as java.net.HttpURLConnection
      conn.requestMethod = "POST"
      conn.connectTimeout = cfg.timeoutMs
      conn.readTimeout = cfg.timeoutMs
      conn.doOutput = true
      conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
      if (cfg.secret.isNotBlank()) conn.setRequestProperty("X-PortalForge-Secret", cfg.secret)
      val payload = JSONObject()
        .put("username", username)
        .put("ip", ip)
        .put("fields", formPayload)
        .toString()
      conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
      val code = conn.responseCode
      val respText = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
      conn.disconnect()
      val json = runCatching { JSONObject(respText) }.getOrNull()
      val allowed = if (json != null && json.has("allowed")) json.optBoolean("allowed", false) else code in 200..299
      val msg = json?.optString("message", "") ?: ""
      WebhookDecision(allowed, msg)
    } catch (_: Throwable) {
      if (cfg.failOpen) WebhookDecision(true, "") else WebhookDecision(false, "Verification server unreachable.")
    }
  }

  private fun quotaBytesLocked(account: Account): Long =
    if (account.quotaGB >= 1_000_000.0) Long.MAX_VALUE / 2
    else (account.quotaGB * GB).toLong().coerceAtLeast(1L)

  private fun quotaExceededLocked(account: Account, username: String): Boolean =
    (usage[username] ?: 0L) >= quotaBytesLocked(account)

  private fun revokeUserLocked(uname: String): List<String> {
    val targets = LinkedHashSet<String>()
    authorizedIps.entries.forEach { (ip, user) ->
      if (user == uname) targets.add(ip)
    }
    devices.values.forEach { d ->
      if (d.user == uname) targets.add(d.ip)
    }
    val tokens = sessions.filterValues { it == uname }.keys.toList()
    tokens.forEach { tok ->
      sessions.remove(tok)
      sessionIps.remove(tok)?.let { targets.add(it) }
    }
    targets.forEach { targetIp ->
      authorizedIps.remove(targetIp)
      devices[targetIp]?.let {
        it.user = null
        it.down = 0.0
        it.up = 0.0
      }
    }
    return targets.toList()
  }

  // --------------------------------------------------------------- devices

  private fun deviceLocked(ip: String, sig: ClientSignal): Device {
    val info = classifySignal(sig)
    return devices.getOrPut(ip) {
      Device(
        id = "dev-" + ip.replace('.', '-').replace(':', '-'),
        name = info.name,
        ip = ip,
        kind = info.kind,
        createdAt = System.currentTimeMillis(),
      ).apply {
        recognitionScore = info.score
      }
    }.also { d ->
      val shouldUpgrade =
        info.score > d.recognitionScore ||
          (info.score == d.recognitionScore && d.name == "Android phone" && info.name.startsWith("Android"))
      if (shouldUpgrade && info.score > 0) {
        d.name = info.name
        d.kind = info.kind
        d.recognitionScore = info.score
      }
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
        FORM_META_CMP.matches(part) -> {
          val m = FORM_META_CMP.matchEntire(part)!!.groupValues
          Rule.FormMetaCmp(m[1], m[2], m[3])
        }
        FORM_LIT_CMP.matches(part) -> {
          val m = FORM_LIT_CMP.matchEntire(part)!!.groupValues
          Rule.FormCmp(m[1], m[2], m[3].trim('"', '\''))
        }
        FORM_MATCHES.matches(part) -> {
          val m = FORM_MATCHES.matchEntire(part)!!.groupValues
          Rule.FormRegex(m[1], Regex(m[2].trim('"', '\'')))
        }
        FORM_IN_DB.matches(part) -> {
          val m = FORM_IN_DB.matchEntire(part)!!.groupValues
          Rule.FormInDb(m[1], negated = m[2].isNotBlank(), column = m[3])
        }
        DB_MATCH.matches(part) -> {
          val m = DB_MATCH.matchEntire(part)!!.groupValues
          Rule.DbMatch(column = m[1], bindUsername = m[2].isNotBlank())
        }
        else -> throw IllegalArgumentException(
          "Use documented user, form.<field>, user.meta.<key>, or db.* conditions joined with and.",
        )
      }
    }

    private const val IDENT = "[a-zA-Z][a-zA-Z0-9_]{1,31}"
    private const val QUOTED = """(?:"[^"]{0,128}"|'[^']{0,128}')"""
    private val VALID_IDENT = Regex("^$IDENT$")
    private val USERNAME_EQ = Regex("""^user\.username == ["'][a-zA-Z0-9_.\-]{2,32}["']$""")
    private val USERNAME_NE = Regex("""^user\.username != ["'][a-zA-Z0-9_.\-]{2,32}["']$""")
    private val BANDWIDTH = Regex("""^user\.bandwidth_mbps (<=|>=|<|>) \d+(\.\d+)?$""")
    private val FORM_META_CMP = Regex("""^form\.($IDENT) (==|!=|~=) user\.meta\.($IDENT)$""")
    private val FORM_LIT_CMP = Regex("""^form\.($IDENT) (==|!=|~=) ($QUOTED)$""")
    private val FORM_MATCHES = Regex("""^form\.($IDENT) matches ($QUOTED)$""")
    private val FORM_IN_DB = Regex("""^form\.($IDENT) (not )?in db\.($IDENT)$""")
    private val DB_MATCH = Regex("""^db\.match\(["']($IDENT)["'](,\s*user)?\)$""")

    data class ClientSignal(
      val ua: String = "",
      val platform: String = "",
      val model: String = "",
      val mobile: String = "",
      val touchPoints: Int = -1,
      val fromPortalJs: Boolean = false,
      val isProbe: Boolean = false,
    )

    data class DeviceClassification(val name: String, val kind: String, val score: Int)

    fun signalFromHeaders(headers: Map<String, String>, isProbe: Boolean = false): ClientSignal =
      signalFromHeadersAndParams(headers, emptyMap(), isProbe)

    fun signalFromHeadersAndParams(
      headers: Map<String, String>,
      params: Map<String, String>,
      isProbe: Boolean = false,
    ): ClientSignal {
      fun hdr(key: String): String =
        headers.entries.firstOrNull { it.key.equals(key, true) }?.value?.trim() ?: ""

      val headerUa = hdr("user-agent")
      val paramUa = params["client_ua"]?.trim().orEmpty()
      val ua = if (paramUa.isNotBlank()) paramUa else headerUa
      val platform = params["client_platform"]?.trim()?.ifBlank { null }
        ?: hdr("sec-ch-ua-platform").trim('"')
      val model = params["client_model"]?.trim()?.ifBlank { null }
        ?: hdr("sec-ch-ua-model").trim('"')
      val mobile = when (val rawMob = params["client_mobile"]?.trim()?.lowercase(Locale.ROOT)) {
        "true", "false" -> rawMob
        else -> when (hdr("sec-ch-ua-mobile").trim()) {
          "?1" -> "true"
          "?0" -> "false"
          else -> ""
        }
      }
      val touch = params["client_touch"]?.toIntOrNull() ?: -1
      val fromJs =
        paramUa.isNotBlank() || !params["client_platform"].isNullOrBlank() || !params["client_model"].isNullOrBlank()
      return ClientSignal(
        ua = ua,
        platform = platform,
        model = model,
        mobile = mobile,
        touchPoints = touch,
        fromPortalJs = fromJs,
        isProbe = isProbe,
      )
    }

    private fun extractAndroidModel(ua: String, chModel: String): String? {
      val explicit = chModel.trim().trim('"')
      if (explicit.isNotBlank() && !explicit.equals("K", true)) {
        return explicit.take(36)
      }
      val m = Regex("""Android[^;)]*;\s*([^;)]+?)(?:\s+Build/|;|\))""", RegexOption.IGNORE_CASE).find(ua)
        ?: return null
      val candidate = m.groupValues[1].trim()
      if (candidate.isBlank() || candidate.equals("K", true) || candidate.equals("wv", true) ||
        candidate.startsWith("Linux", true) || candidate.startsWith("U", true)
      ) {
        return null
      }
      return candidate.take(36)
    }

    fun classifySignal(sig: ClientSignal): DeviceClassification {
      val ua = sig.ua
      val plat = sig.platform
      val hasAnySignal = ua.isNotBlank() || plat.isNotBlank() || sig.model.isNotBlank()
      if (!hasAnySignal) {
        return DeviceClassification("Unknown device", "laptop-outline", 0)
      }

      // 1. iPhone / iPad first
      if (ua.contains("iPhone", true) || plat.equals("iPhone", true)) {
        return DeviceClassification("iPhone", "phone-portrait-outline", 4)
      }
      if (ua.contains("iPad", true) || plat.equals("iPad", true)) {
        return DeviceClassification("iPad", "tablet-portrait-outline", 4)
      }
      if (plat.equals("iOS", true)) {
        return DeviceClassification("iOS device", "phone-portrait-outline", 3)
      }

      // 2. Android (MUST always win over generic "Linux" inside "(Linux; Android ...)")
      val isAndroid =
        plat.contains("Android", true) ||
          ua.contains("Android", true) ||
          ua.contains("Dalvik", true)
      if (isAndroid) {
        val model = extractAndroidModel(ua, sig.model)
        val isTablet = sig.mobile == "false" || ua.contains("Tablet", true) ||
          (ua.contains("Android", true) && !ua.contains("Mobile", true) && !ua.contains("Dalvik", true) && sig.mobile != "true")
        val kind = if (isTablet) "tablet-portrait-outline" else "phone-portrait-outline"
        val base = if (isTablet) "Android tablet" else "Android phone"
        val name = if (model != null) "$base ($model)" else base
        val score = when {
          model != null -> 4
          sig.fromPortalJs || !sig.isProbe -> 3
          else -> 2
        }
        return DeviceClassification(name, kind, score)
      }

      // 3. Windows / macOS / ChromeOS
      if (plat.contains("Win", true) || ua.contains("Windows", true)) {
        return DeviceClassification(
          "Windows laptop",
          "laptop-outline",
          if (sig.fromPortalJs || !sig.isProbe) 3 else 2,
        )
      }
      if (plat.contains("Mac", true) || ua.contains("Macintosh", true) || ua.contains("Mac OS", true)) {
        return DeviceClassification(
          "Mac",
          "laptop-outline",
          if (sig.fromPortalJs || !sig.isProbe) 3 else 2,
        )
      }
      if (plat.contains("Chrome OS", true) || ua.contains("CrOS", true)) {
        return DeviceClassification(
          "Chromebook",
          "laptop-outline",
          if (sig.fromPortalJs || !sig.isProbe) 3 else 2,
        )
      }

      // 4. Desktop Linux vs captive probe background agents
      // Note: Android NetworkMonitor / ConnectivityCheck often sends "X11; Linux x86_64" on /generate_204!
      // Keep captive probe hits at low score (1) so real portal/JS Client-Hints immediately supersede them.
      if (plat.contains("Linux", true) || ua.contains("Linux", true) || ua.contains("X11", true)) {
        if (sig.isProbe && !sig.fromPortalJs) {
          return DeviceClassification("Wi-Fi client", "phone-portrait-outline", 1)
        }
        if (sig.fromPortalJs && (sig.mobile == "true" || sig.touchPoints > 1) && !ua.contains("X11", true)) {
          val model = sig.model.trim().trim('"').takeIf { it.isNotBlank() && !it.equals("K", true) }
          val name = if (model != null) "Android phone ($model)" else "Mobile device"
          return DeviceClassification(name, "phone-portrait-outline", 3)
        }
        return DeviceClassification(
          "Linux device",
          "laptop-outline",
          if (sig.fromPortalJs) 4 else 2,
        )
      }

      if (sig.isProbe) {
        return DeviceClassification("Wi-Fi client", "phone-portrait-outline", 1)
      }
      return DeviceClassification("Guest device", "laptop-outline", 2)
    }

    fun guessKind(ua: String): String = classifySignal(ClientSignal(ua = ua)).kind

    fun guessName(ua: String): String = classifySignal(ClientSignal(ua = ua)).name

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
    data class FormCmp(val field: String, val op: String, val literal: String) : Rule()
    data class FormRegex(val field: String, val regex: Regex) : Rule()
    data class FormMetaCmp(val field: String, val op: String, val metaKey: String) : Rule()
    data class FormInDb(val field: String, val negated: Boolean, val column: String) : Rule()
    data class DbMatch(val column: String, val bindUsername: Boolean) : Rule()
  }

  data class PortalField(
    val key: String,
    val label: String,
    val placeholder: String = "",
    val type: String = "text",
    val required: Boolean = false,
  )

  data class WebhookSettings(
    val enabled: Boolean = false,
    val url: String = "",
    val secret: String = "",
    val timeoutMs: Int = 3000,
    val failOpen: Boolean = false,
  )

  data class WebhookDecision(val allowed: Boolean, val message: String = "")

  data class Account(
    val name: String,
    val hash: String,
    val salt: String,
    val enabled: Boolean,
    val quotaGB: Double,
    val bandwidthMbps: Double,
    val meta: Map<String, String> = emptyMap(),
    val customRules: List<Rule> = emptyList(),
  )

  class Device(
    val id: String,
    var name: String,
    val ip: String,
    var kind: String,
    val createdAt: Long,
  ) {
    var recognitionScore: Int = 0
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
    val submittedFields: MutableMap<String, String> = LinkedHashMap()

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
      .put("fields", JSONObject(submittedFields as Map<*, *>))
      .put("connected", connected)
  }
}
