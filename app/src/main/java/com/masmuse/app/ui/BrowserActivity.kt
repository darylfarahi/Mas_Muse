package com.masmuse.app.ui

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masmuse.app.R
import com.masmuse.app.data.AccountProfile
import com.masmuse.app.data.ConnectionMode
import com.masmuse.app.data.ProfileStore
import com.masmuse.app.data.SettingsStore
import com.masmuse.app.databinding.ActivityBrowserBinding
import com.masmuse.app.net.SshTunnel
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class BrowserActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PROFILE_ID = "profile_id"
        private const val HOME_URL = "https://muse.ai/"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        @Volatile
        private var dataDirectorySet = false
    }

    private lateinit var binding: ActivityBrowserBinding
    private lateinit var profile: AccountProfile
    private var pendingFileChooser: ValueCallback<Array<Uri>>? = null
    private var desktopMode = false

    private val store by lazy { ProfileStore.get(this) }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileChooser
        pendingFileChooser = null
        callback?.onReceiveValue(
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)
        val found = store.find(profileId)
        if (found == null) {
            toast("Profil tidak ditemukan")
            finish()
            return
        }
        profile = found

        // Satu direktori data WebView per profil: cookie dan cache tidak bercampur.
        if (!dataDirectorySet) {
            try {
                WebView.setDataDirectorySuffix(found.id)
                dataDirectorySet = true
            } catch (e: Exception) {
                // WebView sudah dipakai di proses ini.
            }
        }

        binding = ActivityBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdge.apply(this, binding.root)

        setupWebView()
        setupToolbar()
        startSshIfNeeded()

        val startUrl: String = store.lastUrl(profile.id) ?: HOME_URL
        binding.webView.loadUrl(startUrl)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        binding.webView.url?.let { store.setLastUrl(profile.id, it) }
    }

    override fun onDestroy() {
        try {
            binding.webView.destroy()
        } catch (e: Exception) {
        }
        super.onDestroy()
        // Proses :browser harus mati supaya profil lain bisa memakai direktori WebView sendiri.
        if (isFinishing) {
            SshTunnel.disconnect()
            Process.killProcess(Process.myPid())
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val webView = binding.webView
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(webView, true)

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = profile.userAgent
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }

        webView.addJavascriptInterface(DownloadBridge(), "MuseBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                binding.urlInput.setText(url.orEmpty())
                binding.progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.progress.visibility = View.GONE
                binding.urlInput.setText(view?.url ?: url.orEmpty())
                updateNavButtons()
                val current = view?.url ?: url
                if (!current.isNullOrBlank()) store.setLastUrl(profile.id, current)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                return openInOtherApp(url)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    binding.progress.visibility = View.GONE
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progress.progress = newProgress
                binding.progress.visibility =
                    if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pendingFileChooser?.onReceiveValue(null)
                pendingFileChooser = filePathCallback
                val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    pendingFileChooser = null
                    false
                }
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            handleDownload(url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun setupToolbar() {
        binding.urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                goToInput()
                true
            } else {
                false
            }
        }
        binding.goButton.setOnClickListener { goToInput() }
        binding.backButton.setOnClickListener {
            if (binding.webView.canGoBack()) binding.webView.goBack()
        }
        binding.forwardButton.setOnClickListener {
            if (binding.webView.canGoForward()) binding.webView.goForward()
        }
        binding.reloadButton.setOnClickListener { binding.webView.reload() }
        binding.homeButton.setOnClickListener { binding.webView.loadUrl(HOME_URL) }
        binding.menuButton.setOnClickListener { showMenu() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun updateNavButtons() {
        binding.backButton.alpha = if (binding.webView.canGoBack()) 1f else 0.4f
        binding.forwardButton.alpha = if (binding.webView.canGoForward()) 1f else 0.4f
    }

    private fun goToInput() {
        var text = binding.urlInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        if (!text.contains("://")) text = "https://$text"
        binding.webView.loadUrl(text)
    }

    private fun openInOtherApp(url: String): Boolean {
        if (url.startsWith("http://") || url.startsWith("https://") ||
            url.startsWith("about:") || url.startsWith("file:")
        ) {
            return false
        }
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun showMenu() {
        val items = mutableListOf(
            "Simpan cookie",
            "Muat ulang cookie",
            "Hapus cache",
            "Hapus semua data profil",
            if (desktopMode) "Mode mobile" else "Mode desktop",
            "Koneksi: ${profile.connectionMode.label}"
        )
        if (profile.connectionMode == ConnectionMode.SSH) items.add("Lihat log SSH")
        items.add("Pengaturan")
        items.add("Tutup profil")

        MaterialAlertDialogBuilder(this)
            .setTitle(profile.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (val choice = items[which]) {
                    "Simpan cookie" -> saveCookies()
                    "Muat ulang cookie" -> loadCookies()
                    "Hapus cache" -> clearCache()
                    "Hapus semua data profil" -> clearAllData()
                    "Mode mobile", "Mode desktop" -> toggleDesktopMode()
                    "Lihat log SSH" -> showSshLog()
                    "Pengaturan" -> startActivity(Intent(this, SettingsActivity::class.java))
                    "Tutup profil" -> finish()
                    else -> if (choice.startsWith("Koneksi:")) openConnectionSettings()
                }
            }
            .show()
    }

    private fun showSshLog() {
        val text = SshTunnel.logText().ifBlank { "Belum ada log SSH untuk profil ini." }
        MaterialAlertDialogBuilder(this)
            .setTitle("Log SSH")
            .setMessage(text)
            .setPositiveButton("Tutup", null)
            .show()
    }

    /** Pengaturan koneksi sesuai pilihan profil: SSH atau OpenVPN. */
    private fun openConnectionSettings() {
        when (profile.connectionMode) {
            ConnectionMode.SSH -> startActivity(Intent(this, SshSettingsActivity::class.java))
            ConnectionMode.OPENVPN -> startActivity(Intent(this, OpenVpnActivity::class.java))
            ConnectionMode.NONE -> startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    /**
     * Sambung SSH untuk profil ini memakai port listener profil (atau port global),
     * lalu arahkan WebView ke proxy lokal tersebut. Tunnel berjalan di proses :browser.
     */
    private fun startSshIfNeeded() {
        val settings = SettingsStore.get(this)
        when (profile.connectionMode) {
            ConnectionMode.NONE -> return
            ConnectionMode.OPENVPN -> {
                if (settings.openVpnProfile == null) {
                    toast("Belum ada profil .ovpn. Buka menu > Koneksi untuk mengimpor.")
                }
                return
            }
            ConnectionMode.SSH -> Unit
        }
        val base = settings.sshConfig
        if (!base.isComplete) {
            toast("Data SSH belum lengkap. Buka menu > Koneksi.")
            return
        }
        if (!settings.sshEnabled) {
            toast("SSH belum aktif. Buka menu > Koneksi untuk menyambungkan.")
            return
        }
        val port = profile.listenerPortOr(base.proxyPort)
        SshTunnel.log(
            "Profil ${profile.name} memakai listener port $port" +
                if (profile.listenerPort in 1024..65535) " (dari profil)" else " (dari pengaturan)"
        )
        Thread {
            val tunnelHere = SshTunnel.isRunning && SshTunnel.localPort == port
            if (!tunnelHere) {
                if (SshTunnel.isListenerActive(port)) {
                    // Port yang sama sudah dilayani tunnel lain di aplikasi ini: pakai bersama.
                    SshTunnel.log(
                        "Listener 127.0.0.1:$port sudah aktif, dipakai tanpa membuka tunnel baru"
                    )
                } else {
                    SshTunnel.connect(base.copy(proxyPort = port))
                }
            }
            val connected = SshTunnel.isRunning || SshTunnel.isListenerActive(port)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (connected) {
                    setProxy(port)
                } else {
                    toast("SSH gagal: ${SshTunnel.statusMessage}")
                }
            }
        }.start()
    }

    private fun setProxy(port: Int) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            toast("WebView di HP ini tidak mendukung proxy")
            return
        }
        val config = ProxyConfig.Builder()
            .addProxyRule("127.0.0.1:$port")
            .build()
        val executor = Executors.newSingleThreadExecutor()
        ProxyController.getInstance().setProxyOverride(config, executor) { executor.shutdown() }
        SshTunnel.log("WebView diarahkan ke proxy 127.0.0.1:$port")
        binding.webView.reload()
    }

    private fun saveCookies() {
        val url = binding.webView.url ?: HOME_URL
        val manager = CookieManager.getInstance()
        manager.flush()
        val cookie = manager.getCookie(url).orEmpty()
        val dir = File(filesDir, "cookies").apply { mkdirs() }
        val json = JSONObject()
            .put("url", url)
            .put("cookie", cookie)
            .put("savedAt", System.currentTimeMillis())
        File(dir, "${profile.id}.json").writeText(json.toString())
        toast("Cookie disimpan (${cookie.length} karakter)")
    }

    private fun loadCookies() {
        val file = File(File(filesDir, "cookies"), "${profile.id}.json")
        if (!file.exists()) {
            toast("Belum ada cookie tersimpan")
            return
        }
        try {
            val json = JSONObject(file.readText())
            val url = json.optString("url", HOME_URL)
            val cookie = json.optString("cookie", "")
            val manager = CookieManager.getInstance()
            cookie.split(";")
                .map { it.trim() }
                .filter { it.contains("=") }
                .forEach { manager.setCookie(url, "$it; path=/") }
            manager.flush()
            toast("Cookie dimuat, halaman dimuat ulang")
            binding.webView.reload()
        } catch (e: Exception) {
            toast("Gagal memuat cookie")
        }
    }

    private fun clearCache() {
        binding.webView.clearCache(true)
        toast("Cache dihapus")
    }

    private fun clearAllData() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Hapus semua data profil?")
            .setMessage("Cookie, cache, dan data situs profil ini akan dihapus.")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.yes) { _, _ ->
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                binding.webView.clearCache(true)
                binding.webView.clearHistory()
                binding.webView.clearFormData()
                toast("Data profil dihapus")
            }
            .show()
    }

    private fun toggleDesktopMode() {
        desktopMode = !desktopMode
        binding.webView.settings.userAgentString =
            if (desktopMode) DESKTOP_UA else profile.userAgent
        binding.webView.reload()
    }

    private fun handleDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        when {
            url.startsWith("blob:") -> downloadBlob(url, mimeType)
            url.startsWith("data:") -> toast("Download tipe data: belum didukung")
            else -> downloadWithManager(url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun downloadWithManager(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        try {
            val request = DownloadManager.Request(Uri.parse(url))
            request.setMimeType(mimeType)
            if (!userAgent.isNullOrBlank()) request.addRequestHeader("User-Agent", userAgent)
            val cookie = CookieManager.getInstance().getCookie(url)
            if (!cookie.isNullOrBlank()) request.addRequestHeader("Cookie", cookie)
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            request.setTitle(fileName)
            request.setDescription("Mas Muse")
            request.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            request.setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "MasMuse/$fileName"
            )
            val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            toast("Download dimulai: $fileName")
        } catch (e: Exception) {
            toast("Download gagal: ${e.message}")
        }
    }

    /** Download dari URL blob: diambil lewat JavaScript, lalu ditulis ke folder Downloads. */
    private fun downloadBlob(url: String, mimeType: String?) {
        val extension = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mimeType.orEmpty())
            ?.let { ".$it" }
            ?: ""
        val name = "muse_${System.currentTimeMillis()}$extension"
        val script = """
            (function(){
              var u = ${JSONObject.quote(url)};
              fetch(u).then(function(r){ return r.blob(); }).then(function(b){
                var fr = new FileReader();
                fr.onload = function(){
                  var s = String(fr.result);
                  var i = s.indexOf(',');
                  MuseBridge.saveBase64(${JSONObject.quote(name)}, b.type || 'application/octet-stream', s.substring(i + 1));
                };
                fr.readAsDataURL(b);
              }).catch(function(e){ MuseBridge.failed(String(e)); });
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(script, null)
    }

    inner class DownloadBridge {

        @JavascriptInterface
        fun saveBase64(name: String, mime: String, base64: String) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/MasMuse"
                    )
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("tidak bisa membuat file")
                resolver.openOutputStream(uri)?.use {
                    it.write(Base64.decode(base64, Base64.DEFAULT))
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                runOnUiThread { toast("Tersimpan di Download/MasMuse/$name") }
            } catch (e: Exception) {
                runOnUiThread { toast("Gagal menyimpan: ${e.message}") }
            }
        }

        @JavascriptInterface
        fun failed(message: String) {
            runOnUiThread { toast("Download gagal: $message") }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
