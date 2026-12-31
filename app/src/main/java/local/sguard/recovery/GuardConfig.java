package local.sguard.recovery;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

final class GuardConfig {
    static final String SYSTEM_KEY = "sguard_config_v1";

    static final class Target {
        final String label, component, packageName;
        final boolean accessibility;
        boolean enabled;
        Target(String label, String component, boolean enabled) {
            this(label,component,enabled,true);
        }
        Target(String label,String identifier,boolean enabled,boolean accessibility) {
            this.label=label; this.enabled=enabled; this.accessibility=accessibility;
            if(!accessibility) {
                if(!identifier.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) throw new IllegalArgumentException("Invalid package");
                packageName=identifier; component=""; return;
            }
            ComponentName c = ComponentName.unflattenFromString(identifier);
            if (c == null || !c.getPackageName().matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")
                    || !c.getClassName().matches("[A-Za-z0-9_.$]+"))
                throw new IllegalArgumentException("Invalid service component");
            this.component = c.flattenToString();
            packageName=c.getPackageName();
        }
        String pkg() { return packageName; }
        String key() { return accessibility?component:packageName; }
    }

    static SharedPreferences prefs(Context c) { return RecoveryRuntime.storage(c).getSharedPreferences("config", 0); }
    static boolean enabled(Context c) { return prefs(c).getBoolean("guard_enabled", true); }
    static boolean needed(Context c) { return enabled(c) || RecoveryRuntime.enabled(c); }
    static JSONObject keepAliveStatus(Context c) {
        try {
            JSONObject status=new JSONObject(prefs(c).getString("keepalive_status","{}"));
            long age=System.currentTimeMillis()-status.optLong("time");
            if(age>=0 && age<45000) return status;
        } catch(Exception ignored) {}
        return new JSONObject();
    }
    static void setEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("guard_enabled", enabled).commit();
        publish(c);
    }
    static List<Target> targets(Context c) {
        List<Target> targets = new ArrayList<>();
        String raw = prefs(c).getString("guard_targets", null);
        if (raw == null) return targets; // fresh install: user picks targets in the UI
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject t = array.getJSONObject(i);
                boolean accessibility=t.optBoolean("accessibility",true);
                targets.add(new Target(t.getString("label"),accessibility?t.getString("component"):t.getString("pkg"),t.optBoolean("enabled",true),accessibility));
            }
        } catch (Exception e) { RecoveryRuntime.log(c, "保护配置读取失败: " + e.getMessage()); }
        return targets;
    }
    static void save(Context c, List<Target> targets) {
        JSONArray array = new JSONArray();
        try {
            for (Target t : targets) {
                JSONObject o = new JSONObject();
                o.put("label", t.label).put("component", t.component).put("pkg",t.pkg()).put("accessibility",t.accessibility).put("enabled", t.enabled);
                array.put(o);
            }
        } catch (Exception e) { throw new IllegalArgumentException(e); }
        prefs(c).edit().putString("guard_targets", array.toString()).commit();
        publish(c);
    }
    static void publish(Context c) {
        // One setting is the atomic configuration snapshot for the shell worker.
        StringBuilder b = new StringBuilder(enabled(c) ? "1" : "0")
                .append('|').append(RecoveryRuntime.enabled(c) ? '1' : '0')
                .append('|').append(c.getSystemService(android.os.UserManager.class).isUserUnlocked() ? '1' : '0').append(';');
        for (Target t : targets(c)) if (t.enabled)
            b.append(t.pkg()).append('|').append(t.component).append(t.accessibility?"|1|1;":"|0|1;");
        try {
            if (!Settings.Secure.putString(c.getContentResolver(), SYSTEM_KEY, b.toString()))
                throw new SecurityException("写入未成功");
        } catch (Exception e) { RecoveryRuntime.log(c, "需要 ADB 写安全设置授权: " + e.getMessage()); }
    }
}
