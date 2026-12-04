package expo.modules.portalhotspot

import android.annotation.SuppressLint
import android.net.wifi.SoftApConfiguration
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Parcel
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * RootHelperMain — privileged helper launched via `su` + `/system/bin/app_process`.
 *
 * Responsibilities (uid 0):
 * 1. Start an Open (unencrypted, SECURITY_TYPE_OPEN) LocalOnlyHotspot via IWifiManager
 *    with custom SoftApConfiguration without touching Android's saved hotspot settings.
 * 2. Run a captive DNS forwarder/interceptor on UDP 5353 (redirected from port 53).
 * 3. Configure iptables NAT, captive HTTP redirect (port 80 -> 8080), HTTPS/DoT fast-reject
 *    for unauthenticated clients, and per-IP ALLOW + kernel byte accounting in PF_FWD.
 * 4. Configure `tc` HTB download shaping + ingress upload policing per client IP.
 * 5. Stream ARP neighbor + exact kernel byte deltas back to PortalHotspotModule.
 */
object RootHelperMain {
  private const val PORTAL_PORT = 8080
  private const val UPSTREAM_DNS = "8.8.8.8"

  private val authorizedClients = ConcurrentHashMap<String, ClientRule>()
  private val tcSlotByIp = ConcurrentHashMap<String, Int>()
  private val fwLock = Any()
  private var nextTcSlot = 10

  @Volatile private var running = true
  @Volatile private var apIface: String = ""
  @Volatile private var gatewayIp: String = ""
  @Volatile private var subnetCidr: String = ""
  @Volatile private var upstreamIface: String = ""
  @Volatile private var upstreamTable: String = "main"
  @Volatile private var tcSupported: Boolean = false
  @Volatile private var dnsPort: Int = 15353
  @Volatile private var dnsSocket: DatagramSocket? = null
  private var upstreamCheckTick: Int = 0
  private val dnsPool = Executors.newCachedThreadPool()

  private val prevCounters = ConcurrentHashMap<String, Pair<Long, Long>>() // ip -> (upBytes, downBytes)

  private data class ClientRule(val ip: String, val mbps: Double, val slot: Int)

  @JvmStatic
  fun main(args: Array<String>) {
    val ssid = args.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "PortalForge Wi-Fi"
    val bandArg = args.getOrNull(1) ?: "Auto"

    try {
      @Suppress("DEPRECATION")
      Looper.prepareMainLooper()
    } catch (_: Throwable) {
    }

    val beforeIfaces = ipv4Interfaces()
    val apHolder = startOpenLocalOnlyHotspot(ssid, bandArg)
    if (apHolder.error != null) {
      emit("ERROR", JSONObject().put("message", apHolder.error))
      return
    }

    // Wait briefly for the OS to assign IPv4 address to the new AP interface
    var detected: Pair<String, String>? = null
    for (attempt in 0 until 20) {
      val after = ipv4Interfaces()
      val created = (after.keys - beforeIfaces.keys).filter { it != "lo" }
      val changed = after.filter { (k, v) -> k != "lo" && beforeIfaces[k] != v }.keys
      val candidates = (created + changed).distinct()
      if (candidates.size == 1) {
        val name = candidates[0]
        detected = name to (after[name] ?: "")
        break
      }
      Thread.sleep(150)
    }

    if (detected == null || detected.second.isBlank()) {
      stopOpenLocalOnlyHotspot(apHolder.wifiService)
      emit("ERROR", JSONObject().put("message", "Could not detect the Open AP interface IPv4 address."))
      return
    }

    apIface = detected.first
    gatewayIp = detected.second
    subnetCidr = gatewayIp.substringBeforeLast('.') + ".0/24"

    try {
      detectUpstream()
      startDnsServer()
      setupFirewallAndNat()
      tcSupported = setupTcBase()
    } catch (t: Throwable) {
      cleanupFirewallAndTc()
      runCatching { dnsSocket?.close() }
      dnsPool.shutdownNow()
      stopOpenLocalOnlyHotspot(apHolder.wifiService)
      emit("ERROR", JSONObject().put("message", t.message ?: "Failed to initialize root gateway networking."))
      return
    }

    emit(
      "READY",
      JSONObject()
        .put("ssid", apHolder.actualSsid.ifBlank { ssid })
        .put("iface", apIface)
        .put("ip", gatewayIp)
        .put("upstream", upstreamIface)
        .put("dnsPort", dnsPort)
        .put("tc", tcSupported),
    )

    val poller = Thread({
      while (running) {
        try {
          Thread.sleep(1000)
          if (!running) break
          pollTrafficAndNeighbors()
        } catch (_: InterruptedException) {
          break
        } catch (_: Throwable) {
        }
      }
    }, "pf-root-poll").apply {
      isDaemon = true
      start()
    }

    // Read commands from PortalHotspotModule on stdin
    try {
      val reader = BufferedReader(InputStreamReader(System.`in`))
      while (running) {
        val line = reader.readLine() ?: break
        handleCommand(line.trim())
      }
    } catch (_: Throwable) {
    } finally {
      running = false
      poller.interrupt()
      cleanupFirewallAndTc()
      runCatching { dnsSocket?.close() }
      dnsPool.shutdownNow()
      stopOpenLocalOnlyHotspot(apHolder.wifiService)
    }
  }

