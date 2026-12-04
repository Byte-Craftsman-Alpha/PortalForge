package expo.modules.portalhotspot

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import expo.modules.kotlin.Promise
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import javax.net.SocketFactory

/**
 * PortalHotspotModule — Dual-Mode Expo native module backing lib/bridge.ts.
 *
 * Modes:
 *  - "gateway" (Rooted host): Open (unencrypted) Wi-Fi AP via IWifiManager custom SoftApConfiguration,
 *    captive DNS (port 53 -> 5353), captive HTTP redirect (port 80 -> 8080) + RFC 8908 /capport,
 *    iptables NAT internet sharing for authorized IPs, kernel `tc` bandwidth limits, and exact
 *    iptables byte accounting for data caps — without touching Android's saved hotspot settings.
 *  - "proxy" (Non-rooted fallback): WifiManager.startLocalOnlyHotspot() + GuestServer (:8080) +
 *    authenticated GuestProxyServer (:8888) bound to active upstream Network, enforcing per-user
 *    Mbps throttling and exact data usage caps.
 */
class PortalHotspotModule : Module() {

  override fun definition() = ModuleDefinition {
    Name("PortalHotspot")

    AsyncFunction("capabilities") { promise: Promise ->
      Thread({
        try {
          val ctx = appContext.reactContext
          val root = RootGatewayController.isRootAvailable()
          val upstream = ctx?.let { findUpstreamInterface(it) }
          promise.resolve(
            JSONObject()
              .put("rootAvailable", root)
              .put("openHotspotSupported", root)
              .put("kernelTcSupported", root)
              .put("upstreamInterface", upstream ?: JSONObject.NULL)
              .toString(),
          )
        } catch (t: Throwable) {
          promise.reject(E_START, t.message ?: "Unable to inspect capabilities.", t)
        }
      }, "pf-caps").start()
    }

    AsyncFunction("start") { configJson: String, promise: Promise ->
      startHotspot(configJson, promise)
    }

    AsyncFunction("stop") {
      stopHotspot()
    }

    AsyncFunction("isActive") {
      activeState()
    }

    AsyncFunction("details") {
      detailsJson()
    }

    AsyncFunction("snapshot") {
      snapshotJson()
    }

    AsyncFunction("configure") { configJson: String ->
      configure(configJson)
    }

    AsyncFunction("revokeDevice") { ip: String ->
      synchronized(stateLock) {
        activeServer?.revokeIp(ip)
      }
    }

    AsyncFunction("kickDevice") { ip: String ->
      synchronized(stateLock) {
        activeServer?.kickIp(ip)
      }
    }

    AsyncFunction("resetUserUsage") { username: String ->
      synchronized(stateLock) {
        activeServer?.resetUserUsage(username)
      }
    }

    AsyncFunction("hashPassword") { password: String, salt: String, promise: Promise ->
      Thread({
        try {
          promise.resolve(GuestServer.pbkdf2(password, salt))
        } catch (t: Throwable) {
          promise.reject(E_START, t.message ?: "Password hashing failed.", t)
        }
      }, "pf-pbkdf2").start()
    }
  }

  // --------------------------------------------------------------- lifecycle

