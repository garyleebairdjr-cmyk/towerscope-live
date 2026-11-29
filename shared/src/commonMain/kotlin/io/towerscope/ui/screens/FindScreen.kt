package io.towerscope.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.towerscope.AppController
import io.towerscope.FindState
import io.towerscope.WirelessController
import io.towerscope.calc.Confidence
import io.towerscope.calc.Fmt
import io.towerscope.calc.Geo
import io.towerscope.calc.PathLoss
import io.towerscope.calc.ShortRange
import io.towerscope.calc.SweepAnalyzer
import io.towerscope.calc.Trend
import io.towerscope.calc.WirelessSignal
import io.towerscope.calc.fmt
import io.towerscope.model.FindTarget
import io.towerscope.ui.Navigator
import io.towerscope.ui.ScreenColumn
import io.towerscope.ui.Tab
import io.towerscope.ui.components.CompassArrow
import io.towerscope.ui.components.DrillRow
import io.towerscope.ui.components.GlassCard
import io.towerscope.ui.components.InfoNote
import io.towerscope.ui.components.Pill
import io.towerscope.ui.components.ScanningLabel
import io.towerscope.ui.components.SectionHeader
import io.towerscope.ui.components.SignalBars
import io.towerscope.ui.theme.Palette
import io.towerscope.ui.theme.TextStyles

@Composable
fun FindScreen(controller: AppController, w: WirelessController, nav: Navigator) {
    val f by w.find.collectAsState()
    val state = f
    WatchAccess(w)
    ScreenColumn {
        if (state == null) {
            PickTarget(w, nav)
            return@ScreenColumn
        }
        val ready = if (state.target.isWifi) wifiReady(w) else bluetoothReady(w)
        if (!ready) return@ScreenColumn
        val heading by controller.heading.collectAsState()
        val settings by controller.settings.collectAsState()
        val now = rememberTick(w)

        GlassCard(Modifier.fillMaxWidth(), accent = Palette.Cyan) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(state.target.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
                    Text(
                        (if (state.target.isWifi) "Wi-Fi" else "Bluetooth") + " · " +
                            (state.lastHeardMs?.let { "heard " + Fmt.ago((now - it).coerceAtLeast(0)) } ?: "listening…"),
                        fontSize = 12.sp, color = Palette.TextDim,
                    )
                }
                TextButton(onClick = { w.clearTarget() }) { Text("Change") }
            }
        }

        DirectionCard(w, state, heading, now)
        MeterCard(state, controller, now)
        InfoNote(
            "Direction is approximate. It comes from your body shading the phone as you turn, and indoors the strongest signal can be a " +
                "reflection off a wall. Sweep again after walking a few steps, and trust hotter or colder over the arrow when they disagree.",
            icon = Icons.Rounded.Info,
        )
    }
}

