package local.sguard.recovery;

import android.content.Context;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;

final class RecoveryCommands {
    static final String PID = "/data/local/tmp/sguard_watchdog.pid";
    static final String SCRIPT = "/data/local/tmp/sguard_watchdog.sh";
    static final String BRIDGE = "/data/local/tmp/sguard-bridge.jar";
    static final String CLEAN = "/data/local/tmp/sguard_clean.sh";
    static final String HASH = "/data/local/tmp/sguard_watchdog.hash";
    static final String CHECK_SHIZUKU = "p=$(pidof shizuku_server); if [ -n \"$p\" ]; then echo SHIZUKU_RUNNING:$p; else echo SHIZUKU_STOPPED; fi";
    static final String VALID_WATCHDOG = "p=$(cat " + PID + " 2>/dev/null); if [ -n \"$p\" ] && [ -r /proc/$p/cmdline ] && tr '\\000' ' ' < /proc/$p/cmdline | grep -qF '" + SCRIPT + "'; then ";
    static final String WATCHDOG_STATUS = VALID_WATCHDOG + "echo WATCHDOG_RUNNING:$p; else echo WATCHDOG_STOPPED; fi; " + CHECK_SHIZUKU
            + "; echo CONFIG:$(settings --user 0 get secure sguard_config_v1); cat /data/local/tmp/sguard_state/heartbeat 2>/dev/null; tail -n 6 /data/local/tmp/sguard_watchdog.log 2>/dev/null";
    static final String STOP_WATCHDOG = VALID_WATCHDOG + "kill \"$p\"; fi; echo WATCHDOG_STOPPED";

    private static byte[] asset(Context c, String name) throws Exception {
        try (InputStream in = c.getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }
    private static String write(byte[] data, String path) {
        return "echo '" + Base64.encodeToString(data, Base64.NO_WRAP) + "' | base64 -d > " + path + ".new && chmod 700 " + path + ".new && mv " + path + ".new " + path + "; ";
    }
    static String installWatchdog(Context c) throws Exception {
        byte[] script = asset(c, "sguard_watchdog.sh"), bridge = asset(c, "sguard-bridge.jar"), clean = asset(c, "sguard_clean.sh");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(script); digest.update(bridge); digest.update(clean);
        String token=GuardConfig.prefs(c).getString("local_bridge_token","");
        if(!local.sguard.bridge.BridgeAuth.valid(token)) {
            token=local.sguard.bridge.BridgeAuth.newToken(); GuardConfig.prefs(c).edit().putString("local_bridge_token",token).commit();
        }
        byte[] auth=token.getBytes(java.nio.charset.StandardCharsets.US_ASCII); digest.update(auth);
        StringBuilder hash = new StringBuilder();
        for (byte b : digest.digest()) hash.append(String.format(java.util.Locale.US, "%02x", b & 255));
        return "valid=0; " + VALID_WATCHDOG + "valid=1; fi; "
                + "if [ \"$valid\" = 1 ] && [ \"$(cat " + HASH + " 2>/dev/null)\" = '" + hash + "' ]; then echo WATCHDOG_ALREADY_RUNNING; else "
                + "if [ \"$valid\" = 1 ]; then kill \"$p\"; for n in $(seq 1 20); do kill -0 \"$p\" 2>/dev/null || break; sleep 0.2; done; "
                + VALID_WATCHDOG + "kill -9 \"$p\"; fi; fi; "
                + "np=$(pidof sguard-notifications); if [ -n \"$np\" ]; then kill $np; fi; kp=$(pidof sguard-keepalive); if [ -n \"$kp\" ]; then kill $kp; fi; "
                + write(script, SCRIPT) + write(bridge, BRIDGE) + write(clean, CLEAN)
                + write(auth,local.sguard.bridge.BridgeAuth.FILE)+"chmod 600 "+local.sguard.bridge.BridgeAuth.FILE+"; "
                + "echo '" + hash + "' > " + HASH + "; nohup setsid sh " + SCRIPT + " </dev/null >/dev/null 2>&1 & fi; sleep 1; " + WATCHDOG_STATUS;
    }
}
