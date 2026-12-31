package local.sguard.keepalivecheck;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
/** Empty provider: process-lifecycle fixture, stores and exposes no data. */
public final class EmptyProvider extends ContentProvider {
    public boolean onCreate() { return true; }
    public String getType(Uri u) { return null; }
    public Cursor query(Uri u,String[] p,String s,String[] a,String o) { return null; }
    public Uri insert(Uri u,ContentValues v) { return null; }
    public int update(Uri u,ContentValues v,String s,String[] a) { return 0; }
    public int delete(Uri u,String s,String[] a) { return 0; }
}