  private fun handleCommand(line: String) {
    if (line.isEmpty()) return
    val parts = line.split(' ')
    when (parts[0].uppercase()) {
      "ALLOW" -> {
        val ip = parts.getOrNull(1) ?: return
        val mbps = parts.getOrNull(2)?.toDoubleOrNull() ?: 10.0
        allowClient(ip, mbps)
      }
      "REVOKE" -> {
        val ip = parts.getOrNull(1) ?: return
        revokeClient(ip)
      }
      "KICK" -> {
        val ip = parts.getOrNull(1) ?: return
        revokeClient(ip)
        // Drop conntrack / neighbor if conntrack tool exists
        sh("ip neigh del $ip dev $apIface 2>/dev/null || true")
      }
      "REFRESH_UPSTREAM" -> {
        val prevUp = upstreamIface
        detectUpstream()
        if (upstreamIface.isNotBlank() && upstreamIface != prevUp) {
          setupNatAndRouteRules()
        }
      }
      "STOP" -> {
        running = false
      }
    }
  }

  // ------------------------------------------------ Open AP via IWifiManager

  private data class ApHolder(
    val wifiService: Any? = null,
    val actualSsid: String = "",
    val error: String? = null,
    val code: Int = -1,
  )

  private fun describeHotspotCode(code: Int, prefix: String): String = when (code) {
    1 -> "No Wi-Fi channel is available for the Open Wi-Fi AP (code 1)."
    3 -> "Another Wi-Fi hotspot is active or Wi-Fi mode is incompatible (code 3). Turn off Android Hotspot or Airplane mode and retry."
    4 -> "Temporary hotspot blocked by system policy or disabled Location (code 4)."
    else -> "$prefix (code $code)."
  }

  @SuppressLint("PrivateApi")
  private fun attemptStartOpenHotspot(
    wifiService: Any,
    softApConfig: SoftApConfiguration,
    ssid: String,
  ): ApHolder {
    val latch = CountDownLatch(1)
    var startedSsid = ssid
    var failedCode = -1

    // Dynamic Binder implementing android.net.wifi.ILocalOnlyHotspotCallback
    val callbackIface = Class.forName("android.net.wifi.ILocalOnlyHotspotCallback")
    val callbackStub = object : Binder(), IInterface {
      init {
        attachInterface(this, "android.net.wifi.ILocalOnlyHotspotCallback")
      }

      override fun asBinder(): IBinder = this

      override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val descriptor = "android.net.wifi.ILocalOnlyHotspotCallback"
        return when (code) {
          INTERFACE_TRANSACTION -> {
            reply?.writeString(descriptor)
            true
          }
          FIRST_CALL_TRANSACTION -> { // onHotspotStarted(SoftApConfiguration)
            data.enforceInterface(descriptor)
            if (data.readInt() != 0) {
              val cfg = SoftApConfiguration.CREATOR.createFromParcel(data)
              @Suppress("DEPRECATION")
              val cfgSsid = cfg.ssid?.trim('"')
              if (!cfgSsid.isNullOrBlank()) startedSsid = cfgSsid
            }
            latch.countDown()
            true
          }
          FIRST_CALL_TRANSACTION + 1 -> { // onHotspotStopped()
            data.enforceInterface(descriptor)
            running = false
            true
          }
          FIRST_CALL_TRANSACTION + 2 -> { // onHotspotFailed(int)
            data.enforceInterface(descriptor)
            failedCode = data.readInt()
            latch.countDown()
            true
          }
          else -> super.onTransact(code, data, reply, flags)
        }
      }
    }

