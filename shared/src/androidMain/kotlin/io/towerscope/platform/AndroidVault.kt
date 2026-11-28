package io.towerscope.platform

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The vault is one AES-256-GCM file in the no-backup folder. Its key lives in Android Keystore, can't be
 * exported, and only works for a few minutes after the person unlocks. Never log anything from here.
 */
class AndroidVault(private val app: Context) : VaultServices {
    private val file = File(app.noBackupFilesDir, "wifi-vault.bin")

    /** Set by the activity. */
    var unlocker: (((UnlockResult) -> Unit) -> Unit)? = null
    var imagePicker: (((QrRead) -> Unit) -> Unit)? = null
    var camera: (((QrRead) -> Unit) -> Unit)? = null
    var secureSetter: ((Boolean) -> Unit)? = null
    private var secure = false

    override fun screenLockSet(): Boolean = app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    override fun unlock(onResult: (UnlockResult) -> Unit) {
        if (!screenLockSet()) return onResult(UnlockResult.NO_SCREEN_LOCK)
        unlocker?.invoke(onResult) ?: onResult(UnlockResult.FAILED)
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(): SecretKey? = keyStore().getKey(ALIAS, null) as? SecretKey

    private fun key(): SecretKey = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setUserAuthenticationParameters(AUTH_SECONDS, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    } else {
                        @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(AUTH_SECONDS)
                    }
                }
                .build(),
        )
    }.generateKey()

    override fun read(): String? {
        if (!file.exists()) return null
        return guard {
            val k = existingKey() ?: throw VaultException(keyLost = true)
            val raw = file.readBytes()
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, raw, 0, IV))
            c.doFinal(raw, IV, raw.size - IV).decodeToString()
        }
    }

    override fun write(plain: String) = guard {
        val c = Cipher.getInstance(TRANSFORM)
        try {
            c.init(Cipher.ENCRYPT_MODE, key())
        } catch (e: KeyPermanentlyInvalidatedException) {
            // Nothing readable is left under a dead key, so a brand-new vault can simply take a new one.
            if (file.exists()) throw e
            keyStore().deleteEntry(ALIAS)
            c.init(Cipher.ENCRYPT_MODE, key())
        }
        val out = c.iv + c.doFinal(plain.encodeToByteArray())
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(out)
        if (!tmp.renameTo(file)) { file.writeBytes(out); tmp.delete() }
        Unit
    }

    override fun erase() {
        file.delete()
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    private fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: VaultException) {
        throw e
    } catch (e: KeyPermanentlyInvalidatedException) {
        throw VaultException(keyLost = true)
    } catch (e: java.security.UnrecoverableKeyException) {
        throw VaultException(keyLost = true)
    } catch (e: javax.crypto.AEADBadTagException) {
        throw VaultException(keyLost = true)
    } catch (e: Exception) {
        throw VaultException(keyLost = false)
    }

    override fun setSecureScreen(on: Boolean) { secure = on; secureSetter?.invoke(on) }

    /** For a recreated activity to pick up where the old one left off. */
    val secureScreen: Boolean get() = secure

    override fun pickQrImage(onResult: (QrRead) -> Unit) { imagePicker?.invoke(onResult) ?: onResult(QrRead.Unavailable) }
    override fun photographQr(onResult: (QrRead) -> Unit) { camera?.invoke(onResult) ?: onResult(QrRead.Unavailable) }

    /** Reads a QR code from a picture. Slow enough to keep off the main thread. */
    fun decode(uri: Uri): QrRead = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        val big = maxOf(bounds.outWidth, bounds.outHeight)
        if (big <= 0) return QrRead.NotFound
        // Full detail first is slow and noisy; most codes read best around 1000 px, so try a few sizes.
        for (target in listOf(1000, 1800, 600)) {
            val sample = (big / target).coerceAtLeast(1)
            val bmp = app.contentResolver.openInputStream(uri).use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(sample) })
            } ?: continue
            val text = decode(bmp)
            bmp.recycle()
            if (text != null) return QrRead.Text(text)
        }
        QrRead.NotFound
    }.getOrDefault(QrRead.Unavailable)

    private fun decode(b: Bitmap): String? {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val src = RGBLuminanceSource(b.width, b.height, px)
        val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")
        for (s in listOf(src, src.invert())) {
            runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(s)), hints).text }.getOrNull()?.let { return it }
        }
        return null
    }

    override fun qrCode(text: String): List<BooleanArray>? = runCatching {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8"))
        List(m.height) { y -> BooleanArray(m.width) { x -> m.get(x, y) } }
    }.getOrNull()

    private companion object {
        const val ALIAS = "towerscope_wifi_vault"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
        const val AUTH_SECONDS = 300
    }
}
