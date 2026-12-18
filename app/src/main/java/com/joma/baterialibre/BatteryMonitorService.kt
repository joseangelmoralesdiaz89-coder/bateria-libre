package com.joma.baterialibre
import android.app.*; import android.app.usage.UsageStatsManager; import android.content.*; import android.content.pm.PackageManager
import android.os.*; import kotlinx.coroutines.flow.*; import java.io.File; import kotlin.math.abs
data class AppUsageItem(val appName: String, val packageName: String, val minutes: Long, val estMah: Int)
data class BatteryTelemetry(
  val percentage: Int = 0, val netCurrentMa: Int = 0, val chargeInMa: Int = 0, val dischargeOutMa: Int = 0,
  val baselineDischargeMa: Int = 0, val voltageV: Float = 0f, val netWatts: Float = 0f, val peakChargeWatts: Float = 0f,
  val peakDischargeWatts: Float = 0f, val tempC: Float = 0f, val cycles: Int = 0, val counterMah: Int = 0,
  val pluggedLabel: String = "Sin cable", val statusLabel: String = "DESCONOCIDO", val etaText: String = "Calculando...",
  val sourceLabel: String = "API", val historyWatts: List<Float> = emptyList(), val topApps: List<AppUsageItem> = emptyList(),
  val hasUsagePermission: Boolean = false
)
object BatteryStore {
  private val _state = MutableStateFlow(BatteryTelemetry()); val state = _state.asStateFlow()
  private val samples = ArrayDeque<Float>(); private val drainSamples = ArrayDeque<Int>()
  private val counterWindow = ArrayDeque<Pair<Long, Int>>()
  private var cachedApps: List<AppUsageItem> = emptyList(); private var lastAppsMs = 0L
  private var peakIn = 0f; private var peakOut = 0f
  private fun readSysfsMa(name: String): Int? {
    val dirs = File("/sys/class/power_supply").listFiles() ?: return null
    for (d in dirs) {
      val f = File(d, name)
      if (f.exists() && f.canRead()) {
        val raw = runCatching { f.readText().trim().toLong() }.getOrNull() ?: continue
        if (raw != 0L) {
          val ma = if (abs(raw) >= 5_000_000L) (raw / 1_000_000L).toInt() else if (abs(raw) >= 20_000L) (raw / 1_000L).toInt() else raw.toInt()
          if (abs(ma) in 1..25000) return ma
        }
      }
    }
    return null
  }
  private fun normProp(bm: BatteryManager, prop: Int): Int? {
    val raw = runCatching { bm.getIntProperty(prop) }.getOrNull() ?: return null
    if (raw == Int.MIN_VALUE || raw == 0) return null
    val x = raw / 1000
    val ma = if (abs(x) > 25000) raw / 1_000_000 else x
    return if (abs(ma) in 1..25000) ma else null
  }
  fun hasUsagePermission(c: Context): Boolean {
    val u = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager; val e = System.currentTimeMillis()
    return !u.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, e - 86_400_000, e).isNullOrEmpty()
  }
  private fun topAppsCached(c: Context): List<AppUsageItem> {
    val now = SystemClock.elapsedRealtime()
    if (now - lastAppsMs < 60_000L && cachedApps.isNotEmpty()) return cachedApps
    lastAppsMs = now
    if (!hasUsagePermission(c)) return emptyList()
    val u = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager; val e = System.currentTimeMillis()
    val s = u.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, e - 86_400_000, e) ?: return cachedApps
    val pm = c.packageManager
    cachedApps = s.filter { it.totalTimeInForeground > 60_000 }.groupBy { it.packageName }.map { (pkg, list) ->
      val m = list.sumOf { it.totalTimeInForeground } / 60_000
      val lbl = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: PackageManager.NameNotFoundException) { pkg }
      AppUsageItem(lbl, pkg, m, (m * 4.5f).toInt())
    }.sortedByDescending { it.minutes }.take(10)
    return cachedApps
  }
  fun update(c: Context) {
    val it = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
    val bm = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val pct = it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
    val st = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val pl = it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
    val plLbl = when (pl) { BatteryManager.BATTERY_PLUGGED_AC -> "AC"; BatteryManager.BATTERY_PLUGGED_USB -> "USB"; BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Inalámbrica"; else -> "Sin cable" }
    val stLbl = when (st) { BatteryManager.BATTERY_STATUS_CHARGING -> "CARGANDO"; BatteryManager.BATTERY_STATUS_FULL -> "COMPLETA"; BatteryManager.BATTERY_STATUS_DISCHARGING -> "DESCARGANDO"; else -> "REPOSO" }
    val temp = it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
    val mv = it.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0); val v = if (mv > 0) mv / 1000f else 3.85f
    val cycles = runCatching { it.getIntExtra("cycle_count", 0) }.getOrDefault(0)
    val rawCounter = runCatching { bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) }.getOrDefault(Long.MIN_VALUE)
    val counterMah = if (rawCounter != Long.MIN_VALUE && rawCounter > 0L) (rawCounter / 1000L).toInt() else 0
    val nowMs = SystemClock.elapsedRealtime()
    if (counterMah > 0) {
      counterWindow.addLast(nowMs to counterMah)
      while (counterWindow.size > 2 && nowMs - counterWindow.first().first > 120_000L) counterWindow.removeFirst()
    }
    var src = "CURRENT_NOW"
    var ma = normProp(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: run {
      src = "CURRENT_AVG"; normProp(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
    } ?: run {
      src = "sysfs"; readSysfsMa("current_now")
    } ?: run {
      src = "delta_mah"
      if (counterWindow.size >= 2) {
        val (t0, c0) = counterWindow.first(); val (t1, c1) = counterWindow.last()
        val dtH = (t1 - t0) / 3_600_000.0
        if (dtH > 0.002 && c1 != c0) ((c1 - c0) / dtH).toInt() else null
      } else null
    } ?: run { src = "bloqueado"; 0 }
    if (pl == 0 && st == BatteryManager.BATTERY_STATUS_DISCHARGING && ma > 0) ma = -ma
    if (st == BatteryManager.BATTERY_STATUS_CHARGING && ma < 0) ma = abs(ma)
    val w = (ma / 1000f) * v
    if (pl == 0 && ma < 0) { if (drainSamples.size >= 30) drainSamples.removeFirst(); drainSamples.addLast(abs(ma)) }
    val base = if (drainSamples.isNotEmpty()) drainSamples.average().toInt() else 0
    if (w > peakIn) peakIn = w; if (w < 0f && abs(w) > peakOut) peakOut = abs(w)
    val capEst = if (counterMah > 0 && pct > 0) (counterMah * 100 / pct).coerceAtLeast(counterMah) else 4800
    val eta = when {
      st == BatteryManager.BATTERY_STATUS_FULL && ma >= 0 -> "Completa (100%)"
      abs(ma) >= 20 && ma > 0 -> { val min = (((capEst * ((100 - pct) / 100f)) / ma) * 60f).toInt(); "Carga en ${min / 60}h ${min % 60}m" }
      abs(ma) >= 20 && ma < 0 -> { val min = (((capEst * (pct / 100f)) / abs(ma)) * 60f).toInt(); "Quedan ${min / 60}h ${min % 60}m" }
      src == "bloqueado" -> "ROM bloquea mA (usa delta)"
      pl != 0 -> "Enchufado · flujo bajo"
      else -> "En reposo"
    }
    if (samples.size >= 60) samples.removeFirst(); samples.addLast(w)
    _state.value = BatteryTelemetry(
      pct, ma, maxOf(0, ma), if (ma < 0) abs(ma) else 0, base, v, w, peakIn, peakOut, temp, cycles, counterMah,
      plLbl, stLbl, eta, src, samples.toList(), topAppsCached(c), hasUsagePermission(c)
    )
  }
  fun resetPeak() { peakIn = 0f; peakOut = 0f; _state.value = _state.value.copy(peakChargeWatts = 0f, peakDischargeWatts = 0f) }
}
class BatteryMonitorService : Service() {
  private val h = Handler(Looper.getMainLooper())
  private val r = object : Runnable { override fun run() { BatteryStore.update(this@BatteryMonitorService); h.postDelayed(this, 2000) } }
  override fun onCreate() {
    super.onCreate(); val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    nm.createNotificationChannel(NotificationChannel("bat", "Monitor", NotificationManager.IMPORTANCE_LOW))
    startForeground(1, Notification.Builder(this, "bat").setContentTitle("Batería Libre").setContentText("Midiendo flujo").setSmallIcon(android.R.drawable.ic_lock_idle_charging).build())
    h.post(r)
  }
  override fun onDestroy() { h.removeCallbacks(r); super.onDestroy() }
  override fun onBind(i: Intent?): IBinder? = null
}