@Composable
private fun PickTarget(w: WirelessController, nav: Navigator) {
    val wifi by w.wifi.collectAsState()
    val bt by w.bluetooth.collectAsState()
    GlassCard(Modifier.fillMaxWidth(), accent = Palette.Cyan) {
        Text("Find a network or device", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
        Spacer(Modifier.height(6.dp))
        Text(
            "Pick something to look for. You'll turn slowly in a circle, and an arrow will point toward the strongest signal.",
            fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Wi-Fi list") { nav.select(Tab.WIFI) }
            OutlinedButton(onClick = { nav.select(Tab.BLUETOOTH) }) { Text("Bluetooth list") }
        }
    }
    val nearWifi = wifi.networks.take(5)
    if (nearWifi.isNotEmpty()) GlassCard(Modifier.fillMaxWidth()) {
        SectionHeader("Strongest Wi-Fi")
        nearWifi.forEach { n ->
            DrillRow(n.title, "${n.rssi} dBm · ${n.bssid}", leading = { SignalBars(WirelessSignal.bars(n.rssi.toDouble()), Palette.grade(WirelessSignal.grade(n.rssi.toDouble()))) }) {
                w.selectTarget(FindTarget(true, n.bssid, n.title))
            }
        }
    }
    val nearBt = bt.values.sortedByDescending { it.rssi }.take(5)
    if (nearBt.isNotEmpty()) GlassCard(Modifier.fillMaxWidth()) {
        SectionHeader("Strongest Bluetooth")
        nearBt.forEach { d ->
            DrillRow(d.title, "${d.rssi.fmt(0)} dBm · ${d.address}", leading = { SignalBars(WirelessSignal.bars(d.rssi), Palette.grade(WirelessSignal.grade(d.rssi))) }) {
                w.selectTarget(FindTarget(false, d.address, d.title))
            }
        }
    }
}

@Composable
private fun DirectionCard(w: WirelessController, s: FindState, heading: Float?, now: Long) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("Direction", Modifier.weight(1f))
            Pill("APPROXIMATE", Palette.Amber)
        }
        if (heading == null) {
            InfoNote("This phone's compass isn't reporting, so there's no arrow. The hotter/colder meter still works.", icon = Icons.Rounded.Info)
            return@GlassCard
        }
        val r = s.result
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (r != null && !s.sweeping) {
                val color = when (r.confidence) { Confidence.HIGH -> Palette.Green; Confidence.MEDIUM -> Palette.Cyan; Confidence.LOW -> Palette.Amber }
                CompassArrow(r.headingDeg, heading, Modifier.size(200.dp), color)
                val rel = Geo.angleDelta(heading.toDouble(), r.headingDeg)
                Text(
                    if (kotlin.math.abs(rel) < 15) "You're facing the strongest signal" else "Turn ${kotlin.math.abs(rel).fmt(0)}° ${if (rel > 0) "right" else "left"}",
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text,
                )
                Text(
                    "About ${Geo.cardinal(r.headingDeg)} (${r.headingDeg.fmt(0)}°) · ${r.confidence.label.lowercase()} confidence · ${r.spreadDb.fmt(0)} dB difference",
                    fontSize = 12.sp, color = Palette.TextDim,
                )
                if (r.confidence == Confidence.LOW) {
                    Spacer(Modifier.height(6.dp))
                    Text("The signal was much the same all the way round, so this is little better than a guess.", fontSize = 12.sp, color = Palette.Amber)
                }
                Spacer(Modifier.height(10.dp))
                PrimaryButton("Sweep again", icon = Icons.Rounded.Refresh) { w.startSweep() }
            } else if (s.sweeping) {
                SweepRing(s, heading, Modifier.size(200.dp))
                Spacer(Modifier.height(8.dp))
                if (s.live) LiveSweep(w, s) else SteppedSweep(w, s, now)
            } else {
                CompassArrow(null, heading, Modifier.size(160.dp))
                Spacer(Modifier.height(8.dp))
                if (s.inconclusive) Text("Not enough readings to point a direction. Try again, turning through a full circle.", fontSize = 12.sp, color = Palette.Amber)
                Text(
                    if (s.live) "Hold the phone flat against your chest and turn slowly in a full circle, taking about 45 seconds."
                    else "This one only reports every so often, so you'll face four ways in turn and measure each.",
                    fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp,
                )
                Spacer(Modifier.height(10.dp))
                PrimaryButton("Start sweep", icon = Icons.Rounded.Explore) { w.startSweep() }
            }
        }
    }
}

@Composable
private fun LiveSweep(w: WirelessController, s: FindState) {
    val cov = SweepAnalyzer.coverage(s.samples)
    Text("Turn slowly in a full circle", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
    Text("${(cov * 100).fmt(0)}% covered · ${s.samples.size} readings", fontSize = 12.sp, color = Palette.TextDim)
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PrimaryButton("Finish", enabled = cov >= 0.5) { w.finishSweep() }
        OutlinedButton(onClick = { w.startSweep() }) { Text("Start over") }
    }
}

