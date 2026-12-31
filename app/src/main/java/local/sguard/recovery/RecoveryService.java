package local.sguard.recovery;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.Build;

public final class RecoveryService extends Service {
    private volatile boolean cancelled;
    private Thread worker;
    private AccessibilityGuard accessibility;
    private final Object signal = new Object();
    public IBinder onBind(Intent i) { return null; }
    @Override public void onCreate() {
        super.onCreate();
        NotificationChannel channel = new NotificationChannel("guardian", "S-Guard 后台守护", NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null); channel.enableVibration(false); channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }
    @Override public int onStartCommand(Intent i, int flags, int id) {
        if(i!=null) {
            String token=i.getStringExtra("local_bridge_token");
            if(local.sguard.bridge.BridgeAuth.valid(token)) GuardConfig.prefs(this).edit().putString("local_bridge_token",token).commit();
        }
        Notification notice = notification("S-Guard 后台守护中", "无障碍与后台恢复正在检查");
        if (Build.VERSION.SDK_INT >= 34) startForeground(10, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(10, notice);
        GuardConfig.publish(this);
        if (!GuardConfig.needed(this)) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY; }
        if (accessibility == null) { accessibility = new AccessibilityGuard(this); accessibility.start(); }
        if (worker == null || !worker.isAlive()) {
            cancelled = false;
            worker = new Thread(this::recover, "sguard-recovery"); worker.start();
        } else synchronized (signal) { signal.notifyAll(); }
        return START_STICKY;
    }
    private Notification notification(String title, String text) {
        PendingIntent content = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, "guardian")
                .setSmallIcon(R.drawable.ic_stat_shield).setContentTitle(title).setContentText(text)
                .setContentIntent(content).setOngoing(true).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE).build();
    }
    private void notice(String text) {
        getSystemService(NotificationManager.class).notify(10, notification("S-Guard 后台守护中", text));
    }
    private void pause(long millis) {
        synchronized (signal) { if (!cancelled) try { signal.wait(millis); } catch (InterruptedException ignored) {} }
    }
    private void recover() {
        RecoveryRuntime.log(this, "守护服务启动；持续检查本机 ADB 恢复通道");
        boolean connected = false;
        long lastError = 0;
        long failPause = 5000;
        while (!cancelled && GuardConfig.needed(this)) {
            try (RecoveryRuntime.Discovery discovery = new RecoveryRuntime.Discovery(this)) {
                long cycleEnd = android.os.SystemClock.elapsedRealtime() + 300000;
                while (!cancelled && GuardConfig.needed(this) && android.os.SystemClock.elapsedRealtime() < cycleEnd) {
                    try {
                        NotificationShell.enforceLocal(this);
                        RecoveryRuntime.enableWireless(this);
                        try (AdbClient client = RecoveryRuntime.connect(this, discovery)) {
                            String result = client.shell(RecoveryCommands.installWatchdog(this));
                            if (!result.contains("WATCHDOG_RUNNING:")) throw new java.io.IOException("后台守护进程尚未就绪");
                            try { NotificationShell.enforce(this,client); }
                            catch(Exception ignored) { /* Notification data and keys never enter diagnostic logs. */ }
                            GuardConfig.prefs(this).edit().putLong("last_shell_check", System.currentTimeMillis())
                                    .putBoolean("shizuku_running", result.contains("SHIZUKU_RUNNING:"))
                                    .putString("shell_status", result).apply();
                            if (!connected) {
                                RecoveryRuntime.log(this, "后台 ADB 守护已连接；无障碍掉权、进程退出和服务解绑均在检查");
                                connected = true;
                            }
                            int count = 0;
                            if (GuardConfig.enabled(this)) for (GuardConfig.Target t : GuardConfig.targets(this)) if (t.enabled) count++;
                            notice("已保护 " + count + " 个应用 · Shizuku " + (result.contains("SHIZUKU_RUNNING:") ? "运行中" : "等待恢复"));
                        }
                        failPause = 5000;
                        pause(30000);
                    } catch (Exception e) {
                        connected = false;
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (lastError == 0 || now - lastError > 60000) {
                            lastError = now;
                            RecoveryRuntime.log(this, "等待恢复通道: " + e.getMessage());
                        }
                        notice(GuardConfig.keepAliveStatus(this).has("time")?"应用后台保活运行中 · 无线调试尚未连接":"无障碍授权守护运行中 · 等待无线调试恢复后台通道");
                        pause(failPause);
                        failPause = Math.min(30000, failPause * 2);
                    }
                }
            } catch (Exception e) {
                RecoveryRuntime.log(this, "重新发现本机无线调试: " + e.getMessage());
                pause(5000);
            }
        }
    }
    @Override public void onTaskRemoved(Intent rootIntent) {
        RecoveryRuntime.log(this, "控制界面已移除；后台守护继续运行并安排自检重启");
        try {
            android.app.PendingIntent pi = android.app.PendingIntent.getForegroundService(this, 12,
                new Intent(this, RecoveryService.class),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT|android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.AlarmManager am = getSystemService(android.app.AlarmManager.class);
            if (am != null) am.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                android.os.SystemClock.elapsedRealtime()+1000, pi);
        } catch(Exception ignored) {}
        super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy() {
        cancelled = true;
        synchronized (signal) { signal.notifyAll(); }
        if (accessibility != null) accessibility.close();
        super.onDestroy();
    }
}
