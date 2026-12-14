package com.masmuse.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masmuse.app.R
import com.masmuse.app.data.AccountProfile
import com.masmuse.app.data.ProfileStore
import com.masmuse.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    companion object {
        private const val STATE_PENDING_UNLOCK = "pending_unlock"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ProfileAdapter
    private val store by lazy { ProfileStore.get(this) }
    private var pendingUnlockConfirm = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingUnlockConfirm = savedInstanceState?.getBoolean(STATE_PENDING_UNLOCK) ?: false
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(this, binding.root)

        adapter = ProfileAdapter(
            onOpen = { openProfile(it) },
            onEdit = { editProfile(it) },
            onDelete = { confirmDelete(it) }
        )
        binding.profileList.layoutManager = LinearLayoutManager(this)
        binding.profileList.adapter = adapter
        binding.addProfile.setOnClickListener { addProfile() }
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_settings) {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            } else {
                false
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PENDING_UNLOCK, pendingUnlockConfirm)
    }

    override fun onResume() {
        super.onResume()
        val items = store.all().sortedByDescending { it.lastUsed }
        adapter.submitList(items)
        binding.emptyText.isVisible = items.isEmpty()
        // Kembali dari browser setelah membuka tautan: tanyakan konfirmasi.
        confirmUnlockAfterLink()
    }

    /**
     * Profil gratis maksimal [ProfileStore.FREE_PROFILE_LIMIT]. Untuk profil ke-3 dst,
     * user harus membuka [ProfileStore.UNLOCK_URL] lalu mengonfirmasi di dialog.
     */
    private fun addProfile() {
        val count = store.all().size
        if (count < ProfileStore.FREE_PROFILE_LIMIT || store.isExtraProfilesUnlocked()) {
            startActivity(Intent(this, ProfileEditActivity::class.java))
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.profile_limit_title)
            .setMessage(getString(R.string.profile_limit_text, count))
            .setPositiveButton(R.string.profile_limit_open_link) { _, _ ->
                openUnlockLink()
            }
            .setNeutralButton(R.string.profile_limit_later, null)
            .show()
    }

    private fun openUnlockLink() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ProfileStore.UNLOCK_URL)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.profile_limit_no_browser, Toast.LENGTH_LONG).show()
            return
        }
        // Peluang kedua: setelah kembali dari browser, user bisa langsung menambah profil.
        pendingUnlockConfirm = true
    }

    private fun confirmUnlockAfterLink() {
        if (!pendingUnlockConfirm) return
        pendingUnlockConfirm = false
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.profile_limit_confirm_title)
            .setMessage(R.string.profile_limit_confirm_text)
            .setPositiveButton(R.string.yes) { _, _ ->
                store.setExtraProfilesUnlocked()
                startActivity(Intent(this, ProfileEditActivity::class.java))
            }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun openProfile(profile: AccountProfile) {
        store.markUsed(profile.id)
        startActivity(
            Intent(this, BrowserActivity::class.java)
                .putExtra(BrowserActivity.EXTRA_PROFILE_ID, profile.id)
        )
    }

    private fun editProfile(profile: AccountProfile) {
        startActivity(
            Intent(this, ProfileEditActivity::class.java)
                .putExtra(ProfileEditActivity.EXTRA_PROFILE_ID, profile.id)
        )
    }

    private fun confirmDelete(profile: AccountProfile) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_profile_title)
            .setMessage(R.string.delete_profile_text)
            .setNegativeButton(R.string.no, null)
            .setPositiveButton(R.string.yes) { _, _ ->
                store.delete(profile.id)
                deleteProfileData(profile.id)
                onResume()
            }
            .show()
    }

    /** Cookie dan cache tiap profil ada di direktori WebView miliknya sendiri. */
    private fun deleteProfileData(profileId: String) {
        val dir = java.io.File(filesDir.parentFile, "app_webview_$profileId")
        dir.deleteRecursively()
        java.io.File(filesDir, "cookies/${profileId}.json").delete()
    }
}
