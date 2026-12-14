package com.masmuse.app.data

import android.content.Context
import org.json.JSONArray

/**
 * Menyimpan daftar profil akun di SharedPreferences (JSON).
 */
class ProfileStore private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<AccountProfile> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { AccountProfile.fromJson(it) }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun find(id: String?): AccountProfile? = all().firstOrNull { it.id == id }

    @Synchronized
    fun save(profile: AccountProfile) {
        val list = all().toMutableList()
        val index = list.indexOfFirst { it.id == profile.id }
        if (index >= 0) list[index] = profile else list.add(profile)
        persist(list)
    }

    @Synchronized
    fun delete(id: String) {
        persist(all().filterNot { it.id == id })
    }

    fun markUsed(id: String) {
        val profile = find(id) ?: return
        save(profile.copy(lastUsed = System.currentTimeMillis()))
    }

    /**
     * Profil gratis dibatasi [FREE_PROFILE_LIMIT]. Menambah profil ke-3 dan seterusnya
     * memerlukan user membuka [UNLOCK_URL] sekali; setelah itu flag ini permanen.
     */
    fun isExtraProfilesUnlocked(): Boolean = prefs.getBoolean(KEY_EXTRA_UNLOCKED, false)

    fun setExtraProfilesUnlocked() {
        prefs.edit().putBoolean(KEY_EXTRA_UNLOCKED, true).apply()
    }

    fun lastUrl(id: String): String? = prefs.getString("last_url_$id", null)

    fun setLastUrl(id: String, url: String) {
        prefs.edit().putString("last_url_$id", url).apply()
    }

    private fun persist(list: List<AccountProfile>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    companion object {
        private const val KEY = "items"
        private const val KEY_EXTRA_UNLOCKED = "extra_profiles_unlocked"

        /** Jumlah profil yang bisa dibuat tanpa membuka [UNLOCK_URL]. */
        const val FREE_PROFILE_LIMIT = 2

        /** Link yang wajib dibuka user untuk membuka batas profil gratis. */
        const val UNLOCK_URL = "https://i05o.xyz/6b163f69ef866"

        @Volatile
        private var instance: ProfileStore? = null

        fun get(context: Context): ProfileStore =
            instance ?: synchronized(this) {
                instance ?: ProfileStore(context).also { instance = it }
            }
    }
}
