import React, { useState, useEffect, useRef, useCallback } from 'react';
import {
  ConnectionState,
  ProtocolType,
  VpnServer,
  AppSettings,
  LogEntry,
  AbrTunnelConfig,
  ExportableConfigFile,
  ProtocolConfigsMap,
  NativeVpnPayload
} from './types/vpn';
import { INITIAL_SERVERS, INITIAL_LOGS } from './utils/mockData';
import { READY_MADE_CONFIGS } from './utils/readyConfigs';
import { THEMES } from './utils/theme';

// Navigation
import { Wifi, WifiOff, RefreshCw } from 'lucide-react';
import { AppHeader } from './components/AppHeader';
import { SideDrawer } from './components/SideDrawer';
import { useOnlineStatus } from './hooks/usePWAInstall';

export type MainTab = 'tunnel' | 'protocols' | 'tools' | 'settings';

declare global {
  interface Window {
    ArnaAndroidVpn?: {
      isAvailable: () => boolean;
      isConnected: () => boolean;
      getStatsJson: () => string;
      connect: (
        serverHost: string,
        serverPort: number,
        sniHost: string,
        mode: string,
        serverName: string
      ) => void;
      connectWithConfig?: (configJson: string) => void;
      applyConfig?: (configJson: string) => void;
      openExternalUrl?: (url: string) => void;
      runSpeedTest?: () => void;
      disconnect: () => void;
    };
    onArnaNativeVpnStateChanged?: (state: string, txBytes: number, rxBytes: number) => void;
    onArnaNativeSpeedTestUpdate?: (json: string) => void;
  }
}

// Main views
import { AbrHomeView } from './components/AbrHomeView';
import { SettingsView } from './components/settings/SettingsView';

// Protocols
import { CustomSniConfig } from './components/protocols/CustomSniConfig';
import { SSHConfig } from './components/protocols/SSHConfig';
import { DNSTTConfig } from './components/protocols/DNSTTConfig';
import { OpenVPNConfig } from './components/protocols/OpenVPNConfig';
import { HysteriaConfig } from './components/protocols/HysteriaConfig';
import { V2RayConfig } from './components/protocols/V2RayConfig';

// Tools
import { PayloadGenerator } from './components/tools/PayloadGenerator';
import { DeviceFingerprint } from './components/tools/DeviceFingerprint';
import { SystemDiagnostics } from './components/tools/SystemDiagnostics';
import { EncoderDecoder } from './components/tools/EncoderDecoder';
import { ConnectionLogs } from './components/tools/ConnectionLogs';
import { ConfigSitesTool } from './components/tools/ConfigSitesTool';
import { VpnHotspotShare } from './components/tools/VpnHotspotShare';
import { ServerAnalyzer } from './components/tools/ServerAnalyzer';

// Modals
import { AddTimeModal } from './components/AddTimeModal';
import { ConfigManagerModal } from './components/ConfigManagerModal';
import { HelpCenterModal } from './components/help/HelpCenterModal';

const DEFAULT_SETTINGS: AppSettings = {
  language: 'ar',
  themeAccent: 'teal',
  appStyle: 'abr_modern',
  darkMode: true,
  timeReminder: true,
  backgroundAnimation: true,
  dataWaves: true,
  udpForwarding: true,
  autoReconnect: true,
  killSwitch: false,
  dnsLeakProtection: true,
};

const DEFAULT_ABR_CONFIG: AbrTunnelConfig = {
  selectedPort: 'AUTO',
  customSetup: false,
  connectionMode: 'Custom SNI',
  customSni: 'free.ooredoo.dz',
  useTcpPayload: true,
  useRealmHost: false,
  preserveSni: true,
  tcpPayloadText:
    'CONNECT [host_port] HTTP/1.1[crlf]Host: free.ooredoo.dz[crlf]Connection: Keep-Alive[crlf][crlf]',
};

const DEFAULT_PROTOCOL_CONFIGS: ProtocolConfigsMap = {
  custom_sni: {
    sniHost: 'free.ooredoo.dz',
    serverPort: '443',
    proxyType: 'SSL/TLS',
    usePayload: true,
    payloadText:
      'CONNECT [host_port] HTTP/1.1[crlf]Host: free.ooredoo.dz[crlf]Connection: Keep-Alive[crlf][crlf]',
    preserveSni: true,
    dnsResolver: '1.1.1.1',
  },
  ssh: {
    server: 'ssh.arnatunnel.net:22@arna_user:arna_pass123',
    username: 'arna_user',
    password: 'arna_pass123',
    port: 22,
    httpProxy: false,
    proxyHost: '104.16.123.96:8080',
    proxyPort: 8080,
    customPayload: false,
    payloadText:
      'GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]',
    sniEnabled: false,
    sniHost: 'www.snapchat.com',
  },
  ssl_ssh: {
    server: 'ssh.arnatunnel.net:443@arna_user:arna_pass123',
    username: 'arna_user',
    password: 'arna_pass123',
    port: 443,
    httpProxy: false,
    proxyHost: '104.16.123.96:8080',
    proxyPort: 8080,
    customPayload: false,
    payloadText:
      'GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]',
    sniEnabled: true,
    sniHost: 'www.snapchat.com',
  },
  dnstt: {
    server: 'dnstt.arnatunnel.net:53@arna_dns:secret99',
    port: 53,
    username: 'arna_dns',
    password: 'secret99',
    dnsResolver: 'Cloudflare DNS (UDP) - 1.1.1.1',
    dnsResolverCustom: '',
    nameserver: 'dns.arnatunnel.net',
    publicKey: 'c64d28e4695b2d718915ae52723c34f20bf803b30',
  },
  openvpn: {
    profileName: 'arna_vpn_fast.ovpn',
    ovpnContent:
      '# Arna OpenVPN Profile Data\nclient\ndev tun\nproto tcp\nremote 149.202.88.19 1194\nresolv-retry infinite\nnobind\npersist-key\npersist-tun\nauth-user-pass\n',
    remoteOverride: false,
    remoteHost: '149.202.88.19:1194',
    remotePort: 1194,
    authCredentials: true,
    username: 'arna_client',
    password: 'secure_tunnel_pass',
    httpProxy: false,
    proxyHost: '104.21.55.2:8080',
    proxyPort: 8080,
    payload: false,
    payloadText: 'CONNECT [host_port] [protocol][crlf]Host: [host][crlf][crlf]',
    sniEnabled: false,
    sniHost: 'www.snapchat.com',
  },
  ssl_ovpn: {
    profileName: 'arna_ssl_ovpn.ovpn',
    ovpnContent:
      '# Arna SSL OpenVPN Profile Data\nclient\ndev tun\nproto tcp\nremote 149.202.88.19 443\nresolv-retry infinite\nnobind\npersist-key\npersist-tun\nauth-user-pass\n',
    remoteOverride: false,
    remoteHost: '149.202.88.19:443',
    remotePort: 443,
    authCredentials: true,
    username: 'arna_client',
    password: 'secure_tunnel_pass',
    httpProxy: false,
    proxyHost: '104.21.55.2:8080',
    proxyPort: 8080,
    payload: false,
    payloadText: 'CONNECT [host_port] [protocol][crlf]Host: [host][crlf][crlf]',
    sniEnabled: true,
    sniHost: 'www.snapchat.com',
  },
  hysteria: {
    server: 'hysteria.arnatunnel.net:443',
    authPassword: 'arna_secret_pass_2026',
    sni: 'www.snapchat.com',
    allowInsecure: true,
    certificatePin: false,
    pinHash: 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855',
    obfuscation: false,
    obfuscationKey: 'salamander_key',
    bandwidthLimit: true,
    uploadMbps: 50,
    downloadMbps: 100,
    portHopping: false,
    portsRange: '20000-50000',
    quicTuning: false,
  },
  v2ray: {
    mode: 'visual',
    protocol: 'VLESS',
    server: 'xray.arnatunnel.net',
    port: 443,
    uuid: 'b831381d-6324-4d53-ad4f-8cda48b30811',
    encryption: 'none',
    flow: 'xtls-rprx-vision',
    transport: 'tcp',
    path: '/',
    security: 'tls',
    sni: 'www.snapchat.com',
    fingerprint: 'chrome',
    alpn: 'h2, http/1.1',
    allowInsecure: false,
    jsonConfig: `{
  "outbounds": [
    {
      "protocol": "vless",
      "settings": {
        "vnext": [
          {
            "address": "xray.arnatunnel.net",
            "port": 443,
            "users": [
              {
                "id": "b831381d-6324-4d53-ad4f-8cda48b30811",
                "encryption": "none",
                "flow": "xtls-rprx-vision"
              }
            ]
          }
        ]
      },
      "streamSettings": {
        "network": "tcp",
        "security": "tls",
        "tlsSettings": {
          "serverName": "www.snapchat.com",
          "fingerprint": "chrome",
          "alpn": ["h2", "http/1.1"]
        }
      }
    }
  ]
}`,
  },
};

