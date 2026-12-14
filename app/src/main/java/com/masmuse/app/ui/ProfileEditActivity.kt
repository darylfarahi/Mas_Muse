package com.masmuse.app.ui

import android.os.Bundle
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import com.masmuse.app.R
import com.masmuse.app.data.AccountProfile
import com.masmuse.app.data.ConnectionMode
import com.masmuse.app.data.DeviceCatalog
import com.masmuse.app.data.ProfileStore
import com.masmuse.app.data.SettingsStore
import com.masmuse.app.databinding.ActivityProfileEditBinding

class ProfileEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PROFILE_ID = "profile_id"
    }

    private lateinit var binding: ActivityProfileEditBinding
    private val store by lazy { ProfileStore.get(this) }
    private val settings by lazy { SettingsStore.get(this) }
    private var existing: AccountProfile? = null
    private var deviceIndex = 0
    private var connectionMode = ConnectionMode.NONE
    private var listenerPort = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProfileEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val names = DeviceCatalog.devices.map { it.name }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        binding.deviceInput.setAdapter(adapter)
        binding.deviceInput.threshold = 0
        binding.deviceInput.setOnItemClickListener { _, _, position, _ -> deviceIndex = position }

        val modeAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            ConnectionMode.values().map { it.label }
        )
        binding.connectionInput.setAdapter(modeAdapter)
        binding.connectionInput.threshold = 0
        binding.connectionInput.setOnItemClickListener { _, _, position, _ ->
            connectionMode = ConnectionMode.values()[position]
            showConnectionHint()
        }

        existing = intent.getStringExtra(EXTRA_PROFILE_ID)?.let { store.find(it) }
        val profile = existing
        if (profile != null) {
            binding.toolbar.setTitle(R.string.edit_profile)
            binding.nameInput.setText(profile.name)
            deviceIndex = DeviceCatalog.devices.indexOfFirst { it.id == profile.deviceId }.coerceAtLeast(0)
            binding.deviceInput.setText(DeviceCatalog.devices[deviceIndex].name, false)
            binding.uaInput.setText(profile.customUa)
            connectionMode = profile.connectionMode
            listenerPort = profile.listenerPort
            if (listenerPort > 0) binding.listenerPortInput.setText(listenerPort.toString())
        } else {
            binding.toolbar.setTitle(R.string.add_profile)
            binding.deviceInput.setText(names.firstOrNull().orEmpty(), false)
        }
        binding.connectionInput.setText(connectionMode.label, false)
        showConnectionHint()

        binding.saveButton.setOnClickListener { save() }
        binding.cancelButton.setOnClickListener { finish() }
    }

    private fun showConnectionHint() {
        binding.connectionHint.setText(
            when (connectionMode) {
                ConnectionMode.NONE -> R.string.connection_none_hint
                ConnectionMode.SSH -> if (settings.sshConfig.isComplete) {
                    R.string.connection_ssh_hint
                } else {
                    R.string.connection_ssh_missing
                }
                ConnectionMode.OPENVPN -> if (settings.openVpnProfile != null) {
                    R.string.connection_openvpn_hint
                } else {
                    R.string.connection_openvpn_missing
                }
            }
        )
    }

    private fun save() {
        val name = binding.nameInput.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            binding.nameInput.error = getString(R.string.name_required)
            return
        }
        val typedDevice = binding.deviceInput.text?.toString().orEmpty()
        val matched = DeviceCatalog.devices.indexOfFirst { it.name == typedDevice }
        if (matched >= 0) deviceIndex = matched
        val device = DeviceCatalog.devices[deviceIndex.coerceIn(0, DeviceCatalog.devices.lastIndex)]
        val customUa = binding.uaInput.text?.toString()?.trim().orEmpty()
        val portText = binding.listenerPortInput.text?.toString()?.trim().orEmpty()
        val port = if (portText.isEmpty()) 0 else portText.toIntOrNull() ?: -1
        if (portText.isNotEmpty() && port !in 1024..65535) {
            binding.listenerPortInput.error = getString(R.string.listener_port_error)
            return
        }

        val profile = existing?.copy(
            name = name,
            deviceId = device.id,
            customUa = customUa,
            connection = connectionMode.id,
            listenerPort = port
        ) ?: AccountProfile(
            name = name,
            deviceId = device.id,
            customUa = customUa,
            connection = connectionMode.id,
            listenerPort = port
        )
        store.save(profile)
        finish()
    }
}
