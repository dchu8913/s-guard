package local.sguard.recovery;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.text.Editable;
import android.text.TextWatcher;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Ui ui;
    private LinearLayout targetsLayout;
    private TextView status, log, badgeChannel, badgeBoot, badgeGuard;
    private Switch guardSwitch, shizukuSwitch;
    private boolean rebuilding;
    private final Map<String, TextView> targetDetails = new HashMap<>();
    private int dp(int n) { return ui.dp(n); }
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            long checked = GuardConfig.prefs(MainActivity.this).getLong("last_shell_check", 0);
            JSONObject report=GuardConfig.keepAliveStatus(MainActivity.this);
            checked=Math.max(checked,report.optLong("time"));
            boolean fresh = checked > 0 && System.currentTimeMillis() - checked < 90000;
            String checkTime = checked == 0 ? "等待首次连接" : new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(checked));
            boolean guardOn = GuardConfig.enabled(MainActivity.this);
            status.setText(guardOn ? "应用保护已开启" : "应用保护已暂停");
            ui.setBadge(badgeChannel, "后台通道 " + (fresh ? "运行中" : "等待连接") + " · " + checkTime, fresh ? 1 : 2);
            ui.setBadge(badgeBoot, "开机启动 " + (GuardConfig.needed(MainActivity.this) ? "已开启" : "已暂停"),
                    GuardConfig.needed(MainActivity.this) ? 1 : 0);
            ui.setBadge(badgeGuard, "Shizuku 恢复 " + (RecoveryRuntime.enabled(MainActivity.this) ? "已开启" : "已暂停"),
                    RecoveryRuntime.enabled(MainActivity.this) ? 1 : 0);
            Set<String> actual = AccessibilityGuard.parse(Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
            JSONObject protection=report.optJSONObject("apps");
            boolean protectionFresh=protection!=null;
            if(protection==null) protection=new JSONObject();
            for (GuardConfig.Target t : GuardConfig.targets(MainActivity.this)) {
                TextView v = targetDetails.get(t.key());
                if(v==null) continue;
                String detail="已暂停";
                if(t.enabled && guardOn) {
                    JSONObject app=protection.optJSONObject(t.pkg());
                    if(!protectionFresh || app==null) detail="等待 ADB 保活通道";
                    else if(app.has("error")) detail=app.optString("error");
                    else if(app.optBoolean("important")) detail="ADB 优先级保护中 · "+app.optInt("count")+" 个进程";
                    else if(app.optBoolean("running")) detail="运行中 · 优先级待确认";
                    else if(app.optString("mode").equals("manual")) detail="未运行 · 请手动打开一次后保护";
                    else detail="后台恢复中";
                    if(t.accessibility) detail+=(actual.contains(t.component)?"\n无障碍已授权":"\n无障碍待恢复");
                }
                v.setText(detail);
            }
            try {
                File f = new File(RecoveryRuntime.storage(MainActivity.this).getFilesDir(), "recovery.log");
                if (f.isFile()) {
                    String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                    String shell = GuardConfig.prefs(MainActivity.this).getString("shell_status", "");
                    log.setText(text.substring(Math.max(0, text.length() - 6500)) + "\n" + shell);
                }
            } catch (Exception ignored) {}
            handler.postDelayed(this, 2000);
        }
    };
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if(!getIntent().getBooleanExtra("show_guard_controls",false)) {
            startActivity(new Intent(this,NotificationActivity.class)); finish(); return;
        }
        ui = new Ui(this);
        GuardConfig.publish(this);
        ensureService();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(18), dp(18), dp(18), dp(24));
        body.setBackgroundColor(ui.bg);
        body.addView(ui.header("S-Guard", "0.8.0 · ADB 守护 · 应用保活与无障碍恢复"));

        LinearLayout statusCard = ui.card();
        status = ui.text("正在检查守护状态…", 19, ui.text); status.setTypeface(null, Typeface.BOLD);
        statusCard.addView(status);
        LinearLayout badges = new LinearLayout(this); badges.setOrientation(LinearLayout.HORIZONTAL);
        badgeChannel = ui.badge("后台通道 …"); badgeBoot = ui.badge("开机启动 …"); badgeGuard = ui.badge("Shizuku …");
        badges.addView(badgeChannel); badges.addView(badgeBoot);
        statusCard.addView(badges);
        LinearLayout badges2 = new LinearLayout(this); badges2.setOrientation(LinearLayout.HORIZONTAL);
        badges2.addView(badgeGuard);
        statusCard.addView(badges2);
        statusCard.addView(ui.button("通知隐藏管理", true,
                () -> startActivity(new Intent(this, NotificationActivity.class))));
        body.addView(statusCard);

        LinearLayout guardCard = ui.card();
        guardCard.addView(ui.section("应用强力保活"));
        guardSwitch = new Switch(this); guardSwitch.setText("保活与无障碍守护"); guardSwitch.setTextSize(17);
        ui.styleSwitch(guardSwitch);
        guardSwitch.setChecked(GuardConfig.enabled(this)); guardCard.addView(guardSwitch);
        guardSwitch.setOnCheckedChangeListener((v, on) -> {
            if (rebuilding) return;
            GuardConfig.setEnabled(this, on); RecoveryRuntime.log(this, on ? "应用保护已开启" : "应用保护已暂停");
            ensureService();
        });
        guardCard.addView(ui.muted("提升选中应用的进程回收优先级，豁免后台限制；有可用后台接口时自动恢复。始终不主动打开目标应用界面。", 13));
        guardCard.addView(ui.section("保护的应用"));
        targetsLayout = new LinearLayout(this); targetsLayout.setOrientation(LinearLayout.VERTICAL);
        guardCard.addView(targetsLayout);
        renderTargets();
        guardCard.addView(ui.buttonRow(
                ui.button("添加保活应用", false, this::chooseApps),
                ui.button("添加无障碍守护", false, this::chooseTargets)));
        guardCard.addView(ui.muted("没有可用后台接口的普通应用，需要先手动打开一次。保活增加内存和耗电，系统极低内存或厂商强制清理仍可能结束进程。保护开启时，在系统设置中关闭无障碍会被自动恢复；需要关闭时，请先在这里暂停对应应用。长按应用行可打开系统设置或移除。", 12));
        body.addView(guardCard);

        LinearLayout shizukuCard = ui.card();
        shizukuCard.addView(ui.section("Shizuku 恢复"));
        shizukuSwitch = new Switch(this); shizukuSwitch.setText("Shizuku 掉线与开机恢复"); shizukuSwitch.setTextSize(17);
        ui.styleSwitch(shizukuSwitch);
        shizukuSwitch.setChecked(RecoveryRuntime.enabled(this)); shizukuCard.addView(shizukuSwitch);
        shizukuSwitch.setOnCheckedChangeListener((v, on) -> {
            if (rebuilding) return;
            RecoveryRuntime.setEnabled(this, on); GuardConfig.publish(this); ensureService();
        });
        shizukuCard.addView(ui.muted("经已配对的无线 ADB 通道自动重连，Shizuku 掉线或开机后自动拉起。", 13));
        shizukuCard.addView(ui.button("立即检查与恢复", true,
                () -> { GuardConfig.publish(this); ensureService(); Toast.makeText(this, "已请求后台检查", Toast.LENGTH_SHORT).show(); }));
        body.addView(shizukuCard);

        LinearLayout toolsCard = ui.card();
        toolsCard.addView(ui.section("工具"));
        toolsCard.addView(ui.button("清理后台（跳过保护应用）", false, () -> new AlertDialog.Builder(this).setTitle("清理普通后台进程")
                .setMessage("跳过保护列表、S-Guard 和 Shizuku，由 Android 回收可安全清理的其他后台进程。应用数据会保留。")
                .setPositiveButton("开始清理", (d, w) -> cleanBackground()).setNegativeButton("取消", null).show()));
        toolsCard.addView(ui.button("系统后台与自启动设置", false, () -> {
            try { startActivity(new Intent().setComponent(new android.content.ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"))); }
            catch (Exception unavailable) { openDetails("local.sguard.recovery"); }
        }));
        toolsCard.addView(ui.muted("新加入的应用还应在手机系统设置中允许自启动、后台耗电并锁定最近任务。S-Guard 的控制页从最近任务隐藏。", 12));
        toolsCard.addView(ui.button("首次授权恢复通道", false, () -> executor.execute(() -> {
            try (AdbClient client = AdbClient.connect(this, 37191, 55000)) {
                RecoveryRuntime.log(this, client.shell("echo CHANNEL_AUTHORIZED; id"));
            } catch (Exception e) { RecoveryRuntime.log(this, "首次授权: " + e.getMessage()); }
        })));
        log = ui.text("", 11, ui.muted); log.setTypeface(Typeface.MONOSPACE); log.setTextIsSelectable(true);
        log.setVisibility(View.GONE); log.setPadding(0, dp(8), 0, 0);
        toolsCard.addView(ui.button("显示 / 收起诊断记录", false,
                () -> log.setVisibility(log.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE)));
        toolsCard.addView(log);
        Button pauseAll = ui.button("暂停全部守护", false, () -> {
            RecoveryRuntime.setEnabled(this, false); GuardConfig.setEnabled(this, false);
            rebuilding = true; guardSwitch.setChecked(false); shizukuSwitch.setChecked(false); rebuilding = false;
            stopService(new Intent(this, RecoveryService.class));
            RecoveryRuntime.log(this, "全部守护已暂停；保留应用当前运行状态");
        });
        pauseAll.setTextColor(ui.danger);
        toolsCard.addView(pauseAll);
        body.addView(toolsCard);

        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.addView(body);
        scroll.setBackgroundColor(ui.bg);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
            body.setPadding(dp(18) + bars.left, dp(18) + bars.top, dp(18) + bars.right, dp(24) + bars.bottom);
            return insets;
        });
        setContentView(scroll); handler.post(refresh);
    }
    private TextView text(String s, int size) {
        TextView v = ui.text(s, size, ui.text);
        v.setPadding(0, dp(6), 0, dp(6)); return v;
    }
    private void button(LinearLayout body, String label, Runnable action) {
        body.addView(ui.button(label, false, action));
    }
    private void ensureService() {
        if (GuardConfig.needed(this)) startForegroundService(new Intent(this, RecoveryService.class));
        else stopService(new Intent(this, RecoveryService.class));
    }
    private void openDetails(String pkg) {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
    }
    private void cleanBackground() {
        Toast.makeText(this, "正在清理普通后台进程", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try (RecoveryRuntime.Discovery discovery = new RecoveryRuntime.Discovery(this)) {
                for (int n = 0; n < 20 && discovery.candidates.isEmpty(); n++) Thread.sleep(500);
                try (AdbClient client = RecoveryRuntime.connect(this, discovery)) {
                    String result = client.shell("sh " + RecoveryCommands.CLEAN);
                    if (!result.contains("CLEAN_REQUESTED:")) throw new java.io.IOException("后台通道尚未准备好，请稍后重试");
                    RecoveryRuntime.log(this, "跳过保护列表的后台清理已完成: " + result.trim());
                    handler.post(() -> Toast.makeText(this, "已完成后台清理，保护应用已跳过", Toast.LENGTH_LONG).show());
                }
            } catch (Exception e) {
                RecoveryRuntime.log(this, "后台清理: " + e.getMessage());
                handler.post(() -> Toast.makeText(this, "后台通道尚未就绪，请检查无线调试", Toast.LENGTH_LONG).show());
            }
        });
    }
    private void renderTargets() {
        targetsLayout.removeAllViews();
        targetDetails.clear();
        List<GuardConfig.Target> targets = GuardConfig.targets(this);
        Set<String> enabled = AccessibilityGuard.parse(Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
        if (targets.isEmpty()) targetsLayout.addView(ui.muted("尚未添加保护应用，点下方按钮添加。", 13));
        for (GuardConfig.Target t : targets) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(ui.rounded(ui.dark ? ui.bg : ui.accentSoft, ui.border, 12));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.topMargin = dp(8); row.setLayoutParams(rp);
            ImageView icon = new ImageView(this);
            try { icon.setImageDrawable(getPackageManager().getApplicationIcon(t.pkg())); }
            catch (PackageManager.NameNotFoundException removed) { icon.setImageDrawable(getPackageManager().getDefaultActivityIcon()); }
            row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
            LinearLayout col = new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, dp(8), 0);
            TextView name = ui.text(t.label, 16, ui.text); name.setTypeface(null, Typeface.BOLD);
            col.addView(name);
            TextView detail = ui.text(t.accessibility
                    ? (enabled.contains(t.component) ? "无障碍已授权" : "无障碍待恢复")
                    : "普通应用后台保活", 12, ui.muted);
            col.addView(detail);
            targetDetails.put(t.key(), detail);
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            Switch sw = new Switch(this); ui.styleSwitch(sw); sw.setChecked(t.enabled);
            sw.setOnCheckedChangeListener((v, on) -> { t.enabled = on; GuardConfig.save(this, targets); ensureService(); });
            row.addView(sw);
            row.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this).setTitle(t.label).setItems(new String[]{"打开系统应用设置", "从保护列表移除"}, (d, which) -> {
                    if (which == 0) openDetails(t.pkg());
                    else { targets.remove(t); GuardConfig.save(this, targets); renderTargets(); }
                }).show(); return true;
            });
            targetsLayout.addView(row);
        }
    }
    private void chooseTargets() {
        List<AccessibilityServiceInfo> installed = getSystemService(AccessibilityManager.class).getInstalledAccessibilityServiceList();
        List<GuardConfig.Target> current = GuardConfig.targets(this);
        List<GuardConfig.Target> options = new ArrayList<>();
        for (AccessibilityServiceInfo info : installed) {
            String component = AccessibilityGuard.canonical(info.getId());
            boolean found = false; for (GuardConfig.Target t : current) if (t.component.equals(component)) found = true;
            if (!found) options.add(new GuardConfig.Target(String.valueOf(info.getResolveInfo().serviceInfo.applicationInfo.loadLabel(getPackageManager())), component, true));
        }
        options.sort(Comparator.comparing(t -> t.label));
        if (options.isEmpty()) { Toast.makeText(this, "没有可添加的无障碍应用", Toast.LENGTH_SHORT).show(); return; }
        chooseApplication(options,"选择你信任的无障碍应用", target -> {
            new AlertDialog.Builder(this).setTitle("保护 " + target.label)
                    .setMessage("将自动恢复此应用的无障碍授权和后台服务。确认你信任该应用，并希望它持续运行。")
                    .setPositiveButton("开启保护", (dialog, w) -> { current.add(target); GuardConfig.save(this, current); renderTargets(); ensureService(); })
                    .setNegativeButton("取消", null).show();
        });
    }
    private void chooseApps() {
        Intent launcher=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String,GuardConfig.Target> byPackage=new HashMap<>();
        Set<String> existing=new HashSet<>(); for(GuardConfig.Target t:GuardConfig.targets(this)) existing.add(t.pkg());
        for(ResolveInfo app:getPackageManager().queryIntentActivities(launcher,0)) {
            String pkg=app.activityInfo.packageName; int uid=app.activityInfo.applicationInfo.uid;
            if(existing.contains(pkg) || pkg.equals(getPackageName()) || uid<10000 || uid>=20000) continue;
            byPackage.put(pkg,new GuardConfig.Target(String.valueOf(app.activityInfo.applicationInfo.loadLabel(getPackageManager())),pkg,true,false));
        }
        List<GuardConfig.Target> all=new ArrayList<>(byPackage.values()); all.sort(Comparator.comparing(t->t.label));
        chooseApplication(all,"选择后台保活应用",target -> {
            new AlertDialog.Builder(this).setTitle("后台保活 "+target.label)
                    .setMessage("允许后台运行并提高进程回收优先级。有可用后台接口时自动拉起；没有时需要先手动打开一次。不会主动打开此应用的界面，也不授予相册、通讯录等权限。")
                    .setPositiveButton("开启保活",(d,w)->{
                        List<GuardConfig.Target> current=GuardConfig.targets(this);
                        for(GuardConfig.Target t:current) if(t.pkg().equals(target.pkg())) return;
                        current.add(target); GuardConfig.save(this,current); renderTargets(); ensureService();
                    }).setNegativeButton("取消",null).show();
        });
    }
    private void chooseApplication(List<GuardConfig.Target> all,String title,java.util.function.Consumer<GuardConfig.Target> select) {
        List<GuardConfig.Target> visible=new ArrayList<>(all);
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(16),0,dp(16),0);
        EditText search=new EditText(this); search.setSingleLine(true); search.setHint("搜索应用名称或包名"); body.addView(search);
        ExpandableListView choices=new ExpandableListView(this); body.addView(choices,new LinearLayout.LayoutParams(-1,dp(380)));
        TextView empty=text("没有符合条件的应用",15); body.addView(empty); choices.setEmptyView(empty);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(title).setView(body).setNegativeButton("关闭",null).create();
        BaseExpandableListAdapter adapter=new BaseExpandableListAdapter() {
            public int getGroupCount() { return visible.size(); }
            public int getChildrenCount(int group) { return 1; }
            public Object getGroup(int group) { return visible.get(group); }
            public Object getChild(int group,int child) { return visible.get(group); }
            public long getGroupId(int group) { return group; }
            public long getChildId(int group,int child) { return group; }
            public boolean hasStableIds() { return false; }
            public boolean isChildSelectable(int group,int child) { return false; }
            public View getGroupView(int group,boolean expanded,View recycled,ViewGroup parent) {
                GuardConfig.Target target=visible.get(group);
                LinearLayout row=new LinearLayout(MainActivity.this); row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.setPadding(dp(40),dp(10),dp(8),dp(10));
                ImageView icon=new ImageView(MainActivity.this);
                try { icon.setImageDrawable(getPackageManager().getApplicationIcon(target.pkg())); }
                catch(PackageManager.NameNotFoundException removed) { icon.setImageDrawable(getPackageManager().getDefaultActivityIcon()); }
                row.addView(icon,new LinearLayout.LayoutParams(dp(36),dp(36)));
                TextView name=text(target.label,17); name.setPadding(dp(12),dp(4),0,dp(4));
                row.addView(name,new LinearLayout.LayoutParams(-1,-2)); return row;
            }
            public View getChildView(int group,int child,boolean last,View recycled,ViewGroup parent) {
                GuardConfig.Target target=visible.get(group);
                LinearLayout detail=new LinearLayout(MainActivity.this); detail.setOrientation(LinearLayout.VERTICAL);
                detail.setPadding(dp(40),0,dp(8),dp(10));
                TextView pkg=text("包名："+target.pkg()+(target.accessibility?"\n无障碍服务："+target.component:""),13);
                pkg.setTextIsSelectable(true); detail.addView(pkg);
                button(detail,"选择此应用",()->{ dialog.dismiss(); select.accept(target); }); return detail;
            }
        };
        choices.setAdapter(adapter);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void afterTextChanged(Editable s) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {
                for(int i=0;i<visible.size();i++) choices.collapseGroup(i);
                String query=s.toString().trim().toLowerCase(Locale.ROOT); visible.clear();
                for(GuardConfig.Target t:all) if((t.label+" "+t.pkg()).toLowerCase(Locale.ROOT).contains(query)) visible.add(t);
                adapter.notifyDataSetChanged();
            }
        });
        dialog.show();
    }
    @Override protected void onDestroy() { handler.removeCallbacksAndMessages(null); executor.shutdownNow(); super.onDestroy(); }
}
