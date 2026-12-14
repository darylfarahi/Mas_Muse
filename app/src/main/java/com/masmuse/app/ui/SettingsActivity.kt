package com.masmuse.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.masmuse.app.R
import com.masmuse.app.data.SettingsStore
import com.masmuse.app.databinding.ActivitySettingsBinding
import com.masmuse.app.net.SshTunnel

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val settings by lazy { SettingsStore.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.sshCard.setOnClickListener {
            startActivity(Intent(this, SshSettingsActivity::class.java))
        }
        binding.vpnCard.setOnClickListener {
            startActivity(Intent(this, OpenVpnActivity::class.java))
        }
        binding.versionText.text = "Mas Muse 1.0"
    }

    override fun onResume() {
        super.onResume()
        binding.sshStatus.text = when {
            SshTunnel.isRunning -> SshTunnel.statusMessage
            settings.sshHost.isNotBlank() -> "Belum tersambung • ${settings.sshHost}:${settings.sshPort}"
            else -> getString(R.string.ssh_desc)
        }
        binding.vpnStatus.text = settings.openVpnProfile?.let { "Profil: $it" }
            ?: getString(R.string.openvpn_desc)
    }
}
