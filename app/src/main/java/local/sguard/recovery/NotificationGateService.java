package local.sguard.recovery;

import android.content.ComponentName;
import android.content.Context;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import org.json.JSONArray;
import org.json.JSONObject;

public final class NotificationGateService extends NotificationListenerService {
    static final long HIDE_DURATION=30L*24*60*60*1000;
    private static volatile NotificationGateService instance;
    @Override public void onListenerConnected() {
        instance=this;
        if(!NotificationStore.unlocked(this)) return;
        StatusBarNotification[] active=getActiveNotifications();
        if(active!=null) for(StatusBarNotification s:active) apply(s);
    }
    @Override public void onNotificationPosted(StatusBarNotification s) { apply(s); }
    private void apply(StatusBarNotification s) {
        if(s==null || !NotificationStore.unlocked(this)) return;
        JSONObject n=NotificationStore.describe(this,s,false);
        if(NotificationStore.hidden(this,n)) {
            NotificationStore.remember(this,n);
            snoozeNotification(s.getKey(),HIDE_DURATION);
        }
    }
    @Override public void onListenerDisconnected() { instance=null; }
    @Override public void onDestroy() { instance=null; super.onDestroy(); }
    static boolean connected() { return instance!=null; }
    static void ensureBound(Context c) {
        if(!connected() && NotificationStore.unlocked(c)) {
            try { requestRebind(new ComponentName(c,NotificationGateService.class)); } catch(Exception ignored) {}
        }
    }
    static JSONObject localSnapshot(Context c) {
        JSONObject out=new JSONObject(); NotificationGateService service=instance;
        if(service==null) return out;
        try {
            JSONArray active=new JSONArray(), snoozed=new JSONArray();
            StatusBarNotification[] a=service.getActiveNotifications(), h=service.getSnoozedNotifications();
            if(a!=null) for(StatusBarNotification n:a) active.put(NotificationStore.describe(c,n,false));
            if(h!=null) for(StatusBarNotification n:h) snoozed.put(NotificationStore.describe(c,n,true));
            out.put("active",active).put("snoozed",snoozed);
        } catch(Exception ignored) {}
        return out;
    }
}
