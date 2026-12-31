package local.sguard.keepalivecheck;
public final class CheckActivity extends android.app.Activity {
    @Override public void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        throw new AssertionError("The keepalive fixture must never open an Activity");
    }
}
