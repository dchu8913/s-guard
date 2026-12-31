package local.sguard.bridge;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import org.json.JSONObject;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;

/** Shell-only process importance and public provider references; never starts an Activity. */
public final class KeepAliveBridge {
    static final String CONFIG="sguard_config_v1";
    static final String STATUS_FILE="/data/local/tmp/sguard_state/keepalive.json";
    static final String OWNER="local.sguard.recovery";
    static boolean validPackage(String s) { return s.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"); }
    private static String readConfig() throws Exception {
        Process process=new ProcessBuilder("settings","--user","0","get","secure",CONFIG).redirectErrorStream(true).start();
        try {
            if(!process.waitFor(3,TimeUnit.SECONDS)) throw new IOException("Settings command timed out");
            if(process.exitValue()!=0) throw new IOException("Settings command failed");
            String line=new BufferedReader(new InputStreamReader(process.getInputStream(),java.nio.charset.StandardCharsets.UTF_8)).readLine();
            if(line==null || line.length()>65536) throw new IOException("Invalid settings response");
            return line.trim();
        } finally { process.destroy(); }
    }
    static Map<String,Boolean> selected(String raw) {
        Map<String,Boolean> result=new LinkedHashMap<>();
        String[] entries=raw.split(";",-1);
        if(entries.length<1 || !entries[0].matches("1\\|[01]\\|1")) return result;
        for(int i=1;i<entries.length;i++) {
            String[] f=entries[i].split("\\|",-1);
            if(f.length!=4 || !validPackage(f[0]) || !f[2].matches("[01]") || !f[3].equals("1")) continue;
            if(f[2].equals("1") && !f[1].matches("[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+")) continue;
            if(f[2].equals("0") && !f[1].isEmpty()) continue;
            result.put(f[0],result.getOrDefault(f[0],false) || f[2].equals("1"));
        }
        return result;
    }
    private final Context context;
    private final Object am;
    private final Method running, important, getProvider, removeProvider;
    private final Map<Integer,Pin> pins=new HashMap<>();
    private final Map<String,Hold> providers=new HashMap<>();
    private final Map<String,Long> retry=new HashMap<>();
    private final Map<String,Long> pullupRetry=new HashMap<>();
    private static final class Hold {
        final String authority; final IBinder token, remote;
        Hold(String authority,IBinder token,IBinder remote) { this.authority=authority; this.token=token; this.remote=remote; }
    }
    private static final class Pin {
        final IBinder token=new Binder(); final int uid; final String name;
        Pin(ActivityManager.RunningAppProcessInfo p) { uid=p.uid; name=p.processName; }
        boolean owns(ActivityManager.RunningAppProcessInfo p) { return p!=null && uid==p.uid && Objects.equals(name,p.processName); }
    }
    private KeepAliveBridge(Context context) throws Exception {
        this.context=context;
        Class<?> type=Class.forName("android.app.IActivityManager");
        am=ActivityManager.class.getDeclaredMethod("getService").invoke(null);
        running=type.getMethod("getRunningAppProcesses");
        important=type.getMethod("setProcessImportant",IBinder.class,int.class,boolean.class,String.class);
        getProvider=type.getMethod("getContentProviderExternal",String.class,int.class,IBinder.class,String.class);
        removeProvider=type.getMethod("removeContentProviderExternalAsUser",String.class,IBinder.class,int.class);
    }
    private void releaseProvider(String pkg) {
        Hold h=providers.remove(pkg);
        if(h!=null) try { removeProvider.invoke(am,h.authority,h.token,0); } catch(Exception ignored) {}
    }
    private String holdProvider(String pkg,ApplicationInfo app) throws Exception {
        Hold held=providers.get(pkg);
        // isBinderAlive can stay cached after a process dies without a registered death recipient.
        if(held!=null && held.remote.pingBinder()) return "provider";
        releaseProvider(pkg);
        long now=android.os.SystemClock.elapsedRealtime();
        if(now<retry.getOrDefault(pkg,0L)) return "retry";
        PackageInfo info=context.getPackageManager().getPackageInfo(pkg,android.content.pm.PackageManager.GET_PROVIDERS);
        if(info.providers==null) return "manual";
        for(ProviderInfo p:info.providers) {
            // Use only public, permission-free providers in the app's main process; never read data.
            if(!p.enabled || !p.exported || p.readPermission!=null || p.writePermission!=null
                    || p.authority==null || !Objects.equals(p.processName,app.processName)) continue;
            String authority=p.authority.split(";")[0];
            IBinder token=new Binder(); Object holder=null;
            try {
                PackageBridge.unstop(pkg);
                retry.put(pkg,now+60000);
                holder=getProvider.invoke(am,authority,0,token,"S-Guard keepalive");
                if(holder!=null) {
                    Object provider=holder.getClass().getField("provider").get(holder);
                    if(provider instanceof IInterface) {
                        providers.put(pkg,new Hold(authority,token,((IInterface)provider).asBinder()));
                        retry.put(pkg,now+15000);
                        return "provider";
                    }
                }
            } catch(Exception ignored) {
                // A provider may still refuse this caller; do not grant any data permissions.
            }
            if(holder!=null) try { removeProvider.invoke(am,authority,token,0); } catch(Exception ignored) {}
        }
        return "manual";
    }

    private void logPullup(String msg) {
        try {
            java.nio.file.Files.write(java.nio.file.Paths.get("/data/local/tmp/sguard_state/pullup.log"),
                (new java.util.Date()+" "+msg+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch(Exception ignored) {}
    }
    // Background pull-up without UI: explicit broadcast to the app's own exported
    // boot/unlock receivers. Protected actions cannot be sent by shell, so a
    // neutral action is used; receivers that check the action may ignore it.
    private String pullUp(String pkg) {
        long now=android.os.SystemClock.elapsedRealtime();
        if(now<pullupRetry.getOrDefault(pkg,0L)) return "pullup-retry";
        pullupRetry.put(pkg,now+30000);
        String[] actions={"android.intent.action.BOOT_COMPLETED",
            "android.intent.action.USER_UNLOCKED",
            "android.intent.action.QUICKBOOT_POWERON"};
        int sent=0;
        try { PackageBridge.unstop(pkg); } catch(Exception ignored) {}
        for(String action:actions) {
            try {
                Intent probe=new Intent(action).setPackage(pkg);
                java.util.List<ResolveInfo> receivers=context.getPackageManager()
                    .queryBroadcastReceivers(probe,0);
                if(receivers==null) continue;
                for(ResolveInfo r:receivers) {
                    if(r.activityInfo==null || !r.activityInfo.exported || !r.activityInfo.enabled
                            || !pkg.equals(r.activityInfo.packageName)) continue;
                    try {
                        Intent send=new Intent("local.sguard.PULLUP")
                            .setComponent(new ComponentName(pkg,r.activityInfo.name))
                            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                        context.sendBroadcast(send);
                        sent++;
                    } catch(Exception ignored) {}
                }
            } catch(Exception ignored) {}
        }
        logPullup(pkg+" explicit boot-receiver broadcasts sent="+sent);
        return sent>0?"pullup-broadcast":"manual";
    }
    @SuppressWarnings("unchecked") private void update(String raw) throws Exception {
        Map<String,Boolean> selected=selected(raw);
        selected.put(OWNER,true);
        retry.keySet().retainAll(selected.keySet());
        for(String pkg:new ArrayList<>(providers.keySet())) if(!selected.containsKey(pkg)) releaseProvider(pkg);
        Map<String,ApplicationInfo> apps=new LinkedHashMap<>();
        JSONObject status=new JSONObject();
        for(Map.Entry<String,Boolean> entry:selected.entrySet()) {
            String pkg=entry.getKey();
            try {
                ApplicationInfo app=context.getPackageManager().getApplicationInfo(pkg,0);
                if(!app.enabled || app.uid<10000 || app.uid>=20000) { releaseProvider(pkg); continue; }
                apps.put(pkg,app);
                if(entry.getValue()) releaseProvider(pkg);
                String mode=entry.getValue()?"accessibility":holdProvider(pkg,app);
                status.put(pkg,new JSONObject().put("mode",mode).put("running",false).put("important",false).put("count",0));
            } catch(Exception e) { status.put(pkg,new JSONObject().put("error","暂不可用")); }
        }
        List<ActivityManager.RunningAppProcessInfo> list=(List<ActivityManager.RunningAppProcessInfo>)running.invoke(am);
        Set<Integer> wanted=new HashSet<>();
        Map<Integer,ActivityManager.RunningAppProcessInfo> live=new HashMap<>();
        if(list!=null) for(ActivityManager.RunningAppProcessInfo p:list) live.put(p.pid,p);
        if(list!=null) for(ActivityManager.RunningAppProcessInfo p:list) {
            for(Map.Entry<String,ApplicationInfo> app:apps.entrySet()) {
                if(p.uid!=app.getValue().uid || p.pkgList==null || !Arrays.asList(p.pkgList).contains(app.getKey())) continue;
                JSONObject s=status.getJSONObject(app.getKey());
                s.put("running",true).put("count",s.optInt("count")+1);
                wanted.add(p.pid);
                Pin pin=pins.get(p.pid);
                if(pin==null || !pin.owns(p)) { pin=new Pin(p); pins.put(p.pid,pin); }
                try {
                    important.invoke(am,pin.token,p.pid,true,"S-Guard selected application");
                    s.put("important",true);
                } catch(Exception denied) { s.put("error","系统拒绝提升优先级"); }
            }
        }
        for(Integer pid:new ArrayList<>(pins.keySet())) if(!wanted.contains(pid)) {
            // A reused PID may belong to another app: release only tokens that are still ours.
            Pin pin=pins.remove(pid);
            if(pin.owns(live.get(pid))) try { important.invoke(am,pin.token,pid,false,"S-Guard protection removed"); } catch(Exception ignored) {}
        }
        for(String pkg:new ArrayList<>(apps.keySet())) {
            JSONObject s=status.getJSONObject(pkg);
            if(!s.optBoolean("running") && "manual".equals(s.optString("mode")) && !pkg.equals(OWNER))
                s.put("mode",pullUp(pkg));
        }
        byte[] bytes=new JSONObject().put("time",System.currentTimeMillis()).put("apps",status).toString()
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Path temporary=java.nio.file.Paths.get(STATUS_FILE+".new");
        java.nio.file.Files.write(temporary,bytes);
        java.nio.file.Files.move(temporary,java.nio.file.Paths.get(STATUS_FILE),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
    private void close() {
        for(String pkg:new ArrayList<>(providers.keySet())) releaseProvider(pkg);
        // Binder death removes our remaining importance tokens without touching reused PIDs.
        pins.clear();
    }
    private static void selfCheck() throws Exception {
        BridgeAuth.selfCheck();
        if(!selected("1|1|1;com.example.app||0|1;").containsKey("com.example.app")) throw new AssertionError("ordinary app");
        if(!selected("1|0|1;com.example.app|com.example.app/.Service|1|1;").get("com.example.app")) throw new AssertionError("accessibility");
        if(!selected("0|1|1;com.example.app||0|1;").isEmpty()) throw new AssertionError("paused");
        if(!selected("1|1|0;com.example.app||0|1;").isEmpty()) throw new AssertionError("locked user");
        if(!selected("1|1|1;com.example.app;bad||0|1;com.example.app||0|0;").isEmpty()) throw new AssertionError("invalid record");
        if(!selected("1|1|1;com.bad$(id)||0|1;com.example.app|bad;command|0|1;").isEmpty()) throw new AssertionError("invalid input");
        System.out.println("KEEPALIVE_SELF_CHECK_OK");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].equals("--self-check")) { selfCheck(); return; }
        if(android.os.Process.myUid()!=2000) throw new SecurityException("ADB shell required");
        Looper.prepareMainLooper();
        Class<?> thread=Class.forName("android.app.ActivityThread");
        Object at=thread.getMethod("systemMain").invoke(null);
        Context system=(Context)thread.getMethod("getSystemContext").invoke(at);
        Context shell=system.createPackageContext("com.android.shell",Context.CONTEXT_IGNORE_SECURITY);
        KeepAliveBridge guard=new KeepAliveBridge(shell);
        new Thread(()->{
            int exit=0;
            try {
                while(true) {
                    // app_process has a system context; the shell command supplies the correct package attribution.
                    String raw=readConfig();
                    if(raw!=null && raw.matches("0\\|0\\|[01];.*")) break;
                    try { guard.update(raw==null?"":raw); }
                    catch(Exception e) { System.err.println("Keepalive check: "+e.getClass().getSimpleName()); }
                    Thread.sleep(5000);
                }
            } catch(InterruptedException ignored) {
            } catch(Throwable fatal) {
                exit=1; fatal.printStackTrace(System.err);
            } finally { guard.close(); System.exit(exit); }
        },"sguard-process-importance").start();
        Looper.loop();
    }
}
