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
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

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

        @JavascriptInterface
        fun openExternalUrl(url: String) {
            val trimmed = url.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true) &&
                !trimmed.startsWith("http://", ignoreCase = true)
            ) {
                return
            }
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                }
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
                if (url.host == "appassets.androidplatform.net" && url.path == "/api/web-proxy") {
                    return handleNativeWebProxy(url)
                }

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

    private fun isAllowedProxyHost(host: String): Boolean {
        val clean = host.lowercase().removePrefix("www.")
        val allowed = listOf(
            "vpnjantit.com", "sshocean.com", "sshkit.com", "sshs8.com", "cybertunnel.org",
            "fastssh.com", "mytunneling.com", "globalssh.net", "jagoanssh.com", "lionssh.com",
            "opentunnel.net", "akunssh.net", "finessh.com", "cyberssh.com", "createssh.com",
            "howdy.id", "sshmax.net", "vpnsplit.com", "bestv2ray.com", "sshstores.net",
            "freevpn.us", "check-host.net", "ping.pe", "dnschecker.org", "sslshopper.com",
            "bgp.he.net", "yougetsignal.com", "mxtoolbox.com", "radar.cloudflare.com"
        )
        return allowed.any { clean == it || clean.endsWith(".$it") }
    }

    private fun handleNativeWebProxy(requestUri: Uri): WebResourceResponse {
        val rawUrl = requestUri.getQueryParameter("url").orEmpty().trim()
        val lite = requestUri.getQueryParameter("lite") != "0"
        val vpnActive = requestUri.getQueryParameter("vpn") == "1"

        val parsed = try {
            Uri.parse(rawUrl)
        } catch (_: Exception) {
            null
        }
        val scheme = parsed?.scheme?.lowercase().orEmpty()
        val host = parsed?.host.orEmpty()
        if (parsed == null || (scheme != "http" && scheme != "https") || !isAllowedProxyHost(host)) {
            val blocked = "<html><body style='background:#070b14;color:#e2e8f0;font-family:sans-serif;padding:24px;'>Invalid or blocked URL</body></html>"
            return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(blocked.toByteArray(StandardCharsets.UTF_8)))
        }

        return try {
            var currentUrl = rawUrl
            var conn: HttpURLConnection? = null
            for (hop in 0..4) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 12000
                    readTimeout = 12000
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                    )
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    setRequestProperty("Accept-Language", "ar,en-US;q=0.9,en;q=0.8")
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) {
                        conn = c
                        break
                    }
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    continue
                }
                conn = c
                break
            }

            val finalConn = conn ?: throw IllegalStateException("No upstream connection")
            val statusCode = finalConn.responseCode
            val contentTypeHeader = finalConn.contentType ?: "text/html; charset=utf-8"
            val stream = if (statusCode >= 400) finalConn.errorStream else finalConn.inputStream
            val rawBytes = stream?.readBytes() ?: ByteArray(0)
            finalConn.disconnect()

            if (!contentTypeHeader.contains("text/html", ignoreCase = true) &&
                !contentTypeHeader.contains("application/xhtml+xml", ignoreCase = true)
            ) {
                val mime = contentTypeHeader.substringBefore(";").trim().ifBlank { "application/octet-stream" }
                return WebResourceResponse(mime, "UTF-8", ByteArrayInputStream(rawBytes))
            }

            var html = String(rawBytes, StandardCharsets.UTF_8)
            html = html
                .replace(Regex("<meta[^>]+http-equiv=[\"']?Content-Security-Policy[\"']?[^>]*>", RegexOption.IGNORE_CASE), "")
                .replace(
                    Regex(
                        "<script\\b[^>]*>[\\s\\S]*?(?:document\\.documentElement\\.style\\.display\\s*=\\s*[\"']none[\"']|\\(window\\.top\\s*\\|\\|\\s*window\\)\\.location\\.replace)[\\s\\S]*?</script>",
                        RegexOption.IGNORE_CASE
                    ),
                    ""
                )

            if (lite) {
                html = html
                    .replace(
                        Regex(
                            "<script[^>]+(?:googlesyndication|doubleclick|googletagmanager|google-analytics|adsterra|popads|propellerads|mgid|taboola|facebook\\.net)[^>]*>[\\s\\S]*?</script>",
                            RegexOption.IGNORE_CASE
                        ),
                        ""
                    )
                    .replace(Regex("<ins[^>]+adsbygoogle[^>]*>[\\s\\S]*?</ins>", RegexOption.IGNORE_CASE), "")
            }

            val safeBase = currentUrl.replace("\"", "&quot;")
            val jsonUrl = JSONObject.quote(currentUrl)
            val liteStr = if (lite) "1" else "0"
            val vpnStr = if (vpnActive) "1" else "0"
            val injection = """
                <base href="$safeBase" target="_self" />
                <style id="arna-proxy-fix">
                  html, body { display: block !important; visibility: visible !important; opacity: 1 !important; overflow: auto !important; }
                  .adb-wall, #vj-adb { display: none !important; }
                </style>
                <script>
                  (function() {
                    var currentUrl = $jsonUrl;
                    window.VJ = Object.assign(window.VJ || {}, { adb: 'off', banner: 0 });
                    try {
                      document.documentElement.style.display = '';
                      window.parent.postMessage({ type: 'ARNA_WEBVIEW_URL', url: currentUrl }, '*');
                    } catch (e) {}
                    document.addEventListener('click', function(ev) {
                      var el = ev.target;
                      while (el && el.tagName !== 'A') el = el.parentElement;
                      if (!el || !el.getAttribute) return;
                      var href = el.getAttribute('href');
                      if (!href || href.startsWith('#') || href.startsWith('javascript:') || href.startsWith('mailto:')) return;
                      try {
                        var resolved = new URL(href, currentUrl).toString();
                        if (resolved.indexOf('http://') === 0 || resolved.indexOf('https://') === 0) {
                          ev.preventDefault();
                          window.location.href = '/api/web-proxy?url=' + encodeURIComponent(resolved) + '&lite=$liteStr&vpn=$vpnStr';
                        }
                      } catch (e) {}
                    }, true);
                  })();
                </script>
            """.trimIndent()

            val headRegex = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)
            val headMatch = headRegex.find(html)
            html = if (headMatch != null) {
                html.replaceRange(headMatch.range, "${headMatch.value}\n$injection")
            } else {
                "$injection\n$html"
            }

            val headers = mapOf(
                "Cache-Control" to "no-store",
                "Access-Control-Allow-Origin" to "*"
            )
            WebResourceResponse("text/html", "UTF-8", 200, "OK", headers, ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        } catch (err: Exception) {
            val safeErr = (err.message ?: "Connection failed").replace("<", "&lt;")
            val safeUrl = rawUrl.replace("<", "&lt;")
            val fallbackHtml = """
                <!DOCTYPE html><html dir="rtl" lang="ar"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <style>body{margin:0;padding:24px;background:#070b14;color:#e2e8f0;font-family:sans-serif;text-align:center}.card{max-width:420px;margin:24px auto;background:#0f172a;border:1px solid #1e293b;border-radius:20px;padding:20px}h2{color:#34d399;font-size:17px}p{color:#94a3b8;font-size:13px}.u{font-family:monospace;font-size:12px;color:#38bdf8;word-break:break-all;background:#020617;padding:8px;border-radius:10px}</style>
                </head><body><div class="card"><h2>تعذر فتح الموقع</h2><p>تعذر تحميل الصفحة ($safeErr). جرب الضغط على زر <b>مباشر</b> بالأعلى لفتح الموقع في المتصفح.</p><div class="u">$safeUrl</div></div></body></html>
            """.trimIndent()
            WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(fallbackHtml.toByteArray(StandardCharsets.UTF_8)))
        }
    }

    override fun onDestroy() {
        ArnaVpnService.stateListener = null
        super.onDestroy()
    }
}
