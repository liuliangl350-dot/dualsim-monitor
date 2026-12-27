package com.dualsim.monitor;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v4 界面：卡片式 + Switch 开关 + 日志
 */
public class MainActivity extends Activity {

    private static final int REQ_PHONE = 1001;

    private static final int BG = 0xFFF2F3F7, CARD = 0xFFFFFFFF, TEXT = 0xFF111827,
            SUB = 0xFF6B7280, ACCENT = 0xFF2F6BFF, OK = 0xFF16A34A, WARN = 0xFFDC2626;

    private LinearLayout root, simBox, logBox;
    private TextView statusView, logView;
    private EditText threshEdit;
    private Switch swEnabled, swAuto, swBack, swNotify, swKeepAlive;

    private final List<Row> rows = new ArrayList<>();

    private static final class Row {
        String icc;
        String name;
        Switch enabled;
        EditText quota;
        EditText billDay;
        TextView remain;
        ProgressBar bar;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        build();
        askPermission();
        refresh();
    }

    private void askPermission() {
        try {
            if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.READ_PHONE_STATE}, REQ_PHONE);
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onRequestPermissionsResult(int c, String[] p, int[] r) {
        super.onRequestPermissionsResult(c, p, r);
        refresh();
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(18));
        c.setBackground(g);
        int p = dp(16);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView tv(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    private void section(String s) {
        TextView t = tv(s, 12, SUB, true);
        t.setPadding(dp(6), dp(10), 0, dp(6));
        root.addView(t);
    }

    private void build() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        // 顶部留出状态栏高度，避免内容被状态栏遮住
        int sbH = 0;
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) sbH = getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) { }
        root.setPadding(p, p + sbH, p, dp(24));
        sv.addView(root);
        setContentView(sv);

        // ---- 标题 ----
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(6), dp(6), 0, dp(10));
        head.addView(tv("双卡流量", 26, TEXT, true));
        head.addView(tv("按 ICCID 认卡 · 自动切卡 · 不联网", 12, SUB, false));
        root.addView(head);

        // ---- 状态卡 ----
        LinearLayout sc = card();
        statusView = tv("读取中…", 13, SUB, false);
        sc.addView(statusView);
        root.addView(sc);

        // ---- 开关 ----
        section("开关");
        LinearLayout swCard = card();
        swEnabled = addSwitch(swCard, "启用监控", "总开关，关掉后不做任何事", true);
        swAuto = addSwitch(swCard, "自动切卡", "余量低于阈值时切到另一张", true);
        swBack = addSwitch(swCard, "账单日回切", "账单日自动切回主卡", true);
        swNotify = addSwitch(swCard, "通知", "切卡 / 预警时提醒", true);
        swKeepAlive = addSwitch(swCard, "通知保活",
                "常驻通知显示实时用量，降低被系统回收的概率", false);
        root.addView(swCard);

        // ---- 参数 ----
        section("参数");
        LinearLayout pc = card();
        pc.addView(tv("切换阈值（剩余低于此值就切卡，单位 MB）", 12, SUB, false));
        threshEdit = new EditText(this);
        threshEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        threshEdit.setText("500");
        pc.addView(threshEdit);
        root.addView(pc);

        // ---- 每张卡 ----
        section("SIM 卡");
        simBox = new LinearLayout(this);
        simBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(simBox);

        // ---- 保存 ----
        Button save = new Button(this);
        save.setText("保存");
        save.setTextSize(16);
        save.setAllCaps(false);
        save.setBackgroundColor(ACCENT);
        save.setTextColor(Color.WHITE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        slp.topMargin = dp(4);
        save.setLayoutParams(slp);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doSave(); }
        });
        root.addView(save);

        Button re = new Button(this);
        re.setText("立即刷新（重读卡 + 用量）");
        re.setAllCaps(false);
        re.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestImmediateRefresh(); }
        });
        root.addView(re);

        // ---- 日志 ----
        section("运行日志（方便排查）");
        LinearLayout lc = card();
        logView = tv("（暂无）", 11, SUB, false);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        lc.addView(logView);

        LinearLayout lbtns = new LinearLayout(this);
        lbtns.setOrientation(LinearLayout.HORIZONTAL);
        lbtns.setPadding(0, dp(8), 0, 0);
        Button clear = new Button(this);
        clear.setText("清空日志");
        clear.setAllCaps(false);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Config.clearLog(MainActivity.this);
                refreshLog();
            }
        });
        lbtns.addView(clear);
        lc.addView(lbtns);
        root.addView(lc);
        logBox = lc;

        TextView tip = tv("说明：\n"
                + "· 换卡后会自动识别新卡并建档，额度填一次即可；同一张卡换回来会自动带出原额度。\n"
                + "· 剩余 = 月额度 − 本计费周期已用，系统不提供运营商剩余量。\n"
                + "· 配置存在系统设置项里，不联网、不采集个人信息。", 11, SUB, false);
        tip.setPadding(dp(6), dp(10), 0, 0);
        root.addView(tip);
    }

    private Switch addSwitch(LinearLayout parent, String title, String desc, boolean def) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(tv(title, 15, TEXT, true));
        texts.addView(tv(desc, 11, SUB, false));
        row.addView(texts);

        Switch s = new Switch(this);
        s.setChecked(def);
        row.addView(s);

        parent.addView(row);
        return s;
    }

    // ---------------- 刷新 ----------------

    private void refresh() {
        Config cfg = Config.load(this);
        swEnabled.setChecked(cfg.enabled);
        swAuto.setChecked(cfg.autoSwitch);
        swBack.setChecked(cfg.backOnBillDay);
        swNotify.setChecked(cfg.notify);
        swKeepAlive.setChecked(cfg.keepAlive);
        threshEdit.setText(String.valueOf(cfg.threshMB));

        List<String[]> sims = new ArrayList<>();   // {icc, slot, name, subId, used, quotaMB, remain, isDefault}
        String st = Config.loadStatusJson(this);
        if (st != null) {
            try {
                JSONObject o = new JSONObject(st);
                statusView.setText(summary(o));
                JSONArray a = o.optJSONArray("sims");
                if (a != null) {
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject s = a.getJSONObject(i);
                        sims.add(new String[]{
                                s.optString("icc", ""),
                                String.valueOf(s.optInt("slot", 0)),
                                s.optString("name", ""),
                                String.valueOf(s.optInt("subId", 0)),
                                String.valueOf(s.optLong("used", 0)),
                                String.valueOf(s.optInt("quotaMB", 0)),
                                String.valueOf(s.optLong("remain", -1)),
                                s.optBoolean("isDefault") ? "1" : "0"
                        });
                    }
                }
            } catch (Throwable t) {
                statusView.setText("状态解析失败：" + t);
            }
        } else {
            statusView.setText("还没收到状态。\n确认 LSPosed 已启用本模块、作用域勾了「电话」，并重启过。");
        }

        // 兜底：直接从系统取卡列表（只拿得到 icc/slot，没有用量）
        if (sims.isEmpty()) {
            try {
                SubscriptionManager sm = (SubscriptionManager)
                        getSystemService(TELEPHONY_SUBSCRIPTION_SERVICE);
                List<SubscriptionInfo> l = sm.getActiveSubscriptionInfoList();
                if (l != null) {
                    for (SubscriptionInfo si : l) {
                        CharSequence n = si.getDisplayName();
                        sims.add(new String[]{
                                si.getIccId() == null ? "" : si.getIccId(),
                                String.valueOf(si.getSimSlotIndex()),
                                n == null ? "SIM" : n.toString(),
                                String.valueOf(si.getSubscriptionId()),
                                "0", "0", "-1", "0"});
                    }
                }
            } catch (Throwable ignored) { }
        }

        buildSimCards(cfg, sims);
        refreshLog();
    }

    private String summary(JSONObject o) {
        StringBuilder sb = new StringBuilder();
        long ts = o.optLong("ts");
        sb.append("最近更新 ").append(ts == 0 ? "—"
                : new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(ts)));
        sb.append("　·　卡数 ").append(o.optJSONArray("sims") == null ? 0 : o.optJSONArray("sims").length());
        String probe = o.optString("probe", "");
        if (!probe.isEmpty()) sb.append("\n").append(probe);
        return sb.toString();
    }

    private void buildSimCards(Config cfg, List<String[]> sims) {
        simBox.removeAllViews();
        rows.clear();
        if (sims.isEmpty()) {
            LinearLayout c = card();
            c.addView(tv("没检测到 SIM 卡", 14, SUB, false));
            simBox.addView(c);
            return;
        }
        for (String[] s : sims) {
            final String icc = s[0], name = s[2];
            int slot = parseInt(s[1], 0);
            long used = parseLong(s[4], 0);
            int quota = parseInt(s[5], 0);
            long remain = parseLong(s[6], -1);
            boolean isDef = "1".equals(s[7]);

            Config.Sim cs = cfg.simByIcc(icc);
            boolean en = cs == null || cs.enabled;
            int bd = cs != null ? cs.billDay : 1;

            LinearLayout c = card();

            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView t1 = tv("卡" + (slot + 1) + " · " + name, 16, TEXT, true);
            t1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            titleRow.addView(t1);
            if (isDef) {
                TextView badge = tv("数据卡", 11, 0xFFFFFFFF, true);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(ACCENT);
                bg.setCornerRadius(dp(9));
                badge.setBackground(bg);
                badge.setPadding(dp(9), dp(3), dp(9), dp(3));
                titleRow.addView(badge);
            }
            c.addView(titleRow);

            // 剩余大字
            TextView remainTv = tv(remain < 0 ? "额度未填" : fmtMb(remain / 1024 / 1024), 24,
                    remain < 0 ? SUB : (remain < (long) cfg.threshMB * 1024 * 1024 ? WARN : OK), true);
            remainTv.setPadding(0, dp(8), 0, dp(2));
            c.addView(remainTv);
            c.addView(tv("已用 " + fmtMb(used / 1024 / 1024)
                    + (quota > 0 ? " / 额度 " + fmtMb(quota) : ""), 12, SUB, false));

            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            if (quota > 0) {
                int pct = (int) Math.min(1000, used * 1000 / ((long) quota * 1024 * 1024));
                bar.setProgress(pct);
            } else {
                bar.setProgress(0);
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
            blp.topMargin = dp(10);
            blp.bottomMargin = dp(6);
            bar.setLayoutParams(blp);
            c.addView(bar);

            // 参与判断
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(2));
            TextView lab = tv("参与判断", 14, TEXT, false);
            lab.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(lab);
            Switch sw = new Switch(this);
            sw.setChecked(en);
            row.addView(sw);
            c.addView(row);

            c.addView(tv("月额度 MB（0 = 不监控）", 11, SUB, false));
            EditText q = new EditText(this);
            q.setInputType(InputType.TYPE_CLASS_NUMBER);
            q.setText(String.valueOf(quota));
            c.addView(q);

            c.addView(tv("账单日（每月几号重置）", 11, SUB, false));
            EditText d = new EditText(this);
            d.setInputType(InputType.TYPE_CLASS_NUMBER);
            d.setText(String.valueOf(bd));
            c.addView(d);

            Button swBtn = new Button(this);
            swBtn.setText("切到这张卡");
            swBtn.setAllCaps(false);
            final String theIcc = icc;
            swBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { requestSwitch(theIcc); }
            });
            c.addView(swBtn);

            c.addView(tv("ICCID …" + tail(icc), 10, SUB, false));

            Row r = new Row();
            r.icc = icc;
            r.name = name;
            r.enabled = sw;
            r.quota = q;
            r.billDay = d;
            r.remain = remainTv;
            r.bar = bar;
            rows.add(r);

            simBox.addView(c);
        }
    }

    private void refreshLog() {
        String log = Config.loadLog(this);
        logView.setText(log == null || log.trim().isEmpty() ? "（暂无）" : log.trim());
    }

    // ---------------- 操作 ----------------

    private void requestSwitch(String icc) {
        if (icc == null || icc.isEmpty()) {
            Toast.makeText(this, "这张卡没有 ICCID，无法操作", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean ok = false;
        try {
            ok = android.provider.Settings.Global.putString(
                    getContentResolver(), Config.K_CMD, "switchicc:" + icc);
        } catch (Throwable ignored) { }
        Toast.makeText(this, ok ? "已提交，守护进程 1 分钟内执行" : "提交失败（缺权限）",
                Toast.LENGTH_SHORT).show();
    }

    /** 让守护进程立刻重新读卡 + 读用量，然后等它把状态写回来 */
    private void requestImmediateRefresh() {
        boolean ok = false;
        try {
            ok = android.provider.Settings.Global.putString(
                    getContentResolver(), Config.K_CMD, "refresh");
        } catch (Throwable ignored) { }
        if (!ok) {
            Toast.makeText(this, "提交失败（缺 WRITE_SECURE_SETTINGS）", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在刷新…", Toast.LENGTH_SHORT).show();
        final long t0 = System.currentTimeMillis();
        final int[] tries = {0};
        final android.os.Handler h = new android.os.Handler(getMainLooper());
        h.postDelayed(new Runnable() {
            @Override public void run() {
                refresh();
                tries[0]++;
                long ts = 0;
                String st = Config.loadStatusJson(MainActivity.this);
                if (st != null) {
                    try { ts = new JSONObject(st).optLong("ts", 0); } catch (Throwable ignored) { }
                }
                if (ts >= t0) {
                    Toast.makeText(MainActivity.this, "已刷新", Toast.LENGTH_SHORT).show();
                } else if (tries[0] < 12) {
                    h.postDelayed(this, 400);
                } else {
                    Toast.makeText(MainActivity.this, "守护进程没响应，检查模块是否启用", Toast.LENGTH_LONG).show();
                }
            }
        }, 400);
    }

    private void doSave() {
        Config cfg = new Config();
        cfg.enabled = swEnabled.isChecked();
        cfg.autoSwitch = swAuto.isChecked();
        cfg.backOnBillDay = swBack.isChecked();
        cfg.notify = swNotify.isChecked();
        cfg.keepAlive = swKeepAlive.isChecked();
        cfg.threshMB = parseInt(threshEdit.getText().toString(), 500);

        // 保留已有配置（含未插着的卡），只更新界面上这些
        Config old = Config.load(this);
        cfg.primaryIcc = old.primaryIcc;
        cfg.intervalSec = old.intervalSec;
        for (Config.Sim s : old.sims) cfg.sims.add(s);

        for (Row r : rows) {
            Config.Sim s = cfg.simByIcc(r.icc);
            if (s == null) {
                s = new Config.Sim(r.icc, r.name, 0, 1, true);
                cfg.sims.add(s);
            }
            s.quotaMB = parseInt(r.quota.getText().toString(), 0);
            s.billDay = parseInt(r.billDay.getText().toString(), 1);
            s.enabled = r.enabled.isChecked();
            s.name = r.name;
        }

        Config.save(this, cfg);
        Toast.makeText(this, "已保存，1 分钟内生效", Toast.LENGTH_SHORT).show();
        refresh();
    }

    private static int parseInt(String s, int def) {
        try {
            int v = Integer.parseInt(s.trim());
            return v < 0 ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static String fmtMb(long mb) {
        if (mb < 0) return "—";
        if (mb < 1024) return mb + " MB";
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private static String tail(String s) {
        if (s == null || s.isEmpty()) return "?";
        return s.length() <= 4 ? s : s.substring(s.length() - 4);
    }
}
