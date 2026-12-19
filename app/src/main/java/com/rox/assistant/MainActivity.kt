package com.rox.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.SearchManager
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Rox host activity: shows assets/index.html in a WebView and exposes the phone to it as window.RoxNative.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        @Volatile var instance: MainActivity? = null
        @Volatile var inForeground = false
        private const val TAG = "RoxMain"
        /** WhatsApp needs a country code. Used when a saved contact number has none (91 = India). */
        private const val DEFAULT_CC = "91"
        private val PHONE_RE = Regex("^[+\\d\\s()-]{5,}$")

        private val ALIASES: Map<String, String> = mapOf(
            "youtube" to "com.google.android.youtube", "यूट्यूब" to "com.google.android.youtube", "yt" to "com.google.android.youtube",
            "ytmusic" to "com.google.android.apps.youtube.music", "youtubemusic" to "com.google.android.apps.youtube.music",
            "whatsapp" to "com.whatsapp", "व्हाट्सएप" to "com.whatsapp", "वॉट्सऐप" to "com.whatsapp", "व्हाट्सऐप" to "com.whatsapp", "whatsappbusiness" to "com.whatsapp.w4b",
            "instagram" to "com.instagram.android", "इंस्टाग्राम" to "com.instagram.android", "insta" to "com.instagram.android",
            "chrome" to "com.android.chrome", "क्रोम" to "com.android.chrome", "browser" to "com.android.chrome",
            "maps" to "com.google.android.apps.maps", "googlemaps" to "com.google.android.apps.maps", "मैप्स" to "com.google.android.apps.maps",
            "gmail" to "com.google.android.gm", "जीमेल" to "com.google.android.gm",
            "photos" to "com.google.android.apps.photos", "googlephotos" to "com.google.android.apps.photos", "gallery" to "com.google.android.apps.photos", "गैलरी" to "com.google.android.apps.photos",
            "playstore" to "com.android.vending", "googleplay" to "com.android.vending", "प्लेस्टोर" to "com.android.vending", "प्लेस्टोर" to "com.android.vending", "store" to "com.android.vending",
            "spotify" to "com.spotify.music", "telegram" to "org.telegram.messenger", "facebook" to "com.facebook.katana", "फेसबुक" to "com.facebook.katana",
            "messenger" to "com.facebook.orca", "snapchat" to "com.snapchat.android", "x" to "com.twitter.android", "twitter" to "com.twitter.android",
            "chatgpt" to "com.openai.chatgpt", "gemini" to "com.google.android.apps.bard", "claude" to "com.anthropic.claude",
            "discord" to "com.discord", "netflix" to "com.netflix.mediaclient", "hotstar" to "in.startv.hotstar", "jiohotstar" to "in.startv.hotstar",
            "phonepe" to "com.phonepe.app", "फोनपे" to "com.phonepe.app", "gpay" to "com.google.android.apps.nbu.paisa.user", "googlepay" to "com.google.android.apps.nbu.paisa.user",
            "paytm" to "net.one97.paytm", "amazon" to "in.amazon.mShop.android.shopping", "flipkart" to "com.flipkart.android",
            "clock" to "com.google.android.deskclock", "घड़ी" to "com.google.android.deskclock", "calculator" to "com.google.android.calculator", "कैलकुलेटर" to "com.google.android.calculator",
            "contacts" to "com.google.android.contacts", "कॉन्टैक्ट्स" to "com.google.android.contacts", "messages" to "com.google.android.apps.messaging", "drive" to "com.google.android.apps.docs",
            "meet" to "com.google.android.apps.tachyon", "linkedin" to "com.linkedin.android", "zomato" to "com.application.zomato", "swiggy" to "in.swiggy.android",
            "uber" to "com.ubercab", "ola" to "com.olacabs.customer", "pinterest" to "com.pinterest", "reddit" to "com.reddit.frontpage", "files" to "com.google.android.apps.nbu.files"
        )
    }

    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermission: PermissionRequest? = null
    private var pendingGeo: Pair<String, GeolocationPermissions.Callback>? = null
    private var dictation: SpeechRecognizer? = null

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pendingWebPermission?.let { req ->
            val ok = ArrayList<String>()
            for (r in req.resources) {
                if (r == PermissionRequest.RESOURCE_AUDIO_CAPTURE && has(Manifest.permission.RECORD_AUDIO)) ok.add(r)
                if (r == PermissionRequest.RESOURCE_VIDEO_CAPTURE && has(Manifest.permission.CAMERA)) ok.add(r)
            }
            if (ok.isEmpty()) req.deny() else req.grant(ok.toTypedArray())
            pendingWebPermission = null
        }
        pendingGeo?.let { (origin, cb) ->
            cb.invoke(origin, has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION), false)
            pendingGeo = null
        }
        startKeepAlive()
    }

    private val fileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val cb = filePathCallback
        filePathCallback = null
        val data = r.data
        val uris = if (r.resultCode == RESULT_OK && data != null) WebChromeClient.FileChooserParams.parseResult(r.resultCode, data) else null
        cb?.onReceiveValue(uris)
    }

    // ------------------------------------------------------------------ lifecycle

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        val root = FrameLayout(this)
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        setupWebView()
        requestStartupPermissions()
        listenClipboard()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }   // keep Rox alive in the background
        })
        web.loadUrl("file:///android_asset/index.html")
    }

    override fun onStart() {
        super.onStart()
        inForeground = true
        RoxForegroundService.instance?.setAppForeground(true)
    }

    override fun onStop() {
        inForeground = false
        RoxForegroundService.instance?.setAppForeground(false)
        super.onStop()
    }

    // NOTE: we deliberately never call web.onPause(): the voice session keeps running while you use other apps.

    override fun onDestroy() {
        if (instance === this) instance = null
        dictation?.destroy()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ helpers

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun toast(m: String) = main.post { Toast.makeText(applicationContext, m, Toast.LENGTH_SHORT).show() }

    fun js(code: String) {
        main.post { if (::web.isInitialized) web.evaluateJavascript(code, null) }
    }

    private fun <T> onMain(default: T, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val ref = AtomicReference<T>(default)
        val latch = CountDownLatch(1)
        main.post { try { ref.set(block()) } finally { latch.countDown() } }
        latch.await(2, TimeUnit.SECONDS)
        return ref.get()
    }

    private fun requestStartupPermissions() {
        val want = ArrayList<String>()
        want.add(Manifest.permission.RECORD_AUDIO)
        want.add(Manifest.permission.CAMERA)
        want.add(Manifest.permission.READ_CONTACTS)
        want.add(Manifest.permission.CALL_PHONE)
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 31) want.add(Manifest.permission.BLUETOOTH_CONNECT)
        val missing = want.filter { !has(it) }
        if (missing.isEmpty()) startKeepAlive() else permLauncher.launch(missing.toTypedArray())
    }

    fun startKeepAlive() {
        if (!has(Manifest.permission.RECORD_AUDIO)) return
        try { ContextCompat.startForegroundService(this, Intent(this, RoxForegroundService::class.java)) } catch (e: Exception) { Log.w(TAG, "keep-alive: ${e.message}") }
    }

    private fun listenClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.addPrimaryClipChangedListener {
            try {
                val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
                if (!t.isNullOrBlank()) js("window.onRoxClip&&window.onRoxClip(${JSONObject.quote(t)})")
            } catch (e: Exception) { /* Android 10+ blocks background clipboard reads */ }
        }
    }

    // ------------------------------------------------------------------ WebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            allowContentAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
            setSupportZoom(false)
            userAgentString = userAgentString + " RoxApp/2.0"
        }
        web.addJavascriptInterface(RoxBridge(), "RoxNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.scheme == "file") return false
                return openExternal(u.toString())
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val need = ArrayList<String>()
                    for (r in request.resources) {
                        if (r == PermissionRequest.RESOURCE_AUDIO_CAPTURE) need.add(Manifest.permission.RECORD_AUDIO)
                        if (r == PermissionRequest.RESOURCE_VIDEO_CAPTURE) need.add(Manifest.permission.CAMERA)
                    }
                    val missing = need.filter { !has(it) }
                    if (missing.isEmpty()) request.grant(request.resources)
                    else { pendingWebPermission = request; permLauncher.launch(missing.toTypedArray()) }
                }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                runOnUiThread {
                    if (has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)) callback.invoke(origin, true, false)
                    else { pendingGeo = origin to callback; permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
                }
            }

            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = cb
                return try { fileLauncher.launch(params.createIntent()); true } catch (e: Exception) { filePathCallback = null; false }
            }
        }
    }

    private fun openExternal(url: String): Boolean {
        try {
            val isIntent = url.startsWith("intent:")
            val intent = if (isIntent) Intent.parseUri(url, Intent.URI_INTENT_SCHEME).apply {
                addCategory(Intent.CATEGORY_BROWSABLE); component = null; selector = null
            } else Intent(Intent.ACTION_VIEW, Uri.parse(url))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                val fb = if (isIntent) intent.getStringExtra("browser_fallback_url") else null
                if (fb != null) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fb)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else toast("No app can open this")
            }
        } catch (e: Exception) { Log.w(TAG, "openExternal: ${e.message}") }
        return true
    }

    /** Starts an activity even when Rox is in the background (accessibility service context / overlay permission). */
    private fun startFromBest(i: Intent): Boolean {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            if (inForeground) startActivity(i) else (RoxAccessibilityService.instance ?: this).startActivity(i)
            true
        } catch (e: Exception) {
            try { startActivity(i); true } catch (e2: Exception) { Log.w(TAG, "start: ${e2.message}"); false }
        }
    }

    // ------------------------------------------------------------------ contacts / apps

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\\u0900-\\u097F]"), "")

    private fun findNumber(name: String): Pair<String, String>? {
        if (!has(Manifest.permission.READ_CONTACTS)) return null
        val q = name.trim()
        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$q%"), null
        )?.use { c ->
            var best: Pair<String, String>? = null
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                if (n.equals(q, ignoreCase = true)) return n to num
                if (best == null) best = n to num
            }
            return best
        }
        return null
    }

    private fun findByLabel(name: String): String? {
        val n = norm(name)
        if (n.length < 2) return null
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        var best: String? = null
        var bestScore = 0
        for (ri in packageManager.queryIntentActivities(q, 0)) {
            val label = norm(ri.loadLabel(packageManager).toString())
            val score = when {
                label == n -> 3
                label.startsWith(n) || n.startsWith(label) && label.length >= 3 -> 2
                label.contains(n) || (label.length >= 3 && n.contains(label)) -> 1
                else -> 0
            }
            if (score > bestScore) { bestScore = score; best = ri.activityInfo.packageName }
        }
        return best
    }

    private fun specialIntent(n: String): Intent? = when (n) {
        "settings", "सेटिंग", "सेटिंग्स", "setting" -> Intent(Settings.ACTION_SETTINGS)
        "camera", "कैमरा" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        "phone", "dialer", "फोन", "डायलर" -> Intent(Intent.ACTION_DIAL)
        else -> null
    }

    // ------------------------------------------------------------------ the bridge (window.RoxNative)

    inner class RoxBridge {

        private fun svc(block: (RoxAccessibilityService) -> String): String {
            val s = RoxAccessibilityService.instance ?: return "Accessibility is off. Turn on Rox in Accessibility settings."
            return try { block(s) } catch (e: Exception) { "Error: ${e.message}" }
        }

        // ---- accessibility
        @JavascriptInterface fun isAccessibilityEnabled(): Boolean = RoxAccessibilityService.instance != null
        @JavascriptInterface fun openAccessibilitySettings() { startFromBest(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        @JavascriptInterface fun readScreen(): String = svc { it.readScreen() }
        @JavascriptInterface fun tapText(text: String): String = svc { it.tapText(text) }
        @JavascriptInterface fun typeText(text: String): String = svc { it.typeText(text) }
        @JavascriptInterface fun scroll(dir: String): String = svc { it.scroll(dir) }
        @JavascriptInterface fun globalAction(key: String): String = svc { it.globalAction(key) }
        @JavascriptInterface fun nextVideo(): String = svc { it.nextVideo() }
        @JavascriptInterface fun previousVideo(): String = svc { it.previousVideo() }

        // ---- apps
        @JavascriptInterface
        fun launchApp(name: String, pkgIn: String): String {
            val n = norm(name)
            specialIntent(n)?.let { return if (startFromBest(it)) "Opening $name." else "Could not open $name." }
            val pkg = if (pkgIn.isNotBlank()) pkgIn else (ALIASES[n] ?: findByLabel(name))
                ?: return "I could not find an app called $name. Say 'install $name' and I will open the Play Store."
            val intent = packageManager.getLaunchIntentForPackage(pkg)
                ?: return "$name is not installed. Say 'install $name' and I will open the Play Store."
            return if (startFromBest(intent)) "Opening $name." else "Android blocked opening $name. Allow 'Display over other apps' for Rox."
        }

        @JavascriptInterface
        fun installApp(name: String): String {
            val pkg = ALIASES[norm(name)]
            val uri = if (pkg != null) Uri.parse("market://details?id=$pkg") else Uri.parse("market://search?q=${Uri.encode(name)}&c=apps")
            val i = Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending")
            if (!startFromBest(i)) startFromBest(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=${Uri.encode(name)}&c=apps")))
            val s = RoxAccessibilityService.instance
            if (s != null && pkg != null) { s.clickInstallWhenReady(); return "Opening the Play Store to install $name." }
            return if (pkg != null) "Opened $name in the Play Store. Press Install." else "Opened Play Store search for $name. Tell me which result to open."
        }

        @JavascriptInterface
        fun playYo
