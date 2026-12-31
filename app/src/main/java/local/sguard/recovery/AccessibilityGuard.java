package local.sguard.recovery;

import android.content.ComponentName;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.UserManager;
import android.provider.Settings;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Direct secure-setting repair also works while local wireless ADB is reconnecting. */
final class AccessibilityGuard implements AutoCloseable {
    private final Context context;
    private final HandlerThread thread = new HandlerThread("sguard-accessibility");
    private Handler handler;
    private ContentObserver observer;
    private boolean closed;
    private long lastError;
    private long nextHealth;
    private final Map<String, Long> lastRebind = new HashMap<>();

    AccessibilityGuard(Context c) { context = c.getApplicationContext(); }
    void start() {
        thread.start();
        handler = new Handler(thread.getLooper());
        observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange) {
                handler.removeCallbacks(check);
                handler.postDelayed(check, 500);
            }
        };
        context.getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer);
        context.getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, observer);
        handler.post(check);
    }
    static String canonical(String s) {
        ComponentName c = ComponentName.unflattenFromString(s);
        return c == null ? s : c.flattenToString();
    }
    static Set<String> parse(String raw) {
        Set<String> set = new LinkedHashSet<>();
        if (raw != null && !raw.equals("null"))
            for (String s : raw.split(":")) if (!s.isEmpty()) set.add(canonical(s));
        return set;
    }
    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (closed) return;
            try {
                NotificationShell.refreshKeepAlive(context);
                UserManager users = context.getSystemService(UserManager.class);
                if (GuardConfig.enabled(context) && users.isUserUnlocked()) {
                    repair();
                    long now = android.os.SystemClock.elapsedRealtime();
                    long shellCheck = GuardConfig.prefs(context).getLong("last_shell_check", 0);
                    if (now >= nextHealth && System.currentTimeMillis() - shellCheck > 90000) {
                        nextHealth = now + 15000;
                        checkBindings(now);
                    }
                }
            } catch (Exception e) {
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastError > 60000 || lastError == 0) {
                    lastError = now;
                    RecoveryRuntime.log(context, "无障碍恢复等待授权: " + e.getMessage());
                }
            }
            handler.postDelayed(this, 5000);
        }
    };
    private void checkBindings(long now) throws Exception {
        for (GuardConfig.Target t : GuardConfig.targets(context)) {
            if (!t.enabled || !t.accessibility || now - lastRebind.getOrDefault(t.component, -60000L) < 45000) continue;
            try { context.getPackageManager().getServiceInfo(ComponentName.unflattenFromString(t.component), 0); }
            catch (android.content.pm.PackageManager.NameNotFoundException missing) { continue; }
            Process p = new ProcessBuilder("dumpsys", "activity", "services", t.component).redirectErrorStream(true).start();
            if (!p.waitFor(3, TimeUnit.SECONDS)) { p.destroyForcibly(); continue; }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream in = p.getInputStream()) {
                byte[] buffer = new byte[4096]; int n;
                while ((n = in.read(buffer)) > 0 && out.size() < 65536) out.write(buffer, 0, n);
            }
            String dump = out.toString("UTF-8");
            if (p.exitValue() != 0 || dump.contains("Permission Denial") || !dump.contains("ACTIVITY MANAGER SERVICES")) continue;
            if (dump.contains("requested=true received=true hasBound=true")) continue;
            lastRebind.put(t.component, now);
            Set<String> services = parse(Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
            if (services.remove(t.component)) {
                Settings.Secure.putString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, String.join(":", services));
                RecoveryRuntime.log(context, "恢复无障碍服务绑定: " + t.label);
                handler.postDelayed(() -> { try { if (!closed && GuardConfig.enabled(context)) repair(); } catch (Exception ignored) {} }, 300);
            }
        }
    }
    private void repair() throws Exception {
        Set<String> enabled = parse(Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
        boolean changed = false, hasTarget = false;
        for (GuardConfig.Target t : GuardConfig.targets(context)) {
            if (!t.enabled || !t.accessibility) continue;
            try { context.getPackageManager().getServiceInfo(ComponentName.unflattenFromString(t.component), 0); }
            catch (android.content.pm.PackageManager.NameNotFoundException missing) { continue; }
            hasTarget = true;
            if (enabled.add(t.component)) {
                changed = true;
                RecoveryRuntime.log(context, "恢复无障碍授权: " + t.label);
            }
        }
        if (changed && !Settings.Secure.putString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, String.join(":", enabled)))
            throw new SecurityException("写入服务列表失败");
        if (hasTarget && Settings.Secure.getInt(context.getContentResolver(),
                Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1)
            Settings.Secure.putInt(context.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
    }
    @Override public void close() {
        closed = true;
        if (observer != null) context.getContentResolver().unregisterContentObserver(observer);
        if (handler != null) handler.removeCallbacksAndMessages(null);
        thread.quitSafely();
    }
}