function safeReadStorage<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key);
    if (!raw) return fallback;
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === 'object') {
      return { ...fallback, ...parsed };
    }
  } catch {
    // ignore storage errors
  }
  return fallback;
}

export default function App() {
  // App Settings - Default to Arabic & Ocean Teal theme
  const [settings, setSettings] = useState<AppSettings>(() =>
    safeReadStorage('arna_settings_v1', DEFAULT_SETTINGS)
  );

  // Navigation State
  const [activeTab, setActiveTab] = useState<MainTab>('tunnel');
  const [editingProtocol, setEditingProtocol] = useState<ProtocolType | null>(null);
  const [selectedProtocol, setSelectedProtocol] = useState<ProtocolType>(() => {
    try {
      const saved = localStorage.getItem('arna_selected_protocol_v1') as ProtocolType | null;
      return saved || 'custom_sni';
    } catch {
      return 'custom_sni';
    }
  });
  const [protocolConfigs, setProtocolConfigs] = useState<ProtocolConfigsMap>(() =>
    safeReadStorage('arna_protocol_configs_v1', DEFAULT_PROTOCOL_CONFIGS)
  );
  const [activeTool, setActiveTool] = useState<string | null>(null);

  // Dialogs
  const [isDrawerOpen, setIsDrawerOpen] = useState(false);
  const [isAddTimeOpen, setIsAddTimeOpen] = useState(false);
  const [isConfigModalOpen, setIsConfigModalOpen] = useState(false);
  const [isHelpOpen, setIsHelpOpen] = useState(false);
  const [helpTopic, setHelpTopic] = useState<string | undefined>(undefined);

  const isOnline = useOnlineStatus();
  const [internetPrompt, setInternetPrompt] = useState<{
    titleAr: string;
    titleEn: string;
    descAr: string;
    descEn: string;
    onProceed?: () => void;
  } | null>(null);

  const openHelp = (topic?: string) => {
    setHelpTopic(topic);
    setIsHelpOpen(true);
  };

  const requestInternetAccess = (
    descAr: string,
    descEn: string,
    onProceed?: () => void
  ) => {
    setInternetPrompt({
      titleAr: 'طلب الوصول إلى الإنترنت',
      titleEn: 'Internet Access Required',
      descAr,
      descEn,
      onProceed,
    });
  };

  // ABR Tunnel Configuration (persisted)
  const [abrConfig, setAbrConfig] = useState<AbrTunnelConfig>(() =>
    safeReadStorage('arna_abr_config_v1', DEFAULT_ABR_CONFIG)
  );

  // Connection State & Custom Servers
  const [connectionState, setConnectionState] = useState<ConnectionState>('disconnected');
  const [, setRemainingSeconds] = useState(900);
  const [customServers, setCustomServers] = useState<VpnServer[]>(() => {
    try {
      const raw = localStorage.getItem('arna_custom_servers_v1');
      if (raw) {
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed)) return parsed;
      }
    } catch {
      // ignore invalid storage
    }
    return [];
  });
  const allServers: VpnServer[] = [...customServers, ...INITIAL_SERVERS];
  const [selectedServer, setSelectedServer] = useState<VpnServer>(() => {
    try {
      const savedId = localStorage.getItem('arna_selected_server_id_v1');
      if (savedId) {
        const found = allServers.find((s) => s.id === savedId);
        if (found) return found;
      }
    } catch {
      // ignore
    }
    return allServers[0] || INITIAL_SERVERS[0];
  });
  const [activePreset, setActivePreset] = useState<ExportableConfigFile>(() =>
    safeReadStorage('arna_active_preset_v1', READY_MADE_CONFIGS[0])
  );
  const [activeConfigName, setActiveConfigName] = useState<string | null>(() => {
    try {
      return localStorage.getItem('arna_active_config_name_v1') || READY_MADE_CONFIGS[0].name;
    } catch {
      return READY_MADE_CONFIGS[0].name;
    }
  });
  const [liveStats, setLiveStats] = useState({
    rxBytes: 0,
    txBytes: 0,
    downSpeedBps: 0,
    upSpeedBps: 0,
    relayType: 'DIRECT_PROTECTED',
  });
  const prevStatsRef = useRef<{ rx: number; tx: number; ts: number }>({
    rx: 0,
    tx: 0,
    ts: Date.now(),
  });
  const lastRelayKeyRef = useRef<string>('');
  const textApplyTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  // Logs
  const [logs, setLogs] = useState<LogEntry[]>(INITIAL_LOGS);

  useEffect(() => {
    try {
      localStorage.setItem('arna_custom_servers_v1', JSON.stringify(customServers));
    } catch {
      // ignore
    }
  }, [customServers]);

  useEffect(() => {
    try {
      localStorage.setItem('arna_settings_v1', JSON.stringify(settings));
    } catch {
      // ignore
    }
  }, [settings]);

  useEffect(() => {
    try {
      localStorage.setItem('arna_abr_config_v1', JSON.stringify(abrConfig));
    } catch {
      // ignore
    }
  }, [abrConfig]);

  useEffect(() => {
    try {
      localStorage.setItem('arna_selected_protocol_v1', selectedProtocol);
    } catch {
      // ignore
    }
  }, [selectedProtocol]);

  useEffect(() => {
    try {
      localStorage.setItem('arna_protocol_configs_v1', JSON.stringify(protocolConfigs));
    } catch {
      // ignore
    }
  }, [protocolConfigs]);

  useEffect(() => {
    try {
      localStorage.setItem('arna_active_preset_v1', JSON.stringify(activePreset));
      if (activeConfigName) {
        localStorage.setItem('arna_active_config_name_v1', activeConfigName);
      }
    } catch {
      // ignore
    }
  }, [activePreset, activeConfigName]);

  useEffect(() => {
    try {
      localStorage.setItem('arna_selected_server_id_v1', selectedServer.id);
    } catch {
      // ignore
    }
  }, [selectedServer.id]);

  useEffect(() => {
    document.documentElement.dir = settings.language === 'ar' ? 'rtl' : 'ltr';
    document.documentElement.lang = settings.language;
  }, [settings.language]);

  useEffect(() => {
    const activeTheme = THEMES[settings.themeAccent] || THEMES.teal;
    const root = document.documentElement;
    root.style.setProperty('--arna-accent-rgb', activeTheme.rgb);
    root.style.accentColor = activeTheme.primary;
    Object.entries(activeTheme.shades).forEach(([shade, hex]) => {
      root.style.setProperty(`--color-emerald-${shade}`, hex);
      root.style.setProperty(`--color-teal-${shade}`, hex);
    });
  }, [settings.themeAccent]);

  const addLog = useCallback((type: LogEntry['type'], message: string) => {
    const newEntry: LogEntry = {
      id: Date.now().toString() + '-' + Math.floor(Math.random() * 1000),
      time: new Date().toLocaleTimeString(),
      type,
      message,
    };
    setLogs((prev) => [newEntry, ...prev.slice(0, 60)]);
  }, []);

  useEffect(() => {
    window.onArnaNativeVpnStateChanged = (nativeState, txBytes, rxBytes) => {
      if (nativeState === 'connected' || nativeState === 'reconfigured') {
        setConnectionState('connected');
        if (typeof txBytes === 'number' && typeof rxBytes === 'number') {
          setLiveStats((prev) => ({
            ...prev,
            txBytes: Math.max(prev.txBytes, txBytes || 0),
            rxBytes: Math.max(prev.rxBytes, rxBytes || 0),
          }));
        }
        if (nativeState === 'reconfigured') {
          addLog('VPN', `تم تحديث إعدادات نفق VPN النشط فوراً (${selectedServer.name})`);
        } else {
          addLog('VPN', `تم تفعيل نفق VPN النظامي على أندرويد بنجاح (${selectedServer.name})`);
        }
      } else if (nativeState === 'denied') {
        setConnectionState('disconnected');
        addLog('ERROR', 'تم رفض إذن اتصال VPN من نظام أندرويد.');
      } else {
        setConnectionState('disconnected');
        setLiveStats({ rxBytes: 0, txBytes: 0, downSpeedBps: 0, upSpeedBps: 0, relayType: 'DIRECT_PROTECTED' });
        addLog('INFO', 'تم إيقاف نفق VPN النظامي.');
      }
    };

    if (window.ArnaAndroidVpn?.isAvailable() && window.ArnaAndroidVpn.isConnected()) {
      setConnectionState('connected');
    }

    return () => {
      delete window.onArnaNativeVpnStateChanged;
    };
  }, [selectedServer.name, addLog]);

  useEffect(() => {
    let timer: ReturnType<typeof setInterval> | undefined;
    let keepaliveTimer: ReturnType<typeof setInterval> | undefined;

    if (connectionState === 'connected') {
      prevStatsRef.current = { rx: 0, tx: 0, ts: Date.now() };
      timer = setInterval(() => {
        setRemainingSeconds((prev) => {
          if (prev <= 1) {
            if (window.ArnaAndroidVpn?.isAvailable()) {
              window.ArnaAndroidVpn.disconnect();
            }
            setConnectionState('disconnected');
            addLog('INFO', 'انتهت مدة الجلسة المتبقية. يرجى إعادة الاتصال.');
            return 0;
          }
          return prev - 1;
        });

        // Poll native stats on Android every second for accurate speed & total bytes
        if (window.ArnaAndroidVpn?.isAvailable()) {
          try {
            const raw = window.ArnaAndroidVpn.getStatsJson();
            const stats = JSON.parse(raw);
            if (!stats.connected) {
              setConnectionState('disconnected');
              return;
            }
            const now = Date.now();
            const rx = Number(stats.rxBytes || 0);
            const tx = Number(stats.txBytes || 0);
            const dt = Math.max(0.25, (now - prevStatsRef.current.ts) / 1000);
            const dRx = Math.max(0, rx - prevStatsRef.current.rx);
            const dTx = Math.max(0, tx - prevStatsRef.current.tx);
            prevStatsRef.current = { rx, tx, ts: now };
            const relayType = String(stats.relayType || 'DIRECT_PROTECTED');
            const relayStatus = String(stats.relayStatus || '');
            const relayDetail = String(stats.relayDetail || '');
            const relayError = String(stats.relayError || '');
            setLiveStats({
              rxBytes: rx,
              txBytes: tx,
              downSpeedBps: dRx / dt,
              upSpeedBps: dTx / dt,
              relayType: relayDetail || relayType,
            });
            const relayKey = `${relayStatus}|${relayDetail}|${relayError}`;
            if (relayStatus && relayKey !== lastRelayKeyRef.current) {
              lastRelayKeyRef.current = relayKey;
              if (
                relayStatus === 'CONNECTED_SOCKS5' ||
                relayStatus === 'CONNECTED_HTTP_PAYLOAD' ||
                relayStatus === 'CONNECTED_TLS_SNI'
              ) {
                addLog('VPN', `تم ربط النفق الفعلي بنجاح: ${relayDetail}`);
              } else if (relayStatus === 'DIRECT_FALLBACK') {
                addLog(
                  'ERROR',
                  `تحذير: الخادم لم يقبل نفق SOCKS5/HTTP/SNI (${relayError || relayDetail}) — التوجيه الحالي مباشر عبر TUN.`
                );
              }
            }
          } catch {
            // ignore JSON parse issues
          }
        }
      }, 1000);

      keepaliveTimer = setInterval(async () => {
        if (window.ArnaAndroidVpn?.isAvailable()) {
          return;
        }

        // Web/PWA keepalive heartbeat with measured byte accounting
        try {
          const started = performance.now();
          const resp = await fetch(`/api/speed-ping?ts=${Date.now()}`, { cache: 'no-store' });
          const text = await resp.text();
          const elapsedSec = Math.max(0.05, (performance.now() - started) / 1000);
          const rxDelta = new Blob([text]).size + 180;
          const txDelta = 220;
          setLiveStats((prev) => ({
            ...prev,
            rxBytes: prev.rxBytes + rxDelta,
            txBytes: prev.txBytes + txDelta,
            downSpeedBps: rxDelta / elapsedSec,
            upSpeedBps: txDelta / elapsedSec,
            relayType: 'WEB_KEEPALIVE',
          }));
        } catch {
          // keep session resilient across transient network blips
        }
      }, 2500);
    } else if (connectionState === 'disconnected') {
      lastRelayKeyRef.current = '';
      setLiveStats({ rxBytes: 0, txBytes: 0, downSpeedBps: 0, upSpeedBps: 0, relayType: 'DIRECT_PROTECTED' });
    }

    return () => {
      if (timer) clearInterval(timer);
      if (keepaliveTimer) clearInterval(keepaliveTimer);
    };
  }, [connectionState, addLog]);

  const parseHostPort = (rawHostPort: string, defaultPort = 443) => {
    const cleaned = (rawHostPort || '').trim().split('@')[0]?.trim() || '';
    const parts = cleaned.split(':');
    const host = parts[0] || '';
    const port = parts[1] ? parseInt(parts[1], 10) || defaultPort : defaultPort;
    return { host, port };
  };

  const getModeForProtocol = (proto: ProtocolType, port?: number): AbrTunnelConfig['connectionMode'] => {
    if (proto === 'dnstt') return 'SlowDNS';
    if (proto === 'hysteria') return 'Hysteria UDP';
    if (proto === 'ssh' || proto === 'openvpn') {
      return port === 80 || port === 8080 || port === 3128 ? 'Custom Payload' : 'Direct';
    }
    return 'Custom SNI';
  };

  const buildNativePayload = (overrides?: {
    protocol?: ProtocolType;
    abrConfig?: AbrTunnelConfig;
    selectedServer?: VpnServer;
    protocolConfigs?: ProtocolConfigsMap;
    settings?: AppSettings;
    activePreset?: ExportableConfigFile;
    useProtocolEndpoint?: boolean;
  }): NativeVpnPayload => {
    const effAbr = overrides?.abrConfig ?? abrConfig;
    const effServer = overrides?.selectedServer ?? selectedServer;
    const effProtoConfigs = overrides?.protocolConfigs ?? protocolConfigs;
    const effSettings = overrides?.settings ?? settings;
    const effPreset = overrides?.activePreset ?? activePreset ?? READY_MADE_CONFIGS[0];

    const srvParsed = parseHostPort(effServer.ip, 443);
    const hasExplicitHomePort = effAbr.selectedPort.startsWith('P ');
    const homePort = hasExplicitHomePort
      ? parseInt(effAbr.selectedPort.replace('P ', ''), 10) || srvParsed.port
      : srvParsed.port;

    // When Custom Setup is OFF, run strictly using the selected carrier/ready config's OWN protocol, SNI, port & payload
    if (!effAbr.customSetup) {
      const presetProto: ProtocolType = effPreset.protocol || 'custom_sni';
      const presetPort = hasExplicitHomePort ? homePort : effPreset.port || srvParsed.port || 443;
      const presetMode = getModeForProtocol(presetProto, presetPort);
      const isDocIp =
        srvParsed.host.startsWith('198.51.100.') ||
        srvParsed.host.startsWith('203.0.113.') ||
        srvParsed.host.startsWith('192.0.2.');
      const presetServerHost =
        isDocIp && effPreset.server ? parseHostPort(effPreset.server, presetPort).host : srvParsed.host || effPreset.server || '1.1.1.1';
      const presetSni = (effPreset.sniHost || '').trim();
      const presetPayload = effPreset.payloadText || '';
      const presetUsePayload = Boolean(presetPayload.trim()) && presetMode !== 'Direct';
      const presetUseProxy = presetProto === 'ssh' || presetProto === 'openvpn' || presetMode === 'Custom Payload';

      return {
        protocol: presetProto,
        connectionMode: presetMode,
        serverName: effPreset.shortTitle || effPreset.name || effServer.name,
        serverHost: presetServerHost,
        serverPort: presetPort,
        sniHost: presetSni,
        preserveSni: true,
        usePayload: presetUsePayload,
        payloadText: presetPayload,
        useProxy: presetUseProxy,
        proxyHost: '',
        proxyPort: 8080,
        dnsResolver: presetProto === 'dnstt' ? effProtoConfigs.dnstt.dnsResolver || '1.1.1.1' : effProtoConfigs.custom_sni.dnsResolver || '1.1.1.1',
        udpForwarding: effSettings.udpForwarding || presetMode === 'Hysteria UDP' || presetProto === 'hysteria',
        dnsLeakProtection: effSettings.dnsLeakProtection,
        killSwitch: effSettings.killSwitch,
        autoReconnect: effSettings.autoReconnect,
        allowInsecure: true,
        alpn: 'h2, http/1.1',
        transport: presetProto === 'hysteria' ? 'udp' : 'tcp',
        security: presetMode === 'Custom SNI' || presetProto === 'v2ray' ? 'tls' : 'none',
        nameserver: presetProto === 'dnstt' ? effProtoConfigs.dnstt.nameserver : '',
      };
    }

    const effProto = overrides?.protocol ?? selectedProtocol;
    let serverHost = srvParsed.host || '1.1.1.1';
    let serverPort = homePort || 443;
    let sniHost = (effAbr.customSni || '').trim();
    const preserveSni = effAbr.preserveSni;
    let usePayload = effAbr.useTcpPayload;
    let payloadText = effAbr.tcpPayloadText;
    let useProxy = effAbr.connectionMode === 'Custom Payload';
    let proxyHost = '';
    let proxyPort = 8080;
    let authUser = '';
    let authPass = '';
    let dnsResolver = '1.1.1.1';
    let allowInsecure = true;
    let alpn = 'h2, http/1.1';
    let transport = 'tcp';
    let security = effAbr.connectionMode === 'Custom SNI' ? 'tls' : 'none';
    let nameserver = '';

    if (effProto === 'custom_sni') {
      const c = effProtoConfigs.custom_sni;
      sniHost = (effAbr.customSni || c.sniHost || '').trim();
      dnsResolver = c.dnsResolver || '1.1.1.1';
      if (!hasExplicitHomePort && c.serverPort) {
        serverPort = parseInt(c.serverPort, 10) || serverPort;
      }
    } else if (effProto === 'ssh' || effProto === 'ssl_ssh') {
      const c = effProto === 'ssl_ssh' ? effProtoConfigs.ssl_ssh : effProtoConfigs.ssh;
      const pParsed = parseHostPort(c.server, effProto === 'ssl_ssh' ? 443 : 22);
      if (overrides?.useProtocolEndpoint && pParsed.host) {
        serverHost = pParsed.host;
      }
      if (!hasExplicitHomePort) {
        serverPort = c.port || pParsed.port;
      }
      authUser = c.username || '';
      authPass = c.password || '';
      useProxy = c.httpProxy || effAbr.connectionMode === 'Custom Payload';
      if (c.httpProxy && c.proxyHost) {
        if (c.proxyHost.includes('@')) {
          proxyHost = c.proxyHost.trim();
          proxyPort = c.proxyPort || 8080;
        } else {
          const px = parseHostPort(c.proxyHost, c.proxyPort || 8080);
          proxyHost = px.host;
          proxyPort = px.port;
        }
      }
      usePayload = c.customPayload || effAbr.useTcpPayload;
      payloadText = (c.customPayload ? c.payloadText : effAbr.tcpPayloadText) || c.payloadText;
      if (effProto === 'ssl_ssh' && c.sniEnabled !== false) {
        sniHost = (effAbr.customSni || c.sniHost || '').trim();
      }
    } else if (effProto === 'dnstt') {
      const c = effProtoConfigs.dnstt;
      const pParsed = parseHostPort(c.server, 53);
      if (overrides?.useProtocolEndpoint && pParsed.host) {
        serverHost = pParsed.host;
      }
      if (!hasExplicitHomePort) {
        serverPort = c.port || 53;
      }
      dnsResolver = c.dnsResolver || '1.1.1.1';
      nameserver = c.nameserver || '';
    } else if (effProto === 'openvpn' || effProto === 'ssl_ovpn') {
      const c = effProto === 'ssl_ovpn' ? effProtoConfigs.ssl_ovpn : effProtoConfigs.openvpn;
      if (overrides?.useProtocolEndpoint && c.remoteOverride && c.remoteHost) {
        const rParsed = parseHostPort(c.remoteHost, effProto === 'ssl_ovpn' ? 443 : 1194);
        if (rParsed.host) serverHost = rParsed.host;
        if (!hasExplicitHomePort) serverPort = rParsed.port;
      } else if (!hasExplicitHomePort && c.remotePort) {
        serverPort = c.remotePort;
      }
      if (c.authCredentials) {
        authUser = c.username || '';
        authPass = c.password || '';
      }
      useProxy = c.httpProxy || effAbr.connectionMode === 'Custom Payload';
      if (c.httpProxy && c.proxyHost) {
        if (c.proxyHost.includes('@')) {
          proxyHost = c.proxyHost.trim();
          proxyPort = c.proxyPort || 8080;
        } else {
          const px = parseHostPort(c.proxyHost, c.proxyPort || 8080);
          proxyHost = px.host;
          proxyPort = px.port;
        }
      }
      usePayload = c.payload || effAbr.useTcpPayload;
      payloadText = (c.payload ? c.payloadText : effAbr.tcpPayloadText) || c.payloadText;
      if (effProto === 'ssl_ovpn' && c.sniEnabled !== false) {
        sniHost = (effAbr.customSni || c.sniHost || '').trim();
      }
    } else if (effProto === 'hysteria') {
      const c = effProtoConfigs.hysteria;
      const pParsed = parseHostPort(c.server, 443);
      if (overrides?.useProtocolEndpoint && pParsed.host) {
        serverHost = pParsed.host;
      }
      if (!hasExplicitHomePort) serverPort = pParsed.port;
      sniHost = (effAbr.customSni || c.sni || '').trim();
      allowInsecure = c.allowInsecure;
      transport = 'udp';
      security = 'tls';
    } else if (effProto === 'v2ray') {
      const c = effProtoConfigs.v2ray;
      if (overrides?.useProtocolEndpoint && c.server) {
        serverHost = c.server;
      }
      if (!hasExplicitHomePort && c.port) serverPort = c.port;
      sniHost = (effAbr.customSni || c.sni || '').trim();
      allowInsecure = c.allowInsecure;
      alpn = c.alpn;
      transport = c.transport;
      security = c.security;
    }

    return {
      protocol: effProto,
      connectionMode: effAbr.connectionMode,
      serverName: effServer.name,
      serverHost,
      serverPort,
      sniHost,
      preserveSni,
      usePayload: effAbr.connectionMode === 'Direct' ? false : usePayload,
      payloadText,
      useProxy: effAbr.connectionMode === 'Direct' ? false : useProxy,
      proxyHost,
      proxyPort,
      authUser,
      authPass,
      dnsResolver,
      udpForwarding: effSettings.udpForwarding || effAbr.connectionMode === 'Hysteria UDP' || effProto === 'hysteria',
      dnsLeakProtection: effSettings.dnsLeakProtection,
      killSwitch: effSettings.killSwitch,
      autoReconnect: effSettings.autoReconnect,
      allowInsecure,
      alpn,
      transport,
      security,
      nameserver,
    };
  };

  const dispatchNativeConnectOrApply = (payload: NativeVpnPayload, isReapply: boolean) => {
    if (!window.ArnaAndroidVpn?.isAvailable()) return false;
    const json = JSON.stringify(payload);
    if (isReapply && window.ArnaAndroidVpn.applyConfig) {
      window.ArnaAndroidVpn.applyConfig(json);
      return true;
    }
    if (window.ArnaAndroidVpn.connectWithConfig) {
      window.ArnaAndroidVpn.connectWithConfig(json);
      return true;
    }
    window.ArnaAndroidVpn.connect(
      payload.serverHost,
      payload.serverPort,
      payload.sniHost,
      payload.connectionMode,
      payload.serverName
    );
    return true;
  };

  const startHandshakeConnect = async (payloadOverride?: NativeVpnPayload) => {
    const payload = payloadOverride ?? buildNativePayload();
    setConnectionState('connecting');

    const primaryTarget =
      payload.connectionMode === 'Direct'
        ? payload.serverHost
        : payload.sniHost || payload.serverHost || 'www.snapchat.com';

    addLog(
      'INFO',
      `بدء الاتصال عبر ${payload.serverName} · البروتوكول: ${payload.protocol.toUpperCase()} · الوضع: ${payload.connectionMode} · المنفذ: ${payload.serverPort}`
    );

    // Native Android APK path -> triggers real VpnService with full protocol/mode JSON config
    if (window.ArnaAndroidVpn?.isAvailable()) {
      try {
        addLog(
          'VPN',
          `تشغيل نفق VPN النظامي (${payload.protocol} · ${payload.connectionMode} · ${payload.serverHost}:${payload.serverPort}${
            payload.sniHost ? ` · SNI: ${payload.sniHost}` : ''
          })...`
        );
        dispatchNativeConnectOrApply(payload, false);
        return;
      } catch (err) {
        addLog(
          'ERROR',
          `تعذر تشغيل خدمة VPN النظامية: ${err instanceof Error ? err.message : 'خطأ غير معروف'}`
        );
      }
    }

    // Web / PWA path -> real TCP/TLS/SNI probe without fake success fallback
    try {
      const probeStart = performance.now();
      const resp = await fetch(
        `/api/check-host?host=${encodeURIComponent(primaryTarget)}&port=${payload.serverPort}&method=HEAD`,
        { cache: 'no-store' }
      );
      const data = await resp.json();
      const rtt = Math.round(performance.now() - probeStart);
      const tcpOk = Boolean(data.tcp?.connected);
      const tlsOk = Boolean(data.tls?.connected);

      if (data.ok && (tcpOk || tlsOk)) {
        const resolvedIp = (data.ipv4 && data.ipv4[0]) || (data.ipv6 && data.ipv6[0]) || payload.serverHost;
        addLog(
          'SSH',
          `استجابة حقيقية من ${primaryTarget} (${resolvedIp}:${payload.serverPort}) · البينغ: ${
            data.tls?.latencyMs ?? data.tcp?.latencyMs ?? rtt
          } ms${tlsOk ? ` · ${data.tls?.protocol || 'TLS'}` : ' · TCP'}`
        );
        addLog(
          'VPN',
          `تم التحقق من الهوست/المنفذ (${payload.protocol.toUpperCase()} · ${payload.connectionMode}). لتوجيه كامل إنترنت الجهاز عبر النفق استخدم تطبيق أندرويد APK مع سيرفر Proxy/SOCKS5/TLS حقيقي.`
        );
        setConnectionState('connected');
        return;
      }

      const reason =
        data.tcp?.error || data.tls?.error || data.error || 'المنفذ مغلق أو السيرفر غير متاح';
      addLog('ERROR', `فشل الاتصال الحقيقي بـ ${primaryTarget}:${payload.serverPort} — ${reason}`);
      setConnectionState('disconnected');
    } catch (err) {
      addLog('ERROR', `فشل الاتصال بالخادم: ${err instanceof Error ? err.message : 'تحقق من الشبكة'}`);
      setConnectionState('disconnected');
    }
  };

  const applyChangesToActiveVpn = (payload: NativeVpnPayload, reason: string) => {
    if (connectionState !== 'connected') return;

    addLog(
      'VPN',
      `تطبيق فوري على VPN (${reason}): ${payload.protocol.toUpperCase()} · ${payload.connectionMode} · P ${payload.serverPort}${
        payload.sniHost ? ` · ${payload.sniHost}` : ''
      }`
    );

    if (window.ArnaAndroidVpn?.isAvailable()) {
      try {
        dispatchNativeConnectOrApply(payload, true);
      } catch (err) {
        addLog(
          'ERROR',
          `تعذر تطبيق التعديل على VPN: ${err instanceof Error ? err.message : 'خطأ غير معروف'}`
        );
      }
      return;
    }

    // Web/PWA validation log when tuning active tunnel
    const checkTarget =
      payload.connectionMode === 'Direct' ? payload.serverHost : payload.sniHost || payload.serverHost;
    fetch(`/api/check-host?host=${encodeURIComponent(checkTarget)}&port=${payload.serverPort}&method=HEAD`)
      .then((r) => r.json())
      .then((d) => {
        if (d?.ok) {
          addLog(
            'SSH',
            `تم التحقق وتطبيق المسار الجديد (${checkTarget}:${payload.serverPort}) · ${d.tls?.latencyMs ?? d.tcp?.latencyMs ?? 25} ms`
          );
        }
      })
      .catch(() => {
        // Keep active session running
      });
  };

  const ONLINE_TOOLS = new Set(['config_sites', 'server_analyzer', 'speed_test', 'host_checker', 'same_ip']);

  const handleAddServer = (srvData: Omit<VpnServer, 'id'>) => {
    const created: VpnServer = {
      ...srvData,
      id: `srv-custom-${Date.now()}`,
      isCustom: true,
    };
    setCustomServers((prev) => [created, ...prev]);
    setSelectedServer(created);
    addLog('INFO', `تمت إضافة السيرفر المخصص: ${created.name} (${created.ip})`);
    if (connectionState === 'connected') {
      applyChangesToActiveVpn(
        buildNativePayload({ selectedServer: created }),
        `سيرفر ${created.name}`
      );
    }
  };

  const handleDeleteServer = (serverId: string) => {
    setCustomServers((prev) => prev.filter((s) => s.id !== serverId));
    if (selectedServer.id === serverId) {
      setSelectedServer(INITIAL_SERVERS[0]);
    }
    addLog('INFO', 'تم حذف السيرفر المخصص.');
  };

  const handleUpdateServerPing = (serverId: string, ping: number) => {
    setCustomServers((prev) =>
      prev.map((s) => (s.id === serverId ? { ...s, ping } : s))
    );
    setSelectedServer((prev) => (prev.id === serverId ? { ...prev, ping } : prev));
  };

  const handleToggleConnect = () => {
    if (connectionState === 'connected' || connectionState === 'connecting') {
      if (window.ArnaAndroidVpn?.isAvailable()) {
        window.ArnaAndroidVpn.disconnect();
      }
      setConnectionState('disconnected');
      addLog('INFO', 'تم قطع اتصال Arna tunnel.');
    } else if (connectionState === 'disconnected') {
      if (!isOnline && !window.ArnaAndroidVpn?.isAvailable()) {
        requestInternetAccess(
          'تشغيل النفق والاتصال بالخادم يتطلبان اتصالاً بالإنترنت.',
          'Connecting to the VPN server requires internet access.',
          () => startHandshakeConnect()
        );
        return;
      }
      startHandshakeConnect();
    }
  };

  const handleProtocolSelect = (proto: ProtocolType) => {
    setActiveTool(null);
    setEditingProtocol(proto);
    setActiveTab('protocols');
    addLog('INFO', `فتح إعدادات البروتوكول: ${proto}`);
  };

  const handleOpenTool = (toolId: string) => {
    if (toolId === 'config_manager') {
      setIsConfigModalOpen(true);
      return;
    }
    if (ONLINE_TOOLS.has(toolId) && !isOnline && connectionState !== 'connected') {
      requestInternetAccess(
        'هذه الأداة تحتاج إلى إذن الوصول إلى الإنترنت لفتح المواقع أو فحص الشبكة. باقي التطبيق والأدوات المحلية تعمل بدون إنترنت.',
        'This tool requires internet access to fetch live sites or network diagnostics. Other tools work offline.',
        () => {
          setActiveTool(toolId);
          setActiveTab('tools');
        }
      );
      return;
    }
    setActiveTool(toolId);
    setActiveTab('tools');
  };

  const handleApplyExportableConfig = (cfg: ExportableConfigFile) => {
    const proto: ProtocolType = cfg.protocol || 'custom_sni';
    const nextAbr: AbrTunnelConfig = {
      ...abrConfig,
      selectedPort: 'AUTO',
      customSetup: false,
    };

    setActivePreset(cfg);
    setActiveConfigName(cfg.name);
    setAbrConfig(nextAbr);

    addLog('INFO', `تم تشغيل كونفيج ${cfg.shortTitle || cfg.name} ببروتوكوله الخاص (${proto.toUpperCase()})`);
    if (cfg.notes) {
      addLog('INFO', `ملاحظة الكونفيج: ${cfg.notes}`);
    }
    setActiveTab('tunnel');

    if (connectionState === 'connected') {
      applyChangesToActiveVpn(
        buildNativePayload({ protocol: proto, abrConfig: nextAbr, activePreset: cfg }),
        `كونفيج ${cfg.shortTitle || cfg.name}`
      );
    }
  };

  const handleUpdateAbrConfig = (updates: Partial<AbrTunnelConfig>) => {
    const nextAbr: AbrTunnelConfig = { ...abrConfig, ...updates };
    let nextProtocol: ProtocolType = selectedProtocol;

    if (updates.customSetup === false) {
      nextProtocol = activePreset.protocol || 'custom_sni';
    } else if (updates.connectionMode) {
      if (updates.connectionMode === 'SlowDNS') nextProtocol = 'dnstt';
      else if (updates.connectionMode === 'Hysteria UDP') nextProtocol = 'hysteria';
      else if (updates.connectionMode === 'Custom SNI' && (selectedProtocol === 'dnstt' || selectedProtocol === 'hysteria')) {
        nextProtocol = 'custom_sni';
      } else if (updates.connectionMode === 'Custom Payload' && (selectedProtocol === 'dnstt' || selectedProtocol === 'hysteria')) {
        nextProtocol = 'ssh';
      }
      if (nextProtocol !== selectedProtocol) {
        setSelectedProtocol(nextProtocol);
      }
    }

    setAbrConfig(nextAbr);

    if (connectionState === 'connected') {
      const hasTextOnlyChange =
        nextAbr.customSetup &&
        (updates.customSni !== undefined || updates.tcpPayloadText !== undefined) &&
        updates.selectedPort === undefined &&
        updates.connectionMode === undefined &&
        updates.customSetup === undefined;

      if (hasTextOnlyChange) {
        if (textApplyTimerRef.current) clearTimeout(textApplyTimerRef.current);
        textApplyTimerRef.current = setTimeout(() => {
          applyChangesToActiveVpn(
            buildNativePayload({ protocol: nextProtocol, abrConfig: nextAbr }),
            updates.customSni !== undefined ? 'تعديل الهوست SNI' : 'تعديل البايلود'
          );
        }, 850);
      } else {
        const reason =
          updates.customSetup === false
            ? `كونفيج ${activePreset.shortTitle || activePreset.name}`
            : updates.connectionMode
            ? `وضع ${updates.connectionMode}`
            : updates.selectedPort
            ? `المنفذ ${updates.selectedPort}`
            : 'إعداد مخصص';
        applyChangesToActiveVpn(
          buildNativePayload({
            protocol: nextProtocol,
            abrConfig: nextAbr,
            activePreset: updates.customSetup === false ? activePreset : undefined,
          }),
          reason
        );
      }
    }
  };

  const syncProtocolEndpointServer = (host: string, port: number, protoLabel: string): VpnServer => {
    if (!host || host.endsWith('.arnatunnel.net')) {
      return selectedServer;
    }
    const existing = allServers.find((s) => s.ip.split(':')[0].toLowerCase() === host.toLowerCase());
    if (existing) {
      setSelectedServer(existing);
      return existing;
    }
    const created: VpnServer = {
      id: `srv-proto-${protoLabel.toLowerCase().replace(/[^a-z0-9]/g, '')}`,
      name: `${protoLabel} (${host})`,
      country: protoLabel,
      city: `${host}:${port}`,
      countryCode: 'CUSTOM',
      flag: '🌐',
      ip: `${host}:${port}`,
      ping: 28,
      load: 15,
      type: protoLabel,
      speed: '10 Gbps Tunnel',
      isCustom: true,
    };
    setCustomServers((prev) => [created, ...prev.filter((s) => s.id !== created.id)]);
    setSelectedServer(created);
    return created;
  };

  const completeProtocolSave = (
    proto: ProtocolType,
    nextProtoConfigs: ProtocolConfigsMap,
    abrUpdates: Partial<AbrTunnelConfig>,
    serverForEndpoint?: VpnServer,
    logMessage?: string
  ) => {
    const nextAbr: AbrTunnelConfig = { ...abrConfig, ...abrUpdates };
    setProtocolConfigs(nextProtoConfigs);
    setSelectedProtocol(proto);
    setAbrConfig(nextAbr);
    setEditingProtocol(null);
    setActiveTab('tunnel');
    if (logMessage) addLog('VPN', logMessage);

    const payload = buildNativePayload({
      protocol: proto,
      abrConfig: nextAbr,
      selectedServer: serverForEndpoint ?? selectedServer,
      protocolConfigs: nextProtoConfigs,
      useProtocolEndpoint: true,
    });

    if (connectionState === 'connected') {
      applyChangesToActiveVpn(payload, `بروتوكول ${proto.toUpperCase()}`);
    } else {
      startHandshakeConnect(payload);
    }
  };

  const currentPayloadSummary = buildNativePayload();

  return (
    <div
      className={`min-h-screen bg-[#070b14] text-slate-100 ${
        settings.backgroundAnimation ? 'bg-circuit-grid' : ''
      }`}
    >
      <div className="max-w-md mx-auto min-h-screen flex flex-col relative pb-4 shadow-2xl border-x border-slate-900/60 bg-[#080d19]/95">
        {/* SIDE DRAWER */}
        <SideDrawer
          isOpen={isDrawerOpen}
          onClose={() => setIsDrawerOpen(false)}
          activeProtocol={selectedProtocol}
          onSelectProtocol={handleProtocolSelect}
          onOpenTool={handleOpenTool}
          onOpenTunnelHome={() => {
            setActiveTab('tunnel');
            setEditingProtocol(null);
            setActiveTool(null);
          }}
          onOpenSettings={() => setActiveTab('settings')}
          onOpenConfigManager={() => setIsConfigModalOpen(true)}
          onOpenHelp={openHelp}
          settings={settings}
          onUpdateSettings={(up) => setSettings((s) => ({ ...s, ...up }))}
        />

        {/* MAIN BODY VIEW ROUTER */}
        <main className="flex-1 p-4 overflow-y-auto">
          <AppHeader
            connectionState={connectionState}
            onOpenDrawer={() => setIsDrawerOpen(true)}
            onOpenConfigManager={() => setIsConfigModalOpen(true)}
            onOpenHelp={openHelp}
            onChangeTheme={(themeAccent) => setSettings((s) => ({ ...s, themeAccent }))}
            language={settings.language}
            themeAccent={settings.themeAccent}
            showBackToTunnel={activeTab !== 'tunnel'}
            onBackToTunnel={() => {
              setActiveTab('tunnel');
              setEditingProtocol(null);
              setActiveTool(null);
            }}
          />

          {/* TAB 1: TUNNEL HOME */}
          {(activeTab === 'tunnel' ||
            (activeTab === 'protocols' && !editingProtocol) ||
            (activeTab === 'tools' && !activeTool)) && (
            <AbrHomeView
              connectionState={connectionState}
              onToggleConnect={handleToggleConnect}
              selectedServer={selectedServer}
              servers={allServers}
              onSelectServer={(srv) => {
                setSelectedServer(srv);
                addLog('INFO', `تم تغيير السيرفر إلى: ${srv.country} (${srv.city || ''})`);
                if (connectionState === 'connected') {
                  applyChangesToActiveVpn(
                    buildNativePayload({ selectedServer: srv }),
                    `السيرفر ${srv.name}`
                  );
                }
              }}
              onAddServer={handleAddServer}
              onDeleteServer={handleDeleteServer}
              onOpenServerAnalyzer={() => handleOpenTool('server_analyzer')}
              abrConfig={abrConfig}
              onUpdateAbrConfig={handleUpdateAbrConfig}
              onApplyConfig={handleApplyExportableConfig}
              activeConfigName={activeConfigName}
              activePreset={activePreset}
              onOpenLogs={() => handleOpenTool('logs')}
              onOpenVpnShare={() => handleOpenTool('vpn_share')}
              liveStats={liveStats}
              effectiveEndpoint={`P ${currentPayloadSummary.serverPort}${
                currentPayloadSummary.sniHost ? ` · ${currentPayloadSummary.sniHost}` : ''
              }`}
              language={settings.language}
              themeAccent={settings.themeAccent}
            />
          )}

          {/* TAB 2: PROTOCOLS */}
          {activeTab === 'protocols' && editingProtocol && (
            <div>

              {editingProtocol === 'custom_sni' && (
                <CustomSniConfig
                  initialConfig={{
                    ...protocolConfigs.custom_sni,
                    sniHost: abrConfig.customSni || protocolConfigs.custom_sni.sniHost,
                    serverPort:
                      abrConfig.selectedPort === 'AUTO'
                        ? protocolConfigs.custom_sni.serverPort || '443'
                        : abrConfig.selectedPort.replace('P ', ''),
                    payloadText: abrConfig.tcpPayloadText || protocolConfigs.custom_sni.payloadText,
                    usePayload: abrConfig.useTcpPayload,
                    preserveSni: abrConfig.preserveSni,
                  }}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, custom_sni: cfg };
                    completeProtocolSave(
                      'custom_sni',
                      nextProtoConfigs,
                      {
                        customSni: cfg.sniHost,
                        selectedPort: `P ${cfg.serverPort}`,
                        tcpPayloadText: cfg.payloadText,
                        useTcpPayload: cfg.usePayload,
                        preserveSni: cfg.preserveSni,
                        connectionMode: 'Custom SNI',
                        customSetup: true,
                      },
                      undefined,
                      `تطبيق كوستوم SNI: ${cfg.sniHost} عبر المنفذ ${cfg.serverPort}`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}

              {editingProtocol === 'ssh' && (
                <SSHConfig
                  isSslMode={false}
                  initialConfig={protocolConfigs.ssh}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, ssh: cfg };
                    const srvHost = cfg.server.split('@')[0]?.split(':')[0] || '';
                    const epSrv = syncProtocolEndpointServer(srvHost, cfg.port, 'SSH Custom');
                    completeProtocolSave(
                      'ssh',
                      nextProtoConfigs,
                      {
                        selectedPort: `P ${cfg.port}`,
                        connectionMode: cfg.httpProxy || cfg.customPayload ? 'Custom Payload' : 'Direct',
                        useTcpPayload: cfg.customPayload,
                        tcpPayloadText: cfg.payloadText,
                        customSetup: true,
                      },
                      epSrv,
                      `تطبيق SSH المخصص: ${cfg.server}`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}

              {editingProtocol === 'ssl_ssh' && (
                <SSHConfig
                  isSslMode={true}
                  initialConfig={protocolConfigs.ssl_ssh}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, ssl_ssh: cfg };
                    const srvHost = cfg.server.split('@')[0]?.split(':')[0] || '';
                    const epSrv = syncProtocolEndpointServer(srvHost, cfg.port, 'SSL/TLS SSH');
                    completeProtocolSave(
                      'ssl_ssh',
                      nextProtoConfigs,
                      {
                        selectedPort: `P ${cfg.port}`,
                        connectionMode: 'Custom SNI',
                        customSni: cfg.sniHost || abrConfig.customSni,
                        useTcpPayload: cfg.customPayload,
                        tcpPayloadText: cfg.payloadText,
                        customSetup: true,
                      },
                      epSrv,
                      `تطبيق SSL/TLS SSH (SNI: ${cfg.sniHost || 'auto'})`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}

              {editingProtocol === 'dnstt' && (
                <DNSTTConfig
                  initialConfig={protocolConfigs.dnstt}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, dnstt: cfg };
                    const srvHost = cfg.server.split('@')[0]?.split(':')[0] || '';
                    const epSrv = syncProtocolEndpointServer(srvHost, cfg.port, 'DNSTT SlowDNS');
                    completeProtocolSave(
                      'dnstt',
                      nextProtoConfigs,
                      {
                        selectedPort: `P ${cfg.port}`,
                        connectionMode: 'SlowDNS',
                        customSetup: true,
                      },
                      epSrv,
                      `تطبيق DNSTT SlowDNS مع ${cfg.dnsResolver} (${cfg.nameserver})`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}

              {editingProtocol === 'openvpn' && (
                <OpenVPNConfig
                  isSslMode={false}
                  initialConfig={protocolConfigs.openvpn}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, openvpn: cfg };
                    const rHost = cfg.remoteOverride ? cfg.remoteHost.split(':')[0] : '';
                    const epSrv = syncProtocolEndpointServer(rHost, cfg.remotePort, 'OpenVPN');
                    completeProtocolSave(
                      'openvpn',
                      nextProtoConfigs,
                      {
                        selectedPort: `P ${cfg.remotePort}`,
                        connectionMode: cfg.httpProxy || cfg.payload ? 'Custom Payload' : 'Direct',
                        useTcpPayload: cfg.payload,
                        tcpPayloadText: cfg.payloadText,
                        customSetup: true,
                      },
                      epSrv,
                      `تطبيق OpenVPN: ${cfg.profileName}`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}

              {editingProtocol === 'ssl_ovpn' && (
                <OpenVPNConfig
                  isSslMode={true}
                  initialConfig={protocolConfigs.ssl_ovpn}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, ssl_ovpn: cfg };
                    const rHost = cfg.remoteOverride ? cfg.remoteHost.split(':')[0] : '';
                    const epSrv = syncProtocolEndpointServer(rHost, cfg.remotePort, 'SSL OpenVPN');
                    completeProtocolSave(
                      'ssl_ovpn',
                      nextProtoConfigs,
                      {
                        selectedPort: `P ${cfg.remotePort}`,
                        connectionMode: 'Custom SNI',
                        customSni: cfg.sniHost || abrConfig.customSni,
                        useTcpPayload: cfg.payload,
                        tcpPayloadText: cfg.payloadText,
                        customSetup: true,
                      },
                      epSrv,
                      `تطبيق SSL/TLS OVPN (${cfg.profileName})`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}

              {editingProtocol === 'hysteria' && (
                <HysteriaConfig
                  initialConfig={protocolConfigs.hysteria}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, hysteria: cfg };
                    const hParsed = parseHostPort(cfg.server, 443);
                    const epSrv = syncProtocolEndpointServer(hParsed.host, hParsed.port, 'Hysteria UDP');
                    completeProtocolSave(
                      'hysteria',
                      nextProtoConfigs,
                      {
                        selectedPort: `P ${hParsed.port}`,
                        connectionMode: 'Hysteria UDP',
                        customSni: cfg.sni || abrConfig.customSni,
                        customSetup: true,
                      },
                      epSrv,
                      `تطبيق Hysteria UDP (${cfg.downloadMbps} Mbps · SNI: ${cfg.sni})`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}

              {editingProtocol === 'v2ray' && (
                <V2RayConfig
                  initialConfig={protocolConfigs.v2ray}
                  isConnected={connectionState === 'connected'}
                  onSaveAndConnect={(cfg) => {
                    const nextProtoConfigs = { ...protocolConfigs, v2ray: cfg };
                    const epSrv = syncProtocolEndpointServer(cfg.server, cfg.port, `Xray ${cfg.protocol}`);
                    completeProtocolSave(
                      'v2ray',
                      nextProtoConfigs,
                      {
                        selectedPort: `P ${cfg.port}`,
                        connectionMode: cfg.security === 'none' ? 'Direct' : 'Custom SNI',
                        customSni: cfg.sni || abrConfig.customSni,
                        customSetup: true,
                      },
                      epSrv,
                      `تطبيق Xray ${cfg.protocol} (${cfg.transport.toUpperCase()} · ${cfg.security.toUpperCase()})`
                    );
                  }}
                  onBack={() => {
                    setEditingProtocol(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  themeAccent={settings.themeAccent}
                  language={settings.language}
                />
              )}
            </div>
          )}

          {/* TAB 3: TOOLS & LOGS */}
          {activeTab === 'tools' && activeTool && (
            <div>
              {activeTool === 'logs' && (
                <ConnectionLogs
                  logs={logs}
                  onClearLogs={() => setLogs([])}
                  onRefreshLogs={() => addLog('INFO', 'تم تحديث سجلات الاتصال')}
                  onBack={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                />
              )}

              {activeTool === 'vpn_share' && (
                <VpnHotspotShare
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                  connectionState={connectionState}
                  selectedServer={selectedServer}
                  abrConfig={abrConfig}
                  onToggleConnect={handleToggleConnect}
                  onBack={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  onLog={(type, message) => addLog(type, message)}
                />
              )}

              {activeTool === 'config_sites' && (
                <ConfigSitesTool
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                  onBack={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  connectionState={connectionState}
                  onToggleConnect={handleToggleConnect}
                  isOnline={isOnline}
                  onRequestInternet={(descAr, descEn) =>
                    requestInternetAccess(descAr, descEn)
                  }
                />
              )}

              {(activeTool === 'server_analyzer' ||
                activeTool === 'speed_test' ||
                activeTool === 'host_checker' ||
                activeTool === 'same_ip') && (
                <ServerAnalyzer
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                  servers={allServers}
                  onAddServer={handleAddServer}
                  onUpdateServerPing={handleUpdateServerPing}
                  connectionState={connectionState}
                  onToggleConnect={handleToggleConnect}
                  isOnline={isOnline}
                  onRequestInternet={(descAr, descEn) =>
                    requestInternetAccess(descAr, descEn)
                  }
                  initialTab={
                    activeTool === 'speed_test'
                      ? 'speed'
                      : activeTool === 'host_checker'
                      ? 'host_sni'
                      : activeTool === 'same_ip'
                      ? 'ip_san'
                      : 'servers'
                  }
                  onBack={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                />
              )}

              {activeTool === 'payload_gen' && (
                <PayloadGenerator
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                  onBack={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                  onApplyPayload={(p, sniHost) => {
                    const nextAbr: AbrTunnelConfig = {
                      ...abrConfig,
                      tcpPayloadText: p,
                      useTcpPayload: true,
                      connectionMode: 'Custom Payload',
                      customSetup: true,
                      customSni: sniHost || abrConfig.customSni,
                    };
                    setAbrConfig(nextAbr);
                    addLog('INFO', `تم حقن البايلود والهوست ${sniHost || ''} في نفق Arna tunnel`);
                    setActiveTool(null);
                    setActiveTab('tunnel');
                    if (connectionState === 'connected') {
                      applyChangesToActiveVpn(
                        buildNativePayload({ abrConfig: nextAbr }),
                        'حقن البايلود الجديد'
                      );
                    }
                  }}
                />
              )}

              {activeTool === 'fingerprint' && (
                <DeviceFingerprint
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                  onClose={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                />
              )}

              {activeTool === 'diagnostics' && (
                <SystemDiagnostics
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                  onBack={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                />
              )}

              {activeTool === 'encoder' && (
                <EncoderDecoder
                  language={settings.language}
                  themeAccent={settings.themeAccent}
                  onBack={() => {
                    setActiveTool(null);
                    setActiveTab('tunnel');
                  }}
                  onOpenHelp={openHelp}
                />
              )}
            </div>
          )}

          {/* TAB 5: SETTINGS */}
          {activeTab === 'settings' && (
            <SettingsView
              settings={settings}
              onUpdateSettings={(up) => {
                const nextSettings = { ...settings, ...up };
                setSettings(nextSettings);
                if (
                  connectionState === 'connected' &&
                  (up.udpForwarding !== undefined ||
                    up.dnsLeakProtection !== undefined ||
                    up.killSwitch !== undefined)
                ) {
                  applyChangesToActiveVpn(
                    buildNativePayload({ settings: nextSettings }),
                    'تعديل إعدادات أمان VPN'
                  );
                }
              }}
              language={settings.language}
              themeAccent={settings.themeAccent}
              onOpenHelp={() => openHelp('start')}
              onResetSettings={() => {
                setSettings(DEFAULT_SETTINGS);
                addLog('INFO', 'تمت استعادة الإعدادات الافتراضية');
                if (connectionState === 'connected') {
                  applyChangesToActiveVpn(
                    buildNativePayload({ settings: DEFAULT_SETTINGS }),
                    'استعادة الإعدادات الافتراضية'
                  );
                }
              }}
            />
          )}
        </main>

        {/* MODALS */}
        <AddTimeModal
          isOpen={isAddTimeOpen}
          onClose={() => setIsAddTimeOpen(false)}
          onAddTimeSeconds={(sec) => {
            setRemainingSeconds((p) => p + sec);
            addLog('INFO', `تم تمديد وقت الجلسة بمقدار +${Math.round(sec / 60)} دقيقة`);
          }}
          language={settings.language}
          themeAccent={settings.themeAccent}
        />

        <ConfigManagerModal
          isOpen={isConfigModalOpen}
          onClose={() => setIsConfigModalOpen(false)}
          onApplyConfig={handleApplyExportableConfig}
          onOpenHelp={openHelp}
          activeServer={selectedServer}
          activeSni={abrConfig.customSni}
          language={settings.language}
          themeAccent={settings.themeAccent}
        />

        <HelpCenterModal
          isOpen={isHelpOpen}
          onClose={() => setIsHelpOpen(false)}
          initialTopic={helpTopic}
          language={settings.language}
          themeAccent={settings.themeAccent}
        />

        {/* INTERNET ACCESS REQUEST MODAL FOR ONLINE TOOLS & PROTOCOLS WHEN OFFLINE */}
        {internetPrompt && (
          <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/80 backdrop-blur-md animate-fade-in">
            <div className="w-full max-w-sm bg-[#0a101d] border border-emerald-500/40 rounded-3xl p-5 shadow-2xl space-y-4">
              <div className="flex items-center gap-3">
                <div className="w-11 h-11 rounded-2xl bg-emerald-500/15 border border-emerald-500/40 flex items-center justify-center text-emerald-400 shrink-0">
                  <WifiOff className="w-5 h-5" />
                </div>
                <div>
                  <h3 className="text-sm font-bold text-white">
                    {settings.language === 'ar' ? internetPrompt.titleAr : internetPrompt.titleEn}
                  </h3>
                  <p className="text-[11px] text-emerald-300 font-mono">
                    {settings.language === 'ar' ? 'التطبيق يعمل بدون إنترنت (وضع أوفلاين)' : 'App Offline Mode Active'}
                  </p>
                </div>
              </div>

              <p className="text-xs text-slate-300 leading-relaxed">
                {settings.language === 'ar' ? internetPrompt.descAr : internetPrompt.descEn}
              </p>

              <div className="space-y-2 pt-1">
                <button
                  type="button"
                  onClick={() => {
                    if (navigator.onLine) {
                      const proceed = internetPrompt.onProceed;
                      setInternetPrompt(null);
                      if (proceed) proceed();
                    } else {
                      addLog('INFO', 'لا يزال الجهاز غير متصل بالإنترنت.');
                    }
                  }}
                  className="w-full py-2.5 px-3 rounded-xl bg-emerald-500 hover:bg-emerald-400 text-slate-950 font-bold text-xs flex items-center justify-center gap-2 transition-all active:scale-95"
                >
                  {isOnline ? <Wifi className="w-4 h-4" /> : <RefreshCw className="w-4 h-4" />}
                  <span>
                    {settings.language === 'ar'
                      ? isOnline
                        ? 'تم الاتصال — متابعة الآن'
                        : 'إعادة فحص الاتصال بالإنترنت'
                      : 'Check Internet & Retry'}
                  </span>
                </button>

                <div className="grid grid-cols-2 gap-2">
                  {internetPrompt.onProceed && (
                    <button
                      type="button"
                      onClick={() => {
                        const proceed = internetPrompt.onProceed;
                        setInternetPrompt(null);
                        if (proceed) proceed();
                      }}
                      className="py-2 rounded-xl bg-slate-900 border border-slate-800 text-slate-300 hover:text-white text-xs font-bold"
                    >
                      {settings.language === 'ar' ? 'متابعة أوفلاين' : 'Continue Anyway'}
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => setInternetPrompt(null)}
                    className={`py-2 rounded-xl bg-slate-950 border border-slate-800 text-slate-400 hover:text-white text-xs font-bold ${
                      internetPrompt.onProceed ? '' : 'col-span-2'
                    }`}
                  >
                    {settings.language === 'ar' ? 'إلغاء' : 'Cancel'}
                  </button>
                </div>
              </div>
            </div>
          </div>
        )}

        {/* NON-INTRUSIVE OFFLINE MODE BADGE */}
        {!isOnline && (
          <div className="fixed bottom-3 left-3 z-40 flex items-center gap-2 rounded-xl bg-emerald-500/95 px-3 py-1.5 text-[11px] font-bold text-slate-950 shadow-lg pointer-events-none">
            <span className="h-2 w-2 rounded-full bg-slate-950 animate-pulse" />
            <span>
              {settings.language === 'ar'
                ? 'وضع الأوفلاين — يعمل بدون نت'
                : 'Offline Mode — Cached App'}
            </span>
          </div>
        )}
      </div>
    </div>
  );
}
