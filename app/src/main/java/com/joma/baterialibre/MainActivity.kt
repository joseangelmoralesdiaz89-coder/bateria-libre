package com.joma.baterialibre
import android.content.Intent; import android.os.Bundle; import android.provider.Settings
import androidx.activity.ComponentActivity; import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas; import androidx.compose.foundation.background; import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*; import androidx.compose.foundation.shape.RoundedCornerShape; import androidx.compose.material3.*
import androidx.compose.runtime.*; import androidx.compose.ui.Alignment; import androidx.compose.ui.Modifier; import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*; import androidx.compose.ui.graphics.drawscope.Stroke; import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow; import androidx.compose.ui.unit.dp
class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState); startForegroundService(Intent(this, BatteryMonitorService::class.java))
    setContent {
      val st by BatteryStore.state.collectAsState(); var tab by remember { mutableIntStateOf(0) }; var modes by remember { mutableStateOf(false) }
      val bg = Color(0xFF0E141B); val card = Color(0xFF17212C); val ok = Color(0xFF22C55E); val warn = Color(0xFFF59E0B)
      MaterialTheme(colorScheme = darkColorScheme(background = bg, surface = card, primary = ok)) {
        Scaffold(containerColor = bg, bottomBar = {
          NavigationBar(containerColor = card) {
            NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Monitor") }, icon = {})
            NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Apps") }, icon = {})
          }
        }) { pad ->
          if (tab == 0) {
            Column(Modifier.fillMaxSize().padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
              Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                  val s = if (st.netWatts >= 0f) "+" else ""
                  Text("$s${"%.2f".format(st.netWatts)} W", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = if (st.netWatts >= 0f) ok else warn)
                  Text("${if (st.pluggedLabel != "Sin cable") "Cargando neto" else "Descargando"} · ${st.pluggedLabel}", color = Color(0xFFCBD5E1))
                  Text("${st.percentage}% · ${st.counterMah} mAh · Ciclos ${st.cycles} · ${st.etaText}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                }
              }
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowBox("Entra", "+${st.chargeInMa} mA", ok, Modifier.weight(1f))
                FlowBox("Sale", "-${st.dischargeOutMa} mA", warn, Modifier.weight(1f))
              }
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Mini("Neto", "${st.netCurrentMa} mA", Modifier.weight(1f)); Mini("Voltaje", "${"%.2f".format(st.voltageV)} V", Modifier.weight(1f)); Mini("Temp", "${"%.1f".format(st.tempC)} °C", Modifier.weight(1f))
              }
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Mini("Pico carga", "+${"%.2f".format(st.peakChargeWatts)} W", Modifier.weight(1f)); Mini("Pico descarga", "-${"%.2f".format(st.peakDischargeWatts)} W", Modifier.weight(1f))
              }
              Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().height(150.dp)) {
                Canvas(Modifier.fillMaxSize().padding(12.dp)) {
                  val pts = if (st.historyWatts.size >= 2) st.historyWatts else listOf(0f, st.netWatts)
                  val maxA = maxOf(2.5f, pts.maxOf { kotlin.math.abs(it) }); val z = size.height / 2f
                  drawLine(Color(0xFF334155), Offset(0f, z), Offset(size.width, z), 2f)
                  val p = Path(); pts.forEachIndexed { i, v -> val x = (i.toFloat() / (pts.size - 1)) * size.width; val y = z - (v / maxA) * (size.height * 0.45f); if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
                  drawPath(p, color = if (st.netWatts >= 0f) ok else warn, style = Stroke(6f))
                }
              }
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { modes = true }, Modifier.weight(1f)) { Text("Modos de ahorro") }
                OutlinedButton(onClick = { BatteryStore.resetPeak() }) { Text("Reset picos") }
              }
            }
          } else {
            Column(Modifier.fillMaxSize().padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              if (!st.hasUsagePermission) Button(onClick = { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) { Text("Activar acceso de uso") }
              LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(st.topApps) { a ->
                  Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                      Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(a.appName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(a.packageName, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8), maxLines = 1, overflow = TextOverflow.Ellipsis)
                      }
                      Column(horizontalAlignment = Alignment.End) { Text("${a.minutes} min", fontWeight = FontWeight.Bold); Text("~${a.estMah} mAh", style = MaterialTheme.typography.bodySmall, color = warn) }
                    }
                  }
                }
              }
            }
          }
          if (modes) AlertDialog(onDismissRequest = { modes = false }, title = { Text("Modos y ahorro") },
            text = { Text("Base descarga: ${st.baselineDischargeMa} mA. Pico +${"%.2f".format(st.peakChargeWatts)}W / -${"%.2f".format(st.peakDischargeWatts)}W.") },
            confirmButton = { Button(onClick = { modes = false; startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }) { Text("Abrir batería") } })
        }
      }
    }
  }
}
@Composable private fun FlowBox(t: String, v: String, c: Color, m: Modifier) = Card(shape = RoundedCornerShape(16.dp), modifier = m) {
  Column(Modifier.padding(12.dp)) { Box(Modifier.fillMaxWidth().height(4.dp).background(c)); Spacer(Modifier.height(6.dp)); Text(t, style = MaterialTheme.typography.labelMedium, color = Color(0xFF94A3B8)); Text(v, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = c) }
}
@Composable private fun Mini(l: String, v: String, m: Modifier) = Card(shape = RoundedCornerShape(14.dp), modifier = m) {
  Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) { Text(l, style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8)); Text(v, style = MaterialTheme.typography.titleMedium) }
}
