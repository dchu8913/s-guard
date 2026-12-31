package local.sguard.recovery;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

final class AdbProtocol {
    static final int A_CNXN = cmd("CNXN");
    static final int A_AUTH = cmd("AUTH");
    static final int A_OPEN = cmd("OPEN");
    static final int A_OKAY = cmd("OKAY");
    static final int A_CLSE = cmd("CLSE");
    static final int A_WRTE = cmd("WRTE");
    static final int A_STLS = cmd("STLS");

    static final int AUTH_TOKEN = 1;
    static final int AUTH_SIGNATURE = 2;
    static final int AUTH_RSAPUBLICKEY = 3;

    static final int A_VERSION = 0x01000000;
    static final int MAX_DATA = 1024 * 1024;

    private AdbProtocol() {}

    static int cmd(String s) {
        if (s.length() != 4) throw new IllegalArgumentException("ADB command must have 4 chars");
        return (s.charAt(0) & 0xff)
                | ((s.charAt(1) & 0xff) << 8)
                | ((s.charAt(2) & 0xff) << 16)
                | ((s.charAt(3) & 0xff) << 24);
    }

    static String cmdName(int c) {
        char[] a = new char[4];
        a[0] = (char) (c & 0xff);
        a[1] = (char) ((c >>> 8) & 0xff);
        a[2] = (char) ((c >>> 16) & 0xff);
        a[3] = (char) ((c >>> 24) & 0xff);
        return new String(a);
    }

    static final class Packet {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] data;

        Packet(int command, int arg0, int arg1, byte[] data) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.data = data == null ? new byte[0] : data;
        }
    }

    static void writePacket(OutputStream out, int command, int arg0, int arg1, byte[] data) throws IOException {
        if (data == null) data = new byte[0];
        int checksum = 0;
        for (byte b : data) checksum += b & 0xff;
        writeIntLE(out, command);
        writeIntLE(out, arg0);
        writeIntLE(out, arg1);
        writeIntLE(out, data.length);
        writeIntLE(out, checksum);
        writeIntLE(out, command ^ 0xffffffff);
        if (data.length != 0) out.write(data);
        out.flush();
    }

    static Packet readPacket(InputStream in) throws IOException {
        int command = readIntLE(in);
        int arg0 = readIntLE(in);
        int arg1 = readIntLE(in);
        int len = readIntLE(in);
        int checksum = readIntLE(in);
        int magic = readIntLE(in);
        if ((command ^ 0xffffffff) != magic) {
            throw new IOException("ADB packet magic mismatch for " + cmdName(command));
        }
        if (len < 0 || len > MAX_DATA * 4) {
            throw new IOException("ADB packet length invalid: " + len);
        }
        byte[] data = readExactly(in, len);
        int actual = 0;
        for (byte b : data) actual += b & 0xff;
        if (actual != checksum) {
            throw new IOException("ADB checksum mismatch");
        }
        return new Packet(command, arg0, arg1, data);
    }

    static byte[] cString(String s) {
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[raw.length + 1];
        System.arraycopy(raw, 0, out, 0, raw.length);
        return out;
    }

    private static void writeIntLE(OutputStream out, int v) throws IOException {
        out.write(v & 0xff);
        out.write((v >>> 8) & 0xff);
        out.write((v >>> 16) & 0xff);
        out.write((v >>> 24) & 0xff);
    }

    private static int readIntLE(InputStream in) throws IOException {
        int b0 = in.read();
        int b1 = in.read();
        int b2 = in.read();
        int b3 = in.read();
        if ((b0 | b1 | b2 | b3) < 0) throw new EOFException("EOF in ADB header");
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    private static byte[] readExactly(InputStream in, int len) throws IOException {
        byte[] b = new byte[len];
        int pos = 0;
        while (pos < len) {
            int n = in.read(b, pos, len - pos);
            if (n < 0) throw new EOFException("EOF in ADB payload");
            pos += n;
        }
        return b;
    }
}
