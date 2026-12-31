package local.sguard.bridge;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.os.Looper;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Uses the shell's existing STATUS_BAR_SERVICE permission, never root or app impersonation. */
public final class NotificationBridge extends NotificationListenerService {
    private final CountDownLatch connected = new CountDownLatch(1);
    @Override public void onListenerConnected() { connected.countDown(); }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("snapshot, restore, hide or cancel expected");
        Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object at = thread.getMethod("systemMain").invoke(null);
        Context system = (Context)thread.getMethod("getSystemContext").invoke(at);
        Context shell = system.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY);
        NotificationBridge listener = new NotificationBridge();
        Method register = NotificationListenerService.class.getDeclaredMethod("registerAsSystemService", Context.class, ComponentName.class, int.class);
        register.setAccessible(true);
        register.invoke(listener, shell, new ComponentName("com.android.shell", NotificationBridge.class.getName()), 0);
        new Thread(() -> {
            int exit = 0;
            try {
                if (!listener.connected.await(6, TimeUnit.SECONDS)) throw new IllegalStateException("Notification system listener did not connect");
                if(args[0].equals("daemon")) {
                    serve(listener,shell); return;
                }
                JSONObject result = operate(listener,shell,args);
                System.out.println("SGUARD_NOTIFICATIONS_JSON:"+result.toString());
            } catch (Throwable e) {
                exit = 1;
                while (e.getCause()!=null) e=e.getCause();
                try { System.out.println("SGUARD_NOTIFICATIONS_JSON:"+new JSONObject().put("error", e.toString()).toString()); }
                catch (Exception ignored) {}
            } finally {
                try {
                    Method unregister = NotificationListenerService.class.getDeclaredMethod("unregisterAsSystemService");
                    unregister.setAccessible(true); unregister.invoke(listener);
                } catch (Exception ignored) {}
                System.out.flush(); System.exit(exit);
            }
        }, "sguard-notification-shell").start();
        Looper.loop();
    }
    private static void serve(NotificationBridge listener,Context shell) throws Exception {
        String token=new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(BridgeAuth.FILE)),StandardCharsets.US_ASCII).trim();
        if(!BridgeAuth.valid(token)) throw new SecurityException("Bridge activation required");
        try(ServerSocket server=new ServerSocket()) {
            server.setReuseAddress(true); server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),BridgeAuth.PORT));
            while(true) {
                try(Socket socket=server.accept()) {
                    socket.setSoTimeout(1500); BridgeAuth.server(socket,token);
                    socket.setSoTimeout(7000);
                    JSONObject request=new JSONObject(new DataInputStream(socket.getInputStream()).readUTF());
                    String op=request.getString("op");
                    if(!op.equals("snapshot") && !op.equals("hide") && !op.equals("restore") && !op.equals("keepalive")) continue;
                    JSONObject result;
                    try { result=operate(listener,shell,new String[]{op,request.optString("key")}); }
                    catch(Throwable e) { result=new JSONObject().put("error",e.getClass().getSimpleName()); }
                    byte[] data=result.toString().getBytes(StandardCharsets.UTF_8);
                    DataOutputStream out=new DataOutputStream(socket.getOutputStream());
                    out.writeInt(data.length); out.write(data); out.flush();
                } catch(Exception ignored) { /* No notification contents enter stdout or log files. */ }
            }
        }
    }
    private static JSONObject operate(NotificationBridge listener,Context shell,String[] args) throws Exception {
                JSONObject result = new JSONObject();
                if(args[0].equals("keepalive")) {
                    java.nio.file.Path path=java.nio.file.Paths.get(KeepAliveBridge.STATUS_FILE);
                    if(java.nio.file.Files.exists(path) && java.nio.file.Files.size(path)<=65536)
                        result=new JSONObject(new String(java.nio.file.Files.readAllBytes(path),StandardCharsets.UTF_8));
                } else if (args[0].equals("snapshot")) {
                    result.put("active", serialize(listener.getActiveNotifications(), false, shell));
                    result.put("snoozed", serialize(listener.getSnoozedNotifications(), true, shell));
                } else if (args.length >= 2 && args[0].equals("restore")) {
                    Method getManager = NotificationListenerService.class.getDeclaredMethod("getNotificationInterface");
                    getManager.setAccessible(true);
                    java.lang.reflect.Field wrapper = NotificationListenerService.class.getDeclaredField("mWrapper");
                    wrapper.setAccessible(true);
                    Class<?> manager = Class.forName("android.app.INotificationManager");
                    Class<?> token = Class.forName("android.service.notification.INotificationListener");
                    manager.getMethod("unsnoozeNotificationFromSystemListener", token, String.class)
                            .invoke(getManager.invoke(listener), wrapper.get(listener), args[1]);
                    for (int i=0; i<15 && !has(listener.getActiveNotifications(), args[1]); i++) Thread.sleep(150);
                    result.put("restored", has(listener.getActiveNotifications(), args[1]));
                    result.put("snoozed", has(listener.getSnoozedNotifications(), args[1]));
                } else if (args.length >= 2 && args[0].equals("hide")) {
                    listener.snoozeNotification(args[1], 30L*24*60*60*1000);
                    for (int i=0; i<15 && has(listener.getActiveNotifications(), args[1]); i++) Thread.sleep(150);
                    result.put("hidden", !has(listener.getActiveNotifications(), args[1]));
                    result.put("snoozed", has(listener.getSnoozedNotifications(), args[1]));
                } else if (args.length >= 2 && args[0].equals("cancel")) {
                    listener.cancelNotification(args[1]); result.put("requested", true);
                } else throw new IllegalArgumentException("Invalid operation");
                return result;
    }
    private static boolean has(StatusBarNotification[] list, String key) {
        if (list != null) for (StatusBarNotification n:list) if (n.getKey().equals(key)) return true;
        return false;
    }
    private static JSONArray serialize(StatusBarNotification[] list, boolean snoozed, Context c) throws Exception {
        JSONArray out = new JSONArray();
        if (list == null) return out;
        for (StatusBarNotification sbn:list) {
            Notification n=sbn.getNotification();
            String label=sbn.getPackageName();
            try { label=String.valueOf(c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(label, 0))); }
            catch (Exception ignored) {}
            String title=String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TITLE, ""));
            CharSequence body=n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (body==null || body.length()==0) body=n.extras.getCharSequence(Notification.EXTRA_TEXT, "");
            JSONObject o=new JSONObject().put("key",sbn.getKey()).put("pkg",sbn.getPackageName()).put("label",label)
                    .put("user",sbn.getUserId()).put("id",sbn.getId()).put("uid",sbn.getUid())
                    .put("tag",sbn.getTag()==null?JSONObject.NULL:sbn.getTag()).put("channel",n.getChannelId())
                    .put("title",title).put("text",String.valueOf(body)).put("time",sbn.getPostTime())
                    .put("flags",n.flags).put("group",sbn.getGroupKey()).put("summary",(n.flags & Notification.FLAG_GROUP_SUMMARY) != 0)
                    .put("ongoing",sbn.isOngoing()).put("clearable",sbn.isClearable()).put("snoozed",snoozed);
            out.put(o);
        }
        return out;
    }
}