@Composable
private fun SteppedSweep(w: WirelessController, s: FindState, now: Long) {
    val wifi by w.wifi.collectAsState()
    val wait = if (s.target.isWifi) ((wifi.nextScanMs - now + 999) / 1000).coerceAtLeast(0) else 0L
    val n = s.samples.size
    when {
        s.measuring -> ScanningLabel("Hold still, measuring…")
        else -> Text(
            if (n == 0) "Face any direction and measure" else "Turn a quarter circle and measure again",
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text,
        )
    }
    Text(
        "$n of 4 directions" + if (s.target.isWifi && wifi.throttled) " · ${wifi.scansLeft} scans left" else if (!s.target.isWifi) " · each takes up to 25 seconds" else "",
        fontSize = 12.sp, color = Palette.TextDim,
    )
    s.measureNote?.let { Text(it, fontSize = 12.sp, color = Palette.Amber) }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (n < 4) PrimaryButton(if (wait > 0) "Wait ${wait}s" else "Measure here", enabled = !s.measuring && wait == 0L) { w.measureHere() }
        if (n >= 3) (if (n >= 4) PrimaryButton("Show direction") { w.finishSweep() } else OutlinedButton(onClick = { w.finishSweep() }, enabled = !s.measuring) { Text("Show direction") })
        TextButton(onClick = { w.startSweep() }) { Text("Start over") }
    }
}

/** Coloured slices for the headings measured so far; the top of the ring is where the phone points. */
@Composable
private fun SweepRing(s: FindState, heading: Float, modifier: Modifier) {
    val bins = SweepAnalyzer.bins(s.samples)
    Canvas(modifier.aspectRatio(1f)) {
        val stroke = 18.dp.toPx()
        val inset = stroke / 2 + 4
        val arc = Size(size.width - inset * 2, size.height - inset * 2)
        drawCircle(Palette.Stroke, radius = arc.width / 2, style = Stroke(stroke))
        val step = 360f / SweepAnalyzer.BINS
        bins.forEachIndexed { i, v ->
            if (v != null) drawArc(
                Palette.grade(WirelessSignal.grade(v)), startAngle = i * step - heading - 90f + 1f, sweepAngle = step - 2f, useCenter = false,
                topLeft = Offset(inset, inset), size = arc, style = Stroke(stroke),
            )
        }
        drawLine(Palette.Text, Offset(center.x, inset + stroke), Offset(center.x, center.y), 4f, StrokeCap.Round)
    }
}

@Composable
private fun MeterCard(s: FindState, controller: AppController, now: Long) {
    val settings by controller.settings.collectAsState()
    GlassCard(Modifier.fillMaxWidth()) {
        SectionHeader("Hotter or colder")
        val rssi = s.rssi
        // Long silence means the number is no longer true.
        val stale = s.lastHeardMs != null && now - s.lastHeardMs > if (s.live) 10_000 else 60_000
        if (rssi == null) {
            ScanningLabel("Listening…")
            return@GlassCard
        }
        val color = if (stale) Palette.TextFaint else Palette.grade(WirelessSignal.grade(rssi))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(rssi.fmt(0), style = TextStyles.metricLarge)
            Text(" dBm", style = TextStyles.unit, modifier = Modifier.padding(bottom = 8.dp))
            Spacer(Modifier.weight(1f))
            val (label, tc) = when {
                stale -> "Lost signal" to Palette.TextFaint
                s.trend == Trend.HOTTER -> "Hotter" to Palette.Red
                s.trend == Trend.COLDER -> "Colder" to Palette.Blue
                else -> "Steady" to Palette.TextDim
            }
            Text(label, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = tc, modifier = Modifier.padding(bottom = 6.dp))
        }
        Spacer(Modifier.height(8.dp))
        val frac by animateFloatAsState(((rssi + 100) / 70).toFloat().coerceIn(0.02f, 1f))
        Canvas(Modifier.fillMaxWidth().height(16.dp)) {
            val cr = CornerRadius(size.height / 2)
            drawRoundRect(Palette.Stroke, size = size, cornerRadius = cr)
            drawRoundRect(Brush.horizontalGradient(listOf(Palette.Blue, color)), size = Size(size.width * frac, size.height), cornerRadius = cr)
        }
        Spacer(Modifier.height(6.dp))
        val d = if (s.target.isWifi) PathLoss.distanceM(rssi, PathLoss.wifiRef(settings.pathLoss, s.frequencyMhz ?: 2437), settings.pathLoss.exponent)
        else PathLoss.distanceM(rssi, PathLoss.btRef(settings.pathLoss, s.txPowerDbm), settings.pathLoss.exponent)
        Text("About ${ShortRange.format(d, settings.units)} away (estimate)", fontSize = 13.sp, color = Palette.TextDim)
    }
}
