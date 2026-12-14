package com.masmuse.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.core.content.ContextCompat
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

        /**
         * Hook `URL.createObjectURL` agar Blob asli tetap tersimpan di `window.__museBlobs`,
         * karena banyak situs memanggil `URL.revokeObjectURL()` tepat setelah link diklik.
         * `fetch()` pada URL blob yang sudah dicabut menghasilkan `TypeError: Failed to fetch`.
         */
        private val BLOB_HOOK_JS = """
            (function(){
              if (window.__museBlobHook) return;
              window.__museBlobHook = true;
              window.__museBlobs = window.__museBlobs || {};
              var create = URL.createObjectURL;
              var keep = function(url, obj){
                try {
                  var keys = Object.keys(window.__museBlobs);
                  // Batasi agar SPA berumur panjang tidak menahan Blob tanpa batas.
                  if (keys.length > 24) { delete window.__museBlobs[keys[0]]; }
                  window.__museBlobs[url] = obj;
                } catch(e) {}
              };
              if (create) {
                URL.createObjectURL = function(obj){
                  var url = create.call(URL, obj);
                  keep(url, obj);
                  return url;
                };
              }
              // Rekam nama file asli dari atribut `download` pada anchor yang diklik.
              if (!window.__museNameHook) {
                window.__museNameHook = true;
                window.__museDownloadNames = window.__museDownloadNames || {};
                document.addEventListener('click', function(ev){
                  var el = ev.target;
                  while (el && el.tagName !== 'A') { el = el.parentElement; }
                  if (!el || !el.getAttribute) return;
                  var href = el.getAttribute('href') || '';
                  if (href.indexOf('blob:') !== 0 && href.indexOf('data:') !== 0) return;
                  var n = el.getAttribute('download');
                  if (!n) return;
                  try {
                    var keys = Object.keys(window.__museDownloadNames);
                    if (keys.length > 24) { delete window.__museDownloadNames[keys[0]]; }
                    window.__museDownloadNames[href] = n;
                  } catch(e) {}
                }, true);
              }
            })();
        """.trimIndent()

        @Volatile
        private var dataDirectorySet = false
    }

    private lateinit var binding: ActivityBrowserBinding
    private lateinit var profile: AccountProfile
    private val notifier by lazy { DownloadNotifier(this) }
    private val downloadBridge = DownloadBridge()
    private var pendingFileChooser: ValueCallback<Array<Uri>>? = null
    private var desktopMode = false

    private val store by lazy { ProfileStore.get(this) }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* hasil diabaikan: bila ditolak, unduhan tetap jalan tanpa notifikasi */ }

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
        requestNotificationPermissionIfNeeded()
        // Bersihkan sisa unduhan yang tertinggal pending dari sesi sebelumnya.
        DownloadNotifier.cleanupPending(this)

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

        webView.addJavascriptInterface(downloadBridge, "MuseBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                binding.urlInput.setText(url.orEmpty())
                binding.progress.visibility = View.VISIBLE
                injectBlobHook()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.progress.visibility = View.GONE
                binding.urlInput.setText(view?.url ?: url.orEmpty())
                updateNavButtons()
                injectBlobHook()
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

    /** Android 13+ butuh izin runtime agar notifikasi unduhan tampil. */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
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
            url.startsWith("data:") -> downloadDataUri(url)
            else -> downloadWithManager(url, userAgent, contentDisposition, mimeType)
        }
    }

    /**
     * Menjaga objek Blob tetap hidup walau situs memanggil `URL.revokeObjectURL()`.
     * Tanpa ini, `fetch(blobUrl)` setelah revoke memunculkan `TypeError: Failed to fetch`.
     */
    private fun injectBlobHook() {
        binding.webView.evaluateJavascript(BLOB_HOOK_JS, null)
    }

    /**
     * Blob diambil dari map hook (bukan `fetch`) lalu ditulis bertahap per 512 KB,
     * supaya file besar tidak OOM karena base64 satu string utuh.
     */
    private fun downloadBlob(url: String, mimeType: String?) {
        val fallbackMime = mimeType.orEmpty().ifBlank { "application/octet-stream" }
        val extension = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(fallbackMime)
            ?.let { ".$it" }
            ?: ""
        val fallbackName = "muse_${System.currentTimeMillis()}$extension"
        val script = """
            (function(){
              var u = ${JSONObject.quote(url)};
              var fallbackName = ${JSONObject.quote(fallbackName)};
              var fallbackMime = ${JSONObject.quote(fallbackMime)};
              // Nama asli dari atribut `download` anchor, bila situs menyediakannya.
              var name = (window.__museDownloadNames || {})[u] || fallbackName;
              function done(u){ try { delete window.__museBlobs[u]; } catch(e) {} }
              function send(blob){
                if (!blob) {
                  MuseBridge.failed('blob kosong atau sudah dicabut');
                  return;
                }
                var mime = blob.type || fallbackMime;
                // Lengkapi ekstensi hanya bila nama asli belum punya ekstensi.
                if (name.indexOf('.') < 0) {
                  var guess = fallbackName.substring(fallbackName.lastIndexOf('.'));
                  if (guess && guess.length > 1) name = name + guess;
                }
                var id = MuseBridge.begin(name, mime, blob.size);
                if (id < 0) { MuseBridge.failed('tidak bisa membuat file'); return; }
                var CHUNK = 512 * 1024;
                var offset = 0;
                function next(){
                  if (offset >= blob.size) { MuseBridge.end(id, true); done(u); return; }
                  var slice = blob.slice(offset, Math.min(offset + CHUNK, blob.size));
                  var fr = new FileReader();
                  fr.onload = function(){
                    var s = String(fr.result);
                    var i = s.indexOf(',');
                    MuseBridge.write(id, s.substring(i + 1));
                    offset += CHUNK;
                    next();
                  };
                  fr.onerror = function(){ MuseBridge.end(id, false); done(u); };
                  fr.readAsDataURL(slice);
                }
                next();
              }
              var cached = (window.__museBlobs || {})[u];
              if (cached) { send(cached); return; }
              var xhr = new XMLHttpRequest();
              xhr.open('GET', u, true);
              xhr.responseType = 'blob';
              xhr.onload = function(){
                if (xhr.status === 200 || xhr.status === 0) { send(xhr.response); }
                else { MuseBridge.failed('HTTP ' + xhr.status); }
              };
              xhr.onerror = function(){ MuseBridge.failed('Failed to fetch'); };
              try { xhr.send(); } catch(e) { MuseBridge.failed(String(e)); }
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(script, null)
    }

    /** `data:` URI bisa langsung didekode tanpa lewat JavaScript. */
    private fun downloadDataUri(url: String) {
        try {
            val comma = url.indexOf(',')
            if (comma < 0) {
                toast("Download gagal: data URI tidak valid")
                return
            }
            val header = url.substring(5, comma)
            val payload = url.substring(comma + 1)
            val mime = header.substringBefore(';').ifBlank { "application/octet-stream" }
            val isBase64 = header.contains("base64", ignoreCase = true)
            val bytes = if (isBase64) {
                Base64.decode(payload, Base64.DEFAULT)
            } else {
                java.net.URLDecoder.decode(payload, "UTF-8").toByteArray()
            }
            val extension = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mime)
                ?.let { ".$it" }
                ?: ""
            val fallbackName = "muse_${System.currentTimeMillis()}$extension"
            // Nama asli dari atribut `download` anchor diambil lewat callback JS,
            // byte tetap di sisi Kotlin agar payload tidak perlu bolak-balik.
            val script = """
                (function(){
                  var n = (window.__museDownloadNames || {})[${JSONObject.quote(url)}];
                  return n || '';
                })();
            """.trimIndent()
            binding.webView.evaluateJavascript(script) { result ->
                val fromPage = result?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }
                downloadBridge.saveBytes(fromPage ?: fallbackName, mime, bytes)
            }
        } catch (e: Exception) {
            toast("Download gagal: ${e.message}")
        }
    }

    /**
     * Mengambil nama file asli dari header `Content-Disposition`, termasuk bentuk
     * RFC 5987 `filename*=UTF-8''nama%20file.pdf` dan `filename="nama file.pdf"`.
     * Mengembalikan `null` bila header tidak memuat nama yang sah.
     */
    private fun fileNameFromDisposition(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        // filename*=UTF-8''... diprioritaskan karena mendukung non-ASCII.
        val extended = Regex("filename\\*\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE)
            .find(disposition)?.groupValues?.getOrNull(1)?.trim()
        if (!extended.isNullOrBlank()) {
            val value = extended.trim('"')
            val charset = value.substringBefore("''", "").ifBlank { "UTF-8" }
            val encoded = if (value.contains("''")) value.substringAfter("''") else value
            val decoded = runCatching {
                java.net.URLDecoder.decode(encoded, charset)
            }.getOrNull()
            val cleaned = decoded?.let { sanitizeFileName(it) }
            if (!cleaned.isNullOrBlank()) return cleaned
        }
        val plain = Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE)
            .find(disposition)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        return plain?.let { sanitizeFileName(it) }?.takeIf { it.isNotBlank() }
    }

    /** Membuang karakter yang tidak sah untuk nama file, sisanya dipertahankan. */
    private fun sanitizeFileName(raw: String): String = raw
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
        .trim()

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
            val fileName = fileNameFromDisposition(contentDisposition)
                ?: URLUtil.guessFileName(url, contentDisposition, mimeType)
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

    /**
     * Bridge untuk download blob bertahap. Tiap download memakai id unik agar beberapa
     * unduhan paralel tidak saling menimpa, dan stream tetap terbuka antar chunk.
     */
    inner class DownloadBridge {

        private val openStreams = java.util.concurrent.ConcurrentHashMap<Int, PendingDownload>()
        private val nextId = java.util.concurrent.atomic.AtomicInteger(1)

        private inner class PendingDownload(
            val name: String,
            val uri: Uri,
            val stream: java.io.OutputStream,
            val totalBytes: Long
        ) {
            var writtenBytes: Long = 0L
        }

        @JavascriptInterface
        fun begin(name: String, mime: String, size: Long): Int {
            return try {
                // Nama asli dipertahankan; hanya dibersihkan dari karakter terlarang.
                val safeName = sanitizeName(name)
                val safeMime = mime.ifBlank { "application/octet-stream" }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, safeMime)
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/MasMuse"
                    )
                    if (size > 0) put(MediaStore.MediaColumns.SIZE, size)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return -1
                val stream = resolver.openOutputStream(uri) ?: return -1
                val id = nextId.getAndIncrement()
                openStreams[id] = PendingDownload(safeName, uri, stream, size)
                notifier.progress(
                    DownloadNotifier.notificationIdFor(id),
                    safeName,
                    0L,
                    size
                )
                id
            } catch (e: Exception) {
                runOnUiThread { toast("Gagal menyimpan: ${e.message}") }
                -1
            }
        }

        @JavascriptInterface
        fun write(id: Int, base64Chunk: String) {
            val pending = openStreams[id] ?: return
            try {
                val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
                pending.stream.write(bytes)
                pending.writtenBytes += bytes.size
                notifier.progress(
                    DownloadNotifier.notificationIdFor(id),
                    pending.name,
                    pending.writtenBytes,
                    pending.totalBytes
                )
            } catch (e: Exception) {
                runOnUiThread { toast("Gagal menulis: ${e.message}") }
                end(id, false)
            }
        }

        @JavascriptInterface
        fun end(id: Int, success: Boolean) {
            val pending = openStreams.remove(id) ?: return
            val notificationId = DownloadNotifier.notificationIdFor(id)
            try {
                pending.stream.flush()
                pending.stream.close()
                if (!success) {
                    contentResolver.delete(pending.uri, null, null)
                    notifier.finish(notificationId, pending.name, null, false, "Unduhan dibatalkan")
                    runOnUiThread { toast("Download dibatalkan") }
                } else {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    contentResolver.update(pending.uri, values, null, null)
                    notifier.finish(notificationId, pending.name, pending.uri, true)
                    runOnUiThread { toast("Tersimpan di Download/MasMuse/${pending.name}") }
                }
            } catch (e: Exception) {
                notifier.finish(notificationId, pending.name, null, false, e.message)
                runOnUiThread { toast("Gagal menyimpan: ${e.message}") }
            }
        }

        /** Jalur cepat untuk `data:` URI yang sudah punya byte utuh di memori. */
        fun saveBytes(name: String, mime: String, bytes: ByteArray) {
            val safeName = sanitizeName(name)
            val notificationId = DownloadNotifier.notificationIdFor(nextId.getAndIncrement())
            try {
                notifier.progress(notificationId, safeName, 0L, bytes.size.toLong())
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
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
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                notifier.finish(notificationId, safeName, uri, true)
                toast("Tersimpan di Download/MasMuse/$safeName")
            } catch (e: Exception) {
                notifier.finish(notificationId, safeName, null, false, e.message)
                toast("Gagal menyimpan: ${e.message}")
            }
        }

        @JavascriptInterface
        fun failed(message: String) {
            runOnUiThread { toast("Download gagal: $message") }
        }

        /**
         * Hanya membuang karakter yang tidak sah untuk nama file dan memotong path,
         * selebihnya nama asli dari situs dipakai apa adanya.
         */
        private fun sanitizeName(raw: String): String =
            sanitizeFileName(raw).ifBlank { "unduhan_${System.currentTimeMillis()}" }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
