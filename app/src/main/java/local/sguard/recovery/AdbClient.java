package local.sguard.recovery;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

final class AdbClient implements Closeable {
    static final class AuthorizationPendingException extends IOException {
        AuthorizationPendingException(String message) { super(message); }
    }

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private int nextLocalId = 1;

    private AdbClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    static AdbClient connect(Context context, int port, int timeoutMs)
            throws IOException, GeneralSecurityException {
        AdbKey key = AdbKey.loadOrCreate(context);
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress("127.0.0.1", port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        AdbClient c = new AdbClient(socket);
        try {
            c.handshake(key);
            socket.setSoTimeout(timeoutMs);
            return c;
        } catch (IOException | GeneralSecurityException e) {
            try { c.close(); } catch (Exception ignored) {}
            throw e;
        }
    }

    private void handshake(AdbKey key) throws IOException, GeneralSecurityException {
        AdbProtocol.writePacket(out, AdbProtocol.A_CNXN,
                AdbProtocol.A_VERSION, AdbProtocol.MAX_DATA,
                AdbProtocol.cString("host::"));

        boolean signatureSent = false;
        boolean publicKeySent = false;
        long deadline = System.currentTimeMillis() + 55_000L;
        while (System.currentTimeMillis() < deadline) {
            AdbProtocol.Packet p;
            try {
                p = AdbProtocol.readPacket(in);
            } catch (SocketTimeoutException e) {
                if (publicKeySent) {
                    throw new AuthorizationPendingException(
                            "Timed out waiting for the system ADB authorization dialog. Unlock the phone, approve S-Guard, then retry.");
                }
                throw e;
            }
            if (p.command == AdbProtocol.A_CNXN) return;
            if (p.command == AdbProtocol.A_STLS) {
                AdbProtocol.writePacket(out, AdbProtocol.A_STLS, 0x01000000, 0, new byte[0]);
                javax.net.ssl.SSLSocket tls = (javax.net.ssl.SSLSocket) key.tlsContext().getSocketFactory()
                        .createSocket(socket, "127.0.0.1", socket.getPort(), true);
                tls.setSoTimeout(socket.getSoTimeout()); tls.startHandshake();
                socket = tls; in = tls.getInputStream(); out = tls.getOutputStream();
                if (AdbProtocol.readPacket(in).command != AdbProtocol.A_CNXN) throw new IOException("TLS ADB authorization rejected");
                return;
            }
            if (p.command != AdbProtocol.A_AUTH || p.arg0 != AdbProtocol.AUTH_TOKEN) {
                throw new IOException("Unexpected ADB handshake packet: " + AdbProtocol.cmdName(p.command));
            }

            if (!signatureSent) {
                byte[] signature = key.signAdbToken(p.data);
                AdbProtocol.writePacket(out, AdbProtocol.A_AUTH,
                        AdbProtocol.AUTH_SIGNATURE, 0, signature);
                signatureSent = true;
                continue;
            }

            if (!publicKeySent) {
                AdbProtocol.writePacket(out, AdbProtocol.A_AUTH,
                        AdbProtocol.AUTH_RSAPUBLICKEY, 0, key.adbPublicKeyPayload());
                publicKeySent = true;
                // adbd now waits for the on-device "Allow USB debugging?" dialog.
                continue;
            }

            throw new AuthorizationPendingException(
                    "ADB key is not authorized. Unlock the phone, accept the system ADB authorization dialog, then retry.");
        }
        throw new AuthorizationPendingException(
                "Timed out waiting for ADB authorization. Accept the system authorization dialog and retry.");
    }

    String shell(String command) throws IOException {
        return openService("shell:" + command, 512 * 1024);
    }

    String shellLarge(String command) throws IOException {
        return openService("shell:" + command, 8 * 1024 * 1024);
    }

    String rawService(String service) throws IOException {
        return openService(service, 64 * 1024);
    }

    private String openService(String service, int maxOutput) throws IOException {
        int localId = nextLocalId++;
        AdbProtocol.writePacket(out, AdbProtocol.A_OPEN, localId, 0,
                AdbProtocol.cString(service));

        int remoteId = -1;
        ByteArrayOutputStream capture = new ByteArrayOutputStream();
        while (true) {
            AdbProtocol.Packet p = AdbProtocol.readPacket(in);
            if (p.command == AdbProtocol.A_OKAY) {
                if (p.arg1 != localId) continue;
                if (remoteId < 0) remoteId = p.arg0;
                continue;
            }
            if (p.command == AdbProtocol.A_WRTE) {
                if (p.arg1 != localId) continue;
                if (remoteId < 0) remoteId = p.arg0;
                int room = maxOutput - capture.size();
                if (room > 0) capture.write(p.data, 0, Math.min(room, p.data.length));
                AdbProtocol.writePacket(out, AdbProtocol.A_OKAY, localId, remoteId, new byte[0]);
                continue;
            }
            if (p.command == AdbProtocol.A_CLSE) {
                if (p.arg1 != localId) continue;
                if (remoteId < 0) remoteId = p.arg0;
                try {
                    AdbProtocol.writePacket(out, AdbProtocol.A_CLSE, localId, remoteId, new byte[0]);
                } catch (IOException ignored) {
                    // adbd may restart for services such as usb:/tcpip:.
                }
                break;
            }
        }
        return new String(capture.toByteArray(), StandardCharsets.UTF_8);
    }

    @Override public void close() throws IOException {
        socket.close();
    }
}
