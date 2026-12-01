package com.luisc.michi

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import org.json.JSONObject
import java.io.File

// Michi — o caminho dos hábitos.
// The whole app lives in index.html (ios/Michi/Web); this shell shows it full screen,
// keeps the data safe on the phone, hands share images to Android and handles Back.

class MainActivity : ComponentActivity() {

    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        sendRemPerm()
    }

    private fun sendRemPerm() {
        val ok = Reminders.canNotify(this)
        runOnUiThread { try { web.evaluateJavascript("window.michiRemPerm&&window.michiRemPerm($ok)", null) } catch (_: Exception) {} }
    }

    private lateinit var root: FrameLayout
    private lateinit var web: WebView

    private val host = "appassets.androidplatform.net"
    private val startUrl = "https://$host/assets/index.html"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        root = FrameLayout(this)
        root.setBackgroundColor(getColor(R.color.launch_bg))

        web = WebView(this)
        web.setBackgroundColor(Color.TRANSPARENT)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.isHapticFeedbackEnabled = false
        // Long press belongs to the mandala; only text fields (Backup) keep copy/paste.
        web.setOnLongClickListener { web.hitTestResult.type != WebView.HitTestResult.EDIT_TEXT_TYPE }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            textZoom = 100
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
        }

        web.addJavascriptInterface(Bridge(), "MichiAndroid")

        val loader = WebViewAssetLoader.Builder()
            .setDomain(host)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                pushPro()
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == host) return false
                // links to the outside world open in the browser
                try { startActivity(Intent(Intent.ACTION_VIEW, url)) } catch (_: Exception) {}
                return true
            }
        }

        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Keep the page clear of the status bar, camera cut-out, navigation bar and keyboard;
        // the bars themselves show the theme's background (set from the page via bars()).
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.michiBack&&window.michiBack())===true") { res ->
                    if (res != "true") moveTaskToBack(true)
                }
            }
        })

        setupBilling()

        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        if (web.url == null) web.loadUrl(startUrl)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() { super.onResume(); web.onResume() }
    override fun onPause() { web.onPause(); super.onPause() }
    override fun onDestroy() {
        try { billing?.endConnection() } catch (_: Exception) {}
        web.destroy(); super.onDestroy()
    }

    // ---------- Michi completo: 15-day trial, then a one-time unlock through Google Play ----------

    private val productId = "michi_completo"
    private var billing: BillingClient? = null
    private var product: ProductDetails? = null
    private var pageReady = false
    private val prefs by lazy { getSharedPreferences("michi", MODE_PRIVATE) }

    private val firstInstall: Long by lazy { readFirstInstall() }

    @Suppress("DEPRECATION")
    private fun readFirstInstall(): Long =
        try { packageManager.getPackageInfo(packageName, 0).firstInstallTime }
        catch (_: Exception) { System.currentTimeMillis() }

    private fun proJson(msg: String? = null, fresh: Boolean = false): String = JSONObject().apply {
        put("billing", true)
        put("owned", prefs.getBoolean("owned", false))
        put("price", prefs.getString("price", "") ?: "")
        put("first", firstInstall)
        if (msg != null) put("msg", msg)
        if (fresh) put("fresh", true)
    }.toString()

    private fun pushPro(msg: String? = null, fresh: Boolean = false) {
        if (!pageReady) return
        val js = "window.michiPro&&window.michiPro(" + JSONObject.quote(proJson(msg, fresh)) + ")"
        runOnUiThread { try { web.evaluateJavascript(js, null) } catch (_: Exception) {} }
    }

    private val purchasesListener = PurchasesUpdatedListener { result, purchases ->
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> handlePurchases(purchases.orEmpty(), fresh = true, reportNone = false)
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> queryOwned(reportNone = false, fresh = true)
            BillingClient.BillingResponseCode.USER_CANCELED -> {}
            else -> pushPro("proErr")
        }
    }

    private fun setupBilling() {
        val client = BillingClient.newBuilder(this)
            .setListener(purchasesListener)
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
        billing = client
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode != BillingClient.BillingResponseCode.OK) return
                loadProduct(null)
                queryOwned(reportNone = false, fresh = false)
            }
            override fun onBillingServiceDisconnected() {}
        })
    }

    private fun loadProduct(then: (() -> Unit)?) {
        val client = billing ?: return
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(productId)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        )).build()
        client.queryProductDetailsAsync(params) { result, details ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val pd = details.productDetailsList.firstOrNull()
                if (pd != null) {
                    product = pd
                    @Suppress("DEPRECATION")
                    val price = pd.oneTimePurchaseOfferDetails?.formattedPrice
                    if (!price.isNullOrBlank()) prefs.edit().putString("price", price).apply()
                    pushPro()
                }
            }
            then?.invoke()
        }
    }

    private fun queryOwned(reportNone: Boolean, fresh: Boolean) {
        val client = billing ?: run { if (reportNone) pushPro("proNoStore"); return }
        client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                if (reportNone) pushPro("proNoStore")
                return@queryPurchasesAsync
            }
            handlePurchases(purchases, fresh, reportNone)
        }
    }

    private fun handlePurchases(purchases: List<Purchase>, fresh: Boolean, reportNone: Boolean) {
        val mine = purchases.filter { it.products.contains(productId) }
        val bought = mine.firstOrNull { it.purchaseState == Purchase.PurchaseState.PURCHASED }
        when {
            bought != null -> {
                val wasOwned = prefs.getBoolean("owned", false)
                prefs.edit().putBoolean("owned", true).apply()
                if (!bought.isAcknowledged) {
                    billing?.acknowledgePurchase(
                        AcknowledgePurchaseParams.newBuilder().setPurchaseToken(bought.purchaseToken).build()
                    ) { }
                }
                pushPro(fresh = fresh || !wasOwned)
            }
            mine.any { it.purchaseState == Purchase.PurchaseState.PENDING } -> pushPro("proPending")
            else -> {
                // refunded or never bought: the store is the source of truth once it answers
                if (!fresh) prefs.edit().putBoolean("owned", false).apply()
                pushPro(if (reportNone) "proNone" else null)
            }
        }
    }

    private fun startPurchase() {
        val client = billing
        if (client == null || !client.isReady) { pushPro("proNoStore"); return }
        val go = {
            val pd = product
            if (pd == null) pushPro("proNoStore")
            else runOnUiThread {
                val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(pd).build()
                )).build()
                val r = client.launchBillingFlow(this, params)
                if (r.responseCode != BillingClient.BillingResponseCode.OK &&
                    r.responseCode != BillingClient.BillingResponseCode.USER_CANCELED) pushPro("proErr")
            }
        }
        if (product == null) loadProduct { go() } else go()
    }

    /** Saved data lives in a file, so it survives even if the web view's own storage is cleared. */
    private val stateFile: File get() = File(filesDir, "michi-state.json")
    private val lock = Any()

    inner class Bridge {
        @JavascriptInterface
        fun load(): String = synchronized(lock) {
            try { if (stateFile.exists()) stateFile.readText() else "" } catch (_: Exception) { "" }
        }

        @JavascriptInterface
        fun save(text: String?) {
            synchronized(lock) {
                try {
                    if (text.isNullOrEmpty()) { stateFile.delete(); return }
                    val tmp = File(filesDir, "michi-state.json.tmp")
                    tmp.writeText(text)
                    if (!tmp.renameTo(stateFile)) { stateFile.writeText(text); tmp.delete() }
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun share(dataUrl: String?) {
            try {
                val b64 = dataUrl?.substringAfter("base64,", "") ?: return
                if (b64.isEmpty()) return
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val dir = File(cacheDir, "share").apply { mkdirs() }
                val file = File(dir, "michi.png")
                file.writeBytes(bytes)
                val uri: Uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri(null, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runOnUiThread { startActivity(Intent.createChooser(send, null)) }
            } catch (_: Exception) {}
        }

        /** Daily reminders: the page sends the plan for the next days. */
        @JavascriptInterface
        fun setReminders(json: String?) {
            if (json != null) Reminders.schedule(applicationContext, json)
        }

        /** Ask for permission to show notifications (Android 13+), then tell the page. */
        @JavascriptInterface
        fun remPermission() {
            Reminders.ensureChannel(applicationContext)
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
            } else sendRemPerm()
        }

        /** Purchase state for the page (Michi completo). */
        @JavascriptInterface
        fun proInfo(): String = proJson()

        @JavascriptInterface
        fun proBuy() { startPurchase() }

        @JavascriptInterface
        fun proRestore() { queryOwned(reportNone = true, fresh = false) }

        /** Status and navigation bars take the theme's background; icons dark on light themes. */
        @JavascriptInterface
        fun bars(color: String?, dark: Boolean) {
            runOnUiThread {
                try {
                    if (!color.isNullOrBlank()) root.setBackgroundColor(Color.parseColor(color))
                    WindowCompat.getInsetsController(window, root).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                } catch (_: Exception) {}
            }
        }
    }
}