  private fun startHotspot(configJson: String, promise: Promise) {
    val ctx = appContext.reactContext
    if (ctx == null) {
      promise.reject(E_NO_CONTEXT, "The Android context is unavailable.", null)
      return
    }
    val permission =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.NEARBY_WIFI_DEVICES
      } else {
        Manifest.permission.ACCESS_FINE_LOCATION
      }
    if (ctx.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
      promise.reject(
        E_PERMISSION,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          "Nearby Wi-Fi permission is required to create the captive portal network."
        } else {
          "Location permission is required to create the captive portal network."
        },
        null,
      )
      return
    }

    stopHotspot()

    val cfgObj = JSONObject(configJson)
    val requestedEngine = cfgObj.optString("engine", "gateway")
    val requestedSsid = cfgObj.optString("ssid", "PortalForge Wi-Fi").ifBlank { "PortalForge Wi-Fi" }
    val requestedBand = cfgObj.optString("band", "Auto")

    if (requestedEngine == "gateway") {
      startRootGateway(ctx, cfgObj, requestedSsid, requestedBand, promise)
    } else {
      startProxyHotspot(ctx, cfgObj, promise)
    }
  }

  private fun startRootGateway(
    ctx: Context,
    cfgObj: JSONObject,
    ssidValue: String,
    bandValue: String,
    promise: Promise,
  ) {
    Thread({
      var guest: GuestServer? = null
      var controller: RootGatewayController? = null
      try {
        guest = GuestServer("0.0.0.0", cfgObj)
        guest.engineMode = "gateway"
        guest.proxyPort = 0
        guest.webhookVerifier = buildUpstreamWebhookVerifier(ctx.applicationContext, cfgObj)

        controller = RootGatewayController(ctx.applicationContext, guest)
        val ready = controller.start(ssidValue, bandValue)

        val portalIp = ready.ip
        val portalUrl = "http://$portalIp:${GuestServer.PORT}/"
        guest.portalHostProvider = { portalIp }
        guest.listener = object : GuestServer.Listener {
          override fun onClientAuthenticated(ip: String, username: String) {
            val auth = guest.authorizeClient(ip)
            if (auth.allowed) {
              synchronized(stateLock) {
                lastPushedRates[ip] = auth.bandwidthMbps
              }
              controller.allowClient(ip, auth.bandwidthMbps)
            }
          }

          override fun onClientRevoked(ip: String, reason: String) {
            synchronized(stateLock) {
              lastPushedRates.remove(ip)
            }
            controller.revokeClient(ip)
          }

          override fun onClientKicked(ip: String) {
            synchronized(stateLock) {
              lastPushedRates.remove(ip)
            }
            controller.kickClient(ip)
          }
        }
        guest.start(SOCKET_TIMEOUT_MS, true)

        synchronized(stateLock) {
          appContextRef = ctx.applicationContext
          activeServer = guest
          activeRootController = controller
          engineMode = "gateway"
          securityMode = "open"
          ssid = ready.ssid
          password = ""
          gatewayIp = portalIp
          upstreamName = ready.upstream
          url = portalUrl
          proxyPortValue = 0
          running = true
          pendingConfig?.let { stored ->
            runCatching { guest.update(JSONObject(stored)) }
            pendingConfig = null
          }
        }

        PortalService.start(
          ctx.applicationContext,
          "Open Captive Portal: ${ready.ssid}",
          "Hosting Open Wi-Fi · ${ready.ip} · NAT via ${ready.upstream.ifBlank { "local" }}",
        )

        promise.resolve(buildDetailsJson())
      } catch (t: Throwable) {
        runCatching { controller?.stop() }
        runCatching { guest?.stop() }
        promise.reject(E_HOTSPOT, t.message ?: "Root gateway failed to start.", t)
      }
    }, "pf-gw-start").start()
  }

  private fun startProxyHotspot(
    ctx: Context,
    cfgObj: JSONObject,
    promise: Promise,
  ) {
    val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    val before = ipv4Interfaces()
    val handler = Handler(Looper.getMainLooper())

    try {
      wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
        override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
          Thread({
            try {
              var ssidValue = ""
              var passValue = ""
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val softCfg = res.softApConfiguration
                if (softCfg != null) {
                  @Suppress("DEPRECATION")
                  ssidValue = softCfg.ssid?.trim('"') ?: ""
                  passValue = softCfg.passphrase ?: ""
                }
              }
              if (ssidValue.isBlank() || passValue.isBlank()) {
                @Suppress("DEPRECATION")
                val cfg = res.wifiConfiguration
                @Suppress("DEPRECATION")
                if (ssidValue.isBlank()) ssidValue = cfg?.SSID?.trim('"') ?: ""
                @Suppress("DEPRECATION")
                if (passValue.isBlank()) passValue = cfg?.preSharedKey ?: ""
              }

              var ip: String? = null
              for (attempt in 0 until 25) {
                val after = ipv4Interfaces()
                val created = (after.keys - before.keys).filter { it != "lo" }
                val changed = after.filter { (name, addr) -> name != "lo" && before[name] != addr }.keys
                val candidates = (created + changed).distinct()
                if (candidates.size == 1) {
                  ip = after[candidates[0]]
                  if (!ip.isNullOrBlank()) break
                }
                Thread.sleep(150)
              }
              if (ip == null) {
                runCatching { res.close() }
                promise.reject(
                  E_INTERFACE,
                  "Could not identify the isolated hotspot interface. " +
                    "The session failed closed instead of exposing the portal on another network.",
                  null,
                )
                return@Thread
              }

              val guest = GuestServer("0.0.0.0", cfgObj)
              guest.engineMode = "proxy"
              guest.proxyPort = GuestProxyServer.DEFAULT_PORT
              guest.portalHostProvider = { ip }
              guest.webhookVerifier = buildUpstreamWebhookVerifier(ctx.applicationContext, cfgObj)

              val appCtx = ctx.applicationContext
              val proxy = GuestProxyServer(
                guestServer = guest,
                port = GuestProxyServer.DEFAULT_PORT,
                socketFactoryProvider = { findUpstreamSocketFactory(appCtx) },
                portalHostProvider = { ip },
              )
              guest.listener = object : GuestServer.Listener {
                override fun onClientAuthenticated(ipAddr: String, username: String) {}
                override fun onClientRevoked(ipAddr: String, reason: String) {
                  proxy.closeClientSockets(ipAddr)
                }

                override fun onClientKicked(ipAddr: String) {
                  proxy.closeClientSockets(ipAddr)
                }
              }

              guest.start(SOCKET_TIMEOUT_MS, true)
              proxy.start()

              val portalUrl = "http://$ip:${GuestServer.PORT}/"
              val upstream = findUpstreamInterface(appCtx) ?: "Active Network"

              synchronized(stateLock) {
                appContextRef = appCtx
                activeServer = guest
                activeProxy = proxy
                activeReservation = res
                engineMode = "proxy"
                securityMode = "wpa2"
                ssid = ssidValue
                password = passValue
                gatewayIp = ip
                upstreamName = upstream
                url = portalUrl
                proxyPortValue = GuestProxyServer.DEFAULT_PORT
                running = true
                pendingConfig?.let { stored ->
                  runCatching { guest.update(JSONObject(stored)) }
                  pendingConfig = null
                }
              }

              PortalService.start(
                appCtx,
                "Local Hotspot + Proxy: $ssidValue",
                "Portal $portalUrl · Proxy $ip:${GuestProxyServer.DEFAULT_PORT}",
              )

              promise.resolve(buildDetailsJson())
            } catch (t: Throwable) {
              runCatching { res.close() }
              promise.reject(E_START, t.message ?: "The portal server failed to start.", t)
            }
          }, "pf-proxy-start").start()
        }

        override fun onFailed(reason: Int) {
          promise.reject(E_HOTSPOT, hotspotFailureText(reason, null), null)
        }

        override fun onStopped() {
          stopHotspot()
        }
      }, handler)
    } catch (se: SecurityException) {
      promise.reject(E_PERMISSION, "Wi-Fi hotspot permission was denied.", null)
    } catch (t: Throwable) {
      promise.reject(E_START, t.message ?: "Unable to start the temporary hotspot.", null)
    }
  }

  private fun activeState(): Boolean = synchronized(stateLock) {
    running && activeServer != null && (activeReservation != null || activeRootController != null)
  }

  private fun detailsJson(): String = synchronized(stateLock) {
    if (!running || url == null) {
      throw IllegalStateException("No active hotspot session.")
    }
    buildDetailsJson()
  }

  private fun snapshotJson(): String {
    val (active, devices, usage) = synchronized(stateLock) {
      val server = activeServer
      SnapshotTriple(
        running && server != null,
        server?.snapshot() ?: JSONArray(),
        server?.usage() ?: JSONObject(),
      )
    }
    return JSONObject()
      .put("active", active)
      .put("devices", devices)
      .put("usage", usage)
      .toString()
  }

  private fun configure(configJson: String) {
    val cfgObj = JSONObject(configJson)
    val (server, controller, ctx) = synchronized(stateLock) {
      val s = activeServer
      if (s == null) {
        pendingConfig = configJson
      }
      Triple(s, activeRootController, appContextRef)
    }
    if (server != null) {
      if (ctx != null) {
        server.webhookVerifier = buildUpstreamWebhookVerifier(ctx, cfgObj)
      }
      server.update(cfgObj)
      if (controller != null) {
        val current = server.authorizedClients()
        val activeMap = HashMap<String, Double>()
        current.forEach { (ip, acct) -> activeMap[ip] = acct.bandwidthMbps }
        val prevSnapshot = synchronized(stateLock) { lastPushedRates }
        current.forEach { (ip, acct) ->
          if (prevSnapshot[ip] != acct.bandwidthMbps) {
            controller.allowClient(ip, acct.bandwidthMbps)
          }
        }
        synchronized(stateLock) {
          lastPushedRates.clear()
          lastPushedRates.putAll(activeMap)
        }
      }
    }
  }

  private fun buildUpstreamWebhookVerifier(
    ctx: Context,
    cfgObj: JSONObject,
  ): ((String, String, Map<String, String>) -> GuestServer.WebhookDecision)? {
    val wh = cfgObj.optJSONObject("webhook") ?: return null
    if (!wh.optBoolean("enabled", false)) return null
    val rawUrl = wh.optString("url", "").trim()
    if (rawUrl.isBlank()) return null
    val secret = wh.optString("secret", "")
    val timeoutMs = wh.optInt("timeoutMs", 3000).coerceIn(500, 15000)
    val failOpen = wh.optBoolean("failOpen", false)
    return { username, ip, fields ->
      try {
        val targetUrl = java.net.URL(rawUrl)
        val net = findUpstreamNetwork(ctx)
        val conn = (net?.openConnection(targetUrl) ?: targetUrl.openConnection()) as java.net.HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        if (secret.isNotBlank()) conn.setRequestProperty("X-PortalForge-Secret", secret)
        val payload = JSONObject()
          .put("username", username)
          .put("ip", ip)
          .put("fields", JSONObject(fields as Map<*, *>))
          .toString()
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val respText = (if (code >= 400) conn.errorStream else conn.inputStream)
          ?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        val json = runCatching { JSONObject(respText) }.getOrNull()
        val allowed = if (json != null && json.has("allowed")) json.optBoolean("allowed", false) else code in 200..299
        val msg = json?.optString("message", "") ?: ""
        GuestServer.WebhookDecision(allowed, msg)
      } catch (_: Throwable) {
        if (failOpen) GuestServer.WebhookDecision(true, "") else GuestServer.WebhookDecision(false, "Verification server unreachable.")
      }
    }
  }

  // ---------------------------------------------------------------- helpers

  private data class SnapshotTriple(val active: Boolean, val devices: JSONArray, val usage: JSONObject)

  private fun buildDetailsJson(): String = JSONObject()
    .put("ssid", ssid ?: "")
    .put("password", password ?: "")
    .put("url", url ?: "")
    .put("engine", engineMode)
    .put("security", securityMode)
    .put("gatewayIp", gatewayIp ?: "")
    .put("proxyHost", gatewayIp ?: "")
    .put("proxyPort", if (proxyPortValue > 0) proxyPortValue else JSONObject.NULL)
    .put("upstream", upstreamName ?: "")
    .toString()

  private fun findUpstreamNetwork(ctx: Context): Network? {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Suppress("DEPRECATION")
    val networks = cm.allNetworks
    var fallback: Network? = null
    val active = cm.activeNetwork
    if (active != null) {
      val caps = cm.getNetworkCapabilities(active)
      if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
        return active
      }
    }
    for (n in networks) {
      val caps = cm.getNetworkCapabilities(n) ?: continue
      if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return n
        fallback = n
      }
    }
    return fallback
  }

  private fun findUpstreamSocketFactory(ctx: Context): SocketFactory =
    findUpstreamNetwork(ctx)?.socketFactory ?: SocketFactory.getDefault()

  private fun findUpstreamInterface(ctx: Context): String? {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val net = findUpstreamNetwork(ctx) ?: return null
    return cm.getLinkProperties(net)?.interfaceName
  }

  private fun ipv4Interfaces(): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    try {
      val interfaces = NetworkInterface.getNetworkInterfaces() ?: return out
      for (ni in interfaces) {
        try {
          if (!ni.isUp || ni.isLoopback) continue
          val addrs = ni.inetAddresses ?: continue
          for (addr in addrs) {
            if (addr is Inet4Address && !addr.isLoopbackAddress) {
              out[ni.name] = addr.hostAddress ?: continue
            }
          }
        } catch (_: Exception) {
        }
      }
    } catch (_: Exception) {
    }
    return out
  }

  private fun hotspotFailureText(reason: Int, message: String?): String {
    val base = when (reason) {
      WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL ->
        "No Wi-Fi channel is available for a temporary network."
      WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE ->
        "Another Wi-Fi hotspot is active or Wi-Fi mode is incompatible. Turn off system Hotspot and try again."
      WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED ->
        "This device does not allow creating a temporary hotspot."
      WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC ->
        "Android could not start the temporary hotspot."
      else -> "The temporary hotspot could not be started."
    }
    return if (message.isNullOrBlank()) base else "$base ($message)"
  }

  companion object {
    private const val E_NO_CONTEXT = "E_NO_CONTEXT"
    private const val E_PERMISSION = "E_PERMISSION"
    private const val E_HOTSPOT = "E_HOTSPOT"
    private const val E_INTERFACE = "E_INTERFACE"
    private const val E_START = "E_START"
    private const val SOCKET_TIMEOUT_MS = 3000

    private val stateLock = Any()
    private var appContextRef: Context? = null
    private var activeServer: GuestServer? = null
    private var activeProxy: GuestProxyServer? = null
    private var activeRootController: RootGatewayController? = null
    private var activeReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var engineMode: String = "gateway"
    private var securityMode: String = "open"
    private var ssid: String? = null
    private var password: String? = null
    private var gatewayIp: String? = null
    private var upstreamName: String? = null
    private var url: String? = null
    private var proxyPortValue: Int = 0
    private var running: Boolean = false
    private var pendingConfig: String? = null
    private val lastPushedRates = HashMap<String, Double>()

    fun stopHotspot() {
      val ctx: Context?
      synchronized(stateLock) {
        ctx = appContextRef
        runCatching { activeRootController?.stop() }
        activeRootController = null
        runCatching { activeProxy?.stop() }
        activeProxy = null
        runCatching { activeServer?.stop() }
        activeServer = null
        runCatching { activeReservation?.close() }
        activeReservation = null
        ssid = null
        password = null
        gatewayIp = null
        upstreamName = null
        url = null
        proxyPortValue = 0
        running = false
        pendingConfig = null
        lastPushedRates.clear()
      }
      ctx?.let { PortalService.stop(it) }
    }

    fun stopFromService() {
      stopHotspot()
    }
  }
}
