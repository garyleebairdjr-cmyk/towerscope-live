package io.towerscope.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.towerscope.AppController
import io.towerscope.calc.CellAnalysis
import io.towerscope.model.CellObservation
import io.towerscope.model.ConnectionRole
import io.towerscope.model.RadioType
import io.towerscope.ui.components.GlassCard
import io.towerscope.ui.theme.Palette

/** Live analysis of every cell in the current snapshot, recomputed when any input changes. */
data class LiveAnalysis(
    val serving: CellAnalysis?,
    /** 5G NSA leg or other secondary serving cells. */
    val secondary: List<CellAnalysis>,
    val neighbors: List<CellAnalysis>,
) {
    val all: List<CellAnalysis> get() = listOfNotNull(serving) + secondary + neighbors
    fun byKey(key: String) = all.firstOrNull { it.obs.key == key }
}

@Composable
fun rememberLiveAnalysis(controller: AppController): LiveAnalysis {
    val snapshot by controller.snapshot.collectAsState()
    val lookups by controller.lookups.collectAsState()
    val fix by controller.fix.collectAsState()
    val settings by controller.settings.collectAsState()
    val nearby by controller.nearby.collectAsState()
    return remember(snapshot, lookups, fix, settings, nearby) {
        val s = snapshot ?: return@remember LiveAnalysis(null, emptyList(), emptyList())
        val serving = s.serving
        LiveAnalysis(
            serving = serving?.let { controller.analyze(it) },
            secondary = s.cells.filter { it.isServing && it !== serving }.map { controller.analyze(it) },
            neighbors = s.neighbors.map { controller.analyze(it) }.sortedByDescending { it.obs.signal.rsrp ?: it.obs.signal.dbm ?: -200 },
        )
    }
}

fun cellTitle(o: CellObservation): String {
    val id = o.identity
    return when {
        o.synthetic -> "5G NR (NSA leg)"
        id.radio == RadioType.LTE && id.cellId != null -> "eNB ${id.cellId shr 8} · sector ${id.cellId and 0xFF}"
        id.radio == RadioType.NR && id.cellId != null -> "gNB ${id.cellId shr 12} · cell ${id.cellId and 0xFFF}"
        id.cellId != null -> "Cell ${id.cellId}"
        id.pci != null -> "PCI ${id.pci}"
        else -> "${id.radio.label} cell"
    }
}

fun cellSubtitle(a: CellAnalysis): String = listOfNotNull(
    a.obs.identity.operatorName?.takeIf { it.isNotBlank() },
    a.band?.let { b -> b.name + (b.commonName?.let { " ($it)" } ?: "") },
    a.obs.identity.pci?.takeIf { !a.obs.synthetic }?.let { "PCI $it" },
    if (a.obs.role == ConnectionRole.SECONDARY) "secondary" else null,
).joinToString(" · ").ifEmpty { a.obs.identity.radio.label }

fun radioLabel(o: CellObservation): String = when (o.identity.radio) {
    RadioType.NR -> "5G"
    RadioType.LTE -> "4G LTE"
    RadioType.WCDMA, RadioType.TDSCDMA -> "3G"
    RadioType.GSM -> "2G"
    RadioType.CDMA -> "CDMA"
    RadioType.UNKNOWN -> "?"
}

