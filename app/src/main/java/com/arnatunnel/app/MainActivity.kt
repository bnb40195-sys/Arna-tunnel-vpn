package com.arnatunnel.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    private var pendingProtocol: String = "custom_sni"
    private var pendingServerHost: String = ""
    private var pendingServerPort: Int = 443
    private var pendingSniHost: String = ""
    private var pendingMode: String = "Custom SNI"
    private var pendingServerName: String = "Arna Server"
    private var pendingPreserveSni: Boolean = true
    private var pendingUsePayload: Boolean = false
    private var pendingPayloadText: String = ""
    private var pendingUseProxy: Boolean = false
    private var pendingProxyHost: String = ""
    private var pendingProxyPort: Int = 8080
    private var pendingDnsResolver: String = "1.1.1.1"
    private var pendingUdpForwarding: Boolean = true
    private var pendingDnsLeakProtection: Boolean = true
    private var pendingKillSwitch: Boolean = false
    private var pendingAllowInsecure: Boolean = true

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            launchNativeVpnService(ArnaVpnService.ACTION_START)
        } else {
            notifyWebVpnState("denied")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Proceed with VPN preparation regardless of notification grant
        prepareAndStartVpn()
    }

    inner class ArnaVpnBridge {
        @JavascriptInterface
        fun isAvailable(): Boolean = true

        @JavascriptInterface
        fun isConnected(): Boolean = ArnaVpnService.isRunning

        @JavascriptInterface
        fun getStatsJson(): String {
            return JSONObject().apply {
                put("connected", ArnaVpnService.isRunning)
                put("txBytes", ArnaVpnService.getTotalTxBytes())
                put("rxBytes", ArnaVpnService.getTotalRxBytes())
                put("serverName", ArnaVpnService.activeServerName)
                put("protocol", ArnaVpnService.activeProtocol)
                put("connectionMode", ArnaVpnService.activeMode)
                put("sniHost", ArnaVpnService.activeSniHost)
                put("serverPort", ArnaVpnService.activeServerPort)
                put("relayType", ArnaVpnService.activeRelayLabel)
            }.toString()
        }

        @JavascriptInterface
        fun connect(
            serverHost: String,
            serverPort: Int,
            sniHost: String,
            mode: String,
            serverName: String
        ) {
            pendingProtocol = "custom_sni"
            pendingServerHost = serverHost
            pendingServerPort = if (serverPort > 0) serverPort else 443
            pendingSniHost = sniHost
            pendingMode = mode.ifBlank { "Custom SNI" }
            pendingServerName = serverName.ifBlank { "Arna Server" }
            pendingUsePayload = mode.contains("Payload", ignoreCase = true)
            pendingUseProxy = false

            runOnUiThread {
                requestPermissionsAndStartVpn()
            }
        }

        @JavascriptInterface
        fun connectWithConfig(configJson: String) {
            parsePendingConfigJson(configJson)
            runOnUiThread {
                requestPermissionsAndStartVpn()
            }
        }

        @JavascriptInterface
        fun applyConfig(configJson: String) {
            parsePendingConfigJson(configJson)
            runOnUiThread {
                if (ArnaVpnService.isRunning) {
                    launchNativeVpnService(ArnaVpnService.ACTION_APPLY_CONFIG)
                }
            }
        }

        @JavascriptInterface
        fun disconnect() {
            runOnUiThread {
                if (ArnaVpnService.isRunning) {
                    val stopIntent = Intent(this@MainActivity, ArnaVpnService::class.java).apply {
                        action = ArnaVpnService.ACTION_STOP
                    }
                    startService(stopIntent)
                }
                notifyWebVpnState("disconnected")
            }
        }
    }

    private fun parsePendingConfigJson(configJson: String) {
        try {
            val obj = JSONObject(configJson)
            pendingProtocol = obj.optString("protocol", "custom_sni").ifBlank { "custom_sni" }
            pendingMode = obj.optString("connectionMode", "Custom SNI").ifBlank { "Custom SNI" }
            pendingServerName = obj.optString("serverName", "Arna Server").ifBlank { "Arna Server" }
            pendingServerHost = obj.optString("serverHost", "")
            val p = obj.optInt("serverPort", 443)
            pendingServerPort = if (p in 1..65535) p else 443
            pendingSniHost = obj.optString("sniHost", "")
            pendingPreserveSni = obj.optBoolean("preserveSni", true)
            pendingUsePayload = obj.optBoolean("usePayload", false)
            pendingPayloadText = obj.optString("payloadText", "")
            pendingUseProxy = obj.optBoolean("useProxy", false)
            pendingProxyHost = obj.optString("proxyHost", "")
            val pp = obj.optInt("proxyPort", 8080)
            pendingProxyPort = if (pp in 1..65535) pp else 8080
            pendingDnsResolver = obj.optString("dnsResolver", "1.1.1.1").ifBlank { "1.1.1.1" }
            pendingUdpForwarding = obj.optBoolean("udpForwarding", true)
            pendingDnsLeakProtection = obj.optBoolean("dnsLeakProtection", true)
            pendingKillSwitch = obj.optBoolean("killSwitch", false)
            pendingAllowInsecure = obj.optBoolean("allowInsecure", true)
        } catch (_: Exception) {
        }
    }

    private fun requestPermissionsAndStartVpn() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this@MainActivity,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            prepareAndStartVpn()
        }
    }

    private fun prepareAndStartVpn() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            launchNativeVpnService(ArnaVpnService.ACTION_START)
        }
    }

    private fun launchNativeVpnService(serviceAction: String) {
        val startIntent = Intent(this, ArnaVpnService::class.java).apply {
            action = serviceAction
            putExtra(ArnaVpnService.EXTRA_PROTOCOL, pendingProtocol)
            putExtra(ArnaVpnService.EXTRA_SERVER_HOST, pendingServerHost)
            putExtra(ArnaVpnService.EXTRA_SERVER_PORT, pendingServerPort)
            putExtra(ArnaVpnService.EXTRA_SNI_HOST, pendingSniHost)
            putExtra(ArnaVpnService.EXTRA_MODE, pendingMode)
            putExtra(ArnaVpnService.EXTRA_SERVER_NAME, pendingServerName)
            putExtra(ArnaVpnService.EXTRA_PRESERVE_SNI, pendingPreserveSni)
            putExtra(ArnaVpnService.EXTRA_USE_PAYLOAD, pendingUsePayload)
            putExtra(ArnaVpnService.EXTRA_PAYLOAD, pendingPayloadText)
            putExtra(ArnaVpnService.EXTRA_USE_PROXY, pendingUseProxy)
            putExtra(ArnaVpnService.EXTRA_PROXY_HOST, pendingProxyHost)
            putExtra(ArnaVpnService.EXTRA_PROXY_PORT, pendingProxyPort)
            putExtra(ArnaVpnService.EXTRA_DNS_SERVER, pendingDnsResolver)
            putExtra(ArnaVpnService.EXTRA_UDP_FORWARDING, pendingUdpForwarding)
            putExtra(ArnaVpnService.EXTRA_DNS_LEAK_PROTECTION, pendingDnsLeakProtection)
            putExtra(ArnaVpnService.EXTRA_KILL_SWITCH, pendingKillSwitch)
            putExtra(ArnaVpnService.EXTRA_ALLOW_INSECURE, pendingAllowInsecure)
        }
        ContextCompat.startForegroundService(this, startIntent)
    }

    private fun notifyWebVpnState(state: String) {
        val tx = ArnaVpnService.getTotalTxBytes()
        val rx = ArnaVpnService.getTotalRxBytes()
        if (::webView.isInitialized) {
            webView.post {
                webView.evaluateJavascript(
                    "window.onArnaNativeVpnStateChanged && window.onArnaNativeVpnStateChanged('$state', $tx, $rx);",
                    null
                )
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        webView.addJavascriptInterface(ArnaVpnBridge(), "ArnaAndroidVpn")
        ArnaVpnService.stateListener = { state ->
            notifyWebVpnState(state)
        }
        webView.webChromeClient = WebChromeClient()

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url
                val direct = assetLoader.shouldInterceptRequest(url)
                if (direct != null) return direct

                if (url.host == "appassets.androidplatform.net") {
                    val path = url.path ?: return null
                    if (!path.startsWith("/assets/www/")) {
                        val normalized = path.removePrefix("/")
                        val fallbackUri = Uri.parse("https://appassets.androidplatform.net/assets/www/$normalized")
                        return assetLoader.shouldInterceptRequest(fallbackUri)
                    }
                }
                return null
            }
        }

        val hasBundledAssets = try {
            assets.list("www")?.contains("index.html") == true
        } catch (_: Exception) {
            false
        }

        if (hasBundledAssets) {
            webView.loadUrl("https://appassets.androidplatform.net/assets/www/index.html")
        } else {
            webView.loadUrl("http://10.0.2.2:3000/")
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )
    }

    override fun onResume() {
        super.onResume()
        ArnaVpnService.stateListener = { state ->
            notifyWebVpnState(state)
        }
        if (::webView.isInitialized) {
            val state = if (ArnaVpnService.isRunning) "connected" else "disconnected"
            notifyWebVpnState(state)
        }
    }

    override fun onDestroy() {
        ArnaVpnService.stateListener = null
        super.onDestroy()
    }
}
