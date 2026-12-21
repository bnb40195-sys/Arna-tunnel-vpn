package com.arnatunnel.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.core.app.NotificationCompat
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class ArnaVpnService : VpnService() {

    private enum class RelayType {
        DIRECT_PROTECTED,
        SOCKS5_PROXY,
        HTTP_CONNECT_PROXY,
        TLS_SNI_PROXY
    }

    private data class UpstreamRelay(
        val type: RelayType,
        val host: String = "",
        val port: Int = 0,
        val sniHost: String = "",
        val usePayload: Boolean = false,
        val payloadText: String = "",
        val allowInsecure: Boolean = true,
        val authUser: String = "",
        val authPass: String = ""
    )

    private data class ConnectedRelay(
        val socket: Socket,
        val input: InputStream,
        val output: OutputStream
    )

    private data class TunnelProfile(
        val protocol: String = "custom_sni",
        val mode: String = "Custom SNI",
        val serverName: String = "Arna Server",
        val serverHost: String = "",
        val serverPort: Int = 443,
        val sniHost: String = "",
        val preserveSni: Boolean = true,
        val usePayload: Boolean = false,
        val payloadText: String = "",
        val useProxy: Boolean = false,
        val proxyHost: String = "",
        val proxyPort: Int = 8080,
        val authUser: String = "",
        val authPass: String = "",
        val dnsResolver: String = "1.1.1.1",
        val udpForwarding: Boolean = true,
        val dnsLeakProtection: Boolean = true,
        val killSwitch: Boolean = false,
        val allowInsecure: Boolean = true
    )

    companion object {
        const val ACTION_START = "com.arnatunnel.app.START_VPN"
        const val ACTION_APPLY_CONFIG = "com.arnatunnel.app.APPLY_CONFIG"
        const val ACTION_STOP = "com.arnatunnel.app.STOP_VPN"
        const val EXTRA_PROTOCOL = "extra_protocol"
        const val EXTRA_SERVER_NAME = "extra_server_name"
        const val EXTRA_SERVER_HOST = "extra_server_host"
        const val EXTRA_SERVER_PORT = "extra_server_port"
        const val EXTRA_SNI_HOST = "extra_sni_host"
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_PRESERVE_SNI = "extra_preserve_sni"
        const val EXTRA_USE_PAYLOAD = "extra_use_payload"
        const val EXTRA_PAYLOAD = "extra_payload"
        const val EXTRA_USE_PROXY = "extra_use_proxy"
        const val EXTRA_PROXY_HOST = "extra_proxy_host"
        const val EXTRA_PROXY_PORT = "extra_proxy_port"
        const val EXTRA_DNS_SERVER = "extra_dns_server"
        const val EXTRA_UDP_FORWARDING = "extra_udp_forwarding"
        const val EXTRA_DNS_LEAK_PROTECTION = "extra_dns_leak_protection"
        const val EXTRA_KILL_SWITCH = "extra_kill_switch"
        const val EXTRA_ALLOW_INSECURE = "extra_allow_insecure"
        const val EXTRA_AUTH_USER = "extra_auth_user"
        const val EXTRA_AUTH_PASS = "extra_auth_pass"

        private const val CHANNEL_ID = "arna_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TUN_IPV4 = "198.18.0.1"
        private const val TUN_MTU = 8500
        private val HTTP_TUNNEL_OK_REGEX = Regex("^HTTP/\\d\\.\\d\\s+(200|101)\\b", RegexOption.IGNORE_CASE)

        @Volatile
        var isRunning: Boolean = false
            internal set

        @Volatile
        var activeServerName: String = ""
            internal set

        @Volatile
        var activeProtocol: String = "custom_sni"
            internal set

        @Volatile
        var activeMode: String = "Custom SNI"
            internal set

        @Volatile
        var activeSniHost: String = ""
            internal set

        @Volatile
        var activeServerPort: Int = 443
            internal set

        @Volatile
        var activeRelayLabel: String = "DIRECT_PROTECTED"
            internal set

        @Volatile
        var activeRelayHost: String = ""
            internal set

        @Volatile
        var activeRelayPort: Int = 0
            internal set

        @Volatile
        var activeRelayStatus: String = "IDLE"
            internal set

        @Volatile
        var activeRelayDetail: String = ""
            internal set

        @Volatile
        var lastRelayError: String = ""
            internal set

        @Volatile
        var stateListener: ((String) -> Unit)? = null

        val txBytes = AtomicLong(0L)
        val rxBytes = AtomicLong(0L)

        fun getTotalTxBytes(): Long {
            val tproxyTx = try {
                if (isRunning) {
                    val stats = TProxyBridge.getStats()
                    if (stats != null && stats.size >= 4) stats[1] else 0L
                } else 0L
            } catch (_: Throwable) {
                0L
            }
            return maxOf(tproxyTx, txBytes.get())
        }

        fun getTotalRxBytes(): Long {
            val tproxyRx = try {
                if (isRunning) {
                    val stats = TProxyBridge.getStats()
                    if (stats != null && stats.size >= 4) stats[3] else 0L
                } else 0L
            } catch (_: Throwable) {
                0L
            }
            return maxOf(tproxyRx, rxBytes.get())
        }
    }

    private var tunInterface: ParcelFileDescriptor? = null
    private var socksServer: ServerSocket? = null
    private val tproxyStarted = AtomicBoolean(false)
    private val activeRelay = AtomicReference(UpstreamRelay(RelayType.DIRECT_PROTECTED))
    private val activeProfile = AtomicReference(TunnelProfile())
    private val executor = Executors.newCachedThreadPool()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpnTunnel()
            return START_NOT_STICKY
        }

        val profile = parseProfileFromIntent(intent)
        val isReconfigure = intent?.action == ACTION_APPLY_CONFIG && isRunning && tunInterface != null

        if (isReconfigure) {
            applyUpdatedProfile(profile)
        } else {
            startVpnTunnel(profile, notifyState = "connected")
        }
        return START_STICKY
    }

    private fun parseProfileFromIntent(intent: Intent?): TunnelProfile {
        val portExtra = intent?.getIntExtra(EXTRA_SERVER_PORT, 443) ?: 443
        val proxyPortExtra = intent?.getIntExtra(EXTRA_PROXY_PORT, 8080) ?: 8080
        val rawProxyHost = intent?.getStringExtra(EXTRA_PROXY_HOST).orEmpty().trim()
        var parsedProxyHost = rawProxyHost
        var parsedProxyPort = if (proxyPortExtra in 1..65535) proxyPortExtra else 8080
        var parsedUser = intent?.getStringExtra(EXTRA_AUTH_USER).orEmpty().trim()
        var parsedPass = intent?.getStringExtra(EXTRA_AUTH_PASS).orEmpty()

        // Support user:pass@host:port syntax in proxyHost
        if (rawProxyHost.contains("@")) {
            val credPart = rawProxyHost.substringBefore("@")
            val addrPart = rawProxyHost.substringAfter("@")
            if (parsedUser.isEmpty()) {
                parsedUser = credPart.substringBefore(":")
                parsedPass = credPart.substringAfter(":", "")
            }
            parsedProxyHost = addrPart.substringBefore(":").trim()
            val pFromStr = addrPart.substringAfter(":", "").toIntOrNull()
            if (pFromStr != null && pFromStr in 1..65535) {
                parsedProxyPort = pFromStr
            }
        } else if (rawProxyHost.contains(":") && !rawProxyHost.contains("]")) {
            parsedProxyHost = rawProxyHost.substringBefore(":").trim()
            val pFromStr = rawProxyHost.substringAfter(":", "").toIntOrNull()
            if (pFromStr != null && pFromStr in 1..65535) {
                parsedProxyPort = pFromStr
            }
        }

        return TunnelProfile(
            protocol = intent?.getStringExtra(EXTRA_PROTOCOL).orEmpty().ifBlank { "custom_sni" },
            mode = intent?.getStringExtra(EXTRA_MODE).orEmpty().ifBlank { "Custom SNI" },
            serverName = intent?.getStringExtra(EXTRA_SERVER_NAME).orEmpty().ifBlank { "Arna Server" },
            serverHost = intent?.getStringExtra(EXTRA_SERVER_HOST).orEmpty().trim(),
            serverPort = if (portExtra in 1..65535) portExtra else 443,
            sniHost = intent?.getStringExtra(EXTRA_SNI_HOST).orEmpty().trim(),
            preserveSni = intent?.getBooleanExtra(EXTRA_PRESERVE_SNI, true) ?: true,
            usePayload = intent?.getBooleanExtra(EXTRA_USE_PAYLOAD, false) ?: false,
            payloadText = intent?.getStringExtra(EXTRA_PAYLOAD).orEmpty(),
            useProxy = intent?.getBooleanExtra(EXTRA_USE_PROXY, false) ?: false,
            proxyHost = parsedProxyHost,
            proxyPort = parsedProxyPort,
            authUser = parsedUser,
            authPass = parsedPass,
            dnsResolver = intent?.getStringExtra(EXTRA_DNS_SERVER).orEmpty().ifBlank { "1.1.1.1" },
            udpForwarding = intent?.getBooleanExtra(EXTRA_UDP_FORWARDING, true) ?: true,
            dnsLeakProtection = intent?.getBooleanExtra(EXTRA_DNS_LEAK_PROTECTION, true) ?: true,
            killSwitch = intent?.getBooleanExtra(EXTRA_KILL_SWITCH, false) ?: false,
            allowInsecure = intent?.getBooleanExtra(EXTRA_ALLOW_INSECURE, true) ?: true
        )
    }

    private fun updateCompanionTelemetry(
        profile: TunnelProfile,
        relayType: RelayType,
        relayHost: String = "",
        relayPort: Int = 0,
        status: String = "PROBING",
        detail: String = "",
        error: String = ""
    ) {
        activeServerName = profile.serverName
        activeProtocol = profile.protocol
        activeMode = profile.mode
        activeSniHost = profile.sniHost
        activeServerPort = profile.serverPort
        activeRelayLabel = relayType.name
        activeRelayHost = relayHost
        activeRelayPort = relayPort
        activeRelayStatus = status
        activeRelayDetail = detail
        lastRelayError = error
    }

    private fun applyUpdatedProfile(profile: TunnelProfile) {
        val prev = activeProfile.get()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(profile))

        val prevDns = extractDnsIp(prev.dnsResolver)
        val nextDns = extractDnsIp(profile.dnsResolver)
        val needsTunRebuild =
            prevDns != nextDns ||
                prev.udpForwarding != profile.udpForwarding ||
                prev.dnsLeakProtection != profile.dnsLeakProtection ||
                prev.killSwitch != profile.killSwitch

        if (needsTunRebuild) {
            startVpnTunnel(profile, notifyState = "reconfigured")
            return
        }

        // Hot-swap relay/protocol/mode/SNI/payload without tearing down the TUN interface
        activeProfile.set(profile)
        activeRelay.set(UpstreamRelay(RelayType.DIRECT_PROTECTED))
        updateCompanionTelemetry(profile, RelayType.DIRECT_PROTECTED)

        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(profile))
        stateListener?.invoke("reconfigured")

        scheduleRelayDetection(profile)
    }

    private fun startVpnTunnel(profile: TunnelProfile, notifyState: String) {
        stopResourcesOnly()
        if (notifyState == "connected") {
            txBytes.set(0L)
            rxBytes.set(0L)
        }
        activeProfile.set(profile)
        activeRelay.set(UpstreamRelay(RelayType.DIRECT_PROTECTED))
        updateCompanionTelemetry(profile, RelayType.DIRECT_PROTECTED)

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(profile))

        // 1. Start embedded RFC 1928 SOCKS5 server (TCP CONNECT + UDP ASSOCIATE) using protected sockets
        val localSocksPort = startLocalSocks5Server()
        if (localSocksPort <= 0) {
            stopVpnTunnel()
            return
        }

        // 2. Establish full device-wide 0.0.0.0/0 TUN interface with selected DNS & self-exclusion
        val primaryDns = extractDnsIp(profile.dnsResolver)
        val builder = Builder()
            .setSession("Arna tunnel · ${profile.protocol.uppercase()} · ${profile.serverName}")
            .setMtu(TUN_MTU)
            .addAddress(TUN_IPV4, 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(primaryDns)

        if (!profile.dnsLeakProtection && primaryDns != "8.8.8.8") {
            builder.addDnsServer("8.8.8.8")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        if (!profile.killSwitch) {
            builder.allowBypass()
        }

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        val establishedTun = try {
            builder.establish()
        } catch (_: Exception) {
            null
        }

        if (establishedTun == null) {
            stopVpnTunnel()
            return
        }
        tunInterface = establishedTun

        // 3. Write hev-socks5-tunnel YAML config pointing to 127.0.0.1:<localSocksPort>
        val udpEnabled =
            profile.udpForwarding ||
                profile.mode.equals("Hysteria UDP", ignoreCase = true) ||
                profile.protocol.equals("hysteria", ignoreCase = true)
        val configFile = File(filesDir, "hev-tunnel.yml")
        val yamlConfig = """
            tunnel:
              name: tun0
              mtu: $TUN_MTU
              multi-queue: false
              ipv4: $TUN_IPV4
            socks5:
              port: $localSocksPort
              address: 127.0.0.1
              udp: '${if (udpEnabled) "udp" else "tcp"}'
            misc:
              task-stack-size: 81920
              connect-timeout: 10000
              tcp-read-write-timeout: 300000
              udp-read-write-timeout: 60000
              log-level: error
        """.trimIndent()
        configFile.writeText(yamlConfig, StandardCharsets.UTF_8)

        // 4. Start native hev-socks5-tunnel engine on TUN fd
        isRunning = true
        tproxyStarted.set(true)
        val tunFd = establishedTun.fd
        val configPath = configFile.absolutePath

        Thread(Runnable {
            try {
                TProxyBridge.start(configPath, tunFd)
            } catch (_: Throwable) {
            }
        }, "ArnaHevTunnel").apply {
            isDaemon = true
            start()
        }

        stateListener?.invoke(notifyState)

        // 5. Asynchronously check & activate configured upstream relay (SOCKS5 / HTTP Payload / TLS SNI)
        scheduleRelayDetection(profile)
    }

    private fun extractDnsIp(raw: String): String {
        val match = Regex("\\b(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})\\b").find(raw)
        val ip = match?.groupValues?.getOrNull(1)
        return if (!ip.isNullOrBlank()) ip else "1.1.1.1"
    }

    private fun scheduleRelayDetection(profile: TunnelProfile) {
        if (profile.mode.equals("Direct", ignoreCase = true)) {
            activeRelay.set(UpstreamRelay(RelayType.DIRECT_PROTECTED))
            updateCompanionTelemetry(profile, RelayType.DIRECT_PROTECTED, status = "DIRECT", detail = "Direct protected TUN")
            return
        }

        val candidateHost = if (profile.useProxy && profile.proxyHost.isNotBlank()) {
            profile.proxyHost.substringBefore(":").trim()
        } else {
            profile.serverHost.substringBefore(":").trim()
        }
        val candidatePort = if (profile.useProxy && profile.proxyHost.isNotBlank()) {
            profile.proxyPort
        } else {
            profile.serverPort
        }

        if (candidateHost.isEmpty() || isDocumentationIp(candidateHost)) {
            updateCompanionTelemetry(
                profile,
                RelayType.DIRECT_PROTECTED,
                status = "DIRECT_FALLBACK",
                detail = "No real upstream proxy host configured",
                error = if (candidateHost.isEmpty()) "Empty server host" else "Placeholder IP ($candidateHost) cannot relay traffic"
            )
            stateListener?.invoke("reconfigured")
            return
        }

        updateCompanionTelemetry(
            profile,
            RelayType.DIRECT_PROTECTED,
            relayHost = candidateHost,
            relayPort = candidatePort,
            status = "PROBING",
            detail = "Probing $candidateHost:$candidatePort"
        )

        executor.execute(Runnable {
            detectUpstreamRelay(candidateHost, candidatePort, profile)
        })
    }

    private fun isDocumentationIp(host: String): Boolean {
        return host.startsWith("198.51.100.") ||
            host.startsWith("203.0.113.") ||
            host.startsWith("192.0.2.") ||
            host == "127.0.0.1" ||
            host.equals("localhost", ignoreCase = true)
    }

    private fun detectUpstreamRelay(host: String, port: Int, profile: TunnelProfile) {
        if (profile != activeProfile.get()) return

        val effectiveSni = profile.sniHost.ifBlank { host }
        var lastError = ""

        // 1. Test SOCKS5 proxy capability first (no-auth or RFC 1929 user/pass)
        if (!profile.mode.equals("Custom Payload", ignoreCase = true)) {
            val socksStart = System.currentTimeMillis()
            val socksErr = tryProbeSocks5Proxy(host, port, profile.authUser, profile.authPass)
            if (socksErr == null) {
                val rtt = System.currentTimeMillis() - socksStart
                val relay = UpstreamRelay(
                    type = RelayType.SOCKS5_PROXY,
                    host = host,
                    port = port,
                    authUser = profile.authUser,
                    authPass = profile.authPass
                )
                activeRelay.set(relay)
                updateCompanionTelemetry(
                    profile,
                    RelayType.SOCKS5_PROXY,
                    relayHost = host,
                    relayPort = port,
                    status = "CONNECTED_SOCKS5",
                    detail = "SOCKS5 $host:$port (${rtt}ms)"
                )
                stateListener?.invoke("reconfigured")
                return
            } else {
                lastError = socksErr
            }
        }

        // 2. Test HTTP CONNECT proxy capability with custom payload & optional Basic auth
        if (profile.mode.contains("Payload", ignoreCase = true) ||
            profile.useProxy ||
            profile.usePayload ||
            port in listOf(80, 8080, 8000, 3128, 8888)
        ) {
            val httpStart = System.currentTimeMillis()
            val httpProbe = tryProbeHttpConnectProxy(
                host,
                port,
                effectiveSni,
                profile.usePayload,
                profile.payloadText,
                profile.authUser,
                profile.authPass
            )
            if (httpProbe.first) {
                val rtt = System.currentTimeMillis() - httpStart
                val relay = UpstreamRelay(
                    type = RelayType.HTTP_CONNECT_PROXY,
                    host = host,
                    port = port,
                    sniHost = effectiveSni,
                    usePayload = profile.usePayload,
                    payloadText = profile.payloadText,
                    authUser = profile.authUser,
                    authPass = profile.authPass
                )
                activeRelay.set(relay)
                updateCompanionTelemetry(
                    profile,
                    RelayType.HTTP_CONNECT_PROXY,
                    relayHost = host,
                    relayPort = port,
                    status = "CONNECTED_HTTP_PAYLOAD",
                    detail = "${httpProbe.second} (${rtt}ms · $host:$port)"
                )
                stateListener?.invoke("reconfigured")
                return
            } else {
                lastError = httpProbe.second
            }
        }

        // 3. Test SSL/TLS SNI tunnel proxy capability (Custom SNI / SSL-SSH / SSL-OVPN / V2Ray TLS)
        if (profile.mode.contains("SNI", ignoreCase = true) ||
            profile.protocol in listOf("custom_sni", "ssl_ssh", "ssl_ovpn", "v2ray") ||
            port in listOf(443, 8443)
        ) {
            val tlsStart = System.currentTimeMillis()
            val tlsProbe = tryProbeTlsSniProxy(
                host,
                port,
                effectiveSni,
                profile.usePayload,
                profile.payloadText,
                profile.allowInsecure,
                profile.authUser,
                profile.authPass
            )
            if (tlsProbe.first) {
                val rtt = System.currentTimeMillis() - tlsStart
                val relay = UpstreamRelay(
                    type = RelayType.TLS_SNI_PROXY,
                    host = host,
                    port = port,
                    sniHost = effectiveSni,
                    usePayload = profile.usePayload,
                    payloadText = profile.payloadText,
                    allowInsecure = profile.allowInsecure,
                    authUser = profile.authUser,
                    authPass = profile.authPass
                )
                activeRelay.set(relay)
                updateCompanionTelemetry(
                    profile,
                    RelayType.TLS_SNI_PROXY,
                    relayHost = host,
                    relayPort = port,
                    status = "CONNECTED_TLS_SNI",
                    detail = "${tlsProbe.second} · SNI $effectiveSni (${rtt}ms)"
                )
                stateListener?.invoke("reconfigured")
                return
            } else {
                lastError = tlsProbe.second
            }
        }

        // No upstream relay responded with SOCKS5 / HTTP 200 / 101 / TLS CONNECT
        activeRelay.set(UpstreamRelay(RelayType.DIRECT_PROTECTED))
        updateCompanionTelemetry(
            profile,
            RelayType.DIRECT_PROTECTED,
            relayHost = host,
            relayPort = port,
            status = "DIRECT_FALLBACK",
            detail = "No proxy relay on $host:$port — routing direct",
            error = lastError.ifBlank { "Upstream did not accept SOCKS5 / HTTP CONNECT / TLS SNI" }
        )
        stateListener?.invoke("reconfigured")
    }

    private fun buildProxyAuthHeader(user: String, pass: String): String {
        if (user.isBlank()) return ""
        val raw = "$user:$pass".toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.encodeToString(raw, Base64.NO_WRAP)
        return "Proxy-Authorization: Basic $encoded\r\n"
    }

    private fun expandPayloadTemplate(
        template: String,
        targetHost: String,
        targetPort: Int,
        sniHost: String,
        authUser: String = "",
        authPass: String = ""
    ): String {
        val authHeader = buildProxyAuthHeader(authUser, authPass)
        val hostHeader = sniHost.ifBlank { "$targetHost:$targetPort" }
        if (template.isBlank()) {
            return "CONNECT $targetHost:$targetPort HTTP/1.1\r\nHost: $hostHeader\r\n${authHeader}Connection: Keep-Alive\r\n\r\n"
        }

        var normalized = template
            .replace("\\r\\n", "\r\n")
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("[host_port]", "$targetHost:$targetPort")
            .replace("[ssh]", "$targetHost:$targetPort")
            .replace("[host_ip]", targetHost)
            .replace("[host]", sniHost.ifBlank { targetHost })
            .replace("[port]", targetPort.toString())
            .replace("[sni]", sniHost.ifBlank { targetHost })
            .replace("[protocol]", "HTTP/1.1")
            .replace("[method]", "CONNECT")
            .replace("[netData]", "CONNECT $targetHost:$targetPort HTTP/1.1")
            .replace("[raw]", "CONNECT $targetHost:$targetPort HTTP/1.1\r\nHost: $hostHeader")
            .replace("[real_raw]", "CONNECT $targetHost:$targetPort HTTP/1.1\r\nHost: $hostHeader\r\n\r\n")
            .replace("[ua]", "ArnaTunnel/1.0 (Android)")
            .replace("[crlf]", "\r\n")
            .replace("[lfcr]", "\n\r")
            .replace("[lf]", "\n")
            .replace("[cr]", "\r")

        if (authHeader.isNotEmpty() && !normalized.contains("Proxy-Authorization:", ignoreCase = true)) {
            normalized = if (normalized.endsWith("\r\n\r\n")) {
                normalized.dropLast(2) + authHeader + "\r\n"
            } else {
                "$normalized\r\n$authHeader"
            }
        }
        return if (normalized.endsWith("\r\n\r\n")) normalized else "$normalized\r\n\r\n"
    }

    private fun writePayloadWithSplit(out: OutputStream, expandedPayload: String) {
        val markerRegex = Regex("\\[(delay_split|instant_split|split)\\]", RegexOption.IGNORE_CASE)
        val matches = markerRegex.findAll(expandedPayload).toList()
        if (matches.isEmpty()) {
            out.write(expandedPayload.toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            return
        }

        var cursor = 0
        for (match in matches) {
            val chunk = expandedPayload.substring(cursor, match.range.first)
            if (chunk.isNotEmpty()) {
                out.write(chunk.toByteArray(StandardCharsets.US_ASCII))
                out.flush()
            }
            val token = match.groupValues[1].lowercase()
            if (token == "delay_split") {
                try {
                    Thread.sleep(60L)
                } catch (_: InterruptedException) {
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < expandedPayload.length) {
            val tail = expandedPayload.substring(cursor)
            if (tail.isNotEmpty()) {
                out.write(tail.toByteArray(StandardCharsets.US_ASCII))
                out.flush()
            }
        }
    }

    private fun createTlsSocket(
        host: String,
        port: Int,
        sniHost: String,
        allowInsecure: Boolean,
        timeoutMs: Int
    ): SSLSocket {
        val baseSock = Socket()
        protect(baseSock)
        baseSock.connect(InetSocketAddress(host, port), timeoutMs)
        baseSock.soTimeout = timeoutMs

        val factory: SSLSocketFactory = if (allowInsecure) {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            })
            val sc = SSLContext.getInstance("TLS")
            sc.init(null, trustAll, SecureRandom())
            sc.socketFactory
        } else {
            SSLSocketFactory.getDefault() as SSLSocketFactory
        }

        val sslSock = factory.createSocket(baseSock, host, port, true) as SSLSocket
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && sniHost.isNotBlank() && !isIpLiteral(sniHost)) {
            val params: SSLParameters = sslSock.sslParameters
            params.serverNames = listOf(SNIHostName(sniHost))
            sslSock.sslParameters = params
        }
        sslSock.startHandshake()
        return sslSock
    }

    private fun isIpLiteral(value: String): Boolean {
        return value.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) || value.contains(":")
    }

    private fun tryProbeSocks5Proxy(
        host: String,
        port: Int,
        authUser: String,
        authPass: String
    ): String? {
        var sock: Socket? = null
        return try {
            sock = Socket()
            protect(sock)
            sock.connect(InetSocketAddress(host, port), 2200)
            sock.soTimeout = 2200
            val out = sock.getOutputStream()
            val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))
            val greeting = if (authUser.isNotBlank()) {
                byteArrayOf(0x05, 0x02, 0x00, 0x02)
            } else {
                byteArrayOf(0x05, 0x01, 0x00)
            }
            out.write(greeting)
            out.flush()
            val v = inp.readUnsignedByte()
            val m = inp.readUnsignedByte()
            if (v != 0x05) return "Not a SOCKS5 server"
            if (m == 0x00) return null
            if (m == 0x02 && authUser.isNotBlank()) {
                if (performSocks5UserPassAuth(inp, out, authUser, authPass)) return null
                return "SOCKS5 authentication rejected"
            }
            "SOCKS5 method unsupported ($m)"
        } catch (e: Exception) {
            e.message ?: "SOCKS5 probe failed"
        } finally {
            try {
                sock?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun performSocks5UserPassAuth(
        inp: DataInputStream,
        out: OutputStream,
        user: String,
        pass: String
    ): Boolean {
        val uBytes = user.toByteArray(StandardCharsets.UTF_8)
        val pBytes = pass.toByteArray(StandardCharsets.UTF_8)
        if (uBytes.size > 255 || pBytes.size > 255) return false
        val pkt = ByteArray(3 + uBytes.size + pBytes.size)
        pkt[0] = 0x01
        pkt[1] = uBytes.size.toByte()
        System.arraycopy(uBytes, 0, pkt, 2, uBytes.size)
        pkt[2 + uBytes.size] = pBytes.size.toByte()
        System.arraycopy(pBytes, 0, pkt, 3 + uBytes.size, pBytes.size)
        out.write(pkt)
        out.flush()
        val authVer = inp.readUnsignedByte()
        val authStatus = inp.readUnsignedByte()
        return authVer == 0x01 && authStatus == 0x00
    }

    private fun tryProbeHttpConnectProxy(
        host: String,
        port: Int,
        sniHost: String,
        usePayload: Boolean,
        payloadText: String,
        authUser: String,
        authPass: String
    ): Pair<Boolean, String> {
        var sock: Socket? = null
        return try {
            sock = Socket()
            protect(sock)
            sock.connect(InetSocketAddress(host, port), 2400)
            sock.soTimeout = 2400
            val out = sock.getOutputStream()
            val inp = BufferedInputStream(sock.getInputStream())
            val req = if (usePayload && payloadText.isNotBlank()) {
                expandPayloadTemplate(payloadText, "1.1.1.1", 443, sniHost, authUser, authPass)
            } else {
                expandPayloadTemplate("", "1.1.1.1", 443, sniHost, authUser, authPass)
            }
            writePayloadWithSplit(out, req)
            val statusLine = readLineAscii(inp) ?: return Pair(false, "Empty HTTP response")
            if (HTTP_TUNNEL_OK_REGEX.containsMatchIn(statusLine)) {
                Pair(true, statusLine.trim())
            } else {
                Pair(false, "Proxy returned: ${statusLine.trim()}")
            }
        } catch (e: Exception) {
            Pair(false, e.message ?: "HTTP CONNECT probe failed")
        } finally {
            try {
                sock?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun tryProbeTlsSniProxy(
        host: String,
        port: Int,
        sniHost: String,
        usePayload: Boolean,
        payloadText: String,
        allowInsecure: Boolean,
        authUser: String,
        authPass: String
    ): Pair<Boolean, String> {
        var sock: SSLSocket? = null
        return try {
            sock = createTlsSocket(host, port, sniHost, allowInsecure, 2800)
            val tlsProto = sock.session?.protocol ?: "TLS"
            val out = sock.getOutputStream()
            val inp = BufferedInputStream(sock.getInputStream())
            val req = if (usePayload && payloadText.isNotBlank()) {
                expandPayloadTemplate(payloadText, "1.1.1.1", 443, sniHost, authUser, authPass)
            } else {
                expandPayloadTemplate("", "1.1.1.1", 443, sniHost, authUser, authPass)
            }
            writePayloadWithSplit(out, req)
            val statusLine = readLineAscii(inp) ?: return Pair(false, "$tlsProto OK, empty CONNECT reply")
            if (HTTP_TUNNEL_OK_REGEX.containsMatchIn(statusLine)) {
                Pair(true, "$tlsProto · ${statusLine.trim()}")
            } else {
                Pair(false, "$tlsProto reply: ${statusLine.trim()}")
            }
        } catch (e: Exception) {
            Pair(false, e.message ?: "TLS/SNI probe failed")
        } finally {
            try {
                sock?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun startLocalSocks5Server(): Int {
        return try {
            val server = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
            socksServer = server
            val boundPort = server.localPort
            executor.execute {
                while (!server.isClosed) {
                    try {
                        val client = server.accept()
                        executor.execute { handleSocks5Client(client) }
                    } catch (_: Exception) {
                        break
                    }
                }
            }
            boundPort
        } catch (_: Exception) {
            -1
        }
    }

    private fun handleSocks5Client(client: Socket) {
        var shouldCloseClient = true
        try {
            client.tcpNoDelay = true
            client.soTimeout = 60000
            val rawIn = BufferedInputStream(client.getInputStream())
            val dataIn = DataInputStream(rawIn)
            val clientOut = client.getOutputStream()

            // SOCKS5 Greeting: VER + NMETHODS + METHODS
            val version = dataIn.readUnsignedByte()
            if (version != 0x05) return
            val nMethods = dataIn.readUnsignedByte()
            if (nMethods > 0) {
                val methods = ByteArray(nMethods)
                dataIn.readFully(methods)
            }

            // Reply No Authentication Required (0x00)
            clientOut.write(byteArrayOf(0x05, 0x00))
            clientOut.flush()

            // SOCKS5 Request: VER | CMD | RSV | ATYP | DST.ADDR | DST.PORT
            val reqVer = dataIn.readUnsignedByte()
            if (reqVer != 0x05) return
            val cmd = dataIn.readUnsignedByte()
            dataIn.readUnsignedByte() // RSV
            val atyp = dataIn.readUnsignedByte()

            val targetHost: String = when (atyp) {
                0x01 -> {
                    val addr = ByteArray(4)
                    dataIn.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                0x03 -> {
                    val len = dataIn.readUnsignedByte()
                    val domainBytes = ByteArray(len)
                    dataIn.readFully(domainBytes)
                    String(domainBytes, StandardCharsets.UTF_8)
                }
                0x04 -> {
                    val addr = ByteArray(16)
                    dataIn.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: return
                }
                else -> {
                    sendSocks5Reply(clientOut, 0x08) // Address type not supported
                    return
                }
            }
            val targetPort = dataIn.readUnsignedShort()

            when (cmd) {
                0x01 -> { // CONNECT (TCP)
                    handleTcpConnect(client, rawIn, clientOut, targetHost, targetPort)
                }
                0x03 -> { // UDP ASSOCIATE
                    shouldCloseClient = false
                    handleUdpAssociate(client, rawIn, clientOut)
                }
                else -> {
                    sendSocks5Reply(clientOut, 0x07) // Command not supported
                }
            }
        } catch (_: Exception) {
        } finally {
            if (shouldCloseClient) {
                try {
                    client.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun handleTcpConnect(
        client: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        targetHost: String,
        targetPort: Int
    ) {
        var upstream: Socket? = null
        try {
            val relayConn = connectProtectedTcp(targetHost, targetPort)
            upstream = relayConn.socket
            relayConn.socket.tcpNoDelay = true
            relayConn.socket.soTimeout = 0
            client.soTimeout = 0

            sendSocks5Reply(clientOut, 0x00)
            pipeBidirectional(clientIn, clientOut, relayConn.input, relayConn.output)
        } catch (_: Exception) {
            try {
                sendSocks5Reply(clientOut, 0x05) // Connection refused
            } catch (_: Exception) {
            }
        } finally {
            try {
                upstream?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun connectProtectedTcp(targetHost: String, targetPort: Int): ConnectedRelay {
        val relay = activeRelay.get()
        if (relay.type == RelayType.SOCKS5_PROXY && relay.host.isNotEmpty() && relay.port > 0) {
            try {
                val viaSocks = connectViaUpstreamSocks5(relay, targetHost, targetPort)
                if (viaSocks != null) return viaSocks
            } catch (_: Exception) {
            }
        } else if (relay.type == RelayType.HTTP_CONNECT_PROXY && relay.host.isNotEmpty() && relay.port > 0) {
            try {
                val viaHttp = connectViaUpstreamHttp(relay, targetHost, targetPort)
                if (viaHttp != null) return viaHttp
            } catch (_: Exception) {
            }
        } else if (relay.type == RelayType.TLS_SNI_PROXY && relay.host.isNotEmpty() && relay.port > 0) {
            try {
                val viaTls = connectViaUpstreamTlsSni(relay, targetHost, targetPort)
                if (viaTls != null) return viaTls
            } catch (_: Exception) {
            }
        }

        val direct = Socket()
        protect(direct)
        direct.connect(InetSocketAddress(targetHost, targetPort), 10000)
        return ConnectedRelay(direct, direct.getInputStream(), direct.getOutputStream())
    }

    private fun connectViaUpstreamSocks5(
        relay: UpstreamRelay,
        targetHost: String,
        targetPort: Int
    ): ConnectedRelay? {
        val sock = Socket()
        protect(sock)
        sock.connect(InetSocketAddress(relay.host, relay.port), 5000)
        sock.soTimeout = 5000
        val out = sock.getOutputStream()
        val bufIn = BufferedInputStream(sock.getInputStream())
        val inp = DataInputStream(bufIn)

        val greeting = if (relay.authUser.isNotBlank()) {
            byteArrayOf(0x05, 0x02, 0x00, 0x02)
        } else {
            byteArrayOf(0x05, 0x01, 0x00)
        }
        out.write(greeting)
        out.flush()
        val ver = inp.readUnsignedByte()
        val method = inp.readUnsignedByte()
        if (ver != 0x05) {
            sock.close()
            return null
        }
        if (method == 0x02) {
            if (relay.authUser.isBlank() || !performSocks5UserPassAuth(inp, out, relay.authUser, relay.authPass)) {
                sock.close()
                return null
            }
        } else if (method != 0x00) {
            sock.close()
            return null
        }

        val hostBytes = targetHost.toByteArray(StandardCharsets.UTF_8)
        val req = ByteArray(7 + hostBytes.size)
        req[0] = 0x05
        req[1] = 0x01
        req[2] = 0x00
        req[3] = 0x03
        req[4] = hostBytes.size.toByte()
        System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
        req[5 + hostBytes.size] = ((targetPort shr 8) and 0xFF).toByte()
        req[6 + hostBytes.size] = (targetPort and 0xFF).toByte()
        out.write(req)
        out.flush()

        val rVer = inp.readUnsignedByte()
        val rRep = inp.readUnsignedByte()
        inp.readUnsignedByte() // RSV
        val rAtyp = inp.readUnsignedByte()
        when (rAtyp) {
            0x01 -> inp.readFully(ByteArray(6))
            0x03 -> {
                val l = inp.readUnsignedByte()
                inp.readFully(ByteArray(l + 2))
            }
            0x04 -> inp.readFully(ByteArray(18))
            else -> {
                sock.close()
                return null
            }
        }
        if (rVer != 0x05 || rRep != 0x00) {
            sock.close()
            return null
        }
        sock.soTimeout = 0
        // Preserve BufferedInputStream so no server bytes read ahead are lost
        return ConnectedRelay(sock, bufIn, out)
    }

    private fun connectViaUpstreamHttp(
        relay: UpstreamRelay,
        targetHost: String,
        targetPort: Int
    ): ConnectedRelay? {
        val sock = Socket()
        protect(sock)
        sock.connect(InetSocketAddress(relay.host, relay.port), 5000)
        sock.soTimeout = 5000
        val out = sock.getOutputStream()
        val bufIn = BufferedInputStream(sock.getInputStream())
        val req = if (relay.usePayload && relay.payloadText.isNotBlank()) {
            expandPayloadTemplate(relay.payloadText, targetHost, targetPort, relay.sniHost, relay.authUser, relay.authPass)
        } else {
            expandPayloadTemplate("", targetHost, targetPort, relay.sniHost, relay.authUser, relay.authPass)
        }
        writePayloadWithSplit(out, req)

        val status = readLineAscii(bufIn) ?: run {
            sock.close()
            return null
        }
        while (true) {
            val h = readLineAscii(bufIn) ?: break
            if (h.isEmpty()) break
        }
        if (!HTTP_TUNNEL_OK_REGEX.containsMatchIn(status)) {
            sock.close()
            return null
        }
        sock.soTimeout = 0
        // Preserve BufferedInputStream so leftover tunneled payload bytes are never dropped
        return ConnectedRelay(sock, bufIn, out)
    }

    private fun connectViaUpstreamTlsSni(
        relay: UpstreamRelay,
        targetHost: String,
        targetPort: Int
    ): ConnectedRelay? {
        val sock = createTlsSocket(
            host = relay.host,
            port = relay.port,
            sniHost = relay.sniHost,
            allowInsecure = relay.allowInsecure,
            timeoutMs = 5000
        )
        val out = sock.getOutputStream()
        val bufIn = BufferedInputStream(sock.getInputStream())
        val req = if (relay.usePayload && relay.payloadText.isNotBlank()) {
            expandPayloadTemplate(relay.payloadText, targetHost, targetPort, relay.sniHost, relay.authUser, relay.authPass)
        } else {
            expandPayloadTemplate("", targetHost, targetPort, relay.sniHost, relay.authUser, relay.authPass)
        }
        writePayloadWithSplit(out, req)

        val status = readLineAscii(bufIn) ?: run {
            sock.close()
            return null
        }
        while (true) {
            val h = readLineAscii(bufIn) ?: break
            if (h.isEmpty()) break
        }
        if (!HTTP_TUNNEL_OK_REGEX.containsMatchIn(status)) {
            sock.close()
            return null
        }
        sock.soTimeout = 0
        // Preserve BufferedInputStream so leftover tunneled TLS/SSH bytes are never dropped
        return ConnectedRelay(sock, bufIn, out)
    }

    private fun handleUdpAssociate(
        controlTcp: Socket,
        controlIn: InputStream,
        controlOut: OutputStream
    ) {
        var cleanupLocalUdp: DatagramSocket? = null
        var cleanupUpstreamUdp: DatagramSocket? = null
        try {
            val localUdp = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            cleanupLocalUdp = localUdp
            val upstreamUdp = DatagramSocket()
            cleanupUpstreamUdp = upstreamUdp
            protect(upstreamUdp)

            val relayPort = localUdp.localPort
            controlOut.write(
                byteArrayOf(
                    0x05, 0x00, 0x00, 0x01,
                    127, 0, 0, 1,
                    ((relayPort shr 8) and 0xFF).toByte(),
                    (relayPort and 0xFF).toByte()
                )
            )
            controlOut.flush()
            controlTcp.soTimeout = 0

            val clientEndpoint = AtomicReference<InetSocketAddress?>(null)
            val closed = AtomicBoolean(false)

            // Upstream UDP -> Local hev-socks5-tunnel UDP
            val upstreamReader = executor.submit(Runnable {
                val recvBuf = ByteArray(65535)
                while (!closed.get() && !upstreamUdp.isClosed && !localUdp.isClosed) {
                    try {
                        val packet = DatagramPacket(recvBuf, recvBuf.size)
                        upstreamUdp.receive(packet)
                        val clientAddr = clientEndpoint.get() ?: continue
                        val srcAddr = packet.address ?: continue
                        val addrBytes = srcAddr.address
                        val atypByte: Byte = if (srcAddr is Inet4Address) 0x01 else 0x04
                        val payloadLen = packet.length
                        val framed = ByteArray(6 + addrBytes.size + payloadLen)
                        framed[0] = 0x00
                        framed[1] = 0x00
                        framed[2] = 0x00
                        framed[3] = atypByte
                        System.arraycopy(addrBytes, 0, framed, 4, addrBytes.size)
                        val portOffset = 4 + addrBytes.size
                        framed[portOffset] = ((packet.port shr 8) and 0xFF).toByte()
                        framed[portOffset + 1] = (packet.port and 0xFF).toByte()
                        System.arraycopy(recvBuf, 0, framed, portOffset + 2, payloadLen)

                        localUdp.send(DatagramPacket(framed, framed.size, clientAddr))
                        rxBytes.addAndGet(payloadLen.toLong())
                    } catch (_: Exception) {
                        if (closed.get()) break
                    }
                }
            })

            // Local hev-socks5-tunnel UDP -> Protected Upstream UDP
            val localReader = executor.submit(Runnable {
                val recvBuf = ByteArray(65535)
                while (!closed.get() && !localUdp.isClosed && !upstreamUdp.isClosed) {
                    try {
                        val packet = DatagramPacket(recvBuf, recvBuf.size)
                        localUdp.receive(packet)
                        val srcSocketAddr = packet.socketAddress as? InetSocketAddress
                        if (srcSocketAddr != null) {
                            clientEndpoint.set(srcSocketAddr)
                        }

                        val len = packet.length
                        if (len < 10) continue
                        val frag = recvBuf[2].toInt() and 0xFF
                        if (frag != 0) continue // Fragmented SOCKS UDP not supported

                        val atyp = recvBuf[3].toInt() and 0xFF
                        var offset = 4
                        val dstAddr: InetAddress = when (atyp) {
                            0x01 -> {
                                if (len < offset + 4 + 2) continue
                                val raw = recvBuf.copyOfRange(offset, offset + 4)
                                offset += 4
                                InetAddress.getByAddress(raw)
                            }
                            0x03 -> {
                                if (len < offset + 1) continue
                                val domLen = recvBuf[offset].toInt() and 0xFF
                                offset += 1
                                if (len < offset + domLen + 2) continue
                                val domain = String(recvBuf, offset, domLen, StandardCharsets.UTF_8)
                                offset += domLen
                                InetAddress.getByName(domain)
                            }
                            0x04 -> {
                                if (len < offset + 16 + 2) continue
                                val raw = recvBuf.copyOfRange(offset, offset + 16)
                                offset += 16
                                InetAddress.getByAddress(raw)
                            }
                            else -> continue
                        }

                        val dstPort = ((recvBuf[offset].toInt() and 0xFF) shl 8) or
                            (recvBuf[offset + 1].toInt() and 0xFF)
                        offset += 2

                        val payloadLen = len - offset
                        if (payloadLen <= 0) continue

                        upstreamUdp.send(DatagramPacket(recvBuf, offset, payloadLen, dstAddr, dstPort))
                        txBytes.addAndGet(payloadLen.toLong())
                    } catch (_: Exception) {
                        if (closed.get()) break
                    }
                }
            })

            // Per RFC 1928, keep association alive until TCP control socket closes
            val sink = ByteArray(256)
            while (!controlTcp.isClosed) {
                val read = controlIn.read(sink)
                if (read == -1) break
            }

            closed.set(true)
            upstreamReader.cancel(true)
            localReader.cancel(true)
        } catch (_: Exception) {
        } finally {
            try {
                cleanupLocalUdp?.close()
            } catch (_: Exception) {
            }
            try {
                cleanupUpstreamUdp?.close()
            } catch (_: Exception) {
            }
            try {
                controlTcp.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun sendSocks5Reply(out: OutputStream, rep: Int) {
        out.write(byteArrayOf(0x05, rep.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        out.flush()
    }

    private fun pipeBidirectional(
        clientIn: InputStream,
        clientOut: OutputStream,
        upIn: InputStream,
        upOut: OutputStream
    ) {
        val upPump = executor.submit(Runnable {
            val buf = ByteArray(16384)
            try {
                while (true) {
                    val read = clientIn.read(buf)
                    if (read <= 0) break
                    upOut.write(buf, 0, read)
                    upOut.flush()
                    txBytes.addAndGet(read.toLong())
                }
            } catch (_: Exception) {
            }
        })

        val buf = ByteArray(16384)
        try {
            while (true) {
                val read = upIn.read(buf)
                if (read <= 0) break
                clientOut.write(buf, 0, read)
                clientOut.flush()
                rxBytes.addAndGet(read.toLong())
            }
        } catch (_: Exception) {
        } finally {
            upPump.cancel(true)
        }
    }

    private fun readLineAscii(input: InputStream): String? {
        val sb = StringBuilder()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(Char(b))
            b = input.read()
        }
        return sb.toString()
    }

    private fun stopVpnTunnel() {
        stopResourcesOnly()
        val wasRunning = isRunning
        isRunning = false
        activeServerName = ""
        activeRelayLabel = "DIRECT_PROTECTED"
        activeRelayHost = ""
        activeRelayPort = 0
        activeRelayStatus = "IDLE"
        activeRelayDetail = ""
        lastRelayError = ""
        if (wasRunning) {
            stateListener?.invoke("disconnected")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun stopResourcesOnly() {
        if (tproxyStarted.compareAndSet(true, false)) {
            try {
                TProxyBridge.stop()
            } catch (_: Throwable) {
            }
        }

        try {
            socksServer?.close()
        } catch (_: Exception) {
        }
        socksServer = null

        try {
            tunInterface?.close()
        } catch (_: Exception) {
        }
        tunInterface = null
    }

    override fun onRevoke() {
        stopVpnTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopResourcesOnly()
        val wasRunning = isRunning
        isRunning = false
        if (wasRunning) {
            stateListener?.invoke("disconnected")
        }
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Arna tunnel VPN",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "حالة اتصال نفق Arna tunnel"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(profile: TunnelProfile): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ArnaVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sniLabel = if (profile.sniHost.isNotBlank()) " · ${profile.sniHost}" else ""
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Arna tunnel · ${profile.protocol.uppercase()} (${profile.serverPort})")
            .setContentText("${profile.serverName} · ${profile.mode}$sniLabel")
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "قطع الاتصال", stopPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
