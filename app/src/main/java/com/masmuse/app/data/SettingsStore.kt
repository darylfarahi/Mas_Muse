package com.masmuse.app.data

import android.content.Context

data class SshConfig(
    val host: String,
    val port: Int,
    val user: String,
    val password: String,
    val proxyPort: Int,
    val enabled: Boolean
) {
    val isComplete: Boolean
        get() = host.isNotBlank() && user.isNotBlank() && port in 1..65535 && proxyPort in 1024..65535
}

class SettingsStore private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var sshHost: String
        get() = prefs.getString("ssh_host", "") ?: ""
        set(value) = prefs.edit().putString("ssh_host", value).apply()

    var sshPort: Int
        get() = prefs.getInt("ssh_port", 22)
        set(value) = prefs.edit().putInt("ssh_port", value).apply()

    var sshUser: String
        get() = prefs.getString("ssh_user", "") ?: ""
        set(value) = prefs.edit().putString("ssh_user", value).apply()

    var sshPassword: String
        get() = prefs.getString("ssh_password", "") ?: ""
        set(value) = prefs.edit().putString("ssh_password", value).apply()

    var sshProxyPort: Int
        get() = prefs.getInt("ssh_proxy_port", 8888)
        set(value) = prefs.edit().putInt("ssh_proxy_port", value).apply()

    var sshEnabled: Boolean
        get() = prefs.getBoolean("ssh_enabled", false)
        set(value) = prefs.edit().putBoolean("ssh_enabled", value).apply()

    var openVpnProfile: String?
        get() = prefs.getString("ovpn_profile", null)
        set(value) = prefs.edit().putString("ovpn_profile", value).apply()

    val sshConfig: SshConfig
        get() = SshConfig(sshHost, sshPort, sshUser, sshPassword, sshProxyPort, sshEnabled)

    fun saveSsh(config: SshConfig) {
        sshHost = config.host
        sshPort = config.port
        sshUser = config.user
        sshPassword = config.password
        sshProxyPort = config.proxyPort
        sshEnabled = config.enabled
    }

    companion object {
        @Volatile
        private var instance: SettingsStore? = null

        fun get(context: Context): SettingsStore =
            instance ?: synchronized(this) {
                instance ?: SettingsStore(context).also { instance = it }
            }
    }
}
