package local.sguard.bridge;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Mutual challenge authentication for the phone-only loopback bridge. */
public final class BridgeAuth {
    public static final int PORT=47744;
    public static final String FILE="/data/local/tmp/sguard_bridge.auth";
    public static boolean valid(String token) { return token!=null && token.matches("[0-9a-f]{64}"); }
    public static String newToken() {
        byte[] bytes=new byte[32]; new SecureRandom().nextBytes(bytes);
        StringBuilder out=new StringBuilder(); for(byte b:bytes) out.append(String.format(java.util.Locale.US,"%02x",b&255));
        return out.toString();
    }
    private static byte[] proof(String token,String side,byte[] client,byte[] server) throws Exception {
        if(!valid(token)) throw new IOException("Background bridge needs ADB activation");
        Mac mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.US_ASCII),"HmacSHA256"));
        mac.update(side.getBytes(StandardCharsets.US_ASCII)); mac.update(client); return mac.doFinal(server);
    }
    public static void client(Socket socket,String token) throws Exception {
        DataInputStream in=new DataInputStream(socket.getInputStream()); DataOutputStream out=new DataOutputStream(socket.getOutputStream());
        byte[] client=new byte[32],server=new byte[32],signature=new byte[32]; new SecureRandom().nextBytes(client);
        out.write(client); out.flush(); in.readFully(server); in.readFully(signature);
        if(!MessageDigest.isEqual(signature,proof(token,"server",client,server))) throw new IOException("Untrusted background bridge");
        out.write(proof(token,"client",client,server)); out.flush();
    }
    public static void server(Socket socket,String token) throws Exception {
        DataInputStream in=new DataInputStream(socket.getInputStream()); DataOutputStream out=new DataOutputStream(socket.getOutputStream());
        byte[] client=new byte[32],server=new byte[32],signature=new byte[32]; in.readFully(client); new SecureRandom().nextBytes(server);
        out.write(server); out.write(proof(token,"server",client,server)); out.flush(); in.readFully(signature);
        if(!MessageDigest.isEqual(signature,proof(token,"client",client,server))) throw new IOException("Unauthenticated client");
    }
    public static void selfCheck() throws Exception {
        String token=newToken(); byte[] a=new byte[32],b=new byte[32]; b[0]=1;
        if(!valid(token) || valid("bad") || MessageDigest.isEqual(proof(token,"server",a,b),proof(token,"client",a,b))
                || MessageDigest.isEqual(proof(token,"server",a,b),proof(newToken(),"server",a,b))) throw new AssertionError("Bridge authentication");
    }
}
