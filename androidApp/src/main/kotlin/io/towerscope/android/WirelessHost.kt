package io.towerscope.android

import android.Manifest
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import io.towerscope.platform.AndroidPlatform
import io.towerscope.platform.QrRead
import io.towerscope.platform.UnlockResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A separate class only because two providers in one manifest can't share a name. */
class QrPhotoProvider : FileProvider()

/** The parts of Wireless mode that need an activity: permission dialogs, unlocking, pictures. Create before onStart. */
class WirelessHost(private val activity: ComponentActivity, private val platform: () -> AndroidPlatform) {
    private val w get() = platform().wireless
    private var onAccess: () -> Unit = {}
    private var onQr: ((QrRead) -> Unit)? = null
    private var attached: Any? = null
    private val photo get() = File(activity.cacheDir, "qr/photo.jpg")

    private val permissions = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        platform().refreshPermissions(requestedOnce = true)
        w.refreshAccess()
        onAccess()
    }

    private val picker = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> finishQr(uri, deletePhoto = false) }

    private val camera = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        finishQr(if (ok) Uri.fromFile(photo) else null, deletePhoto = true)
    }

    private fun finishQr(uri: Uri?, deletePhoto: Boolean) {
        val done = onQr
        onQr = null
        activity.lifecycleScope.launch {
            val r = if (uri == null) QrRead.Cancelled else withContext(Dispatchers.IO) { w.vault.decode(uri) }
            if (deletePhoto) photo.delete()
            done?.invoke(r)
        }
    }

    fun attach(onAccess: () -> Unit) {
        this.onAccess = onAccess
        attached = Any().also { token ->
            photo.delete() // anything left by a crash
            w.wifiRequester = {
                permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
            w.bluetoothRequester = {
                permissions.launch(
                    when {
                        // One "Nearby devices" dialog covers all three.
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES)
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                        else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    },
                )
            }
            w.vault.unlocker = ::unlock
            w.vault.imagePicker = { done ->
                onQr = done
                runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    .onFailure { onQr = null; done(QrRead.Unavailable) }
            }
            w.vault.camera = { done ->
                onQr = done
                runCatching {
                    photo.parentFile?.mkdirs()
                    camera.launch(FileProvider.getUriForFile(activity, "${activity.packageName}.qrphoto", photo))
                }.onFailure { onQr = null; done(QrRead.Unavailable) }
            }
            w.vault.secureSetter = { on -> if (attached === token) secure(on) }
            secure(w.vault.secureScreen)
        }
    }

    fun detach() { attached = null }

    private fun secure(on: Boolean) {
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun unlock(onResult: (UnlockResult) -> Unit) {
        if (activity.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true) return onResult(UnlockResult.NO_SCREEN_LOCK)
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("Unlock Wi-Fi vault")
            .setSubtitle("Use your fingerprint, face or screen lock")
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
                } else {
                    @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
                }
            }
            .build()
        prompt.authenticate(
            CancellationSignal(), ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onResult(UnlockResult.UNLOCKED)
                override fun onAuthenticationError(code: Int, msg: CharSequence?) = onResult(
                    when (code) {
                        BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> UnlockResult.CANCELLED
                        else -> UnlockResult.FAILED
                    },
                )
            },
        )
    }
}
