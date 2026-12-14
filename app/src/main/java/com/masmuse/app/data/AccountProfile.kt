package com.masmuse.app.data

import org.json.JSONObject
import java.util.UUID

/** Pilihan koneksi untuk satu profil. */
enum class ConnectionMode(val id: String, val label: String) {
    NONE("none", "Tanpa tunnel"),
    SSH("ssh", "SSH Tunnel"),
    OPENVPN("openvpn", "OpenVPN");

    companion object {
        fun fromId(id: String?): ConnectionMode =
            values().firstOrNull { it.id == id } ?: NONE
    }
}

data class AccountProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val deviceId: String,
    val customUa: String = "",
    val connection: String = ConnectionMode.NONE.id,
    /** Port listener proxy lokal untuk profil ini. 0 = ikut port di Pengaturan SSH. */
    val listenerPort: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsed: Long = 0L
) {
    val device: DeviceSpec get() = DeviceCatalog.byId(deviceId)
    val userAgent: String get() = customUa.ifBlank { device.userAgent }
    val connectionMode: ConnectionMode get() = ConnectionMode.fromId(connection)

    fun listenerPortOr(fallback: Int): Int =
        if (listenerPort in 1024..65535) listenerPort else fallback

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("deviceId", deviceId)
        .put("customUa", customUa)
        .put("connection", connection)
        .put("listenerPort", listenerPort)
        .put("createdAt", createdAt)
        .put("lastUsed", lastUsed)

    companion object {
        fun fromJson(json: JSONObject): AccountProfile = AccountProfile(
            id = json.optString("id", UUID.randomUUID().toString()),
            name = json.optString("name", "Profil"),
            deviceId = json.optString("deviceId", DeviceCatalog.devices.first().id),
            customUa = json.optString("customUa", ""),
            connection = ConnectionMode.fromId(json.optString("connection", "none")).id,
            listenerPort = json.optInt("listenerPort", 0),
            createdAt = json.optLong("createdAt", System.currentTimeMillis()),
            lastUsed = json.optLong("lastUsed", 0L)
        )
    }
}
