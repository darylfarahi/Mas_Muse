package com.masmuse.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.masmuse.app.data.SettingsStore
import com.masmuse.app.data.SshConfig
import com.masmuse.app.databinding.ActivitySshBinding
import com.masmuse.app.net.SshTunnel

class SshSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySshBinding
    private val settings by lazy { SettingsStore.get(this) }
    private val handler = Handler(Looper.getMainLooper())

    private val logTicker = object : Runnable {
        override fun run() {
            renderLog()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySshBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.hostInput.setText(settings.sshHost)
        binding.portInput.setText(settings.sshPort.toString())
        binding.userInput.setText(settings.sshUser)
        binding.passInput.setText(settings.sshPassword)
        binding.proxyPortInput.setText(settings.sshProxyPort.toString())
        binding.enableSwitch.isChecked = settings.sshEnabled

        binding.saveButton.setOnClickListener {
            val config = readConfig()
            if (config == null) return@setOnClickListener
            settings.saveSsh(config)
            if (config.enabled) {
                connect(config)
            } else {
                SshTunnel.disconnect()
                updateStatus()
                toast("Pengaturan tersimpan, tunnel nonaktif")
            }
        }

        binding.testButton.setOnClickListener {
            val config = readConfig() ?: return@setOnClickListener
            settings.saveSsh(config.copy(enabled = true))
            binding.enableSwitch.isChecked = true
            connect(config.copy(enabled = true))
        }

        binding.disconnectButton.setOnClickListener {
            SshTunnel.disconnect()
            settings.sshEnabled = false
            binding.enableSwitch.isChecked = false
            updateStatus()
        }

        binding.clearLogButton.setOnClickListener {
            SshTunnel.clearLog()
            renderLog()
        }

        binding.copyLogButton.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Log SSH", SshTunnel.logText()))
            toast("Log disalin")
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        renderLog()
        logTicker.run()
    }

    override fun onPause() {
        handler.removeCallbacks(logTicker)
        super.onPause()
    }

    private fun renderLog() {
        val text = SshTunnel.logText().ifBlank { "Belum ada log. Tekan Tes koneksi." }
        if (binding.logText.text.toString() != text) {
            binding.logText.text = text
            binding.logScroll.post { binding.logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun readConfig(): SshConfig? {
        val host = binding.hostInput.text?.toString()?.trim().orEmpty()
        val port = binding.portInput.text?.toString()?.toIntOrNull() ?: 22
        val user = binding.userInput.text?.toString()?.trim().orEmpty()
        val password = binding.passInput.text?.toString().orEmpty()
        val proxyPort = binding.proxyPortInput.text?.toString()?.toIntOrNull() ?: 8888
        if (host.isEmpty() || user.isEmpty()) {
            toast("Host dan username wajib diisi")
            return null
        }
        if (proxyPort < 1024 || proxyPort > 65535) {
            toast("Port listener harus 1024 - 65535")
            return null
        }
        return SshConfig(host, port, user, password, proxyPort, binding.enableSwitch.isChecked)
    }

    private fun connect(config: SshConfig) {
        binding.statusText.text = "Menyambung ke ${config.host}:${config.port} ..."
        binding.testButton.isEnabled = false
        SshTunnel.log("Tombol tes ditekan")
        Thread {
            val result = SshTunnel.connect(config)
            runOnUiThread {
                binding.testButton.isEnabled = true
                binding.statusText.text = result
                renderLog()
                if (SshTunnel.isRunning) {
                    settings.sshEnabled = true
                    toast("SSH tersambung")
                } else {
                    settings.sshEnabled = false
                    binding.enableSwitch.isChecked = false
                    toast("SSH gagal tersambung")
                }
            }
        }.start()
    }

    private fun updateStatus() {
        binding.statusText.text = when {
            SshTunnel.isRunning -> SshTunnel.statusMessage
            settings.sshEnabled && settings.sshHost.isNotBlank() -> "Aktif, belum tersambung"
            else -> "Tunnel nonaktif"
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