@Composable
fun PermissionCard(controller: AppController) {
    val perms by controller.permissions.collectAsState()
    val deferred by controller.permissionsDeferred.collectAsState()
    val iPhone = controller.platform.device.platform == io.towerscope.model.PlatformKind.IOS
    val system = if (iPhone) "iOS" else "Android"

    if (deferred) {
        // "Not now": a smaller reminder, and the parts that work without location stay usable.
        GlassCard(accent = Palette.Cyan) {
            Text("Location is off", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
            Spacer(Modifier.height(6.dp))
            Text(
                "You can still run a speed test on the Speed tab. Turn location on to find nearby towers and see their " +
                    "distance and direction.",
                fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { controller.deferPermissions(false) },
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Cyan, contentColor = Palette.Bg),
            ) { Text("Turn on location", fontWeight = FontWeight.SemiBold) }
        }
        return
    }

    GlassCard(accent = Palette.Cyan) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Lock, null, tint = Palette.Cyan, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("Before we start", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
        }
        Spacer(Modifier.height(10.dp))
        val flags = io.towerscope.platform.FeatureFlags.current
        Text(
            (if (iPhone) "TowerScope Live uses your location to find the cell towers recorded near you and show how far away " +
                "they are and which way to face. iPhones don't let apps see which tower you're connected to, so these are " +
                "the nearest known towers. "
            else "TowerScope Live reads the cell towers your phone can hear and pairs them with your location to show how far " +
                "away they are and which way to face. ") +
                "It only uses your location while the app is open. " +
                (if (flags.allowHistoryLogging) "Nothing is kept after you close it unless you turn on History & patterns. "
                else "It doesn't keep a record of where you've been. ") +
                "The only things sent anywhere are tower lookups to OpenCelliD (only if you add a key) and speed tests you start. " +
                "$system will ask next; nothing is requested until you tap Continue.",
            fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp,
        )
        Spacer(Modifier.height(14.dp))
        PermissionLine(
            Icons.Rounded.LocationOn, "Precise location",
            if (iPhone) "For nearby towers, distance and direction, only while the app is open"
            else "Android requires it to read tower IDs; also used for distance and direction, only while the app is open",
            perms.location,
        )
        if (perms.phoneStateApplicable) {
            Spacer(Modifier.height(8.dp))
            PermissionLine(Icons.Rounded.PhoneAndroid, "Phone state", "Optional. Network type, 5G status and carrier aggregation. Android calls this \"make and manage phone calls\", but the app never reads your number, calls or contacts", perms.phoneState, optional = true)
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { controller.platform.permissions.request() },
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Cyan, contentColor = Palette.Bg),
            ) { Text("Continue", fontWeight = FontWeight.SemiBold) }
            if (perms.requestedOnce) {
                OutlinedButton(onClick = { controller.platform.permissions.openSettings() }) { Text("Open settings") }
            } else {
                androidx.compose.material3.TextButton(onClick = { controller.deferPermissions() }) { Text("Not now", color = Palette.TextDim) }
            }
        }
    }
}

@Composable
private fun PermissionLine(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, granted: Boolean, optional: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (granted) Palette.Green else Palette.TextDim, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = Palette.Text, fontWeight = FontWeight.Medium)
            Text(body, fontSize = 12.sp, color = Palette.TextFaint)
        }
        Text(
            when { granted -> "Granted"; optional -> "Optional"; else -> "Needed" }, fontSize = 12.sp,
            color = when { granted -> Palette.Green; optional -> Palette.TextDim; else -> Palette.Amber },
        )
    }
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, subtitle: String? = null, content: @Composable () -> Unit) {
    GlassCard(modifier.fillMaxWidth()) {
        io.towerscope.ui.components.SectionHeader(title, subtitle = subtitle, modifier = Modifier)
        content()
    }
}

/** The credit CC BY-SA 4.0 asks for, on every screen that shows tower positions. */
@Composable
fun TowerDataCredit(controller: AppController) {
    androidx.compose.foundation.layout.FlowRow {
        Text("Cell tower data from ", fontSize = 11.sp, color = Palette.TextFaint)
        CreditLink("OpenCelliD") { controller.openUrl("https://opencellid.org") }
        Text(", licensed under ", fontSize = 11.sp, color = Palette.TextFaint)
        CreditLink("CC BY-SA 4.0") { controller.openUrl("https://creativecommons.org/licenses/by-sa/4.0/") }
    }
}

@Composable
private fun CreditLink(text: String, onClick: () -> Unit) {
    Text(
        text, fontSize = 11.sp, color = Palette.Cyan,
        modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
    )
}
