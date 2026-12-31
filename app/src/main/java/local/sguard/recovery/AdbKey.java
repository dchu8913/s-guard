package local.sguard.recovery;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.security.Signature;
import java.security.Principal;
import java.security.cert.X509Certificate;
import java.security.cert.CertificateFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.KeyManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import javax.crypto.Cipher;

final class AdbKey {
    private static final int RSA_BYTES = 256;
    private static final byte[] SHA1_DIGEST_INFO_PREFIX = new byte[] {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private final PrivateKey privateKey;
    private final RSAPublicKey publicKey;

    private AdbKey(PrivateKey privateKey, RSAPublicKey publicKey) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    static synchronized AdbKey loadOrCreate(Context context) throws GeneralSecurityException, IOException {
        context = context.createDeviceProtectedStorageContext();
        File privFile = new File(context.getFilesDir(), "sguard_adb_private.pk8");
        File pubFile = new File(context.getFilesDir(), "sguard_adb_public.x509");
        KeyFactory kf = KeyFactory.getInstance("RSA");

        if (privFile.isFile() && pubFile.isFile()) {
            byte[] priv = readAll(privFile);
            byte[] pub = readAll(pubFile);
            PrivateKey privateKey = kf.generatePrivate(new PKCS8EncodedKeySpec(priv));
            PublicKey publicKey = kf.generatePublic(new X509EncodedKeySpec(pub));
            return new AdbKey(privateKey, (RSAPublicKey) publicKey);
        }

        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        writeAll(privFile, pair.getPrivate().getEncoded());
        writeAll(pubFile, pair.getPublic().getEncoded());
        return new AdbKey(pair.getPrivate(), (RSAPublicKey) pair.getPublic());
    }

    byte[] signAdbToken(byte[] token) throws GeneralSecurityException {
        if (token.length != 20) {
            throw new GeneralSecurityException("ADB auth token length is " + token.length + ", expected 20");
        }
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO_PREFIX.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.length, token.length);

        Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(Cipher.ENCRYPT_MODE, privateKey);
        return rsa.doFinal(digestInfo);
    }

    byte[] adbPublicKeyPayload() {
        byte[] struct = androidPublicKeyStruct(publicKey);
        String b64 = Base64.encodeToString(struct, Base64.NO_WRAP);
        String line = b64 + " sguard@android";
        byte[] raw = line.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[raw.length + 1];
        System.arraycopy(raw, 0, out, 0, raw.length);
        return out;
    }

    String fingerprintHint() {
        String b64 = Base64.encodeToString(androidPublicKeyStruct(publicKey), Base64.NO_WRAP);
        return b64.substring(0, Math.min(18, b64.length())) + "...";
    }

    SSLContext tlsContext() throws GeneralSecurityException, IOException {
        final X509Certificate cert = certificate();
        X509KeyManager manager = new X509KeyManager() {
            public String[] getClientAliases(String t, Principal[] i) { return new String[]{"sguard"}; }
            public String chooseClientAlias(String[] t, Principal[] i, java.net.Socket s) { return "sguard"; }
            public String[] getServerAliases(String t, Principal[] i) { return null; }
            public String chooseServerAlias(String t, Principal[] i, java.net.Socket s) { return null; }
            public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[]{cert}; }
            public PrivateKey getPrivateKey(String a) { return privateKey; }
        };
        // Only the loopback address is used. adbd authenticates the paired client key.
        X509TrustManager trust = new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] c, String a) {}
            public void checkServerTrusted(X509Certificate[] c, String a) {}
        };
        SSLContext ssl = SSLContext.getInstance("TLSv1.3");
        ssl.init(new KeyManager[]{manager}, new TrustManager[]{trust}, null);
        return ssl;
    }

    private X509Certificate certificate() throws GeneralSecurityException, IOException {
        byte[] algorithm = der(0x30, new byte[]{0x06,0x09,0x2a,(byte)0x86,0x48,(byte)0x86,(byte)0xf7,0x0d,0x01,0x01,0x0b,0x05,0x00});
        byte[] name = der(0x30, der(0x31, der(0x30, join(new byte[]{0x06,0x03,0x55,0x04,0x03},
                der(0x0c, "S-Guard".getBytes(StandardCharsets.UTF_8))))));
        byte[] validity = der(0x30, join(der(0x17, "200101000000Z".getBytes(StandardCharsets.US_ASCII)),
                der(0x18, "20500101000000Z".getBytes(StandardCharsets.US_ASCII))));
        byte[] tbs = der(0x30, join(new byte[]{(byte)0xa0,0x03,0x02,0x01,0x02,0x02,0x01,0x01},
                algorithm, name, validity, name, publicKey.getEncoded()));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(privateKey); sig.update(tbs);
        byte[] encoded = der(0x30, join(tbs, algorithm, der(0x03, join(new byte[]{0}, sig.sign()))));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
        cert.verify(publicKey);
        return cert;
    }
    private static byte[] join(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p);
        return out.toByteArray();
    }
    private static byte[] der(int tag, byte[] body) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag); int n = body.length;
        if (n < 128) out.write(n);
        else if (n < 256) { out.write(0x81); out.write(n); }
        else { out.write(0x82); out.write(n >> 8); out.write(n); }
        out.write(body); return out.toByteArray();
    }
    static byte[] androidPublicKeyStruct(RSAPublicKey key) {
        BigInteger n = key.getModulus();
        BigInteger e = key.getPublicExponent();
        BigInteger two32 = BigInteger.ONE.shiftLeft(32);
        BigInteger nLow = n.mod(two32);
        BigInteger inv = nLow.modInverse(two32);
        BigInteger n0inv = two32.subtract(inv).mod(two32);
        BigInteger r = BigInteger.ONE.shiftLeft(RSA_BYTES * 8);
        BigInteger rr = r.multiply(r).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(4 + 4 + RSA_BYTES + RSA_BYTES + 4)
                .order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(RSA_BYTES / 4);
        buf.putInt(n0inv.intValue());
        buf.put(toFixedLittleEndian(n, RSA_BYTES));
        buf.put(toFixedLittleEndian(rr, RSA_BYTES));
        buf.putInt(e.intValue());
        return buf.array();
    }

    private static byte[] toFixedLittleEndian(BigInteger v, int size) {
        byte[] be = v.toByteArray();
        int first = (be.length > 1 && be[0] == 0) ? 1 : 0;
        int count = be.length - first;
        if (count > size) throw new IllegalArgumentException("Big integer too large");
        byte[] le = new byte[size];
        for (int i = 0; i < count; i++) {
            le[i] = be[be.length - 1 - i];
        }
        return le;
    }

    private static byte[] readAll(File file) throws IOException {
        long length = file.length();
        if (length <= 0 || length > 1024 * 1024) throw new IOException("Bad key file length");
        byte[] data = new byte[(int) length];
        try (FileInputStream in = new FileInputStream(file)) {
            int p = 0;
            while (p < data.length) {
                int n = in.read(data, p, data.length - p);
                if (n < 0) throw new IOException("Short key file");
                p += n;
            }
        }
        return data;
    }

    private static void writeAll(File file, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data);
            out.getFD().sync();
        }
        // App-private files are already sandboxed. Keep the key non-exported.
        file.setReadable(false, false);
        file.setWritable(false, false);
        file.setReadable(true, true);
        file.setWritable(true, true);
    }
}
