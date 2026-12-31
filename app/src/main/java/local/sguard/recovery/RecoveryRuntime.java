package local.sguard.recovery;
import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.provider.Settings;
import android.util.Log;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
final class RecoveryRuntime {
    static Context storage(Context c) { return c.createDeviceProtectedStorageContext(); }
    static boolean enabled(Context c) { return storage(c).getSharedPreferences("config",0).getBoolean("auto",true); }
    static void setEnabled(Context c,boolean v) { storage(c).getSharedPreferences("config",0).edit().putBoolean("auto",v).commit(); }
    static synchronized void log(Context c,String msg) {
        Log.i("SGuard",msg);
        try {
            File f=new File(storage(c).getFilesDir(),"recovery.log");
            if(f.length()>131072) f.renameTo(new File(f.getParentFile(),"recovery.previous.log"));
            try(FileOutputStream out=new FileOutputStream(f,true)) {
                String line=new SimpleDateFormat("MM-dd HH:mm:ss",Locale.US).format(new Date())+" "+msg+"\n";
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch(Exception ignored) {}
    }
    static void enableWireless(Context c) {
        Settings.Global.putInt(c.getContentResolver(),Settings.Global.ADB_ENABLED,1);
        Settings.Global.putInt(c.getContentResolver(),"adb_wifi_enabled",1);
        Settings.Global.putLong(c.getContentResolver(),"adb_allowed_connection_time",0L);
    }
    static final class Discovery implements AutoCloseable {
        final AtomicInteger port=new AtomicInteger();
        final AtomicBoolean resolving=new AtomicBoolean();
        final ConcurrentLinkedQueue<NsdServiceInfo> pending=new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedDeque<Integer> candidates=new ConcurrentLinkedDeque<>();
        final ConcurrentHashMap<String,Integer> servicePorts=new ConcurrentHashMap<>();
        final NsdManager manager;
        volatile boolean active;
        final NsdManager.DiscoveryListener listener=new NsdManager.DiscoveryListener() {
            public void onDiscoveryStarted(String t) {}
            public void onDiscoveryStopped(String t) {}
            public void onStartDiscoveryFailed(String t,int code) { active=false; }
            public void onStopDiscoveryFailed(String t,int code) {}
            public void onServiceLost(NsdServiceInfo s) {
                Integer lost=servicePorts.remove(s.getServiceName());
                if(lost!=null) candidates.remove(lost);
            }
            public void onServiceFound(NsdServiceInfo service) {
                pending.offer(service); resolveNext();
            }
        };
        private void resolveNext() {
                if(!active || !resolving.compareAndSet(false,true)) return;
                NsdServiceInfo service=pending.poll();
                if(service==null) { resolving.set(false); return; }
                try {
                    manager.resolveService(service,new NsdManager.ResolveListener() {
                        public void onResolveFailed(NsdServiceInfo s,int code) { resolving.set(false); resolveNext(); }
                        public void onServiceResolved(NsdServiceInfo s) {
                            try {
                                InetAddress host=s.getHost();
                                boolean local=host!=null && host.isLoopbackAddress();
                                if(!local && host!=null) {
                                    for(NetworkInterface ni:Collections.list(NetworkInterface.getNetworkInterfaces())) {
                                        if(Collections.list(ni.getInetAddresses()).contains(host)) { local=true; break; }
                                    }
                                }
                                if(local && s.getPort()>0) {
                                    port.set(s.getPort()); servicePorts.put(s.getServiceName(),s.getPort());
                                    candidates.remove((Integer)s.getPort()); candidates.addFirst(s.getPort());
                                }
                            } catch(Exception ignored) {}
                            resolving.set(false); resolveNext();
                        }
                    });
                } catch(Exception e) { resolving.set(false); resolveNext(); }
        }
        Discovery(Context c) {
            manager=c.getSystemService(NsdManager.class); active=true;
            manager.discoverServices("_adb-tls-connect._tcp.",NsdManager.PROTOCOL_DNS_SD,listener);
        }
        public void close() { if(active) { active=false; try {manager.stopServiceDiscovery(listener);}catch(Exception ignored){} } }
    }
    static AdbClient connect(Context c,Discovery d) throws Exception {
        Exception last=null;
        for(Integer candidate:d.candidates) {
            try { AdbClient client=AdbClient.connect(c,candidate,7000); d.port.set(candidate); return client; }
            catch(Exception e) { last=e; d.candidates.remove(candidate); }
        }
        if(last!=null) throw last;
        throw new java.io.IOException("等待本机无线调试端口");
    }
}
