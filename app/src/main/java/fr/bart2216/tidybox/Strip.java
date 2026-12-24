package fr.bart2216.tidybox;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Lossless metadata removal for JPEG and PNG (no re-encoding, no quality loss). */
final class Strip {
    private Strip() {}

    private static final class Src {
        final InputStream in;
        final byte[] buf = new byte[65536];
        int pos, lim;

        Src(InputStream in) { this.in = in; }

        int read() throws IOException {
            if (pos == lim) {
                int n = in.read(buf, 0, buf.length);
                if (n <= 0) { pos = 0; lim = 0; return -1; }
                pos = 0;
                lim = n;
            }
            return buf[pos++] & 0xFF;
        }

        void readFully(byte[] b) throws IOException {
            for (int i = 0; i < b.length; i++) {
                int c = read();
                if (c < 0) throw new EOFException();
                b[i] = (byte) c;
            }
        }
    }

    private static final class Sink {
        final OutputStream out;
        final byte[] b = new byte[65536];
        int n;

        Sink(OutputStream out) { this.out = out; }

        void put(int v) throws IOException {
            if (n == b.length) flush();
            b[n++] = (byte) v;
        }

        void put(byte[] d, int off, int len) throws IOException {
            for (int i = 0; i < len; i++) put(d[off + i]);
        }

        void flush() throws IOException {
            if (n > 0) { out.write(b, 0, n); n = 0; }
        }
    }

    private static boolean startsWith(byte[] d, String prefix) {
        byte[] p = prefix.getBytes(StandardCharsets.US_ASCII);
        if (d.length < p.length) return false;
        for (int i = 0; i < p.length; i++) if (d[i] != p[i]) return false;
        return true;
    }

    private static boolean keepJpegSegment(int m, byte[] data) {
        if (m == 0xE0) return startsWith(data, "JFIF");          // drops JFXX thumbnails
        if (m == 0xE2) return startsWith(data, "ICC_PROFILE");   // keeps colour profile only
        if (m == 0xEE) return startsWith(data, "Adobe");         // keeps colour transform flag
        if (m >= 0xE1 && m <= 0xEF) return false;                // EXIF, XMP, IPTC, MPF, ...
        if (m == 0xFE) return false;                             // comments
        return true;
    }

    static void jpeg(InputStream is, OutputStream os) throws IOException {
        Src in = new Src(is);
        Sink out = new Sink(os);
        if (in.read() != 0xFF || in.read() != 0xD8) throw new IOException("Not a JPEG");
        out.put(0xFF);
        out.put(0xD8);
        int pending = -1;
        try {
            while (true) {
                int m;
                if (pending != -1) {
                    m = pending;
                    pending = -1;
                } else {
                    int b = in.read();
                    if (b == -1) break;
                    if (b != 0xFF) continue;
                    m = in.read();
                    while (m == 0xFF) m = in.read();
                    if (m == -1) break;
                }
                if (m == 0x00) continue;
                if (m == 0xD9) { out.put(0xFF); out.put(0xD9); break; }   // EOI: drop anything after
                if (m == 0x01 || (m >= 0xD0 && m <= 0xD8)) { out.put(0xFF); out.put(m); continue; }
                int hi = in.read();
                int lo = in.read();
                if (hi < 0 || lo < 0) break;
                int len = (hi << 8) | lo;
                if (len < 2) throw new IOException("Corrupt JPEG");
                byte[] data = new byte[len - 2];
                in.readFully(data);
                if (keepJpegSegment(m, data)) {
                    out.put(0xFF);
                    out.put(m);
                    out.put(hi);
                    out.put(lo);
                    out.put(data, 0, data.length);
                }
                if (m == 0xDA) {
                    boolean eof = false;
                    while (true) {
                        int c = in.read();
                        if (c == -1) { eof = true; break; }
                        if (c != 0xFF) { out.put(c); continue; }
                        int n = in.read();
                        while (n == 0xFF) n = in.read();
                        if (n == -1) { eof = true; break; }
                        if (n == 0x00 || (n >= 0xD0 && n <= 0xD7)) { out.put(0xFF); out.put(n); }
                        else { pending = n; break; }
                    }
                    if (eof) break;
                }
            }
        } finally {
            out.flush();
        }
    }

    private static final Set<String> PNG_KEEP = new HashSet<>(Arrays.asList(
            "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT",
            "acTL", "fcTL", "fdAT"));

    static void png(InputStream is, OutputStream os) throws IOException {
        DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(is, 65536));
        java.io.BufferedOutputStream out = new java.io.BufferedOutputStream(os, 65536);
        byte[] sig = new byte[8];
        in.readFully(sig);
        if ((sig[0] & 0xFF) != 0x89 || sig[1] != 'P' || sig[2] != 'N' || sig[3] != 'G') {
            throw new IOException("Not a PNG");
        }
        out.write(sig);
        byte[] buf = new byte[65536];
        try {
            while (true) {
                int len;
                try { len = in.readInt(); } catch (EOFException e) { break; }
                byte[] type = new byte[4];
                in.readFully(type);
                String t = new String(type, StandardCharsets.ISO_8859_1);
                if (len < 0) throw new IOException("Corrupt PNG");
                if (PNG_KEEP.contains(t)) {
                    out.write((len >>> 24) & 0xFF);
                    out.write((len >>> 16) & 0xFF);
                    out.write((len >>> 8) & 0xFF);
                    out.write(len & 0xFF);
                    out.write(type);
                    long left = len;
                    while (left > 0) {
                        int r = in.read(buf, 0, (int) Math.min(buf.length, left));
                        if (r < 0) throw new EOFException();
                        out.write(buf, 0, r);
                        left -= r;
                    }
                    in.readFully(buf, 0, 4);
                    out.write(buf, 0, 4);
                } else {
                    long left = (long) len + 4;
                    while (left > 0) {
                        int r = in.read(buf, 0, (int) Math.min(buf.length, left));
                        if (r < 0) throw new EOFException();
                        left -= r;
                    }
                }
                if (t.equals("IEND")) break;
            }
        } finally {
            out.flush();
        }
    }
}
