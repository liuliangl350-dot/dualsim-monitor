package com.dualsim.monitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.provider.Settings;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v4 守护逻辑
 *
 * 按用户要求：
 *  - 不加防护（不做 debounce / 不做白名单校验），只保证动作本身正确
 *  - 加事件日志，方便以后修 bug；只在"有事件"时写，不做每次轮询落盘（控功耗）
 *  - 换卡自动识别：按 ICCID 认卡，新卡自动建档，同卡换回来自动带出原配置
 *  - 状态写入做节流，避免每分钟写系统设置
 */
public final class Monitor implements Runnable {

    private static volatile boolean sStarted = false;

    private final Context sys;
    private static final Map<String, String> sState = new HashMap<>();

    private static final StringBuilder sLog = new StringBuilder();
    private static final int LOG_MAX = 1800;
    private static final SimpleDateFormat TS = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);

    private long lastStatusWrite = 0L;
    private String lastDefKey = "";
    private int lastSimCount = -1;

    /** 指令唤醒：App 写 dualsim_cmd 时立刻醒来，不用等 60 秒轮询 */
    private final Object mLock = new Object();
    private volatile boolean mWake = false;
    /** 本次 tick 是否强制写状态（手动刷新时用） */
    private boolean forceStatus = false;
    /** 本轮待执行的切换指令（在拿到卡列表之后才执行） */
    private String pendingSwitch = "";

    private final StringBuilder probe = new StringBuilder();

    private Monitor(Context sys) {
        this.sys = sys;
    }

    public static void start(Context sysCtx) {
        if (sysCtx == null || sStarted) return;
        synchronized (Monitor.class) {
            if (sStarted) return;
            sStarted = true;
        }
        Thread t = new Thread(new Monitor(sysCtx), "dualsim-monitor");
        t.setDaemon(true);
        t.start();
        L.i("监控线程启动 ctx=" + sysCtx.getPackageName());
    }

    @Override
    public void run() {
        registerCmdObserver();
        try { Thread.sleep(15000L); } catch (InterruptedException ignored) { }
        logEvent("守护启动");
        while (true) {
            int wait = 60;
            try {
                Config cfg = readConfig();
                if (cfg != null) {
                    if (!cfg.enabled) {
                        wait = 300;                      // 总开关关掉：只偶尔看一眼配置
                    } else {
                        wait = Math.max(30, cfg.intervalSec);
                        tick(cfg);
                    }
                }
            } catch (Throwable t) {
                logEvent("tick 异常: " + t.getClass().getSimpleName());
                L.e("tick 失败", t);
            }
            // 可被指令立刻唤醒
            synchronized (mLock) {
                if (!mWake) {
                    try { mLock.wait(wait * 1000L); } catch (InterruptedException ignored) { }
                }
                mWake = false;
            }
        }
    }

    private void registerCmdObserver() {
        try {
            sys.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Config.K_CMD), false,
                    new android.database.ContentObserver(null) {
                        @Override
                        public void onChange(boolean selfChange) {
                            synchronized (mLock) {
                                mWake = true;
                                mLock.notifyAll();
                            }
                        }
                    });
        } catch (Throwable t) {
            L.e("注册指令监听失败", t);
        }
    }

    // ================= 主逻辑 =================

    private void tick(Config cfg) throws Exception {
        if (cfg == null) cfg = new Config();
        probe.setLength(0);
        readCmd();          // 先看有没有 App 发来的指令（刷新 / 切卡）

        SubscriptionManager sm = (SubscriptionManager)
                sys.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
        if (sm == null) return;

        int defSub = getDefaultDataSub();
        List<SubscriptionInfo> subs = readSubs(sm);
        if (subs.isEmpty()) {
            maybePushStatus(null, defSub, "noSim", cfg);
            return;
        }

        boolean dirty = false;
        JSONArray arr = new JSONArray();
        Map<Integer, Long> usedMap = new HashMap<>();     // subId -> used
        Map<Integer, Long> quotaMap = new HashMap<>();    // subId -> quotaBytes
        Map<Integer, String> iccMap = new HashMap<>();    // subId -> icc
        Map<Integer, String> nameMap = new HashMap<>();
        int defIccSub = 0;

        for (SubscriptionInfo si : subs) {
            int subId = si.getSubscriptionId();
            String name = safe(si);
            String icc = "";
            try { icc = si.getIccId(); } catch (Throwable ignored) { }
            if (icc == null) icc = "";

            // ---- 换卡自动识别：按 ICCID 建档 ----
            Config.Sim cs = cfg.simByIcc(icc);
            if (cs == null && !icc.isEmpty()) {
                cs = new Config.Sim(icc, name, 0, 1, true);
                cfg.sims.add(cs);
                dirty = true;
                logEvent("新卡建档 " + name + " …" + tail(icc) + "（额度待填）");
            } else if (cs != null && name != null && !name.equals(cs.name)) {
                cs.name = name;
                dirty = true;
            }
            if (subId == defSub) defIccSub = subId;

            int quotaMB = cs != null ? cs.quotaMB : 0;
            int billDay = cs != null ? cs.billDay : 1;
            boolean monitored = cs != null && cs.monitored();

            Usage u = usedBytes(subId, periodStart(billDay), System.currentTimeMillis());

            usedMap.put(subId, u.bytes);
            iccMap.put(subId, icc);
            nameMap.put(subId, name);
            if (quotaMB > 0) quotaMap.put(subId, quotaMB * 1024L * 1024L);

            JSONObject o = new JSONObject();
            o.put("subId", subId);
            o.put("slot", si.getSimSlotIndex());
            o.put("name", name);
            o.put("icc", icc);
            o.put("used", u.bytes);
            o.put("src", u.src);
            o.put("quotaMB", quotaMB);
            o.put("billDay", billDay);
            o.put("isDefault", subId == defSub);
            o.put("monitored", monitored);
            o.put("remain", quotaMB > 0 ? (quotaMB * 1024L * 1024L) - u.bytes : -1);
            arr.put(o);
        }

        // 主卡未指定时，自动记为当前默认数据卡
        String defIcc = iccMap.containsKey(defSub) ? iccMap.get(defSub) : "";
        if ((cfg.primaryIcc == null || cfg.primaryIcc.isEmpty()) && !defIcc.isEmpty()) {
            cfg.primaryIcc = defIcc;
            dirty = true;
            logEvent("记录主卡 " + defIcc.substring(Math.max(0, defIcc.length() - 4)));
        }
        if (dirty) Config.save(sys, cfg);

        // 手动切卡（拿到卡列表之后执行，保证 ICCID→subId 映射是准的）
        if (!pendingSwitch.isEmpty()) execPendingSwitch(subs, iccMap);

        maybePushStatus(arr, defSub, "ok", cfg);

        String curIcc = iccMap.get(defSub);
        Config.Sim cur = cfg.simByIcc(curIcc);

        // ---- 账单日回切 ----
        if (cfg.backOnBillDay && !cfg.primaryIcc.isEmpty()
                && !cfg.primaryIcc.equals(curIcc)) {
            Config.Sim ps = cfg.simByIcc(cfg.primaryIcc);
            if (ps != null && ps.enabled && !"".equals(readState("switchedTo"))) {
                String mk = monthKey();
                if (dayOfMonth() >= ps.billDay && !mk.equals(readState("returnMonth"))) {
                    int target = findSubByIcc(iccMap, cfg.primaryIcc);
                    if (target > 0 && switchData(target)) {
                        writeState("returnMonth", mk);
                        writeState("switchedTo", "");
                        notifyUser("已回切主卡", "账单日到，已切回 " + ps.name);
                        logEvent("账单日回切 -> " + ps.name);
                    }
                }
            }
        }

        // ---- 余量预警 ----
        if (cfg.notify && cur != null && cur.monitored()) {
            long used = usedMap.containsKey(defSub) ? usedMap.get(defSub) : 0L;
            long remain = quotaMap.get(defSub) == null ? -1 : quotaMap.get(defSub) - used;
            long threshB = (long) cfg.threshMB * 1024L * 1024L;
            if (remain > 0 && remain < threshB) {
                String mk = monthKey() + "#" + curIcc;
                if (!mk.equals(readState("warnMonth"))) {
                    writeState("warnMonth", mk);
                    notifyUser("流量即将用尽", cur.name + " 剩余 " + mb(remain) + "MB，低于阈值 " + cfg.threshMB + "MB");
                    logEvent("余量预警 " + cur.name + " 剩余 " + mb(remain) + "MB");
                }
            }
        }

        // ---- 自动切卡 ----
        if (cfg.autoSwitch && cur != null && cur.monitored()) {
            long used = usedMap.containsKey(defSub) ? usedMap.get(defSub) : 0L;
            long q = quotaMap.get(defSub) == null ? 0 : quotaMap.get(defSub);
            long remain = q - used;
            long threshB = (long) cfg.threshMB * 1024L * 1024L;
            if (q > 0 && remain <= threshB) {
                int alt = pickAlternative(cfg, subs, defSub, usedMap, quotaMap, iccMap);
                if (alt > 0) {
                    if (switchData(alt)) {
                        writeState("switchedFrom", String.valueOf(defSub));
                        writeState("switchedTo", String.valueOf(alt));
                        String altName = nameMap.get(alt);
                        notifyUser("已自动切卡", cur.name + " 剩余 " + mb(Math.max(0, remain))
                                + "MB，已切到 " + altName);
                        logEvent("自动切卡 " + cur.name + " -> " + altName
                                + "（剩余 " + mb(Math.max(0, remain)) + "MB）");
                    }
                }
            }
        }
    }

    // ================= 换卡/切卡 =================

    private int pickAlternative(Config cfg, List<SubscriptionInfo> subs, int cur,
                                Map<Integer, Long> usedMap, Map<Integer, Long> quotaMap,
                                Map<Integer, String> iccMap) {
        long threshB = (long) cfg.threshMB * 1024L * 1024L;
        int best = -1;
        long bestRemain = Long.MIN_VALUE;
        for (SubscriptionInfo si : subs) {
            int subId = si.getSubscriptionId();
            if (subId == cur) continue;
            Config.Sim s = cfg.simByIcc(iccMap.get(subId));
            if (s == null || !s.monitored()) continue;
            Long q = quotaMap.get(subId);
            if (q == null || q <= 0) continue;
            long remain = q - (usedMap.containsKey(subId) ? usedMap.get(subId) : 0L);
            if (remain <= threshB * 2) continue;
            if (remain > bestRemain) { bestRemain = remain; best = subId; }
        }
        return best;
    }

    /** 读取并清空指令：refresh（立即刷新）/ switch:<subId> / switchicc:<iccid> */
    private void readCmd() {
        try {
            String cmd = Settings.Global.getString(sys.getContentResolver(), Config.K_CMD);
            if (cmd == null || cmd.isEmpty()) return;
            Settings.Global.putString(sys.getContentResolver(), Config.K_CMD, "");
            if ("refresh".equals(cmd.trim())) {
                forceStatus = true;
                logEvent("手动刷新");
            } else if (cmd.startsWith("switch:") || cmd.startsWith("switchicc:")) {
                pendingSwitch = cmd.trim();
            }
        } catch (Throwable t) {
            L.e("读指令失败", t);
        }
    }

    private void execPendingSwitch(List<SubscriptionInfo> subs, Map<Integer, String> iccMap) {
        String cmd = pendingSwitch;
        pendingSwitch = "";
        int target = 0;
        try {
            if (cmd.startsWith("switch:")) {
                target = Integer.parseInt(cmd.substring(7).trim());
            } else if (cmd.startsWith("switchicc:")) {
                target = findSubByIcc(iccMap, cmd.substring(10).trim());
            }
        } catch (Throwable ignored) { }
        if (target <= 0) {
            logEvent("切卡指令无效: " + cmd);
            return;
        }
        if (switchData(target)) {
            writeState("returnMonth", monthKey());
            String nm = "";
            for (SubscriptionInfo si : subs)
                if (si.getSubscriptionId() == target) nm = safe(si);
            notifyUser("已切换数据卡", "已切到 " + nm);
            logEvent("手动切卡 -> " + nm + "(subId=" + target + ")");
            forceStatus = true;
        }
    }

    private int findSubByIcc(Map<Integer, String> iccMap, String icc) {
        if (icc == null) return 0;
        for (Map.Entry<Integer, String> e : iccMap.entrySet())
            if (icc.equals(e.getValue())) return e.getKey();
        return 0;
    }

    private boolean switchData(int subId) {
        if (subId <= 0) return false;
        if (subId == getDefaultDataSub()) return true;
        SubscriptionManager sm = (SubscriptionManager)
                sys.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
        String[] names = {"setDefaultDataSubscriptionId", "setDefaultDataSubId"};
        String lastErr = "";
        for (String n : names) {
            try {
                SubscriptionManager.class.getMethod(n, int.class).invoke(sm, subId);
                // 只有真正成功才记一条，回退过程中的失败不当错误
                logEvent("切卡成功（" + n + "）-> subId=" + subId);
                return true;
            } catch (Throwable t) {
                lastErr = t.getClass().getSimpleName();
            }
        }
        logEvent("切卡失败 -> subId=" + subId + "（" + lastErr + "）");
        return false;
    }

    private int getDefaultDataSub() {
        try {
            Object v = SubscriptionManager.class.getMethod("getDefaultDataSubscriptionId")
                    .invoke(sys.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE));
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        try {
            Object v = SubscriptionManager.class.getMethod("getDefaultDataSubId")
                    .invoke(sys.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE));
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        return 0;
    }

    // ================= 卡列表 =================

    private List<SubscriptionInfo> readSubs(SubscriptionManager sm) {
        List<SubscriptionInfo> out = new ArrayList<>();
        try {
            List<SubscriptionInfo> l = sm.getActiveSubscriptionInfoList();
            probe.append("S1=").append(l == null ? "null" : String.valueOf(l.size())).append(";");
            if (l != null && !l.isEmpty()) return l;
        } catch (Throwable t) {
            probe.append("S1!").append(t.getClass().getSimpleName()).append(";");
        }
        try {
            List<SubscriptionInfo> l = (List<SubscriptionInfo>) SubscriptionManager.class
                    .getMethod("getAvailableSubscriptionInfoList").invoke(sm);
            probe.append("S2=").append(l == null ? "null" : String.valueOf(l.size())).append(";");
            if (l != null && !l.isEmpty()) return l;
        } catch (Throwable t) {
            probe.append("S2!").append(t.getClass().getSimpleName()).append(";");
        }
        try {
            int slots = ((TelephonyManager) sys.getSystemService(Context.TELEPHONY_SERVICE))
                    .getActiveModemCount();
            for (int i = 0; i < slots; i++) {
                try {
                    SubscriptionInfo si = sm.getActiveSubscriptionInfoForSimSlotIndex(i);
                    if (si != null) out.add(si);
                } catch (Throwable ignored) { }
            }
            probe.append("S3=").append(out.size()).append(";");
        } catch (Throwable t) {
            probe.append("S3!").append(t.getClass().getSimpleName()).append(";");
        }
        return out;
    }

    // ================= 用量 =================

    static final class Usage {
        long bytes; String src;
        Usage(long b, String s) { bytes = b; src = s; }
    }

    private Usage usedBytes(int subId, long start, long end) {
        NetworkStatsManager nsm = (NetworkStatsManager)
                sys.getSystemService(Context.NETWORK_STATS_SERVICE);
        if (nsm == null) return new Usage(0, "noNsm");

        String imsi = null;
        try {
            imsi = ((TelephonyManager) sys.getSystemService(Context.TELEPHONY_SERVICE))
                    .createForSubscriptionId(subId).getSubscriberId();
            probe.append("imsi").append(subId).append("=")
                    .append(imsi == null ? "null" : imsi.substring(0, Math.min(6, imsi.length()))).append(";");
        } catch (Throwable t) {
            probe.append("imsi").append(subId).append("!");
        }

        if (imsi != null) {
            try {
                NetworkStats.Bucket b = nsm.querySummaryForDevice(
                        ConnectivityManager.TYPE_MOBILE, imsi, start, end);
                if (b != null) return new Usage(b.getRxBytes() + b.getTxBytes(), "A");
            } catch (Throwable t) {
                probe.append("A").append(subId).append("!");
            }
            try {
                NetworkStats ns = nsm.querySummary(
                        ConnectivityManager.TYPE_MOBILE, imsi, start, end);
                if (ns != null) {
                    long total = 0;
                    NetworkStats.Bucket b = new NetworkStats.Bucket();
                    while (ns.hasNextBucket()) {
                        ns.getNextBucket(b);
                        total += b.getRxBytes() + b.getTxBytes();
                    }
                    ns.close();
                    return new Usage(total, "B");
                }
            } catch (Throwable t) {
                probe.append("B").append(subId).append("!");
            }
        }
        try {
            NetworkStats.Bucket b = nsm.querySummaryForDevice(
                    ConnectivityManager.TYPE_MOBILE, null, start, end);
            if (b != null) {
                long v = b.getRxBytes() + b.getTxBytes();
                if (v > 0) return new Usage(v, "C");
            }
        } catch (Throwable t) {
            probe.append("C").append(subId).append("!");
        }
        return new Usage(0, "none");
    }

    // ================= 状态 / 日志 =================

    /** 状态写入节流：默认数据卡变了、卡数变了、或超过 2 分钟才写一次 */
    private void maybePushStatus(JSONArray arr, int defSub, String note, Config cfg) {
        long now = System.currentTimeMillis();
        String key = defSub + "/" + (arr == null ? 0 : arr.length());
        boolean changed = !key.equals(lastDefKey);
        boolean force = forceStatus;
        forceStatus = false;
        if (arr != null && !changed && !force && now - lastStatusWrite < 120000L) {
            updateKeepAlive(cfg, arr, defSub);      // 保活通知也要跟着刷
            return;
        }
        lastDefKey = key;
        lastStatusWrite = now;

        try {
            JSONObject o = new JSONObject();
            o.put("ts", now);
            o.put("def", defSub);
            o.put("note", note);
            o.put("proc", sys.getPackageName());
            o.put("probe", probe.toString());
            if (arr != null) o.put("sims", arr);
            Settings.Global.putString(sys.getContentResolver(), Config.K_STATUS, o.toString());
        } catch (Throwable t) {
            L.e("推送状态失败", t);
        }

        updateKeepAlive(cfg, arr, defSub);
    }

    // ================= 通知保活 =================

    private static final String KA_CH = "dualsim_keepalive";
    private static final int KA_ID = 0x0D52;

    private void updateKeepAlive(Config cfg, JSONArray arr, int defSub) {
        NotificationManager nm = (NotificationManager)
                sys.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (cfg == null || !cfg.keepAlive || arr == null) {
            try { nm.cancel(KA_ID); } catch (Throwable ignored) { }
            return;
        }
        try {
            nm.createNotificationChannel(new NotificationChannel(
                    KA_CH, "双卡流量（常驻）", NotificationManager.IMPORTANCE_LOW));
        } catch (Throwable ignored) { }

        StringBuilder sb = new StringBuilder();
        String defName = "";
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject s = arr.getJSONObject(i);
                long remainMb = s.optLong("remain", -1) / 1024L / 1024L;
                String cn = s.optString("name", "");
                if (sb.length() > 0) sb.append("　·　");
                sb.append(cn).append(" ").append(remainMb >= 0 ? human(remainMb) : "未设额度");
                if (s.optInt("subId") == defSub) defName = cn;
            } catch (Throwable ignored) { }
        }
        if (!defName.isEmpty()) sb.append("　（当前数据：").append(defName).append("）");
        try {
            Notification n = new Notification.Builder(sys, KA_CH)
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentTitle("双卡流量守护中")
                    .setContentText(sb.toString())
                    .setStyle(new Notification.BigTextStyle().bigText(sb.toString()))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .build();
            nm.notify(KA_ID, n);
        } catch (Throwable t) {
            L.e("保活通知失败", t);
        }
    }

    /** 事件日志：只在有事发生时写一次，不轮询落盘 */
    private void logEvent(String msg) {
        try {
            String line = TS.format(new Date()) + " " + msg + "\n";
            sLog.append(line);
            if (sLog.length() > LOG_MAX) sLog.delete(0, sLog.length() - LOG_MAX);
            Settings.Global.putString(sys.getContentResolver(), Config.K_LOG, sLog.toString());
            L.i(msg);
        } catch (Throwable ignored) { }
    }

    private Config readConfig() {
        try {
            String s = Settings.Global.getString(sys.getContentResolver(), Config.K_CFG);
            if (s != null) return Config.fromJson(s);
        } catch (Throwable t) {
            L.e("读配置失败", t);
        }
        return new Config();
    }

    private String readState(String key) {
        String v = sState.get(key);
        return v == null ? "" : v;
    }

    private void writeState(String key, String val) { sState.put(key, val); }

    // ================= 通知 =================

    private static final String CH = "dualsim";
    private static final int NOTIFY_ID = 0x0D51;

    private void notifyUser(String title, String text) {
        Config cfg = readConfig();
        if (cfg != null && !cfg.notify) return;
        try {
            NotificationManager nm = (NotificationManager)
                    sys.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            try {
                nm.createNotificationChannel(new NotificationChannel(
                        CH, "双卡流量", NotificationManager.IMPORTANCE_DEFAULT));
            } catch (Throwable ignored) { }
            Notification n = new Notification.Builder(sys, CH)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIFY_ID, n);
        } catch (Throwable t) {
            L.e("发通知失败", t);
        }
    }

    // ================= 工具 =================

    private static String safe(SubscriptionInfo si) {
        try {
            CharSequence n = si.getDisplayName();
            if (n != null && n.length() > 0) return n.toString();
        } catch (Throwable ignored) { }
        return "卡" + (si.getSimSlotIndex() + 1);
    }

    private static String tail(String s) {
        if (s == null) return "";
        return s.length() <= 4 ? s : s.substring(s.length() - 4);
    }

    private static long mb(long bytes) { return bytes / 1024L / 1024L; }

    /** 剩余量人性化显示：小于 1GB 用 MB，否则用 GB */
    private static String human(long mb) {
        if (mb < 0) return "未设";
        if (mb < 1024) return mb + "MB";
        return String.format(Locale.US, "%.1fGB", mb / 1024.0);
    }
    private static int dayOfMonth() { return Calendar.getInstance().get(Calendar.DAY_OF_MONTH); }

    private static String monthKey() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.YEAR) + "-" + (c.get(Calendar.MONTH) + 1);
    }

    private static long periodStart(int billDay) {
        Calendar c = Calendar.getInstance();
        int day = c.get(Calendar.DAY_OF_MONTH);
        int bd = Math.max(1, Math.min(31, billDay));
        if (day < bd) c.add(Calendar.MONTH, -1);
        int maxDay = c.getActualMaximum(Calendar.DAY_OF_MONTH);
        c.set(Calendar.DAY_OF_MONTH, Math.min(bd, maxDay));
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
}
