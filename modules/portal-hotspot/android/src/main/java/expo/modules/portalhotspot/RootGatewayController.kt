package expo.modules.portalhotspot

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * RootGatewayController — spawns and supervises RootHelperMain under `su`.
 * Handles startup handshake, client ALLOW/REVOKE/KICK commands, and kernel
 * byte-counter / ARP neighbor updates fed back into GuestServer.
 */
class RootGatewayController(
  private val context: Context,
  private val guestServer: GuestServer,
) {
  data class ReadyInfo(
    val ssid: String,
    val iface: String,
    val ip: String,
    val upstream: String,
    val tcSupported: Boolean,
  )

  private var proc: Process? = null
  private var writer: BufferedWriter? = null
  private var readerThread: Thread? = null
  @Volatile private var stopped = false
  private val allowedIps = java.util.Collections.synchronizedSet(HashSet<String>())

  fun start(ssid: String, band: String): ReadyInfo {
    stopped = false
    val apkPath = context.packageCodePath
    val safeSsid = ssid.replace("'", "'\"'\"'")
    val safeBand = band.replace("'", "")
    val cmd = "exec /system/bin/env CLASSPATH='$apkPath' /system/bin/app_process /system/bin " +
      "expo.modules.portalhotspot.RootHelperMain '$safeSsid' '$safeBand'"

    val p = ProcessBuilder("su", "-c", cmd).start()
    proc = p
    writer = BufferedWriter(OutputStreamWriter(p.outputStream))

    val latch = CountDownLatch(1)
    var readyInfo: ReadyInfo? = null
    var errorMsg: String? = null
    val stderrBuf = StringBuilder()

    val errThread = Thread({
      try {
        val eb = BufferedReader(InputStreamReader(p.errorStream))
        while (!stopped) {
          val line = eb.readLine() ?: break
          synchronized(stderrBuf) {
            if (stderrBuf.length < 600) {
              if (stderrBuf.isNotEmpty()) stderrBuf.append('\n')
              stderrBuf.append(line)
            }
          }
        }
      } catch (_: Throwable) {
      }
    }, "pf-root-err").apply {
      isDaemon = true
      start()
    }

    readerThread = Thread({
      try {
        val br = BufferedReader(InputStreamReader(p.inputStream))
        while (!stopped) {
          val line = br.readLine() ?: break
          val space = line.indexOf(' ')
          if (space <= 0) continue
          val tag = line.substring(0, space)
          val json = runCatching { JSONObject(line.substring(space + 1)) }.getOrNull() ?: continue
          when (tag) {
            "READY" -> {
              readyInfo = ReadyInfo(
                ssid = json.optString("ssid", ssid),
                iface = json.optString("iface", ""),
                ip = json.optString("ip", ""),
                upstream = json.optString("upstream", ""),
                tcSupported = json.optBoolean("tc", false),
              )
              latch.countDown()
            }
            "ERROR" -> {
              errorMsg = json.optString("message", "Root gateway failed to start.")
              latch.countDown()
            }
            "TRAFFIC" -> {
              handleTrafficEvent(json)
            }
          }
        }
      } catch (_: Throwable) {
      } finally {
        latch.countDown()
      }
    }, "pf-root-ipc").apply {
      isDaemon = true
      start()
    }

    if (!latch.await(15, TimeUnit.SECONDS)) {
      stop()
      throw IllegalStateException("Timed out waiting for root gateway startup (check Magisk Superuser grant).")
    }
    if (errorMsg != null) {
      stop()
      throw IllegalStateException(errorMsg)
    }
    return readyInfo ?: run {
      val detail = synchronized(stderrBuf) { stderrBuf.toString().trim() }
      stop()
      val msg = if (detail.isNotBlank()) {
        "Root gateway exited: $detail"
      } else {
        "Root gateway terminated unexpectedly (ensure Magisk root is granted to PortalForge)."
      }
      throw IllegalStateException(msg)
    }
  }

  fun allowClient(ip: String, mbps: Double) {
    allowedIps.add(ip)
    send("ALLOW $ip $mbps")
  }

  fun revokeClient(ip: String) {
    allowedIps.remove(ip)
    send("REVOKE $ip")
  }

  fun kickClient(ip: String) {
    allowedIps.remove(ip)
    send("KICK $ip")
  }

  fun refreshUpstream() {
    send("REFRESH_UPSTREAM")
  }

  fun stop() {
    stopped = true
    allowedIps.clear()
    send("STOP")
    runCatching { writer?.close() }
    writer = null
    val p = proc
    proc = null
    if (p != null) {
      runCatching {
        if (!p.waitFor(2, TimeUnit.SECONDS)) {
          p.destroyForcibly()
        }
      }
    }
    readerThread?.interrupt()
    readerThread = null
  }

  @Synchronized
  private fun send(line: String) {
    runCatching {
      writer?.let { w ->
        w.write(line)
        w.newLine()
        w.flush()
      }
    }
  }

  private fun handleTrafficEvent(json: JSONObject) {
    val clients = json.optJSONArray("clients") ?: return
    for (i in 0 until clients.length()) {
      val c = clients.optJSONObject(i) ?: continue
      val ip = c.optString("ip", "")
      if (ip.isBlank()) continue
      val mac = if (c.isNull("mac")) null else c.optString("mac", "")
      val up = c.optLong("upBytes", 0L)
      val down = c.optLong("downBytes", 0L)

      guestServer.upsertNeighborDevice(ip, mac)
      if (up > 0L || down > 0L) {
        val quotaHit = guestServer.recordExternalTraffic(ip, null, down, up)
        if (quotaHit) {
          revokeClient(ip)
        }
      }
    }
    // Reconcile iptables allowlist with GuestServer so every device sharing a capped or
    // revoked username is cut off in the kernel on the very same tick.
    val snapshotAllowed = synchronized(allowedIps) { allowedIps.toList() }
    for (allowedIp in snapshotAllowed) {
      if (!guestServer.isIpAuthorized(allowedIp)) {
        revokeClient(allowedIp)
      }
    }
  }

  companion object {
    fun isRootAvailable(): Boolean {
      return try {
        val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        p.outputStream.close()
        val finished = p.waitFor(2500, TimeUnit.MILLISECONDS)
        if (!finished) {
          p.destroyForcibly()
          false
        } else {
          val out = p.inputStream.bufferedReader().readText()
          p.exitValue() == 0 && out.contains("uid=0")
        }
      } catch (_: Throwable) {
        false
      }
    }
  }
}
