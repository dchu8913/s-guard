package local.sguard.recovery;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
public final class BootReceiver extends BroadcastReceiver {
    public void onReceive(Context c,Intent i) {
        if(!GuardConfig.needed(c)) return;
        RecoveryRuntime.log(c,"Boot event: "+i.getAction());
        GuardConfig.publish(c);
        try { c.startForegroundService(new Intent(c,RecoveryService.class)); }
        catch(Exception e) {
            RecoveryRuntime.log(c,"Boot service failed, scheduling retry: "+e);
            try {
                android.app.PendingIntent pi = android.app.PendingIntent.getForegroundService(c, 11,
                    new Intent(c,RecoveryService.class),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT|android.app.PendingIntent.FLAG_IMMUTABLE);
                android.app.AlarmManager am = c.getSystemService(android.app.AlarmManager.class);
                if (am != null) am.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    android.os.SystemClock.elapsedRealtime()+15000, pi);
            } catch(Exception ignored) {}
        }
    }
}
