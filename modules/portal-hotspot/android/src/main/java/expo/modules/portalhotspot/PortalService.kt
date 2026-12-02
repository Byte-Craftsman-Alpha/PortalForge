package expo.modules.portalhotspot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Foreground service that keeps the Captive Portal HTTP server, Proxy/Root gateway,
 * and Wi-Fi hotspot alive while the app is backgrounded or screen is off.
 */
class PortalService : Service() {
  private var wakeLock: PowerManager.WakeLock? = null
  private var wifiLock: WifiManager.WifiLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    createChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      PortalHotspotModule.stopFromService()
      stopSelf()
      return START_NOT_STICKY
    }

    val title = intent?.getStringExtra(EXTRA_TITLE) ?: "PortalForge Captive Hotspot"
    val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Captive portal session is running."
    val notif = buildNotification(title, text)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } else {
      startForeground(NOTIF_ID, notif)
    }

    acquireLocks()
    return START_STICKY
  }

  override fun onDestroy() {
    releaseLocks()
    super.onDestroy()
  }

  private fun acquireLocks() {
    if (wakeLock == null) {
      val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
      wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PortalForge::HotspotWakeLock").apply {
        setReferenceCounted(false)
        acquire()
      }
    }
    if (wifiLock == null) {
      val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
      @Suppress("DEPRECATION")
      val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
      } else {
        WifiManager.WIFI_MODE_FULL_HIGH_PERF
      }
      wifiLock = wm.createWifiLock(mode, "PortalForge::HotspotWifiLock").apply {
        setReferenceCounted(false)
        acquire()
      }
    }
  }

  private fun releaseLocks() {
    runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    wakeLock = null
    runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    wifiLock = null
  }

  private fun createChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      val ch = NotificationChannel(
        CHANNEL_ID,
        "Captive Hotspot Session",
        NotificationManager.IMPORTANCE_LOW,
      ).apply {
        description = "Keeps the PortalForge captive Wi-Fi gateway active"
      }
      nm.createNotificationChannel(ch)
    }
  }

  private fun buildNotification(title: String, text: String): Notification {
    val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
    val contentPi = PendingIntent.getActivity(
      this,
      0,
      launchIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val stopIntent = Intent(this, PortalService::class.java).apply { action = ACTION_STOP }
    val stopPi = PendingIntent.getService(
      this,
      1,
      stopIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(this, CHANNEL_ID)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(this)
    }
    val smallIcon = if (applicationInfo.icon != 0) {
      applicationInfo.icon
    } else {
      android.R.drawable.ic_dialog_info
    }
    return builder
      .setContentTitle(title)
      .setContentText(text)
      .setSmallIcon(smallIcon)
      .setContentIntent(contentPi)
      .setOngoing(true)
      .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
      .build()
  }

  companion object {
    private const val CHANNEL_ID = "portalforge_hotspot"
    private const val NOTIF_ID = 4401
    const val ACTION_STOP = "expo.modules.portalhotspot.STOP"
    const val EXTRA_TITLE = "title"
    const val EXTRA_TEXT = "text"

    fun start(context: Context, title: String, text: String) {
      val i = Intent(context, PortalService::class.java).apply {
        putExtra(EXTRA_TITLE, title)
        putExtra(EXTRA_TEXT, text)
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(i)
      } else {
        context.startService(i)
      }
    }

    fun stop(context: Context) {
      runCatching { context.stopService(Intent(context, PortalService::class.java)) }
    }
  }
}
