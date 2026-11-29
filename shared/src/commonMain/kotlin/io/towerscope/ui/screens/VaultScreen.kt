package io.towerscope.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.towerscope.VaultState
import io.towerscope.WirelessController
import io.towerscope.data.VaultEntry
import io.towerscope.ui.ScreenColumn
import io.towerscope.ui.components.GlassCard
import io.towerscope.ui.components.InfoNote
import io.towerscope.ui.components.SectionHeader
import io.towerscope.ui.theme.Mono
import io.towerscope.ui.theme.Palette
import kotlinx.coroutines.delay

// Nothing here uses rememberSaveable: that would write passwords into Android's saved state.

@Composable
fun VaultScreen(w: WirelessController) {
    val state by w.vault.collectAsState()
    val note by w.vaultNote.collectAsState()
    ScreenColumn {
        when (val s = state) {
            VaultState.Locked, VaultState.Unlocking -> LockedVault(w)
            VaultState.KeyLost -> LostVault(w)
            is VaultState.Unlocked -> OpenVault(w, s.entries)
        }
        note?.let { InfoNote(it, color = Palette.Amber, icon = Icons.Rounded.Warning) }
    }
}

@Composable
private fun LockedVault(w: WirelessController) {
    val pending by w.pendingQr.collectAsState()
    // It can be set or removed in Android's settings while this screen waits.
    var lockSet by remember { mutableStateOf(w.services.vault.screenLockSet()) }
    LaunchedEffect(Unit) {
        while (true) {
            lockSet = w.services.vault.screenLockSet()
            delay(1_000)
        }
    }
    GlassCard(Modifier.fillMaxWidth(), accent = Palette.Cyan) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(12.dp))
            Icon(Icons.Rounded.Lock, null, tint = Palette.Cyan, modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(12.dp))
            Text("Wi-Fi vault is locked", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
            Spacer(Modifier.height(6.dp))
            Text(
                if (pending != null) "Unlock to finish importing the Wi-Fi QR code." else "Keep Wi-Fi names and passwords you enter yourself, behind your fingerprint, face or screen lock.",
                fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            if (lockSet) PrimaryButton("Unlock", icon = Icons.Rounded.Lock) { w.unlockVault() }
            else Text("Set a screen lock (PIN, pattern, password or fingerprint) in Android settings to use the vault.", fontSize = 13.sp, color = Palette.Amber)
            if (pending != null) TextButton(onClick = { w.clearPendingQr() }) { Text("Cancel import") }
            Spacer(Modifier.height(8.dp))
        }
    }
    InfoNote(
        "Entries are encrypted and stay on this phone. They're never uploaded, synced, backed up or exported, so they can't be recovered if you " +
            "delete them, uninstall the app or remove your screen lock. TowerScope can't read the passwords Android has already saved.",
        icon = Icons.Rounded.Lock,
    )
}

