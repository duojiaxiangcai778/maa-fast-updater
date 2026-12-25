package com.jinjin.maafast;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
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

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int BG = 0xFFEDF4FF;
    private static final int CARD = 0xFFFFFFFF;
    private static final int CARD2 = 0xFFE1EDFF;
    private static final int TEXT = 0xFF142642;
    private static final int SUB = 0xFF526883;
    private static final int ACCENT = 0xFF2458DF;
    private static final int OK = 0xFF08765E;
    private static final int WARN = 0xFFA35009;
    private static final int ERR = 0xFFB42332;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final List<Card> cards = new ArrayList<>();

    private SharedPreferences prefs;
    private EditText accelInput;
    private Switch silentSwitch;
    private TextView rootState;
    private Button allButton;
    private TextView permissions;
    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizResult =
        (code,result) -> { if(code==703) ui.post(this::showPermissions); };
    private final rikka.shizuku.Shizuku.OnBinderReceivedListener shizConnected = () -> ui.post(this::showPermissions);
    private final rikka.shizuku.Shizuku.OnBinderDeadListener shizDead = () -> ui.post(this::showPermissions);
    private void showPermissions() {
        if(permissions==null || isDestroyed())return;
        permissions.setText("Shizuku  " + ShizukuInstaller.status() + "\n安装提示  " +
                (InstallGuide.enabled(this)?"已开启":"未开启，可选") +
                "\n静默安装优先使用已授权的 Root，其次使用 Shizuku。普通 ADB 授权无法写入 MAA 私有资源。");
    }
    private void askShizuku() {
        try {
            if(!rikka.shizuku.Shizuku.pingBinder()){
                Intent start=getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                if(start!=null) startActivity(start);
                else android.widget.Toast.makeText(this,"请先安装并启动 Shizuku",android.widget.Toast.LENGTH_LONG).show();
            } else if(!ShizukuInstaller.ready()) rikka.shizuku.Shizuku.requestPermission(703);
            else showPermissions();
        } catch(Exception ex){ android.widget.Toast.makeText(this,"请先在 Shizuku 中启动服务并授权",android.widget.Toast.LENGTH_LONG).show(); }
    }
    private volatile boolean runningAll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("cfg", MODE_PRIVATE);
        setContentView(buildRoot());
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizResult);
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(shizConnected);
        rikka.shizuku.Shizuku.addBinderDeadListener(shizDead);
        pool.execute(this::trimUpdateCache);
        detectRootAsync();
        checkAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showPermissions();
        // 装完回来刷新已装版本；若刚从系统安装器返回，复位卡片并重新检测
        boolean needRecheck = false;
        for (Card c : cards) {
            refreshInstalled(c);
            if (c.waitingInstaller) {
                c.waitingInstaller = false;
                needRecheck = true;
            }
        }
        if (needRecheck) checkAll();
    }

    @Override
    protected void onDestroy() {
        rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizResult);
        rikka.shizuku.Shizuku.removeBinderReceivedListener(shizConnected);
        rikka.shizuku.Shizuku.removeBinderDeadListener(shizDead);
        super.onDestroy();
        pool.shutdownNow();
    }

    // ---------------------------------------------------------------- UI

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable roundStroke(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(1), stroke);
        return g;
    }

    private View buildRoot() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFE2EEFF, 0xFFF5F8FF, BG}));
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(28), dp(18), dp(28));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        TextView title = new TextView(this);
        title.setText("MAA 秒更");
        title.setTextColor(TEXT);
        title.setTextSize(26);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(getApplicationInfo().icon);
        header.addView(logo, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout captions = new LinearLayout(this);
        captions.setOrientation(LinearLayout.VERTICAL);
        captions.setPadding(dp(12), 0, 0, 0);
        captions.addView(title);
        header.addView(captions, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(header, margins(0, 0, dp(20), 0));

        TextView subtitle = new TextView(this);
        subtitle.setText("v1.4.3   ·   Android   ·   多源加速");
        subtitle.setTextColor(SUB);
        subtitle.setTextSize(12);
        subtitle.setPadding(0, dp(2), 0, 0);
        captions.addView(subtitle);

        for (Target t : Target.all()) {
            Card c = new Card(t);
            cards.add(c);
            root.addView(buildCard(c));
        }

        allButton = new Button(this);
        allButton.setText("全部更新");
        allButton.setAllCaps(false);
        allButton.setTextSize(15);
        allButton.setTextColor(0xFFFFFFFF);
        allButton.setBackground(round(ACCENT, 14));
        allButton.setOnClickListener(v -> runAll());
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, dp(50));
        alp.topMargin = dp(6);
        root.addView(allButton, alp);

        root.addView(buildSettings(), margins(dp(16), 0, 0, 0));

        TextView footer = new TextView(this);
        footer.setText("MAA 资源可单独更新，MaaEnd 资源随本体更新。已是最新时，长按应用按钮可重新安装。");
        footer.setTextColor(0xFF526883);
        footer.setTextSize(11);
        footer.setLineSpacing(dp(3), 1f);
        footer.setPadding(0, dp(18), 0, 0);
        root.addView(footer);

        return scroll;
    }

    private LinearLayout.LayoutParams margins(int top, int right, int bottom, int left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(left, top, right, bottom);
        return lp;
    }

    private View buildCard(Card c) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundStroke(0xFFF3F8FF, 0xFF5280E9, 15));
        card.setPadding(dp(16), dp(16), dp(16), dp(14));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        android.widget.ImageView appIcon = new android.widget.ImageView(this);
        try { appIcon.setImageDrawable(getPackageManager().getApplicationIcon(c.target.pkg)); }
        catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            appIcon.setImageResource(android.R.drawable.stat_sys_download_done);
            appIcon.setColorFilter(ACCENT);
        }
        appIcon.setBackground(round(CARD2, 12));
        appIcon.setPadding(dp(5), dp(5), dp(5), dp(5));
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(42), dp(42));
        iconSize.rightMargin = dp(10);
        head.addView(appIcon, iconSize);
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText(c.target.label);
        name.setTextColor(TEXT);
        name.setTextSize(17);
        name.setTypeface(name.getTypeface(), android.graphics.Typeface.BOLD);
        names.addView(name);
        TextView tag = new TextView(this);
        tag.setText(c.target.tagline + "  ·  " + c.target.archLabel());
        tag.setTextColor(SUB);
        tag.setTextSize(12);
        names.addView(tag);
        head.addView(names, new LinearLayout.LayoutParams(0, -2, 1f));

        c.badge = new TextView(this);
        c.badge.setTextSize(11);
        c.badge.setTextColor(SUB);
        c.badge.setGravity(Gravity.CENTER);
        c.badge.setPadding(dp(9), dp(3), dp(9), dp(3));
        c.badge.setBackground(round(CARD2, 9));
        c.badge.setText("未检测");
        head.addView(c.badge);

        card.addView(head);

        c.versions = new TextView(this);
        c.versions.setTextSize(13);
        c.versions.setTextColor(0xFF213958);
        c.versions.setPadding(0, dp(12), 0, 0);
        c.versions.setText("读取已装版本…");
        card.addView(c.versions);

        c.meta = new TextView(this);
        c.meta.setTextSize(12);
        c.meta.setTextColor(SUB);
        c.meta.setPadding(0, dp(4), 0, 0);
        c.meta.setText("");
        card.addView(c.meta);

        c.res = new TextView(this);
        c.res.setTextSize(12);
        c.res.setTextColor(SUB);
        c.res.setPadding(0, dp(6), 0, 0);
        c.res.setText("资源读取中…");
        card.addView(c.res);

        c.bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        c.bar.setMax(1000);
        c.bar.setProgress(0);
        c.bar.setVisibility(View.GONE);
        c.bar.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        c.bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFCDDDF5));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(6));
        blp.topMargin = dp(12);
        card.addView(c.bar, blp);

        c.status = new TextView(this);
        c.status.setTextSize(12);
        c.status.setTextColor(SUB);
        c.status.setPadding(0, dp(10), 0, 0);
        c.status.setText("");
        card.addView(c.status);

        c.action = new Button(this);
        c.action.setAllCaps(false);
        c.action.setTextSize(15);
        c.action.setText("检查中…");
        c.action.setTextColor(0xFFFFFFFF);
        c.action.setBackground(round(ACCENT, 13));
        c.action.setEnabled(false);
        c.action.setAlpha(0.5f);
        c.action.setOnClickListener(v -> onAction(c));
        c.action.setOnLongClickListener(v -> {
            // 长按：强制重装（已最新时也能重下一遍，用来修坏包）
            if (c.release != null && c.release.hasAsset && !runningAll) {
                startUpdate(c);
            }
            return true;
        });
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(-1, dp(46));
        blp2.topMargin = dp(14);
        card.addView(c.action, blp2);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.bottomMargin = dp(12);
        card.setLayoutParams(clp);
        return card;
    }

    private View buildSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundStroke(CARD, 0xFFD3E1F6, 15));
        box.setPadding(dp(16), dp(14), dp(16), dp(16));

        TextView h = new TextView(this);
        h.setText("下载与安装设置");
        h.setTextColor(TEXT);
        h.setTextSize(14);
        h.setTypeface(h.getTypeface(), android.graphics.Typeface.BOLD);
        box.addView(h);

        TextView lbl = new TextView(this);
        lbl.setText("下载加速前缀");
        lbl.setTextColor(SUB);
        lbl.setTextSize(11);
        lbl.setPadding(0, dp(12), 0, dp(6));
        box.addView(lbl);

        accelInput = new EditText(this);
        accelInput.setSingleLine(true);
        accelInput.setTextSize(13);
        accelInput.setTextColor(TEXT);
        accelInput.setBackground(roundStroke(CARD2, 0xFFCDDDF5, 10));
        accelInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        accelInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        accelInput.setText(prefs.getString("accel", Net.FALLBACK_ACCEL[0]));
        box.addView(accelInput);

        TextView hint = new TextView(this);
        hint.setText("多个地址用空格分隔。系统代理、直连和加速站同时测速，优先使用最快线路，失败自动切换。");
        hint.setTextColor(0xFF526883);
        hint.setTextSize(12);
        hint.setPadding(0, dp(6), 0, 0);
        box.addView(hint);

        LinearLayout swRow = new LinearLayout(this);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        swRow.setPadding(0, dp(14), 0, 0);

        LinearLayout swText = new LinearLayout(this);
        swText.setOrientation(LinearLayout.VERTICAL);
        TextView swTitle = new TextView(this);
        swTitle.setText("优先使用已授权的静默安装");
        swTitle.setTextColor(TEXT);
        swTitle.setTextSize(13);
        swText.addView(swTitle);
        rootState = new TextView(this);
        rootState.setText("检测中…");
        rootState.setTextColor(SUB);
        rootState.setTextSize(10);
        swText.addView(rootState);
        swRow.addView(swText, new LinearLayout.LayoutParams(0, -2, 1f));

        silentSwitch = new Switch(this);
        silentSwitch.setChecked(prefs.getBoolean("silent", true));
        swRow.addView(silentSwitch);
        box.addView(swRow);

        Button rootBtn = new Button(this);
        rootBtn.setAllCaps(false);
        rootBtn.setText("申请 root 授权（静默安装用）");
        rootBtn.setTextSize(13);
        rootBtn.setTextColor(TEXT);
        rootBtn.setBackground(roundStroke(CARD2, 0xFFC3D6F2, 11));
        rootBtn.setOnClickListener(v -> {
            rootBtn.setEnabled(false);
            rootState.setText("正在请求 root…");
            rootState.setTextColor(SUB);
            pool.submit(() -> {
                RootInstaller.resetCache();
                boolean ok = RootInstaller.available();
                ui.post(() -> {
                    rootBtn.setEnabled(true);
                    if (ok) {
                        rootState.setText("root 已授权，安装全静默");
                        rootState.setTextColor(OK);
                    } else {
                        rootState.setText("未授权：在 SukiSU / KernelSU 里给「MAA 秒更」打开 root，再点“重新检测”");
                        rootState.setTextColor(WARN);
                        openRootManager();
                    }
                });
            });
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, dp(42));
        rlp.topMargin = dp(10);
        box.addView(rootBtn, rlp);
        permissions=new TextView(this);
        permissions.setTextColor(SUB); permissions.setTextSize(12);
        permissions.setPadding(0,dp(12),0,dp(4)); permissions.setLineSpacing(dp(2),1);
        box.addView(permissions);
        Button sh=new Button(this); sh.setText("连接并授权 Shizuku"); sh.setAllCaps(false);
        sh.setTextColor(TEXT);sh.setBackground(roundStroke(CARD2,0xFFC3D6F2,11));
        sh.setOnClickListener(v -> askShizuku());box.addView(sh,rlp);
        Button ac=new Button(this);ac.setText("手动开启无障碍安装提示");ac.setTextColor(TEXT);
        ac.setBackground(roundStroke(CARD2,0xFFC3D6F2,11));
        ac.setOnClickListener(v -> {
            try {startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));}
            catch(Exception ignored){android.widget.Toast.makeText(this,"请在设置的无障碍服务中打开 MAA 秒更",android.widget.Toast.LENGTH_LONG).show();}
        });
        box.addView(ac,rlp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(14), 0, 0);

        Button save = new Button(this);
        save.setAllCaps(false);
        save.setText("保存设置");
        save.setTextSize(13);
        save.setTextColor(TEXT);
        save.setBackground(roundStroke(CARD2, 0xFFC3D6F2, 11));
        save.setOnClickListener(v -> {
            prefs.edit()
                    .putString("accel", accelInput.getText().toString().trim())
                    .putBoolean("silent", silentSwitch.isChecked())
                    .apply();
            for (Card c : cards) c.status.setText("设置已保存，重新检测…");
            checkAll();
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        p1.rightMargin = dp(8);
        btnRow.addView(save, p1);

        Button recheck = new Button(this);
        recheck.setAllCaps(false);
        recheck.setText("重新检测");
        recheck.setTextSize(13);
        recheck.setTextColor(TEXT);
        recheck.setBackground(roundStroke(CARD2, 0xFFC3D6F2, 11));
        recheck.setOnClickListener(v -> checkAll());
        btnRow.addView(recheck, new LinearLayout.LayoutParams(0, dp(42), 1f));

        box.addView(btnRow);
        return box;
    }

    // ---------------------------------------------------------------- 逻辑

    private String accel() {
        CharSequence cs = accelInput == null ? null : accelInput.getText();
        return cs == null ? Net.FALLBACK_ACCEL[0] : cs.toString();
    }

    private void detectRootAsync() {
        pool.submit(() -> {
            RootInstaller.resetCache();
            boolean ok = RootInstaller.available();
            ui.post(() -> {
                if (rootState != null) {
                    rootState.setText(ok ? "root 可用，安装无需点确认" : "未取得 Root，可用 Shizuku 或手动确认");
                    rootState.setTextColor(ok ? OK : WARN);
                }
            });
        });
    }

    private void refreshInstalled(Card c) {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(c.target.pkg, 0);
            c.installed = true;
            c.installedVersion = pi.versionName;
            c.installedCode = pi.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            c.installed = false;
            c.installedVersion = null;
            c.installedCode = -1;
        }
    }

    private int checkGeneration;
    private void checkAll() {
        final int generation = ++checkGeneration;
        for (Card c : cards) {
            c.state = Card.CHECKING;
            c.release = null;
            c.badge.setText("检测中");
            c.badge.setTextColor(SUB);
            c.badge.setBackground(round(CARD2, 9));
            c.action.setEnabled(false);
            c.action.setAlpha(0.5f);
            c.action.setText("检查中…");
            c.action.setBackground(round(ACCENT, 13));
            c.status.setText("正在查询 GitHub…");
            c.bar.setVisibility(View.GONE);
            refreshInstalled(c);
        }
        final String accel = accel();
        for (Card c : cards) {
            checkResource(c);
            pool.submit(() -> {
                try {
                    Release r = Net.fetchLatest(c.target, accel);
                    ui.post(() -> { if (generation == checkGeneration) applyRelease(c, r); });
                } catch (Exception e) {
                    ui.post(() -> {
                        if (generation != checkGeneration) return;
                        c.state = Card.ERROR;
                        c.badge.setText("查询失败");
                        c.badge.setTextColor(ERR);
                        c.status.setTextColor(ERR);
                        c.status.setText("查询失败：" + e.getMessage());
                        c.action.setEnabled(true);
                        c.action.setAlpha(1f);
                        c.action.setText("重试");
                        refreshInstalled(c);
                        renderVersions(c);
                    });
                }
            });
        }
    }

    private void renderVersions(Card c) {
        String installed = c.installed ? c.installedVersion : "未安装";
        String latest = c.release == null ? "?" : c.release.version;
        c.versions.setText("已装 " + installed + "   →   最新 " + latest);
        String meta = "";
        if (c.release != null && c.release.hasAsset) {
            meta = Net.human(c.release.size) + " · " + c.target.archLabel() + " · " + c.release.assetName;
        } else if (c.release != null) {
            meta = "release 里没有适配本机的安装包";
        }
        c.meta.setText(meta);
    }

    private void applyRelease(Card c, Release r) {
        c.release = r;
        refreshInstalled(c);
        renderVersions(c);
        c.status.setTextColor(SUB);
        c.bar.setVisibility(View.GONE);
        c.action.setEnabled(true);
        c.action.setAlpha(1f);
        c.action.setBackground(round(ACCENT, 13));
        renderAction(c);
    }

    /** 依据「本体版本 + 资源版本」决定徽标与主按钮文案 */
    private void renderAction(Card c) {
        Release r = c.release;
        if (r == null) return;

        if (!r.hasAsset) {
            c.state = Card.ERROR;
            c.badge.setText("无适配包");
            c.badge.setTextColor(WARN);
            c.action.setEnabled(false);
            c.action.setAlpha(0.5f);
            c.action.setText("暂无安装包");
            c.status.setText("这个 release 没找到 " + c.target.archLabel() + " 的包");
            return;
        }

        if (!c.installed) {
            c.state = Card.IDLE;
            c.badge.setText("未安装");
            c.badge.setTextColor(WARN);
            c.action.setText("安装 " + r.version);
            c.status.setText("本机还没有装这个应用");
            return;
        }

        int cmp = Release.compare(r.version, c.installedVersion);
        if (cmp > 0) {
            c.state = Card.IDLE;
            c.badge.setText("可更新");
            c.badge.setTextColor(ACCENT);
            c.action.setText("一键更新到 " + r.version);
            c.action.setBackground(round(ACCENT, 13));
            c.status.setText("本体 + 资源一起更新");
            return;
        }

        if (c.resNeeds) {
            c.state = Card.IDLE;
            c.badge.setText("资源待更新");
            c.badge.setTextColor(WARN);
            c.action.setText("更新资源");
            c.action.setBackground(round(WARN, 13));
            c.status.setText("本体已最新，但 MAA 里的资源还是旧的");
            return;
        }

        c.state = Card.DONE;
        c.badge.setText("已最新");
        c.badge.setTextColor(OK);
        c.action.setText("打开应用");
        c.action.setBackground(round(ACCENT, 13));
        c.status.setText("meow".equals(c.target.kind) && !c.resKnown ? "本体已是最新，资源版本尚未确认" : "本体和资源都是最新");
    }

    private void onAction(Card c) {
        if (c.state == Card.DONE && c.installed) {
            launch(c.target.pkg);
            return;
        }
        if (c.release == null) {
            checkAll();
            return;
        }
        boolean bodyOutdated = c.installed
                && Release.compare(c.release.version, c.installedVersion) > 0;
        if (c.installed && !bodyOutdated && ("meow".equals(c.target.kind) || c.resNeeds)) {
            startResourceUpdate(c);
            return;
        }
        startUpdate(c);
    }

    // ---------------------------------------------------------------- 资源

    /** 探测「内置基线 / 现有 overlay / 线上版本」，三个都拿到才能判断资源是否落后 */
    private void checkResource(Card c) {
        if (!"meow".equals(c.target.kind)) {
            c.resKnown = false;
            c.resNeeds = false;
            c.res.setText("资源随本体更新（资源包内置在 APK 里，装机即最新）");
            c.res.setTextColor(SUB);
            return;
        }
        c.resKnown = false;
        c.res.setText("资源读取中…");
        c.res.setTextColor(SUB);
        final String accel = accel();
        pool.submit(() -> {
            String local = "";
            try {
                ResourceUpdater.Status st = ResourceUpdater.probe(MainActivity.this, c.target.pkg, getCacheDir());
                local = st.current;
            } catch (Exception ignored) {
            }
            String remote = null;
            try {
                remote = Net.fetchResourceVersion(accel);
            } catch (Exception ignored) {
            }
            final String fLocal = local;
            final String fRemote = remote;
            ui.post(() -> {
                c.resLocal = fLocal;
                c.resRemote = fRemote == null ? "" : fRemote;
                c.resKnown = fRemote != null && !fRemote.isEmpty();
                c.resNeeds = c.resKnown && (fLocal.isEmpty()
                        || PackFormat.compareVersion(c.resRemote, fLocal) > 0);
                renderResource(c);
                if (c.state == Card.DONE || c.state == Card.IDLE) renderAction(c);
            });
        });
    }

    private void renderResource(Card c) {
        if (!"meow".equals(c.target.kind)) return;
        String local = shortStamp(c.resLocal);
        if (!c.resKnown) {
            c.res.setText("资源 " + (local.isEmpty() ? "未知" : local)
                    + " · 线上版本没查到（可点“更新资源”直接试）");
            c.res.setTextColor(SUB);
            return;
        }
        String remote = shortStamp(c.resRemote);
        if (c.resNeeds) {
            c.res.setText("资源 " + (local.isEmpty() ? "未装" : local) + " → " + remote + "（需更新）");
            c.res.setTextColor(WARN);
        } else {
            c.res.setText("资源 " + local + " · 已最新");
            c.res.setTextColor(OK);
        }
    }

    private static String shortStamp(String v) {
        if (v == null) return "";
        String s = v.trim();
        return s.length() > 19 ? s.substring(0, 19) : s;
    }

    private void startResourceUpdate(Card c) {
        if(!RootInstaller.available()){
            c.state=Card.DONE; c.status.setTextColor(WARN);
            c.status.setText("独立资源需要 Root。可打开 MaaMeow，使用应用内资源更新。");
            c.action.setText("打开应用"); c.action.setEnabled(true); c.action.setAlpha(1f);

            return;
        }
        final String accel = accel();
        ui.post(() -> {
            c.state = Card.DOWNLOADING;
            c.bar.setVisibility(View.VISIBLE);
            c.bar.setProgress(0);
            c.action.setEnabled(false);
            c.action.setAlpha(0.5f);
            c.action.setText("更新资源中…");
            c.status.setTextColor(SUB);
            c.status.setText("准备资源更新…");
        });
        pool.submit(() -> {
            try {
                ResourceUpdater.Result r = ResourceUpdater.apply(MainActivity.this, c.target.pkg, accel,
                        getCacheDir(), null, new ResourceUpdater.Listener() {
                            @Override
                            public void onStage(String text) {
                                ui.post(() -> c.status.setText(text));
                            }

                            @Override
                            public void onProgress(int permille) {
                                ui.post(() -> c.bar.setProgress(Math.max(0, Math.min(1000, permille))));
                            }
                        }, new Downloader.Listener() {
                            @Override public void onRoute(String message) {
                                ui.post(() -> c.status.setText(message));
                            }
                            @Override
                            public void onProgress(long done, long total, double bps, String prefix) {
                                ui.post(() -> {
                                    String sp = bps > 0 ? String.format(Locale.US, "%.1f MB/s", bps / 1048576.0) : "";
                                    String line = Net.label(prefix) + " · 资源 " + Net.human(done)
                                            + (total > 0 ? " / " + Net.human(total) : "") + "  " + sp;
                                    c.status.setText(line);
                                    if (total > 0) c.bar.setProgress((int) Math.min(1000, done * 1000 / total));
                                });
                            }

                            @Override
                            public void onRetry(String prefix, String reason) {
                                ui.post(() -> c.status.setText("线路异常，正在切换 · " + Net.label(prefix)));
                            }
                        });
                ui.post(() -> {
                    c.bar.setProgress(1000);
                    c.state = Card.DONE;
                    c.status.setTextColor(OK);
                    c.status.setText(r.note);
                    c.resLocal = r.version;
                    c.resRemote = r.version;
                    c.resKnown = true;
                    c.resNeeds = false;
                    renderResource(c);
                    renderAction(c);
                    c.badge.setText("已最新");
                    c.badge.setTextColor(OK);
                    c.action.setEnabled(true);
                    c.action.setAlpha(1f);
                    c.action.setText("打开应用");
                    c.action.setBackground(round(ACCENT, 13));
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                ui.post(() -> {
                    c.state = Card.ERROR;
                    c.status.setTextColor(ERR);
                    c.status.setText("资源更新失败：" + msg);
                    c.bar.setVisibility(View.GONE);
                    c.action.setEnabled(true);
                    c.action.setAlpha(1f);
                    c.action.setText("重试");
                    c.action.setBackground(round(WARN, 13));
                });
            }
        });
    }

    private static String officialSigner(Target target) {
        return "meow".equals(target.kind)
                ? "09bf3f06e609e6a90a03213d688ae30f5ed17b57a1a28de31d502241b49b1ebe"
                : "76c75d2c5d5e74d6dddabe4436bf6e13d8884ce530c0b906ed3bf2dfcacb9216";
    }

    private void trimUpdateCache() {
        ResourceUpdater.cleanIdle(getCacheDir());
        for (Target target : Target.all()) {
            try {
                String installed = installedCertSha256(target.pkg);
                String expected = installed != null ? installed : officialSigner(target);
                UpdateCache.sweep(getCacheDir(), target.kind, file -> {
                    PackageInfo pi = getPackageManager().getPackageArchiveInfo(
                            file.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
                    return pi != null && target.pkg.equals(pi.packageName) &&
                            expected.equals(certSha256(pi)) ? pi.getLongVersionCode() : -1;
                });
            } catch (Exception ignored) { /* leave inaccessible caches alone */ }
        }
    }

    private void startUpdate(Card c) {
        final Release release = c.release;
        if (release == null || !release.hasAsset) return;
        final String accel = accel();
        final boolean silent = silentSwitch == null || silentSwitch.isChecked();
        ui.post(() -> {
            c.state = Card.DOWNLOADING;
            c.bar.setVisibility(View.VISIBLE);
            c.bar.setProgress(0);
            c.action.setEnabled(false);
            c.action.setAlpha(0.5f);
            c.action.setText("更新中…");
            c.status.setTextColor(SUB);
            c.status.setText("准备下载…");
        });
        pool.submit(() -> {
            try {
                final File apk = UpdateCache.obtain(getCacheDir(), c.target.kind,
                        release.assetName, release.size, dest ->
                        Downloader.downloadFast(release.url, dest, accel,
                            release.size, new Downloader.Listener() {
                            @Override public void onRoute(String message) {
                                ui.post(() -> c.status.setText(message));
                            }
                                @Override
                                public void onProgress(long done, long total, double bps, String prefix) {
                                    ui.post(() -> {
                                        if (total > 0) {
                                            c.bar.setProgress((int) (done * 1000 / total));
                                        }
                                        String sp = bps > 0 ? String.format(Locale.US, "%.1f MB/s", bps / 1048576.0) : "";
                                        c.status.setText(Net.label(prefix) + " · " + Net.human(done)
                                                + (total > 0 ? " / " + Net.human(total) : "") + "  " + sp);
                                    });
                                }

                                @Override
                                public void onRetry(String prefix, String reason) {
                                    ui.post(() -> c.status.setText("线路异常，正在切换 · " + Net.label(prefix)));
                                }
                            }), candidate -> {
                    ui.post(() -> c.status.setText("校验安装包…"));
                    verify(c, release, candidate);
                });
                ui.post(() -> {
                    c.bar.setProgress(1000);
                    c.state = Card.INSTALLING;
                });
                boolean root=silent && RootInstaller.available();
                boolean shiz=silent && !root && ShizukuInstaller.ready();
                ui.post(() -> c.status.setText(root ? "正在通过 Root 安装…" : shiz ? "正在通过 Shizuku 安装…" : "请手动确认系统安装…"));
                if (root) {
                    String err = RootInstaller.install(apk.getAbsolutePath());
                    if (err != null) throw new Exception(err);
                } else if(shiz) {
                    ShizukuInstaller.install(this,apk,c.target.pkg);
                } else {
                    InstallGuide.arm();
                    c.waitingInstaller = true;
                    systemInstall(apk);
                    ui.post(() -> c.status.setText("已交给系统安装器，装完回到这里会自动刷新"));
                    return;
                }
                ui.post(() -> finishUpdate(c, apk));
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                ui.post(() -> {
                    c.state = Card.ERROR;
                    c.status.setTextColor(ERR);
                    c.status.setText("失败：" + msg);
                    c.bar.setVisibility(View.GONE);
                    c.action.setEnabled(true);
                    c.action.setAlpha(1f);
                    c.action.setText("重试");
                    c.action.setBackground(round(WARN, 13));
                });
            }
        });
    }

    private void finishUpdate(Card c, File apk) {
        c.bar.setProgress(1000);
        refreshInstalled(c);
        c.state = Card.DONE;
        c.status.setTextColor(OK);
        c.status.setText("更新完成：" + c.installedVersion + "（安装包位于本应用缓存中）");
        c.badge.setText("已最新");
        c.badge.setTextColor(OK);
        c.action.setEnabled(true);
        c.action.setAlpha(1f);
        c.action.setText("打开应用");
        c.action.setBackground(round(OK, 13));
        // 本体装完 → MAA 的资源增量层还要单独补一次（资源不随 APK 走）
        if ("meow".equals(c.target.kind) && !runningAll && RootInstaller.available()) {
            c.status.setText("本体已更新，接着补资源…");
            ui.postDelayed(() -> startResourceUpdate(c), 1500);
            return;
        }
        ui.postDelayed(() -> checkAll(), 1200);
    }

    private void verify(Card c, Release release, File apk) throws Exception {
        PackageManager pm = getPackageManager();
        PackageInfo arc = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (release.digest != null && release.digest.matches("sha256:[0-9a-fA-F]{64}")) {
            MessageDigest sum=MessageDigest.getInstance("SHA-256");
            try(FileInputStream in=new FileInputStream(apk)){
                byte[] buf=new byte[65536];int n;while((n=in.read(buf))>0)sum.update(buf,0,n);
            }
            StringBuilder hex=new StringBuilder("sha256:");
            for(byte x:sum.digest())hex.append(String.format(Locale.ROOT,"%02x",x&255));
            if(!hex.toString().equalsIgnoreCase(release.digest))throw new Exception("官方发布摘要不一致，已停止安装");
        } else if(!c.installed) throw new Exception("首次安装缺少官方 SHA-256，请改用官方发布页");
        if (arc == null) throw new Exception("安装包无法解析，可能下载不完整");
        if (!c.target.pkg.equals(arc.packageName)) {
            throw new Exception("包名不符：" + arc.packageName);
        }
        if (!c.installed) {
            String expected=officialSigner(c.target);
            if(!expected.equals(certSha256(arc))) throw new Exception("首次安装签名与已验证官方版本不同，请核实发布来源");
        }
        if (c.installed && arc.getLongVersionCode() < c.installedCode) {
            throw new Exception("版本回退，" + arc.getLongVersionCode() + " < " + c.installedCode);
        }
        if (c.installed) {
            String a = certSha256(arc);
            String b = installedCertSha256(c.target.pkg);
            if (a == null || b == null || !a.equals(b)) {
                throw new Exception("签名与已装版本不一致");
            }
        }
    }

    private String certSha256(PackageInfo pi) {
        try {
            Signature[] sigs = pi.signingInfo.getApkContentsSigners();
            if (sigs == null || sigs.length == 0) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private String installedCertSha256(String pkg) {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            return certSha256(pi);
        } catch (Exception e) {
            return null;
        }
    }

    private void systemInstall(File apk) throws Exception {
        Uri uri = new Uri.Builder().scheme("content").authority(getPackageName()+".packages")
                .appendPath(apk.getName()).build();
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    private void launch(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    private void openRootManager() {
        String[] managers = {"com.sukisu.ultra", "com.rifsxd.ksunext", "me.weishu.kernelsu"};
        for (String m : managers) {
            Intent i = getPackageManager().getLaunchIntentForPackage(m);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    startActivity(i);
                    return;
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void runAll() {
        if (runningAll) return;
        runningAll = true;
        allButton.setEnabled(false);
        allButton.setAlpha(0.5f);
        pool.submit(() -> {
            for (Card c : cards) {
                if (c.release == null || !c.release.hasAsset) continue;
                boolean need = !c.installed || Release.compare(c.release.version, c.installedVersion) > 0;
                if (!need) continue;
                ui.post(() -> startUpdate(c));
                waitCard(c, 30 * 60 * 1000L);
                // 等一下安装落地
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ignored) {
                }
            }
            // 本体都处理完，再补 MAA 的增量资源
            for (Card c : cards) {
                if (!"meow".equals(c.target.kind) || !c.installed || !RootInstaller.available()) continue;
                if (c.state == Card.ERROR) continue;
                ui.post(() -> startResourceUpdate(c));
                waitCard(c, 20 * 60 * 1000L);
            }
            ui.post(() -> {
                runningAll = false;
                allButton.setEnabled(true);
                allButton.setAlpha(1f);
                checkAll();
            });
        });
    }

    /** 等一张卡跑完（DONE / ERROR），超时就放弃等待 */
    private void waitCard(Card c, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        try {
            Thread.sleep(800);
        } catch (InterruptedException ignored) {
        }
        while (System.currentTimeMillis() < deadline) {
            if (c.state == Card.DONE || c.state == Card.ERROR) return;
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    // ---------------------------------------------------------------- 卡片状态

    static class Card {
        static final int IDLE = 0;
        static final int CHECKING = 1;
        static final int DOWNLOADING = 2;
        static final int INSTALLING = 3;
        static final int DONE = 4;
        static final int ERROR = 5;

        final Target target;
        TextView badge;
        TextView versions;
        TextView meta;
        TextView res;
        TextView status;
        ProgressBar bar;
        Button action;

        Release release;
        boolean installed;
        boolean waitingInstaller;
        String installedVersion;
        long installedCode = -1;
        int state = IDLE;

        // 资源侧（仅 MAA 有独立的增量资源层）
        String resLocal = "";
        String resRemote = "";
        boolean resKnown;
        boolean resNeeds;

        Card(Target target) {
            this.target = target;
        }
    }
}
