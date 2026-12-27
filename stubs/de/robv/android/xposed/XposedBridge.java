package de.robv.android.xposed;

/** 编译期桩，不进 dex。 */
public final class XposedBridge {
    public static void log(String text) { }
    public static void log(Throwable t) { }
    public static void log(String text, Throwable t) { }
}
