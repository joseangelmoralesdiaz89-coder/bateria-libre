package com.joma.baterialibre
import android.app.*; import android.app.usage.UsageStatsManager; import android.content.*; import android.content.pm.PackageManager
import android.os.*; import kotlinx.coroutines.flow.*; import java.io.File; import kotlin.math.abs
data class AppUsageItem(val appName: String, val packageName: String, val minutes: Long, val estMah: Int)
data class BatteryTelemetry(
  val percentage: Int = 0, val netCurrentMa: Int = 0, val chargeInMa: Int = 0, val dischargeOutMa: Int = 0,
  val baselineDischargeMa: Int = 0, val voltageV: Float = 0f, val netWatts: Float = 0f, val peakChargeWatts: Float = 0f,
  val peakDischargeWatts: Float = 0f, val tempC: Float = 0f, val pluggedLabel: String = "Sin cable", val etaText: String = "Calculando...",
  val sourceLabel: String = "sin lectura", val historyWatts: List<Float> = emptyList(), val topApps: List<AppUsageItem> = emptyList(), val hasUsagePermission: Boolean = false
)
object BatteryStore {
  private val _state = MutableStateFlow(BatteryTelemetry()); val state = _state.asStateFlow()
  private val samples = ArrayDeque<Float>(); private val drainSamples = ArrayDeque<Int>()
  private var peakIn = 0f; private var peakOut = 0f; private const val CAP_MAH = 4800f
  private fun readSysfsPair(name: String): Pair<String, Long>? {
    val base = File("/sys/class/power_supply")
    val dirs = base.listFiles()?.filter { it.name.contains("bat", true) || it.name.contains("bms", true) || it.name.contains("usb", true) || it.name.contains("main", true) } ?: return null
    for (d in dirs) {
      val f = File(d, name)
      if (f.exists() && f.canRead()) {
        val raw = runCatching { f.readText().trim().toLong() }.getOrNull() ?: continue
        if (raw != 0L) return "${d.name}/$name" to raw
      }
    }
    return null
  }
  private fun normalizeMa(raw: Long): Int {
    val absV = abs(raw)
    return when {
      absV >= 5_000_000L -> (raw / 1_000_000L).toInt()
      absV >= 20_000L -> (raw / 1_000L).toInt()
      else -> raw.toInt()
    }
  }
  fun hasUsagePermission(c: Context): Boolean {
    val u = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager; val e = System.currentTimeMillis()
    return !u.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, e - 86_400_000, e).isNullOrEmpty()
  }
  private fun topApps(c: Context): List<AppUsageItem> {
    if (!hasUsagePermission(c)) return emptyList()
    val u = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager; val e = System.currentTimeMillis()
    val s = u.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, e - 86_400_000, e) ?: return emptyList()
    val pm = c.packageManager
    return s.filter { it.totalTimeInForeground > 60_000 }.groupBy { it.packageName }.map { (pkg, list) ->
      val m = list.sumOf { it.totalTimeInForeground } / 60_000
      val lbl = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: PackageManager.NameNotFoundException) { pkg }
      AppUsageItem(lbl, pkg, m, (m * 4.5f).toInt())
    }.sortedByDescending { it.minutes }.take(10)
  }
  fun update(c: Context) {
    val it = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
    val bm = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val pct = it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0); val st = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val pl = it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
    val plLbl = when (pl) { BatteryManager.BATTERY_PLUGGED_AC -> "AC"; BatteryManager.BATTERY_PLUGGED_USB -> "USB"; BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Inalámbrica"; else -> "Sin cable" }
    val temp = it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
    val mv = it.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0); val v = if (mv > 0) mv / 1000f else 3.85f
    val rawApi = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    val sysCurr = readSysfsPair("current_now")
    val sysPow = readSysfsPair("power_now")
    var src = "sin lectura"
    var ma = 0
    var w = 0f
    if (rawApi != Int.MIN_VALUE && rawApi != 0) {
      ma = normalizeMa(rawApi.toLong()); src = "API CURRENT_NOW"; w = (ma / 1000f) * v
    } else if (sysCurr != null) {
      ma = normalizeMa(sysCurr.second); src = sysCurr.first; w = (ma / 1000f) * v
    } else if (sysPow != null) {
      w = sysPow.second / 1_000_000f; ma = if (v > 0f) ((w / v) * 1000f).toInt() else 0; src = sysPow.first
    }
    if (pl == 0 && st == BatteryManager.BATTERY_STATUS_DISCHARGING && ma > 0) { ma = -ma; w = -abs(w) }
    else if (st == BatteryManager.BATTERY_STATUS_CHARGING && ma < 0) { ma = abs(ma); w = abs(w) }
    if (pl == 0 && ma < 0) { if (drainSamples.size >= 30) drainSamples.removeFirst(); drainSamples.addLast(abs(ma)) }
    val base = if (drainSamples.isNotEmpty()) drainSamples.average().toInt() else 0
    if (w > peakIn) peakIn = w; if (w < 0f && abs(w) > peakOut) peakOut = abs(w)
    val eta = if (abs(ma) >= 20) {
      val rem = if (ma > 0) CAP_MAH * ((100 - pct) / 100f) else CAP_MAH * (pct / 100f)
      val h = rem / abs(ma); if (ma > 0) "Carga en ${h.toInt()}h ${((h - h.toInt()) * 60).toInt()}m" else "Duración ~${h.toInt()}h ${((h - h.toInt()) * 60).toInt()}m"
    } else if (pl != 0) "Enchufado · flujo neto bajo" else "En reposo"
    if (samples.size >= 60) samples.removeFirst(); samples.addLast(w)
    _state.value = BatteryTelemetry(pct, ma, maxOf(0, ma), if (ma < 0) abs(ma) else if (pl != 0) base else 0, base, v, w, peakIn, peakOut, temp, plLbl, eta, src, samples.toList(), topApps(c), hasUsagePermission(c))
  }
  fun resetPeak() { peakIn = 0f; peakOut = 0f; _state.value = _state.value.copy(peakChargeWatts = 0f, peakDischargeWatts = 0f) }
}
class BatteryMonitorService : Service() {
  private val h = Handler(Looper.getMainLooper())
  private val r = object : Runnable { override fun run() { BatteryStore.update(this@BatteryMonitorService); h.postDelayed(this, 1500) } }
  override fun onCreate() {
    super.onCreate(); val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    nm.createNotificationChannel(NotificationChannel("bat", "Monitor", NotificationManager.IMPORTANCE_LOW))
    startForeground(1, Notification.Builder(this, "bat").setContentTitle("Batería Libre").setContentText("Midiendo flujo").setSmallIcon(android.R.drawable.ic_lock_idle_charging).build())
    h.post(r)
  }
  override fun onDestroy() { h.removeCallbacks(r); super.onDestroy() }
  override fun onBind(i: Intent?): IBinder? = null
}
