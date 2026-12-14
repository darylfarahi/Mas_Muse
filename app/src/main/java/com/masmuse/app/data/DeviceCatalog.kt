package com.masmuse.app.data

/**
 * Daftar perangkat yang bisa dipakai untuk spoof User Agent pada setiap profil.
 */
data class DeviceSpec(
    val id: String,
    val name: String,
    val brand: String,
    val model: String,
    val android: String,
    val chrome: String
) {
    /** User Agent lengkap yang dikirim WebView untuk perangkat ini. */
    val userAgent: String
        get() = "Mozilla/5.0 (Linux; Android $android; $model) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$chrome Mobile Safari/537.36"
}

object DeviceCatalog {

    val devices: List<DeviceSpec> = listOf(
        DeviceSpec("pixel_6", "Google Pixel 6", "Google", "Pixel 6", "14", "126.0.6478.71"),
        DeviceSpec("pixel_6_pro", "Google Pixel 6 Pro", "Google", "Pixel 6 Pro", "14", "126.0.6478.71"),
        DeviceSpec("pixel_6a", "Google Pixel 6a", "Google", "Pixel 6a", "14", "126.0.6478.71"),
        DeviceSpec("galaxy_s24", "Samsung Galaxy S24", "samsung", "SM-S921B", "14", "126.0.6478.71"),
        DeviceSpec("galaxy_s25", "Samsung Galaxy S25", "samsung", "SM-S931B", "15", "131.0.6778.39"),
        DeviceSpec("galaxy_a15", "Samsung Galaxy A15", "samsung", "SM-A155F", "14", "126.0.6478.71"),
        DeviceSpec("galaxy_a35", "Samsung Galaxy A35", "samsung", "SM-A356E", "14", "126.0.6478.71"),
        DeviceSpec("galaxy_a55", "Samsung Galaxy A55", "samsung", "SM-A556E", "14", "126.0.6478.71"),
        DeviceSpec("redmi_note_12", "Xiaomi Redmi Note 12", "Xiaomi", "22111317G", "13", "124.0.6367.82"),
        DeviceSpec("redmi_note_13", "Xiaomi Redmi Note 13", "Xiaomi", "23124RA7EO", "14", "126.0.6478.71"),
        DeviceSpec("redmi_note_14", "Xiaomi Redmi Note 14", "Xiaomi", "24094RAD4G", "14", "128.0.6613.88"),
        DeviceSpec("poco_x6", "Xiaomi POCO X6", "Xiaomi", "24069PC21G", "14", "126.0.6478.71"),
        DeviceSpec("poco_f6", "Xiaomi POCO F6", "Xiaomi", "24053PY09I", "14", "126.0.6478.71"),
        DeviceSpec("oneplus_11", "OnePlus 11", "OnePlus", "CPH2449", "14", "126.0.6478.71"),
        DeviceSpec("oneplus_12", "OnePlus 12", "OnePlus", "CPH2573", "14", "126.0.6478.71"),
        DeviceSpec("oneplus_13", "OnePlus 13", "OnePlus", "CPH2649", "15", "131.0.6778.39"),
        DeviceSpec("oppo_reno_11", "OPPO Reno 11", "OPPO", "CPH2599", "14", "126.0.6478.71"),
        DeviceSpec("oppo_reno_12", "OPPO Reno 12", "OPPO", "CPH2621", "14", "126.0.6478.71"),
        DeviceSpec("vivo_v29", "Vivo V29", "vivo", "V2250", "13", "124.0.6367.82"),
        DeviceSpec("vivo_v30", "Vivo V30", "vivo", "V2318", "14", "126.0.6478.71")
    )

    fun byId(id: String?): DeviceSpec =
        devices.firstOrNull { it.id == id } ?: devices.first()
}
