package local.sguard.recovery;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.UserManager;
import android.service.notification.StatusBarNotification;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** Only hidden rules are persisted, in credential-encrypted application-private storage. */
final class NotificationStore {
    static boolean unlocked(Context c) { return c.getSystemService(UserManager.class).isUserUnlocked(); }
    private static SharedPreferences prefs(Context c) {
        Context app=c.getApplicationContext();
        if(app.isDeviceProtectedStorage()) throw new IllegalStateException("Notification storage must be credential protected");
        return app.getSharedPreferences("notification_rules_v1", 0);
    }
    static String identity(JSONObject n) {
        return new JSONArray().put(n.optString("pkg")).put(n.optInt("user"))
                .put(n.optInt("id")).put(n.opt("tag")).put(n.optString("channel")).toString();
    }
    static synchronized List<JSONObject> rules(Context c) {
        List<JSONObject> out=new ArrayList<>();
        if (!unlocked(c)) return out;
        try {
            JSONArray a=new JSONArray(prefs(c).getString("rules", "[]"));
            for(int i=0;i<a.length();i++) out.add(a.getJSONObject(i));
        } catch(Exception ignored) {}
        return out;
    }
    private static void save(Context c, List<JSONObject> rules) {
        JSONArray a=new JSONArray(); for(JSONObject n:rules) a.put(n);
        if(!prefs(c).edit().putString("rules",a.toString()).commit()) throw new IllegalStateException("隐藏规则保存失败");
    }
    static synchronized boolean hidden(Context c, JSONObject n) {
        String id=identity(n); for(JSONObject rule:rules(c)) if(identity(rule).equals(id)) return true;
        return false;
    }
    static synchronized void hide(Context c, JSONObject n) {
        List<JSONObject> all=rules(c); String id=identity(n);
        all.removeIf(r -> identity(r).equals(id));
        all.add(n); save(c,all);
        release(c,n,false);
    }
    static synchronized void forget(Context c, JSONObject n) {
        List<JSONObject> all=rules(c); String id=identity(n);
        all.removeIf(r -> identity(r).equals(id)); save(c,all);
        release(c,n,true);
    }
    static synchronized List<JSONObject> releases(Context c) {
        List<JSONObject> result=new ArrayList<>(); if(!unlocked(c)) return result;
        try {
            JSONArray all=new JSONArray(prefs(c).getString("releases","[]"));
            for(int i=0;i<all.length();i++) {
                JSONObject n=all.getJSONObject(i);
                if(System.currentTimeMillis()-n.optLong("released_at")<31L*24*60*60*1000) result.add(n);
            }
        } catch(Exception ignored) {}
        return result;
    }
    static synchronized void release(Context c,JSONObject n,boolean pending) {
        List<JSONObject> result=releases(c); result.removeIf(r->identity(r).equals(identity(n)));
        if(pending) try {
            JSONObject copy=new JSONObject(n.toString()).put("released_at",System.currentTimeMillis()); result.add(copy);
        } catch(Exception ignored) {}
        JSONArray all=new JSONArray(); for(JSONObject r:result) all.put(r);
        prefs(c).edit().putString("releases",all.toString()).commit();
    }
    static synchronized void remember(Context c, JSONObject n) {
        if(hidden(c,n)) hide(c,n);
    }
    static synchronized int importSnoozedOnce(Context c, JSONArray snoozed) {
        if(prefs(c).getBoolean("import_done",false)) return 0;
        int count=0;
        for(int i=0;i<snoozed.length();i++) {
            JSONObject n=snoozed.optJSONObject(i);
            if(n!=null && !n.optString("pkg").equals("com.android.shell") && !n.optBoolean("summary")) { hide(c,n); count++; }
        }
        prefs(c).edit().putBoolean("import_done",true).commit();
        return count;
    }
    static JSONObject describe(Context c, StatusBarNotification s, boolean snoozed) {
        try {
            Notification n=s.getNotification(); String label=s.getPackageName();
            try { label=String.valueOf(c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(label,0))); }
            catch(Exception ignored) {}
            CharSequence body=n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if(body==null || body.length()==0) body=n.extras.getCharSequence(Notification.EXTRA_TEXT,"");
            return new JSONObject().put("key",s.getKey()).put("pkg",s.getPackageName()).put("label",label)
                    .put("user",s.getUserId()).put("uid",s.getUid()).put("id",s.getId())
                    .put("tag",s.getTag()==null?JSONObject.NULL:s.getTag()).put("channel",n.getChannelId())
                    .put("title",String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TITLE,"")))
                    .put("text",String.valueOf(body)).put("time",s.getPostTime()).put("flags",n.flags)
                    .put("group",s.getGroupKey()).put("summary",(n.flags & Notification.FLAG_GROUP_SUMMARY)!=0)
                    .put("ongoing",s.isOngoing()).put("clearable",s.isClearable()).put("snoozed",snoozed);
        } catch(Exception e) { return new JSONObject(); }
    }
    static List<JSONObject> rows(Context c, JSONObject snapshot) {
        LinkedHashMap<String,JSONObject> rows=new LinkedHashMap<>();
        for(String section:new String[]{"active","snoozed"}) {
            JSONArray a=snapshot.optJSONArray(section); if(a==null) continue;
            for(int i=0;i<a.length();i++) {
                JSONObject n=a.optJSONObject(i); if(n==null) continue;
                try { n.put("present",true).put("snoozed",section.equals("snoozed")); } catch(Exception ignored) {}
                rows.put(identity(n),n); remember(c,n);
            }
        }
        for(JSONObject rule:rules(c)) if(!rows.containsKey(identity(rule))) {
            try { rule.put("present",false).put("snoozed",true); } catch(Exception ignored) {}
            rows.put(identity(rule),rule);
        }
        List<JSONObject> out=new ArrayList<>(rows.values());
        out.sort((a,b)->Long.compare(b.optLong("time"),a.optLong("time")));
        return out;
    }
}
