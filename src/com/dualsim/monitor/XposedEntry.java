package com.dualsim.monitor;

import android.content.Context;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 入口。
 *
 * 这里刻意**不使用** XposedHelpers / hook 任何方法：
 * 这个 LSPosed 版本把 Xposed API 做了混淆改名，
 * 编译期按标准签名写的 findAndHookMethod 在运行时会 NoSuchMethodError。
 *
 * 但 handleLoadPackage 本身是能进来的，而此刻我们已经在目标进程里了，
 * 所以直接用反射拿 ActivityThread 的 systemContext，起一个线程干活即可。
 */
public final class XposedEntry implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        final String pkg = lp.packageName == null ? "" : lp.packageName;
        final String proc = lp.processName == null ? "" : lp.processName;

        // 先留痕，无条件
        log("[双卡流量] load pkg=" + pkg + " proc=" + proc + " first=" + lp.isFirstApplication);

        if (!isTarget(pkg)) return;

        log("[双卡流量] 命中目标 " + pkg + "/" + proc + "，等进程就绪后取 Context");

        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                // 进程刚注入时 ActivityThread 还没建好，轮询等它
                for (int i = 0; i < 180; i++) {
                    try {
                        Context ctx = grabContext();
                        if (ctx != null) {
                            log("[双卡流量] 拿到 Context: " + ctx.getPackageName());
                            Monitor.start(ctx);
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                    try { Thread.sleep(1000L); } catch (InterruptedException e) { return; }
                }
                log("[双卡流量] 180 秒内没拿到 Context，放弃");
            }
        }, "dualsim-boot");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 反射取 Context。
     *
     * 必须用 getApplication()：它的包名是 com.android.phone，和进程 uid 1001 匹配，
     * 系统在每次权限校验时都会核对「包名属不属于该 uid」。
     * 用 getSystemContext() 拿到的包名是 "android"，所有校验都会报
     * "android does not belong to uid 1001" 而被拒。
     */
    private static Context grabContext() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method current = atClass.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object at = current.invoke(null);
            if (at == null) return null;

            java.lang.reflect.Method ga = atClass.getDeclaredMethod("getApplication");
            ga.setAccessible(true);
            Object app = ga.invoke(at);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) { }
        return null;
    }

    private static boolean isTarget(String pkg) {
        return "system".equals(pkg)                    // LSPosed 对 system_server 的标识
                || "android".equals(pkg)               // system_server 常规包名
                || "com.android.phone".equals(pkg)     // 电话：权限最全，首选
                || "com.android.settings".equals(pkg)
                || "com.android.systemui".equals(pkg);
    }

    private static void log(String s) {
        try { android.util.Log.i("DualSim", s); } catch (Throwable ignored) { }
        try { XposedBridge.log(s); } catch (Throwable ignored) { }
    }
}
