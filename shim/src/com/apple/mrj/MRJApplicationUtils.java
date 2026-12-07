package com.apple.mrj;

import java.lang.reflect.*;

/**
 * Stand-in for Apple's long-removed MRJ toolkit. Hooks the app's About,
 * Preferences and Quit handlers into the macOS application menu using
 * java.awt.Desktop (Java 9+) or com.apple.eawt.Application (Java 8).
 */
public class MRJApplicationUtils {

    public static void registerQuitHandler(final MRJQuitHandler h) {
        install("QuitHandler", "setQuitHandler", new Callback() {
            public void call(Object[] args) {
                h.handleQuit();
                // If the app did not exit (e.g. user cancelled), tell macOS not to quit.
                if (args != null && args.length > 1 && args[1] != null) {
                    try { args[1].getClass().getMethod("cancelQuit").invoke(args[1]); } catch (Throwable t) { }
                }
            }
        });
    }

    public static void registerPrefsHandler(final MRJPrefsHandler h) {
        install("PreferencesHandler", "setPreferencesHandler", new Callback() {
            public void call(Object[] args) { h.handlePrefs(); }
        });
    }

    public static void registerAboutHandler(final MRJAboutHandler h) {
        install("AboutHandler", "setAboutHandler", new Callback() {
            public void call(Object[] args) { h.handleAbout(); }
        });
    }

    public static void registerOpenDocumentHandler(final MRJOpenDocumentHandler h) {
        install("OpenFilesHandler", "setOpenFileHandler", new Callback() {
            public void call(Object[] args) {
                try {
                    java.util.List files = (java.util.List) args[0].getClass().getMethod("getFiles").invoke(args[0]);
                    for (Object f : files) h.handleOpenFile((java.io.File) f);
                } catch (Throwable t) { }
            }
        });
    }

    interface Callback { void call(Object[] args); }

    private static void install(String iface, String setter, final Callback cb) {
        // Java 9+: java.awt.Desktop
        try {
            Class<?> hc = Class.forName("java.awt.desktop." + iface);
            Object proxy = makeProxy(hc, cb);
            Object desktop = Class.forName("java.awt.Desktop").getMethod("getDesktop").invoke(null);
            String s = setter.equals("setOpenFileHandler") ? "setOpenFileHandler" : setter;
            desktop.getClass().getMethod(s, hc).invoke(desktop, proxy);
            return;
        } catch (Throwable t) { }
        // Java 8 on macOS: com.apple.eawt
        try {
            Class<?> hc = Class.forName("com.apple.eawt." + iface);
            Object proxy = makeProxy(hc, cb);
            Object app = Class.forName("com.apple.eawt.Application").getMethod("getApplication").invoke(null);
            app.getClass().getMethod(setter, hc).invoke(app, proxy);
        } catch (Throwable t) { }
    }

    private static Object makeProxy(Class<?> hc, final Callback cb) {
        return Proxy.newProxyInstance(hc.getClassLoader(), new Class<?>[] { hc }, new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] args) {
                if (m.getDeclaringClass() == Object.class) {
                    if (m.getName().equals("hashCode")) return System.identityHashCode(p);
                    if (m.getName().equals("equals")) return p == args[0];
                    return "MRJProxy";
                }
                final Object[] a = args;
                java.awt.EventQueue.invokeLater(new Runnable() { public void run() { cb.call(a); } });
                return null;
            }
        });
    }
}