    val callbackProxy = java.lang.reflect.Proxy.newProxyInstance(
      callbackIface.classLoader,
      arrayOf(callbackIface),
    ) { _, method, _ ->
      when (method.name) {
        "asBinder" -> callbackStub
        "toString" -> "PortalForgeLohsCallback"
        "hashCode" -> System.identityHashCode(callbackStub)
        "equals" -> false
        else -> null
      }
    }

    val bundle = Bundle()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val attrBuilderClass = Class.forName("android.content.AttributionSource\$Builder")
      val attrBuilder = attrBuilderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(0)
      attrBuilderClass.getMethod("setPackageName", String::class.java).invoke(attrBuilder, "root")
      val attrSource = attrBuilderClass.getMethod("build").invoke(attrBuilder) as android.os.Parcelable
      bundle.putParcelable("EXTRA_PARAM_KEY_ATTRIBUTION_SOURCE", attrSource)
    }

    val methods = wifiService.javaClass.methods.filter { it.name == "startLocalOnlyHotspot" }
    val m6 = methods.firstOrNull { it.parameterCount == 6 }
    val m5 = methods.firstOrNull { it.parameterCount == 5 }
    val m4 = methods.firstOrNull { it.parameterCount == 4 }

    val rc: Int = when {
      m6 != null -> m6.invoke(wifiService, callbackProxy, "root", null, softApConfig, bundle, false) as Int
      m5 != null -> m5.invoke(wifiService, callbackProxy, "root", null, softApConfig, bundle) as Int
      m4 != null -> m4.invoke(wifiService, callbackProxy, "root", null, bundle) as Int
      else -> return ApHolder(error = "Unsupported IWifiManager.startLocalOnlyHotspot signature.")
    }

    if (rc != 0) {
      return ApHolder(error = describeHotspotCode(rc, "startLocalOnlyHotspot rejected request"), code = rc)
    }
    if (!latch.await(12, TimeUnit.SECONDS)) {
      return ApHolder(error = "Timed out waiting for Open AP hotspot startup.")
    }
    if (failedCode >= 0) {
      return ApHolder(error = describeHotspotCode(failedCode, "Open AP hotspot failed"), code = failedCode)
    }
    return ApHolder(wifiService = wifiService, actualSsid = startedSsid)
  }

  @SuppressLint("PrivateApi")
  private fun startOpenLocalOnlyHotspot(ssid: String, bandArg: String): ApHolder {
    return try {
      val smClass = Class.forName("android.os.ServiceManager")
      val getService = smClass.getMethod("getService", String::class.java)
      val binder = getService.invoke(null, "wifi") as? IBinder
        ?: return ApHolder(error = "Wi-Fi Binder service is unavailable.")

      val stubClass = Class.forName("android.net.wifi.IWifiManager\$Stub")
      val wifiService = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)

      // Build SoftApConfiguration with SECURITY_TYPE_OPEN (0)
      val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
      val builder = builderClass.getDeclaredConstructor().newInstance()
      builderClass.getMethod("setSsid", String::class.java).invoke(builder, ssid)
      builderClass.getMethod("setPassphrase", String::class.java, Int::class.javaPrimitiveType)
        .invoke(builder, null, 0) // 0 = SECURITY_TYPE_OPEN
      val bandCode = when {
        bandArg.contains("5") -> 2 // BAND_5GHZ
        bandArg.contains("2.4") -> 1 // BAND_2GHZ
        else -> 3 // BAND_2GHZ | BAND_5GHZ
      }
      runCatching {
        builderClass.getMethod("setBand", Int::class.javaPrimitiveType).invoke(builder, bandCode)
      }
      val softApConfig = builderClass.getMethod("build").invoke(builder) as SoftApConfiguration

      var res = attemptStartOpenHotspot(wifiService, softApConfig, ssid)
      if (res.code == 3) {
        // Conflicting SoftAp / LocalOnlyHotspot active: stop existing AP cleanly without altering config and retry once
        stopOpenLocalOnlyHotspot(wifiService)
        sh("cmd wifi stop-softap 2>/dev/null || true")
        Thread.sleep(1200)
        res = attemptStartOpenHotspot(wifiService, softApConfig, ssid)
      }
      res
    } catch (t: Throwable) {
      val msg = t.cause?.message ?: t.message ?: "Failed to start Open Wi-Fi AP"
      ApHolder(error = msg)
    }
  }

  private fun stopOpenLocalOnlyHotspot(wifiService: Any?) {
    if (wifiService == null) return
    runCatching {
      wifiService.javaClass.getMethod("stopLocalOnlyHotspot").invoke(wifiService)
    }
  }

  // ------------------------------------------------ Upstream & Routing

  private fun detectUpstream() {
    // Ask kernel which interface and routing table route to 8.8.8.8
    val out = shOut("ip route get 8.8.8.8 2>/dev/null | head -n 1")
    val devMatch = Regex("""\bdev\s+(\S+)""").find(out)
    val tableMatch = Regex("""\btable\s+(\S+)""").find(out)
    val dev = devMatch?.groupValues?.getOrNull(1) ?: ""
    if (dev.isNotBlank() && dev != apIface && dev != "lo" && !dev.startsWith("dummy")) {
      upstreamIface = dev
      val tbl = tableMatch?.groupValues?.getOrNull(1)
      if (!tbl.isNullOrBlank()) {
        upstreamTable = tbl
      } else {
        val rulesOut = shOut("ip rule show")
        val rMatch = Regex("""oif\s+${Regex.escape(dev)}.*?lookup\s+(\S+)""").find(rulesOut)
          ?: Regex("""lookup\s+(\S+)""").find(shOut("ip route show table all | grep -m1 'default.*dev ${Regex.escape(dev)}'"))
        upstreamTable = rMatch?.groupValues?.getOrNull(1) ?: dev
      }
      return
    }
    // Fallback: inspect all kernel routing tables for any active non-AP default route
    val defaultsOut = shOut("ip route show table all 2>/dev/null | grep -E '^default\\b'")
    for (line in defaultsOut.lineSequence()) {
      val d = Regex("""\bdev\s+(\S+)""").find(line)?.groupValues?.getOrNull(1) ?: continue
      if (d == apIface || d == "lo" || d.startsWith("dummy")) continue
      val t = Regex("""\btable\s+(\S+)""").find(line)?.groupValues?.getOrNull(1) ?: "main"
      upstreamIface = d
      upstreamTable = t
      return
    }
    val ifaces = ipv4Interfaces().keys.filter { it != "lo" && it != apIface && !it.startsWith("dummy") }
    upstreamIface = ifaces.firstOrNull() ?: ""
    upstreamTable = if (upstreamIface.isNotBlank()) upstreamIface else "main"
  }

  private fun setupFirewallAndNat() {
    sh("sysctl -w net.ipv4.ip_forward=1 >/dev/null 2>&1 || true")
    cleanupFirewallAndTc()

    // Create custom chains
    sh("iptables -N PF_FWD 2>/dev/null || iptables -F PF_FWD")
    sh("iptables -t nat -N PF_NAT_PRE 2>/dev/null || iptables -t nat -F PF_NAT_PRE")
    sh("iptables -t nat -N PF_NAT_POST 2>/dev/null || iptables -t nat -F PF_NAT_POST")

    // Allow portal HTTP + captive DNS on AP interface in INPUT
    sh("iptables -I INPUT 1 -i $apIface -p tcp --dport $PORTAL_PORT -j ACCEPT")
    sh("iptables -I INPUT 2 -i $apIface -p udp --dport $dnsPort -j ACCEPT")
    sh("iptables -I INPUT 3 -i $apIface -p tcp --dport $dnsPort -j ACCEPT")

    // Prevent IPv6 bypass on AP interface
    sh("ip6tables -I FORWARD 1 -i $apIface -j DROP 2>/dev/null || true")
    sh("ip6tables -I FORWARD 2 -o $apIface -j DROP 2>/dev/null || true")

    // Hook into FORWARD and NAT tables at top
    sh("iptables -I FORWARD 1 -i $apIface -j PF_FWD")
    sh("iptables -I FORWARD 2 -o $apIface -j PF_FWD")
    sh("iptables -t nat -I PREROUTING 1 -i $apIface -j PF_NAT_PRE")

    // Default captive rules in PF_NAT_PRE:
    // 1-2. Intercept all DNS UDP/TCP 53 -> our GuestDnsServer on $dnsPort
    sh("iptables -t nat -A PF_NAT_PRE -p udp --dport 53 -j REDIRECT --to-ports $dnsPort")
    sh("iptables -t nat -A PF_NAT_PRE -p tcp --dport 53 -j REDIRECT --to-ports $dnsPort")
    // 3. Unauthenticated HTTP port 80 -> portal port 8080 (authed clients get inserted at index 3 BEFORE this!)
    sh("iptables -t nat -A PF_NAT_PRE -p tcp --dport 80 -j REDIRECT --to-ports $PORTAL_PORT")

    // Default block/fast-fail rules at bottom of PF_FWD (authed clients get inserted at top!)
    sh("iptables -A PF_FWD -i $apIface -p tcp --dport 80 -j REJECT --reject-with tcp-reset")
    sh("iptables -A PF_FWD -i $apIface -p tcp --dport 443 -j REJECT --reject-with tcp-reset")
    sh("iptables -A PF_FWD -i $apIface -p tcp --dport 853 -j REJECT --reject-with tcp-reset")
    sh("iptables -A PF_FWD -i $apIface -p udp --dport 443 -j REJECT --reject-with icmp-port-unreachable")
    sh("iptables -A PF_FWD -i $apIface -j DROP")
    sh("iptables -A PF_FWD -o $apIface -j DROP")

    setupNatAndRouteRules()
  }

  private fun setupNatAndRouteRules() {
    sh("ip rule del iif $apIface pref 11500 2>/dev/null || true")
    sh("iptables -t nat -F PF_NAT_POST")
    if (upstreamIface.isBlank()) return

    // Check if upstream table actually has a default route; else fall back to main
    val hasTableDefault = shOut("ip route show table $upstreamTable 2>/dev/null | grep -c '^default'").trim()
    val targetTable = if (hasTableDefault == "0" || hasTableDefault.isBlank()) "main" else upstreamTable
    sh("ip rule add iif $apIface lookup $targetTable pref 11500 2>/dev/null || true")
    sh("iptables -t nat -D POSTROUTING -j PF_NAT_POST 2>/dev/null || true")
    sh("iptables -t nat -I POSTROUTING 1 -j PF_NAT_POST")
    sh("iptables -t nat -A PF_NAT_POST -s $subnetCidr -o $upstreamIface -j MASQUERADE")
  }

  private fun setupTcBase(): Boolean {
    sh("tc qdisc del dev $apIface root 2>/dev/null || true")
    sh("tc qdisc del dev $apIface ingress 2>/dev/null || true")
    val rc = shCode(
      "tc qdisc add dev $apIface root handle 1: htb default 999 && " +
        "tc class add dev $apIface parent 1: classid 1:999 htb rate 1000mbit ceil 1000mbit",
    )
    sh("tc qdisc add dev $apIface handle ffff: ingress 2>/dev/null || true")
    return rc == 0
  }

  private fun allowClient(ip: String, mbps: Double) {
    synchronized(fwLock) {
      val slot = tcSlotByIp.computeIfAbsent(ip) { nextTcSlot++ }
      authorizedClients[ip] = ClientRule(ip, mbps, slot)

      // Remove any existing rules for this IP first to prevent duplicates
      removeIpFirewallRules(ip)

      // Bypass port 80 captive redirect (inserted right after the two DNS rules = index 3)
      sh("iptables -t nat -I PF_NAT_PRE 3 -s $ip -j RETURN")

      // Allow + count upload & download in PF_FWD at top of chain
      sh("iptables -I PF_FWD 1 -i $apIface -s $ip -j ACCEPT")
      sh("iptables -I PF_FWD 2 -o $apIface -d $ip -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT")

      // Apply tc download & upload bandwidth limits
      if (tcSupported) {
        val rateStr = formatTcRate(mbps)
        sh("tc filter del dev $apIface parent 1: prio $slot 2>/dev/null || true")
        sh("tc class replace dev $apIface parent 1: classid 1:$slot htb rate $rateStr ceil $rateStr 2>/dev/null || true")
        sh("tc filter replace dev $apIface protocol ip parent 1: prio $slot u32 match ip dst $ip/32 flowid 1:$slot 2>/dev/null || true")

        // Ingress upload policing
        sh("tc filter del dev $apIface parent ffff: prio $slot 2>/dev/null || true")
        sh("tc filter replace dev $apIface parent ffff: protocol ip prio $slot u32 match ip src $ip/32 police rate $rateStr burst 128k drop flowid :1 2>/dev/null || true")
      }
    }
  }

  private fun revokeClient(ip: String) {
    synchronized(fwLock) {
      val rule = authorizedClients.remove(ip)
      removeIpFirewallRules(ip)
      prevCounters.remove(ip)
      sh("conntrack -D -s $ip 2>/dev/null || true; conntrack -D -d $ip 2>/dev/null || true")
      if (tcSupported && rule != null) {
        sh("tc filter del dev $apIface parent 1: prio ${rule.slot} 2>/dev/null || true")
        sh("tc class del dev $apIface parent 1: classid 1:${rule.slot} 2>/dev/null || true")
        sh("tc filter del dev $apIface parent ffff: prio ${rule.slot} 2>/dev/null || true")
      }
    }
  }

  private fun removeIpFirewallRules(ip: String) {
    sh("while iptables -t nat -D PF_NAT_PRE -s $ip -j RETURN 2>/dev/null; do :; done")
    sh("while iptables -D PF_FWD -i $apIface -s $ip -j ACCEPT 2>/dev/null; do :; done")
    sh("while iptables -D PF_FWD -o $apIface -d $ip -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT 2>/dev/null; do :; done")
  }

  private fun cleanupFirewallAndTc() {
    if (apIface.isNotBlank()) {
      sh("ip rule del iif $apIface pref 11500 2>/dev/null || true")
      sh("while iptables -D INPUT -i $apIface -p tcp --dport $PORTAL_PORT -j ACCEPT 2>/dev/null; do :; done")
      sh("while iptables -D INPUT -i $apIface -p udp --dport $dnsPort -j ACCEPT 2>/dev/null; do :; done")
      sh("while iptables -D INPUT -i $apIface -p tcp --dport $dnsPort -j ACCEPT 2>/dev/null; do :; done")
      sh("while ip6tables -D FORWARD -i $apIface -j DROP 2>/dev/null; do :; done")
      sh("while ip6tables -D FORWARD -o $apIface -j DROP 2>/dev/null; do :; done")
      sh("while iptables -D FORWARD -i $apIface -j PF_FWD 2>/dev/null; do :; done")
      sh("while iptables -D FORWARD -o $apIface -j PF_FWD 2>/dev/null; do :; done")
      sh("while iptables -t nat -D PREROUTING -i $apIface -j PF_NAT_PRE 2>/dev/null; do :; done")
      sh("tc qdisc del dev $apIface root 2>/dev/null || true")
      sh("tc qdisc del dev $apIface ingress 2>/dev/null || true")
    }
    sh("iptables -t nat -D POSTROUTING -j PF_NAT_POST 2>/dev/null || true")
    sh("iptables -F PF_FWD 2>/dev/null; iptables -X PF_FWD 2>/dev/null || true")
    sh("iptables -t nat -F PF_NAT_PRE 2>/dev/null; iptables -t nat -X PF_NAT_PRE 2>/dev/null || true")
    sh("iptables -t nat -F PF_NAT_POST 2>/dev/null; iptables -t nat -X PF_NAT_POST 2>/dev/null || true")
  }

  // ------------------------------------------------ Kernel Stats & ARP

  private fun pollTrafficAndNeighbors() {
    if (++upstreamCheckTick >= 3) {
      upstreamCheckTick = 0
      val prevIface = upstreamIface
      val prevTable = upstreamTable
      detectUpstream()
      if (upstreamIface != prevIface || upstreamTable != prevTable) {
        synchronized(fwLock) { setupNatAndRouteRules() }
      }
    }
    val arpMap = LinkedHashMap<String, String>()
    shOut("cat /proc/net/arp 2>/dev/null || true").lineSequence().drop(1).forEach { line ->
      val cols = line.trim().split(Regex("\\s+"))
      if (cols.size >= 6 && cols[5] == apIface && cols[3] != "00:00:00:00:00:00") {
        arpMap[cols[0]] = cols[3]
      }
    }

    // Parse `iptables -L PF_FWD -v -n -x`
    val currentCounts = HashMap<String, Pair<Long, Long>>() // ip -> (upBytes, downBytes)
    val fwOut = synchronized(fwLock) {
      shOut("iptables -L PF_FWD -v -n -x 2>/dev/null || true")
    }
    fwOut.lineSequence().forEach { line ->
      val cols = line.trim().split(Regex("\\s+"))
      // Format: pkts bytes target prot opt in out source destination ...
      if (cols.size >= 9 && cols[2] == "ACCEPT") {
        val bytes = cols[1].toLongOrNull() ?: 0L
        val inIf = cols[5]
        val outIf = cols[6]
        val src = cols[7]
        val dst = cols[8]
        if (inIf == apIface && src != "0.0.0.0/0") {
          val cur = currentCounts[src] ?: (0L to 0L)
          currentCounts[src] = (cur.first + bytes) to cur.second
        } else if (outIf == apIface && dst != "0.0.0.0/0") {
          val cur = currentCounts[dst] ?: (0L to 0L)
          currentCounts[dst] = cur.first to (cur.second + bytes)
        }
      }
    }

    val allIps = (arpMap.keys + currentCounts.keys + authorizedClients.keys).distinct()
    val arr = JSONArray()
    for (ip in allIps) {
      val cur = currentCounts[ip] ?: (0L to 0L)
      val prev = prevCounters[ip] ?: (0L to 0L)
      val upDelta = if (cur.first >= prev.first) cur.first - prev.first else cur.first
      val downDelta = if (cur.second >= prev.second) cur.second - prev.second else cur.second
      prevCounters[ip] = cur

      arr.put(
        JSONObject()
          .put("ip", ip)
          .put("mac", arpMap[ip] ?: JSONObject.NULL)
          .put("upBytes", upDelta)
          .put("downBytes", downDelta),
      )
    }
    emit("TRAFFIC", JSONObject().put("clients", arr))
  }

  // ------------------------------------------------ Captive DNS Server (Dynamic Port)

  private fun bindDnsSocket(): DatagramSocket {
    val candidates = intArrayOf(15353, 25353, 35353, 0)
    var lastErr: Throwable? = null
    for (p in candidates) {
      try {
        val sock = DatagramSocket(null)
        sock.reuseAddress = true
        sock.bind(InetSocketAddress("0.0.0.0", p))
        dnsPort = sock.localPort
        return sock
      } catch (t: Throwable) {
        lastErr = t
      }
    }
    throw lastErr ?: IllegalStateException("Unable to bind captive DNS UDP socket.")
  }

  private fun startDnsServer() {
    val sock = bindDnsSocket()
    dnsSocket = sock
    Thread({
      val buf = ByteArray(1500)
      while (running && !sock.isClosed) {
        try {
          val pkt = DatagramPacket(buf, buf.size)
          sock.receive(pkt)
          val copy = pkt.data.copyOf(pkt.length)
          val clientAddr = pkt.address
          val clientPort = pkt.port
          dnsPool.execute { handleDnsQuery(sock, copy, clientAddr, clientPort) }
        } catch (_: Exception) {
          if (!running) break
        }
      }
    }, "pf-dns").apply {
      isDaemon = true
      start()
    }
  }

  private fun handleDnsQuery(
    serverSock: DatagramSocket,
    req: ByteArray,
    clientAddr: InetAddress,
    clientPort: Int,
  ) {
    if (req.size < 12) return
    val clientIp = clientAddr.hostAddress ?: return
    if (authorizedClients.containsKey(clientIp)) {
      // Authorized: forward raw DNS query to upstream DNS
      try {
        DatagramSocket().use { upSock ->
          upSock.soTimeout = 3000
          upSock.send(DatagramPacket(req, req.size, InetAddress.getByName(UPSTREAM_DNS), 53))
          val rbuf = ByteArray(1500)
          val rpkt = DatagramPacket(rbuf, rbuf.size)
          upSock.receive(rpkt)
          serverSock.send(DatagramPacket(rpkt.data, rpkt.length, clientAddr, clientPort))
        }
      } catch (_: Exception) {
      }
      return
    }

    // Unauthenticated: intercept DNS -> A returns gatewayIp (TTL 0), AAAA/HTTPS returns empty NOERROR
    val qtype = parseQuestionType(req)
    val resp = buildCaptiveDnsResponse(req, qtype, InetAddress.getByName(gatewayIp).address) ?: return
    runCatching {
      serverSock.send(DatagramPacket(resp, resp.size, clientAddr, clientPort))
    }
  }

  private fun parseQuestionType(req: ByteArray): Int {
    var idx = 12
    while (idx < req.size) {
      val len = req[idx].toInt() and 0xFF
      if (len == 0) {
        idx++
        break
      }
      if ((len and 0xC0) == 0xC0) {
        idx += 2
        break
      }
      idx += 1 + len
    }
    if (idx + 4 > req.size) return 1
    return ((req[idx].toInt() and 0xFF) shl 8) or (req[idx + 1].toInt() and 0xFF)
  }

  private fun buildCaptiveDnsResponse(req: ByteArray, qtype: Int, ipBytes: ByteArray): ByteArray? {
    // Find end of first question
    var idx = 12
    while (idx < req.size) {
      val len = req[idx].toInt() and 0xFF
      if (len == 0) {
        idx++
        break
      }
      if ((len and 0xC0) == 0xC0) {
        idx += 2
        break
      }
      idx += 1 + len
    }
    val qEnd = idx + 4
    if (qEnd > req.size) return null

    val answerLen = if (qtype == 1 && ipBytes.size == 4) 16 else 0
    val out = ByteBuffer.allocate(qEnd + answerLen)
    out.put(req, 0, qEnd)
    // Flags: QR=1, AA=1, RD=copy, RA=1, RCODE=0
    val rd = req[2].toInt() and 0x01
    out.put(2, (0x84 or rd).toByte())
    out.put(3, 0x80.toByte())
    // QDCOUNT = 1, ANCOUNT = 1 (for A) or 0 (for AAAA/HTTPS)
    out.putShort(4, 1)
    out.putShort(6, if (answerLen > 0) 1 else 0)
    out.putShort(8, 0)
    out.putShort(10, 0)

    if (answerLen > 0) {
      out.position(qEnd)
      out.putShort(0xC00C.toShort()) // pointer to name at offset 12
      out.putShort(1) // TYPE A
      out.putShort(1) // CLASS IN
      out.putInt(0) // TTL = 0s (never cache captive redirect!)
      out.putShort(4) // RDLENGTH
      out.put(ipBytes)
    }
    return out.array()
  }

  // ------------------------------------------------ Utilities

  private fun formatTcRate(mbps: Double): String {
    val kbps = (mbps * 1000.0).toLong().coerceAtLeast(64L)
    return "${kbps}kbit"
  }

  private fun ipv4Interfaces(): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    runCatching {
      val ifs = NetworkInterface.getNetworkInterfaces() ?: return out
      for (ni in ifs) {
        if (!ni.isUp || ni.isLoopback) continue
        val addrs = ni.inetAddresses ?: continue
        for (addr in addrs) {
          if (addr is Inet4Address && !addr.isLoopbackAddress) {
            out[ni.name] = addr.hostAddress ?: continue
          }
        }
      }
    }
    return out
  }

  private fun sh(cmd: String) {
    runCatching {
      val p = ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start()
      p.inputStream.close()
      p.waitFor(4, TimeUnit.SECONDS)
    }
  }

  private fun shCode(cmd: String): Int {
    return try {
      val p = ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start()
      p.inputStream.close()
      if (p.waitFor(4, TimeUnit.SECONDS)) p.exitValue() else -1
    } catch (_: Throwable) {
      -1
    }
  }

  private fun shOut(cmd: String): String {
    return try {
      val p = ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start()
      val text = p.inputStream.bufferedReader().readText()
      p.waitFor(4, TimeUnit.SECONDS)
      text
    } catch (_: Throwable) {
      ""
    }
  }

  private fun emit(event: String, payload: JSONObject) {
    println("$event ${payload.toString()}")
    System.out.flush()
  }
}
