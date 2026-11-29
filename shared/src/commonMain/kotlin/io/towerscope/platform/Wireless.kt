package io.towerscope.platform

import io.towerscope.model.BtSighting
import io.towerscope.model.WifiConnection
import io.towerscope.model.WifiNetwork
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** What the host OS provides for Wireless mode. Everything here runs only while the app is on screen. */
interface WirelessServices {
    val access: StateFlow<WirelessAccess>
    val wifi: WifiScanner
    val bluetooth: BluetoothScanner
    val vault: VaultServices

    /** Re-reads permissions and radio switches. Cheap. */
    fun refreshAccess()
    fun requestWifi()
    fun requestBluetooth()
    fun openAppSettings()
    fun openWifiSettings()
    fun openBluetoothSettings()
    fun openLocationSettings()
}

data class WirelessAccess(
    val wifiGranted: Boolean = false,
    /** The dialog was shown before and the permission is still missing. */
    val wifiAsked: Boolean = false,
    val bluetoothGranted: Boolean = false,
    val bluetoothAsked: Boolean = false,
    val wifiOn: Boolean = true,
    val bluetoothOn: Boolean = true,
    val hasBluetooth: Boolean = true,
    /** Android returns no Wi-Fi results while the Location switch is off. */
    val locationOn: Boolean = true,
    /** Android 11 and older need precise location for Bluetooth scans too. */
    val bluetoothNeedsLocation: Boolean = false,
)

interface WifiScanner {
    /** The current list, then a new list after each completed scan. */
    fun results(): Flow<List<WifiNetwork>>

    /** False when Android refuses (throttled, or Wi-Fi is off). */
    fun startScan(): Boolean

    /** False only when the person turned throttling off in developer options. */
    fun throttleEnabled(): Boolean

    /** The joined network, polled about once a second; null while not joined. */
    fun connection(): Flow<WifiConnection?>
}

interface BluetoothScanner {
    /** Live sightings. Classic devices only answer an inquiry, which takes about 12 seconds. */
    fun sightings(includeClassic: Boolean, includeLe: Boolean): Flow<BtSighting>
}

enum class UnlockResult { UNLOCKED, CANCELLED, NO_SCREEN_LOCK, FAILED }

/** Encrypted storage for the Wi-Fi vault. Nothing here may be logged. */
interface VaultServices {
    /** True when the phone has a PIN, pattern, password or fingerprint to unlock with. */
    fun screenLockSet(): Boolean

    /** Shows the system biometric or device-unlock prompt. */
    fun unlock(onResult: (UnlockResult) -> Unit)

    /** Decrypts the vault; null when nothing is saved. Only works just after [unlock]. */
    @Throws(VaultException::class)
    fun read(): String?

    @Throws(VaultException::class)
    fun write(plain: String)

    /** Deletes the vault and its key for good. */
    fun erase()

    /** Blocks screenshots and the recent-apps preview while passwords may be on screen. */
    fun setSecureScreen(on: Boolean)

    /** Lets the person choose a picture, and returns the text of a QR code in it. */
    fun pickQrImage(onResult: (QrRead) -> Unit)

    /** Opens the camera app for one photo, reads the QR code, and deletes the photo. */
    fun photographQr(onResult: (QrRead) -> Unit)

    /** QR code modules, true where dark. */
    fun qrCode(text: String): List<BooleanArray>?
}

sealed interface QrRead {
    data class Text(val value: String) : QrRead
    data object NotFound : QrRead
    data object Cancelled : QrRead
    data object Unavailable : QrRead
}

/** [keyLost] means the key is gone for good (screen lock removed), so the saved entries can't be decrypted. */
class VaultException(val keyLost: Boolean) : Exception()
