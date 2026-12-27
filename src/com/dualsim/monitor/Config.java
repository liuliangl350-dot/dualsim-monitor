package com.dualsim.monitor;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 配置模型（v4）
 *
 * 重大变化：按 **ICCID** 认卡，不再按 subId。
 * subId 每次换卡/重启都可能变，ICCID 才是卡的身份——
 * 换成另一张卡再换回来，额度、账单日、开关都能原样带出来。
 */
public final class Config {

    public static final String PKG = "com.dualsim.monitor";
    public static final String AUTHORITY = "com.dualsim.monitor.cfg";

    public static final String K_CFG = "dualsim_cfg";
    public static final String K_STATUS = "dualsim_status";
    public static final String K_CMD = "dualsim_cmd";
    public static final String K_LOG = "dualsim_log";

    // ---------- 开关 ----------
    public boolean enabled = true;
    public boolean autoSwitch = true;
    public boolean backOnBillDay = true;
    public boolean notify = true;
    /** 通知保活：常驻通知显示当前用量，同时降低被系统回收的概率 */
    public boolean keepAlive = false;

    // ---------- 参数 ----------
    public int threshMB = 500;
    public int intervalSec = 60;
    /** 主卡的 ICCID（空表示未指定） */
    public String primaryIcc = "";

    public final List<Sim> sims = new ArrayList<>();

    public static final class Sim {
        public String icc = "";
        public String name = "";
        public int quotaMB = 0;
        public int billDay = 1;
        public boolean enabled = true;

        public Sim() { }

        public Sim(String icc, String name, int quotaMB, int billDay, boolean enabled) {
            this.icc = icc == null ? "" : icc;
            this.name = name == null ? "" : name;
            this.quotaMB = Math.max(0, quotaMB);
            this.billDay = Math.max(1, Math.min(31, billDay));
            this.enabled = enabled;
        }

        public boolean monitored() { return enabled && quotaMB > 0; }
    }

    public Sim simByIcc(String icc) {
        if (icc == null || icc.isEmpty()) return null;
        for (Sim s : sims) if (icc.equals(s.icc)) return s;
        return null;
    }

    // ---------------- JSON ----------------

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("autoSwitch", autoSwitch);
            o.put("backOnBillDay", backOnBillDay);
            o.put("notify", notify);
            o.put("keepAlive", keepAlive);
            o.put("threshMB", threshMB);
            o.put("intervalSec", intervalSec);
            o.put("primaryIcc", primaryIcc == null ? "" : primaryIcc);
            JSONArray a = new JSONArray();
            for (Sim s : sims) {
                JSONObject j = new JSONObject();
                j.put("icc", s.icc);
                j.put("name", s.name);
                j.put("quotaMB", s.quotaMB);
                j.put("billDay", s.billDay);
                j.put("enabled", s.enabled);
                a.put(j);
            }
            o.put("sims", a);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static Config fromJson(String s) {
        Config c = new Config();
        if (s == null || s.trim().isEmpty()) return c;
        try {
            JSONObject o = new JSONObject(s);
            c.enabled = o.optBoolean("enabled", true);
            c.autoSwitch = o.optBoolean("autoSwitch", true);
            c.backOnBillDay = o.optBoolean("backOnBillDay", true);
            c.notify = o.optBoolean("notify", true);
            c.keepAlive = o.optBoolean("keepAlive", false);
            c.threshMB = o.optInt("threshMB", 500);
            c.intervalSec = Math.max(30, o.optInt("intervalSec", 60));
            c.primaryIcc = o.optString("primaryIcc", "");
            JSONArray a = o.optJSONArray("sims");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject j = a.optJSONObject(i);
                    if (j == null) continue;
                    Sim sm = new Sim(j.optString("icc", ""), j.optString("name", ""),
                            j.optInt("quotaMB", 0), j.optInt("billDay", 1),
                            j.optBoolean("enabled", true));
                    if (!sm.icc.isEmpty()) c.sims.add(sm);
                }
            }
        } catch (Throwable ignored) {
        }
        return c;
    }

    // ---------------- 存取：系统设置项 ----------------

    public static Config load(Context ctx) {
        try {
            String s = android.provider.Settings.Global.getString(ctx.getContentResolver(), K_CFG);
            return fromJson(s);
        } catch (Throwable t) {
            return new Config();
        }
    }

    public static void save(Context ctx, Config c) {
        try {
            android.provider.Settings.Global.putString(ctx.getContentResolver(), K_CFG, c.toJson());
        } catch (Throwable ignored) { }
    }

    public static String loadStatusJson(Context ctx) {
        try {
            return android.provider.Settings.Global.getString(ctx.getContentResolver(), K_STATUS);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String loadLog(Context ctx) {
        try {
            return android.provider.Settings.Global.getString(ctx.getContentResolver(), K_LOG);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void clearLog(Context ctx) {
        try {
            android.provider.Settings.Global.putString(ctx.getContentResolver(), K_LOG, "");
        } catch (Throwable ignored) { }
    }
}
