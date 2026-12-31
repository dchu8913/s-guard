package local.sguard.recovery;

import android.content.Context;
import java.net.Socket;
import java.net.InetSocketAddress;
import local.sguard.bridge.BridgeAuth;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

final class NotificationShell {
    private static RecoveryRuntime.Discovery discovery;
    private static boolean installed;
    private static long lastEnforce;
    private static String quote(String s) { return "'"+s.replace("'","'\\''")+"'"; }
    private static JSONObject local(Context c,String op,String key) throws Exception {
        try(Socket socket=new Socket()) {
            socket.setSoTimeout(7000);
            socket.connect(new InetSocketAddress("127.0.0.1",BridgeAuth.PORT),1500);
            BridgeAuth.client(socket,GuardConfig.prefs(c).getString("local_bridge_token",""));
            JSONObject request=new JSONObject().put("op",op);
            if(key!=null) request.put("key",key);
            DataOutputStream out=new DataOutputStream(socket.getOutputStream());
            out.writeUTF(request.toString()); out.flush();
            DataInputStream in=new DataInputStream(socket.getInputStream());
            int size=in.readInt(); if(size<2 || size>8*1024*1024) throw new IOException("Invalid local response size");
            byte[] bytes=new byte[size]; in.readFully(bytes);
            JSONObject result=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
            if(result.has("error")) throw new IOException("系统通知接口暂不可用");
            return result;
        }
    }
    private static JSONObject call(Context c,AdbClient client,String op,String key) throws Exception {
        try { return local(c,op,key); } catch(Exception e) { if(client==null) throw e; }
        String cmd="CLASSPATH="+RecoveryCommands.BRIDGE+" app_process /system/bin local.sguard.bridge.NotificationBridge "+op;
        if(key!=null) cmd+=" "+quote(key);
        String raw=client.shellLarge(cmd), prefix="SGUARD_NOTIFICATIONS_JSON:";
        int start=raw.lastIndexOf(prefix);
        if(start<0) throw new IOException("系统通知通道未就绪");
        JSONObject out=new JSONObject(raw.substring(start+prefix.length()).trim());
        if(out.has("error")) throw new IOException("系统通知接口调用失败，请检查后台通道");
        return out;
    }
    static synchronized JSONObject run(Context context,String op,String key) throws Exception {
        Context c=context.getApplicationContext();
        try { return local(c,op,key); } catch(Exception ignored) {}
        if(discovery==null) discovery=new RecoveryRuntime.Discovery(c);
        for(int i=0;i<40 && discovery.candidates.isEmpty();i++) Thread.sleep(250);
        try(AdbClient client=RecoveryRuntime.connect(c,discovery)) {
            if(!installed) { client.shell(RecoveryCommands.installWatchdog(c)); installed=true; }
            return call(c,client,op,key);
        } catch(Exception e) { installed=false; throw e; }
    }
    static synchronized void enforce(Context c,AdbClient client) throws Exception {
        if(!NotificationStore.unlocked(c)) return;
        NotificationGateService.ensureBound(c);
        long now=android.os.SystemClock.elapsedRealtime();
        if(now-lastEnforce<60000 || NotificationStore.rules(c).isEmpty() && NotificationStore.releases(c).isEmpty()) return;
        lastEnforce=now;
        JSONObject snap=call(c,client,"snapshot",null);
        JSONArray active=snap.optJSONArray("active");
        if(active==null) return;
        for(int i=0;i<active.length();i++) {
            JSONObject n=active.getJSONObject(i);
            if(NotificationStore.hidden(c,n)) {
                NotificationStore.remember(c,n); call(c,client,"hide",n.getString("key"));
            }
        }
        JSONArray snoozed=snap.optJSONArray("snoozed");
        if(snoozed!=null) for(JSONObject release:NotificationStore.releases(c)) {
            for(int i=0;i<snoozed.length();i++) {
                JSONObject n=snoozed.getJSONObject(i);
                if(NotificationStore.identity(n).equals(NotificationStore.identity(release))) {
                    JSONObject result=call(c,client,"restore",n.getString("key"));
                    if(result.optBoolean("restored")) NotificationStore.release(c,release,false);
                }
            }
        }
    }
    static void enforceLocal(Context c) { try { enforce(c,null); } catch(Exception ignored) {} }
    static void refreshKeepAlive(Context c) {
        try {
            JSONObject report=local(c,"keepalive",null);
            if(report.has("time")) GuardConfig.prefs(c).edit().putString("keepalive_status",report.toString()).apply();
        } catch(Exception ignored) {}
    }
}
