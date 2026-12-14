package com.masmuse.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masmuse.app.R
import com.masmuse.app.data.SettingsStore
import com.masmuse.app.databinding.ActivityOpenvpnBinding
import java.io.File

class OpenVpnActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOpenvpnBinding
    private lateinit var adapter: VpnAdapter
    private val settings by lazy { SettingsStore.get(this) }

    private val vpnDirectory: File by lazy {
        File(filesDir, "ovpn").apply { mkdirs() }
    }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importProfile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOpenvpnBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = VpnAdapter(
            onOpen = { openInVpnApp(it) },
            onShare = { shareProfile(it) },
            onDelete = { confirmDelete(it) }
        )
        binding.vpnList.layoutManager = LinearLayoutManager(this)
        binding.vpnList.adapter = adapter
        binding.importButton.setOnClickListener {
            picker.launch(arrayOf("*/*"))
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val files = vpnDirectory.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
        adapter.submitList(files)
        binding.emptyText.visibility = if (files.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun importProfile(uri: Uri) {
        val name = queryName(uri) ?: "profil_${System.currentTimeMillis()}.ovpn"
        val safeName = if (name.lowercase().endsWith(".ovpn") || name.lowercase().endsWith(".conf")) {
            name
        } else {
            "$name.ovpn"
        }
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                File(vpnDirectory, safeName).outputStream().use { output -> input.copyTo(output) }
            }
            settings.openVpnProfile = safeName
            toast("Profil $safeName diimpor")
            refresh()
        } catch (e: Exception) {
            toast("Impor gagal: ${e.message}")
        }
    }

    private fun queryName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (e: Exception) {
            null
        }
    }

    private fun openInVpnApp(file: File) {
        settings.openVpnProfile = file.name
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/x-openvpn-profile")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val vpnPackages = listOf("net.openvpn.openvpn", "de.blinkt.openvpn")
        val installed = vpnPackages.firstOrNull { isInstalled(it) }
        if (installed != null) {
            intent.setPackage(installed)
            try {
                startActivity(intent)
                return
            } catch (e: Exception) {
                // coba cara lain di bawah
            }
        }
        try {
            startActivity(Intent.createChooser(intent, "Buka profil dengan"))
        } catch (e: Exception) {
            MaterialAlertDialogBuilder(this)
                .setTitle("App OpenVPN belum ada")
                .setMessage(
                    "Pasang OpenVPN Connect atau OpenVPN for Android dari Play Store, " +
                        "lalu tekan Sambung lagi. File profil tersimpan di folder app."
                )
                .setPositiveButton("Mengerti", null)
                .show()
        }
    }

    private fun shareProfile(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/x-openvpn-profile"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, "Bagikan profil"))
        } catch (e: Exception) {
            toast("Tidak ada app untuk membagikan file")
        }
    }

    private fun confirmDelete(file: File) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Hapus profil ${file.name}?")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.yes) { _, _ ->
                file.delete()
                if (settings.openVpnProfile == file.name) settings.openVpnProfile = null
                refresh()
            }
            .show()
    }

    private fun isInstalled(packageName: String): Boolean {
        return try {
            packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