@Composable
private fun LostVault(w: WirelessController) {
    GlassCard(Modifier.fillMaxWidth(), accent = Palette.Red) {
        Text("These entries can't be opened", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
        Spacer(Modifier.height(6.dp))
        Text("Android destroys the vault's key when the phone's screen lock is removed. The saved entries can't be recovered.", fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = { w.eraseVault() }) { Text("Erase and start a new vault", color = Palette.Red) }
    }
}

@Composable
private fun OpenVault(w: WirelessController, entries: List<VaultEntry>) {
    val pending by w.pendingQr.collectAsState()
    var editing by remember { mutableStateOf<VaultEntry?>(null) }
    var importing by remember { mutableStateOf(false) }
    var openId by remember { mutableStateOf<String?>(null) }

    val draft = pending?.let { remember(it) { w.fromQr(it) } } ?: editing
    if (draft != null) {
        EntryEditor(
            draft, isNew = entries.none { it.id == draft.id },
            onSave = { if (w.saveEntry(it)) { editing = null; w.clearPendingQr(); importing = false } },
            onCancel = { editing = null; w.clearPendingQr() },
        )
        return
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("${entries.size} saved", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
            Text("Locks when you leave, or after 4 minutes", fontSize = 12.sp, color = Palette.TextDim)
        }
        TextButton(onClick = { w.lockVault() }) { Text("Lock") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PrimaryButton("Add", icon = Icons.Rounded.Add) { editing = VaultEntry(w.newId(), "", "", "WPA", false) }
        OutlinedButton(onClick = { importing = !importing }) { Text("Import QR code") }
    }
    if (importing) ImportCard(w)
    if (entries.isEmpty()) InfoNote("Nothing saved yet. Add a network, or import one from a Wi-Fi QR code.", icon = Icons.Rounded.Lock)
    entries.forEach { e ->
        val open = openId == e.id
        GlassCard(Modifier.fillMaxWidth(), onClick = { openId = if (open) null else e.id }) {
            Text(e.ssid, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = Palette.Text)
            Text(typeLabel(e.type) + if (e.hidden) " · hidden network" else "", fontSize = 12.sp, color = Palette.TextDim)
            if (open) EntryDetail(w, e, onEdit = { editing = e }, onDelete = { w.deleteEntry(e.id) })
        }
    }
}

private val TYPES = listOf("WPA" to "WPA/WPA2", "SAE" to "WPA3", "WEP" to "WEP", "nopass" to "Open")
private fun typeLabel(t: String) = TYPES.firstOrNull { it.first == t }?.second ?: t

@Composable
private fun ImportCard(w: WirelessController) {
    var text by remember { mutableStateOf("") }
    GlassCard(Modifier.fillMaxWidth()) {
        SectionHeader("Import a Wi-Fi QR code", subtitle = "The vault locks while you're away; you'll unlock again to save")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { w.importQr(camera = true) }) { Text("Take photo") }
            OutlinedButton(onClick = { w.importQr(camera = false) }) { Text("Choose picture") }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            text, { text = it }, label = { Text("Or paste WIFI:… text") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        )
        TextButton(enabled = text.isNotBlank(), onClick = { w.importText(text) }) { Text("Read text") }
        Text("A photo goes straight to TowerScope and is deleted after reading. Your camera app may have its own settings about keeping copies.", fontSize = 11.sp, color = Palette.TextFaint)
    }
}

@Composable
private fun EntryDetail(w: WirelessController, e: VaultEntry, onEdit: () -> Unit, onDelete: () -> Unit) {
    var show by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Spacer(Modifier.height(10.dp))
    if (e.password.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (show) e.password else "••••••••", fontFamily = Mono, fontSize = 15.sp, color = Palette.Text, modifier = Modifier.weight(1f))
        IconButton(onClick = { show = !show }) {
            Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide password" else "Show password", tint = Palette.TextDim)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { qr = !qr }) { Text(if (qr) "Hide QR" else "Share as QR") }
        TextButton(onClick = onEdit) { Text("Edit") }
        TextButton(onClick = { if (confirm) onDelete() else confirm = true }) { Text(if (confirm) "Delete for good?" else "Delete", color = Palette.Red) }
    }
    if (qr) {
        val code = remember(e) { w.services.vault.qrCode(e.toQr().encode()) }
        if (code == null) Text("Couldn't make a QR code for this entry.", fontSize = 12.sp, color = Palette.Amber)
        else {
            Text("Anyone who scans this gets the password. It's only on your screen; nothing is sent.", fontSize = 12.sp, color = Palette.TextDim)
            Spacer(Modifier.height(8.dp))
            Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                drawRect(Color.White)
                val c = size.width / code.size
                code.forEachIndexed { y, row -> row.forEachIndexed { x, dark -> if (dark) drawRect(Color.Black, Offset(x * c, y * c), Size(c + 0.5f, c + 0.5f)) } }
            }
        }
    }
}

@Composable
private fun EntryEditor(e: VaultEntry, isNew: Boolean, onSave: (VaultEntry) -> Unit, onCancel: () -> Unit) {
    var ssid by remember(e) { mutableStateOf(e.ssid) }
    var pass by remember(e) { mutableStateOf(e.password) }
    var type by remember(e) { mutableStateOf(e.type) }
    var hidden by remember(e) { mutableStateOf(e.hidden) }
    var show by remember(e) { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth(), accent = Palette.Cyan) {
        SectionHeader(if (isNew) "New network" else "Edit network")
        OutlinedTextField(
            ssid, { ssid = it }, label = { Text("Network name (SSID)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        )
        Spacer(Modifier.height(8.dp))
        if (type != "nopass") OutlinedTextField(
            pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { show = !show }) {
                    Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide password" else "Show password")
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { TYPES.forEach { (k, label) -> Chip(label, type == k) { type = k } } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hidden network", fontSize = 14.sp, color = Palette.TextDim, modifier = Modifier.weight(1f))
            Switch(hidden, { hidden = it }, colors = SwitchDefaults.colors(checkedThumbColor = Palette.Cyan, checkedTrackColor = Palette.Cyan.copy(alpha = 0.3f)))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Save", enabled = ssid.isNotBlank() && (type == "nopass" || pass.isNotEmpty())) {
                onSave(VaultEntry(e.id, ssid, if (type == "nopass") "" else pass, type, hidden))
            }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}
