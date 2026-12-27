package com.dualsim.monitor;

import android.util.Log;

import de.robv.android.xposed.XposedBridge;

/** 日志：logcat + LSPosed 日志各一份，排查用。 */
public final class L {

    public static final String TAG = "DualSim";

    private L() { }

    public static void i(String msg) {
        Log.i(TAG, msg);
        try { XposedBridge.log("[双卡流量] " + msg); } catch (Throwable ignored) { }
    }

    public static void e(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        try { XposedBridge.log("[双卡流量] " + msg + " : " + t); } catch (Throwable ignored) { }
    }
}
