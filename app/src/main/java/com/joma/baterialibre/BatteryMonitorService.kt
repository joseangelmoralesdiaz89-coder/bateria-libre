package com.joma.baterialibre
import android.app.*; import android.app.usage.UsageStatsManager; import android.content.*; import android.content.pm.PackageManager
import android.os.*; import kotlinx.coroutines.flow.*; import java.io.File; import kotlin.math.abs
data class AppUsageItem(val appName: String, val packageName: String, val minutes: Long, val estMah: Int)
data class BatteryTelemetry(
  val percentage: Int = 0, val netCurrentMa: Int = 0, val chargeInMa: Int = 0, val dischargeOutMa: Int = 0,
  val baselineDischargeMa: Int = 0, val voltageV: Float = 0f, val netWatts: Float = 0f, val peakChargeWatts: Float = 0f,
  val peakDischargeWatts: Float = 0f, val tempC: Float = 0f, val pluggedLabel: String = "Batería", val etaText: String = "Calculando...",
  val historyWatts: List<Float> = emptyList(), val topApps: List<AppUsageItem> = emptyList(), val hasUsagePermission: Boolean = false
)
object BatteryStore {
  private val _state = MutableStateFlow(BatteryTelemetry()); val state = _state.asStateFlow()
  private val samples = ArrayDeque<Float>(); private val drainSamples = ArrayDeque<Int>()
  private var peakIn = 0f; private var peakOut = 0f; private const val CAP_MAH = 4800f
  private fun readSysfsMa(p: String): Int? = try {
    val v = File(p).readText().trim().toLong(); val ma = if (abs(v) > 200_000) (v / 1000L).toInt() else v.toInt()
    if (abs(ma) in 1..25000) ma else null
  } catch (_: Exception) { null }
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
    val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    var ma = if (raw != Int.MIN_VALUE && raw != 0) { val x = raw / 1000; if (abs(x) > 15000) raw / 1_000_000 else x }
      else readSysfsMa("/sys/class/power_supply/battery/current_now") ?: readSysfsMa("/sys/class/power_supply/bms/current_now") ?: 0
    if (pl == 0 && st == BatteryManager.BATTERY_STATUS_DISCHARGING) ma = -abs(ma) else if (st == BatteryManager.BATTERY_STATUS_CHARGING && ma < 0) ma = abs(ma)
    if (pl == 0 && ma < 0) { if (drainSamples.size >= 30) drainSamples.removeFirst(); drainSamples.addLast(abs(ma)) }
    val base = if (drainSamples.isNotEmpty()) drainSamples.average().toInt() else 0
    val w = (ma / 1000f) * v
    if (w > peakIn) peakIn = w; if (w < 0f && abs(w) > peakOut) peakOut = abs(w)
    val eta = if (abs(ma) >= 20) {
      val rem = if (ma > 0) CAP_MAH * ((100 - pct) / 100f) else CAP_MAH * (pct / 100f)
      val h = rem / abs(ma); if (ma > 0) "Carga en ${h.toInt()}h ${((h - h.toInt()) * 60).toInt()}m" else "Duración ~${h.toInt()}h ${((h - h.toInt()) * 60).toInt()}m"
    } else if (pl != 0) "Enchufado · flujo neto bajo" else "En reposo"
    if (samples.size >= 60) samples.removeFirst(); samples.addLast(w)
    _state.value = BatteryTelemetry(pct, ma, maxOf(0, ma), if (ma < 0) abs(ma) else if (pl != 0) base else 0, base, v, w, peakIn, peakOut, temp, plLbl, eta, samples.toList(), topApps(c), hasUsagePermission(c))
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
