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
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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
    private var pendingAuthUser: String = ""
    private var pendingAuthPass: String = ""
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
                put("relayHost", ArnaVpnService.activeRelayHost)
                put("relayPort", ArnaVpnService.activeRelayPort)
                put("relayStatus", ArnaVpnService.activeRelayStatus)
                put("relayDetail", ArnaVpnService.activeRelayDetail)
                put("relayError", ArnaVpnService.lastRelayError)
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

        @JavascriptInterface
        fun runSpeedTest() {
            Thread(Runnable {
                executeNativeSpeedTest()
            }, "ArnaSpeedTest").apply {
                isDaemon = true
                start()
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
            pendingAuthUser = obj.optString("authUser", "")
            pendingAuthPass = obj.optString("authPass", "")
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
            putExtra(ArnaVpnService.EXTRA_AUTH_USER, pendingAuthUser)
            putExtra(ArnaVpnService.EXTRA_AUTH_PASS, pendingAuthPass)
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
                if (url.host == "appassets.androidplatform.net") {
                    when (url.path) {
                        "/api/web-proxy" -> return handleNativeWebProxy(url)
                        "/api/check-host" -> return handleNativeCheckHost(url)
                        "/api/speed-ping" -> return jsonWebResponse(
                            JSONObject().put("t", System.currentTimeMillis()).toString()
                        )
                    }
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

    private fun jsonWebResponse(json: String, statusCode: Int = 200): WebResourceResponse {
        val headers = mapOf(
            "Cache-Control" to "no-store",
            "Access-Control-Allow-Origin" to "*"
        )
        val reason = if (statusCode == 200) "OK" else "Error"
        return WebResourceResponse(
            "application/json",
            "UTF-8",
            statusCode,
            reason,
            headers,
            ByteArrayInputStream(json.toByteArray(StandardCharsets.UTF_8))
        )
    }

    private fun isPrivateOrLocalAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isSiteLocalAddress) {
            return true
        }
        val bytes = addr.address
        if (bytes.size == 4) {
            val a = bytes[0].toInt() and 0xFF
            val b = bytes[1].toInt() and 0xFF
            if (a == 0 || a == 10 || a == 127) return true
            if (a == 169 && b == 254) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
            if (a == 100 && b in 64..127) return true
            if (a >= 224) return true
        } else if (bytes.size == 16) {
            val first = bytes[0].toInt() and 0xFF
            if ((first and 0xFE) == 0xFC) return true // fc00::/7 unique local
        }
        return false
    }

    private fun isIpLiteral(value: String): Boolean {
        val v4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        return v4.matches(value) || value.contains(":")
    }

    private fun extractDnField(dn: String, key: String): String? {
        val parts = dn.split(",")
        val prefix = "$key="
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.startsWith(prefix, ignoreCase = true)) {
                return trimmed.substring(prefix.length).trim().trim('"').ifBlank { null }
            }
        }
        return null
    }

    private fun handleNativeCheckHost(requestUri: Uri): WebResourceResponse {
        val rawHost = requestUri.getQueryParameter("host").orEmpty().trim()
        val requestedPort = (requestUri.getQueryParameter("port")?.toIntOrNull() ?: 443).coerceIn(1, 65535)
        val rawMethod = requestUri.getQueryParameter("method").orEmpty().uppercase()
        val fetchMethod = if (rawMethod in listOf("GET", "HEAD", "OPTIONS")) rawMethod else "HEAD"

        if (rawHost.isEmpty()) {
            return jsonWebResponse(
                JSONObject().put("ok", false).put("error", "Missing host parameter").toString(),
                400
            )
        }

        val cleanHost = rawHost
            .replace(Regex("^https?://", RegexOption.IGNORE_CASE), "")
            .substringBefore("/")
            .substringBefore(":")
            .trim()

        val lowerHost = cleanHost.lowercase()
        if (cleanHost.isEmpty() ||
            lowerHost == "localhost" ||
            lowerHost.endsWith(".local") ||
            lowerHost.endsWith(".internal") ||
            lowerHost.endsWith(".localhost")
        ) {
            return jsonWebResponse(
                JSONObject()
                    .put("ok", false)
                    .put("host", cleanHost)
                    .put("error", "Blocked or invalid hostname")
                    .toString()
            )
        }

        return try {
            val dnsStart = System.currentTimeMillis()
            val resolvedAll = InetAddress.getAllByName(cleanHost)
            val dnsMs = (System.currentTimeMillis() - dnsStart).toInt()

            val ipv4List = mutableListOf<String>()
            val ipv6List = mutableListOf<String>()
            var targetAddr: InetAddress? = null
            for (addr in resolvedAll) {
                if (isPrivateOrLocalAddress(addr)) {
                    throw SecurityException("Resolved to private/internal IP")
                }
                if (targetAddr == null) targetAddr = addr
                val ipText = addr.hostAddress ?: continue
                if (addr is Inet4Address && !ipv4List.contains(ipText)) ipv4List.add(ipText)
                if (addr is Inet6Address && !ipv6List.contains(ipText)) ipv6List.add(ipText)
            }
            val finalTarget = targetAddr ?: throw IllegalStateException("DNS resolution returned no addresses")
            val targetIp = finalTarget.hostAddress ?: cleanHost

            // 1. TCP Port Probe
            val tcpObj = JSONObject()
            var tcpSock: Socket? = null
            val tcpStart = System.currentTimeMillis()
            try {
                tcpSock = Socket()
                tcpSock.connect(InetSocketAddress(finalTarget, requestedPort), 5000)
                val tcpLatency = (System.currentTimeMillis() - tcpStart).toInt()
                tcpSock.soTimeout = 250
                var banner: String? = null
                try {
                    val buf = ByteArray(128)
                    val read = tcpSock.getInputStream().read(buf)
                    if (read > 0) {
                        banner = String(buf, 0, read, StandardCharsets.UTF_8)
                            .replace(Regex("[\\r\\n]+"), " ")
                            .trim()
                            .take(120)
                            .ifBlank { null }
                    }
                } catch (_: Exception) {
                }
                tcpObj.put("connected", true)
                tcpObj.put("latencyMs", tcpLatency)
                tcpObj.put("banner", banner ?: JSONObject.NULL)
            } catch (e: Exception) {
                tcpObj.put("connected", false)
                tcpObj.put("latencyMs", (System.currentTimeMillis() - tcpStart).toInt())
                tcpObj.put("banner", JSONObject.NULL)
                tcpObj.put("error", e.message ?: "TCP connection failed")
            } finally {
                try {
                    tcpSock?.close()
                } catch (_: Exception) {
                }
            }

            // 2. TLS / SNI Handshake Probe
            val nonTlsPorts = setOf(21, 22, 53, 80, 1194, 3128, 8000, 8080)
            val tlsObj = JSONObject()
            val sanArray = JSONArray()
            if (requestedPort in nonTlsPorts) {
                tlsObj.put("connected", false)
                tlsObj.put("latencyMs", 0)
                tlsObj.put("protocol", JSONObject.NULL)
                tlsObj.put("cipherName", JSONObject.NULL)
                tlsObj.put("alpnProtocol", JSONObject.NULL)
                tlsObj.put("subjectCn", JSONObject.NULL)
                tlsObj.put("issuer", JSONObject.NULL)
                tlsObj.put("validTo", JSONObject.NULL)
                tlsObj.put("sanDomains", sanArray)
                tlsObj.put("error", "Plain TCP port (TLS skipped)")
            } else {
                var baseSock: Socket? = null
                var sslSock: SSLSocket? = null
                val tlsStart = System.currentTimeMillis()
                try {
                    val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                    })
                    val sc = SSLContext.getInstance("TLS")
                    sc.init(null, trustAll, SecureRandom())

                    baseSock = Socket()
                    baseSock.connect(InetSocketAddress(finalTarget, requestedPort), 6000)
                    baseSock.soTimeout = 6000
                    sslSock = sc.socketFactory.createSocket(baseSock, cleanHost, requestedPort, true) as SSLSocket
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !isIpLiteral(cleanHost)) {
                        val params = sslSock.sslParameters
                        params.serverNames = listOf(SNIHostName(cleanHost))
                        sslSock.sslParameters = params
                    }
                    sslSock.startHandshake()
                    val tlsLatency = (System.currentTimeMillis() - tlsStart).toInt()
                    val session = sslSock.session
                    var subjectCn: String? = null
                    var issuer: String? = null
                    var validTo: String? = null
                    val uniqueSans = LinkedHashSet<String>()
                    try {
                        val cert = session.peerCertificates.firstOrNull() as? X509Certificate
                        if (cert != null) {
                            subjectCn = extractDnField(cert.subjectX500Principal.name, "CN")
                            val issuerDn = cert.issuerX500Principal.name
                            issuer = extractDnField(issuerDn, "O") ?: extractDnField(issuerDn, "CN")
                            validTo = cert.notAfter?.toString()
                            val altNames = cert.subjectAlternativeNames
                            if (altNames != null) {
                                for (entry in altNames) {
                                    val type = entry.getOrNull(0) as? Int
                                    val value = entry.getOrNull(1) as? String
                                    if (type == 2 && !value.isNullOrBlank() && uniqueSans.size < 30) {
                                        uniqueSans.add(value.trim())
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                    for (d in uniqueSans) sanArray.put(d)

                    tlsObj.put("connected", true)
                    tlsObj.put("latencyMs", tlsLatency)
                    tlsObj.put("protocol", session.protocol ?: JSONObject.NULL)
                    tlsObj.put("cipherName", session.cipherSuite ?: JSONObject.NULL)
                    tlsObj.put("alpnProtocol", JSONObject.NULL)
                    tlsObj.put("subjectCn", subjectCn ?: JSONObject.NULL)
                    tlsObj.put("issuer", issuer ?: JSONObject.NULL)
                    tlsObj.put("validTo", validTo ?: JSONObject.NULL)
                    tlsObj.put("sanDomains", sanArray)
                } catch (e: Exception) {
                    tlsObj.put("connected", false)
                    tlsObj.put("latencyMs", (System.currentTimeMillis() - tlsStart).toInt())
                    tlsObj.put("protocol", JSONObject.NULL)
                    tlsObj.put("cipherName", JSONObject.NULL)
                    tlsObj.put("alpnProtocol", JSONObject.NULL)
                    tlsObj.put("subjectCn", JSONObject.NULL)
                    tlsObj.put("issuer", JSONObject.NULL)
                    tlsObj.put("validTo", JSONObject.NULL)
                    tlsObj.put("sanDomains", sanArray)
                    tlsObj.put("error", e.message ?: "TLS handshake failed")
                } finally {
                    try {
                        sslSock?.close()
                    } catch (_: Exception) {
                    }
                    try {
                        baseSock?.close()
                    } catch (_: Exception) {
                    }
                }
            }

            // 3. HTTP / CDN Headers Probe
            val httpObj = JSONObject()
            val hdrObj = JSONObject()
            var httpStatus: Int? = null
            var httpStatusText: String? = null
            var httpMs: Int? = null
            var cdnProvider = "Direct / Unknown Edge"
            val scheme = if (requestedPort == 80 || requestedPort == 8080) "http" else "https"
            var httpConn: HttpURLConnection? = null
            try {
                val hStart = System.currentTimeMillis()
                httpConn = (URL("$scheme://$cleanHost").openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = fetchMethod
                    connectTimeout = 6000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "ArnaTunnel-Diagnostics/2.0")
                }
                httpStatus = httpConn.responseCode
                httpStatusText = httpConn.responseMessage ?: ""
                httpMs = (System.currentTimeMillis() - hStart).toInt()
                val keys = listOf("server", "cf-ray", "cf-cache-status", "via", "x-cache", "content-type", "alt-svc", "x-served-by")
                for (k in keys) {
                    val v = httpConn.getHeaderField(k)
                    if (!v.isNullOrBlank()) hdrObj.put(k, v)
                }
                val srvHeader = httpConn.getHeaderField("server").orEmpty()
                val srvLower = srvHeader.lowercase()
                cdnProvider = when {
                    !httpConn.getHeaderField("cf-ray").isNullOrBlank() || srvLower.contains("cloudflare") -> "Cloudflare Edge"
                    !httpConn.getHeaderField("x-served-by").isNullOrBlank() || srvLower.contains("fastly") || srvLower.contains("varnish") -> "Fastly / Varnish CDN"
                    srvLower.contains("akamaighost") || !httpConn.getHeaderField("x-akamai-transformed").isNullOrBlank() -> "Akamai CDN"
                    !httpConn.getHeaderField("x-amz-cf-id").isNullOrBlank() || srvLower.contains("cloudfront") -> "AWS CloudFront"
                    srvLower.contains("gws") || srvLower.contains("sffe") || srvLower.contains("esf") -> "Google Global Edge"
                    srvHeader.isNotBlank() -> srvHeader
                    else -> "Direct / Unknown Edge"
                }
            } catch (_: Exception) {
            } finally {
                try {
                    httpConn?.disconnect()
                } catch (_: Exception) {
                }
            }

            val wsCapable =
                cdnProvider.contains("Cloudflare") ||
                    cdnProvider.contains("Fastly") ||
                    cdnProvider.contains("Google") ||
                    httpStatus == 101 ||
                    httpStatus == 200 ||
                    httpStatus == 301 ||
                    httpStatus == 302

            httpObj.put("status", httpStatus ?: JSONObject.NULL)
            httpObj.put("statusText", httpStatusText ?: JSONObject.NULL)
            httpObj.put("latencyMs", httpMs ?: JSONObject.NULL)
            httpObj.put("headers", hdrObj)
            httpObj.put("cdnProvider", cdnProvider)
            httpObj.put("websocketCapable", wsCapable)

            val ipv4Json = JSONArray().apply { ipv4List.forEach { put(it) } }
            val ipv6Json = JSONArray().apply { ipv6List.forEach { put(it) } }

            val result = JSONObject()
                .put("ok", true)
                .put("host", cleanHost)
                .put("port", requestedPort)
                .put("dnsMs", dnsMs)
                .put("ipv4", ipv4Json)
                .put("ipv6", ipv6Json)
                .put("cnames", JSONArray())
                .put("tcp", tcpObj)
                .put("tls", tlsObj)
                .put("http", httpObj)
                .put("sanDomains", sanArray)
                .put("targetIp", targetIp)

            jsonWebResponse(result.toString())
        } catch (err: Exception) {
            jsonWebResponse(
                JSONObject()
                    .put("ok", false)
                    .put("host", cleanHost)
                    .put("error", err.message ?: "Host check failed")
                    .toString()
            )
        }
    }

    private fun emitNativeSpeedUpdate(payload: JSONObject) {
        if (!::webView.isInitialized) return
        val quoted = JSONObject.quote(payload.toString())
        webView.post {
            webView.evaluateJavascript(
                "window.onArnaNativeSpeedTestUpdate && window.onArnaNativeSpeedTestUpdate($quoted);",
                null
            )
        }
    }

    private fun executeNativeSpeedTest() {
        try {
            emitNativeSpeedUpdate(
                JSONObject().put("phase", "ping").put("done", false)
            )

            // 1. Ping & Jitter (4 real HTTPS round-trips)
            val pings = mutableListOf<Double>()
            for (i in 0 until 4) {
                var conn: HttpURLConnection? = null
                try {
                    val t0 = System.nanoTime()
                    conn = (URL("https://speed.cloudflare.com/__down?bytes=1&ts=${System.currentTimeMillis()}_$i").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6000
                        readTimeout = 6000
                        useCaches = false
                        setRequestProperty("Cache-Control", "no-store")
                    }
                    conn.inputStream?.use { it.readBytes() }
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                    pings.add(elapsedMs)
                } catch (_: Exception) {
                } finally {
                    try {
                        conn?.disconnect()
                    } catch (_: Exception) {
                    }
                }
            }
            if (pings.isEmpty()) {
                emitNativeSpeedUpdate(
                    JSONObject()
                        .put("phase", "error")
                        .put("done", true)
                        .put("error", "تعذر الوصول لخادم قياس السرعة")
                )
                return
            }
            val avgPing = pings.average().roundToInt()
            var jitterSum = 0.0
            for (idx in 1 until pings.size) {
                jitterSum += abs(pings[idx] - pings[idx - 1])
            }
            val jitterVal = if (pings.size > 1) (jitterSum / (pings.size - 1)).roundToInt() else 0
            emitNativeSpeedUpdate(
                JSONObject()
                    .put("phase", "download")
                    .put("done", false)
                    .put("ping", avgPing)
                    .put("jitter", jitterVal)
            )

            // 2. Real Download Speed (2 MB from Cloudflare speed endpoint)
            var downMbps = 0.0
            var downConn: HttpURLConnection? = null
            try {
                val targetBytes = 2_000_000
                val dStart = System.nanoTime()
                downConn = (URL("https://speed.cloudflare.com/__down?bytes=$targetBytes&ts=${System.currentTimeMillis()}").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 15000
                    useCaches = false
                    setRequestProperty("Cache-Control", "no-store")
                }
                var totalRead = 0L
                val buf = ByteArray(16384)
                BufferedInputStream(downConn.inputStream).use { inp ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        totalRead += n.toLong()
                    }
                }
                val dSec = max(0.01, (System.nanoTime() - dStart) / 1_000_000_000.0)
                downMbps = ((totalRead * 8.0) / (dSec * 1_000_000.0) * 100.0).roundToInt() / 100.0
            } finally {
                try {
                    downConn?.disconnect()
                } catch (_: Exception) {
                }
            }
            emitNativeSpeedUpdate(
                JSONObject()
                    .put("phase", "upload")
                    .put("done", false)
                    .put("ping", avgPing)
                    .put("jitter", jitterVal)
                    .put("downloadMbps", downMbps)
            )

            // 3. Real Upload Speed (512 KB POST to Cloudflare speed endpoint)
            var upMbps = 0.0
            var upConn: HttpURLConnection? = null
            try {
                val upSize = 512 * 1024
                val upPayload = ByteArray(upSize) { 0x61.toByte() }
                val uStart = System.nanoTime()
                upConn = (URL("https://speed.cloudflare.com/__up").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 15000
                    setFixedLengthStreamingMode(upSize)
                    setRequestProperty("Content-Type", "application/octet-stream")
                }
                upConn.outputStream.use { out ->
                    out.write(upPayload)
                    out.flush()
                }
                val status = upConn.responseCode
                val drain = if (status >= 400) upConn.errorStream else upConn.inputStream
                drain?.use { it.readBytes() }
                val uSec = max(0.01, (System.nanoTime() - uStart) / 1_000_000_000.0)
                upMbps = ((upSize * 8.0) / (uSec * 1_000_000.0) * 100.0).roundToInt() / 100.0
            } finally {
                try {
                    upConn?.disconnect()
                } catch (_: Exception) {
                }
            }

            emitNativeSpeedUpdate(
                JSONObject()
                    .put("phase", "done")
                    .put("done", true)
                    .put("ping", avgPing)
                    .put("jitter", jitterVal)
                    .put("downloadMbps", downMbps)
                    .put("uploadMbps", upMbps)
            )
        } catch (err: Exception) {
            emitNativeSpeedUpdate(
                JSONObject()
                    .put("phase", "error")
                    .put("done", true)
                    .put("error", err.message ?: "Speed test failed")
            )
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
