package io.towerscope.data

import io.towerscope.calc.WifiQr
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One network the person saved. toString is overridden so a password can't reach a log by accident. */
@Serializable
class VaultEntry(
    val id: String,
    val ssid: String,
    val password: String,
    /** QR type: WPA, WEP, SAE or nopass. */
    val type: String,
    val hidden: Boolean,
) {
    override fun toString() = "VaultEntry"

    fun toQr() = WifiQr(ssid, password, type, hidden)
}

object VaultCodec {
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = kotlinx.serialization.builtins.ListSerializer(VaultEntry.serializer())
    fun encode(e: List<VaultEntry>): String = json.encodeToString(ser, e)
    fun decode(s: String?): List<VaultEntry> = if (s == null) emptyList() else json.decodeFromString(ser, s)
}
