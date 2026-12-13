package com.arnatunnel.app;

import java.lang.reflect.Method;

/**
 * Pure Java reflection bridge to org.amnezia.awg.hevtunnel.TProxyService
 * so hevtunnel can be scoped as runtimeOnly and Kotlin 2.0.x compiles cleanly
 * without reading Kotlin 2.2 module metadata on the compile classpath.
 */
public final class TProxyBridge {

    private static final String TARGET_CLASS = "org.amnezia.awg.hevtunnel.TProxyService";
    private static volatile Method startMethod;
    private static volatile Method stopMethod;
    private static volatile Method getStatsMethod;
    private static volatile boolean initialized;

    private TProxyBridge() {
    }

    private static void ensureInitialized() {
        if (initialized) {
            return;
        }
        synchronized (TProxyBridge.class) {
            if (initialized) {
                return;
            }
            try {
                Class<?> cls = Class.forName(TARGET_CLASS);
                startMethod = cls.getMethod("TProxyStartService", String.class, int.class);
                stopMethod = cls.getMethod("TProxyStopService");
                getStatsMethod = cls.getMethod("TProxyGetStats");
            } catch (Throwable ignored) {
            } finally {
                initialized = true;
            }
        }
    }

    public static void start(String configPath, int tunFd) {
        ensureInitialized();
        Method m = startMethod;
        if (m == null) {
            return;
        }
        try {
            m.invoke(null, configPath, tunFd);
        } catch (Throwable ignored) {
        }
    }

    public static void stop() {
        ensureInitialized();
        Method m = stopMethod;
        if (m == null) {
            return;
        }
        try {
            m.invoke(null);
        } catch (Throwable ignored) {
        }
    }

    public static long[] getStats() {
        ensureInitialized();
        Method m = getStatsMethod;
        if (m == null) {
            return null;
        }
        try {
            Object res = m.invoke(null);
            return (res instanceof long[]) ? (long[]) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
