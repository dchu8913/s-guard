package local.sguard.bridge;

import java.lang.reflect.Method;

/** Runs only as the ADB shell. It never reads protected app data. */
public final class PackageBridge {
    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
            throw new IllegalArgumentException("Expected one Android package name");
        unstop(args[0]);
        System.out.println("UNSTOPPED " + args[0]);
    }
    static void unstop(String pkg) throws Exception {
        if(!pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) throw new IllegalArgumentException("Invalid package");
        Object pm = Class.forName("android.app.ActivityThread")
                .getMethod("getPackageManager").invoke(null);
        Method unstop = Class.forName("android.content.pm.IPackageManager")
                .getMethod("setPackageStoppedState", String.class, boolean.class, int.class);
        unstop.invoke(pm, pkg, false, 0);
    }
}
