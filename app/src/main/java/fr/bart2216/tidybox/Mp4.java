package fr.bart2216.tidybox;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Lossless metadata removal for MP4 / MOV / M4V / 3GP (no re-encoding).
 * Removes udta (GPS, make, model, software...), meta (iOS/QuickTime keys), uuid (XMP...) boxes,
 * zeroes creation/modification dates, and fixes chunk offsets when the file layout changes.
 */
final class Mp4 {
    private Mp4() {}

    /** Random access to the source. */
    interface Src {
        long length() throws IOException;

        void readAt(long pos, byte[] b, int off, int len) throws IOException;
    }

    /** One detected metadata entry: kind is one of GPS, CAMERA, DATE, OTHER. */
    static final class Found {
        final String kind, label, value;

        Found(String kind, String label, String value) {
            this.kind = kind;
            this.label = label;
            this.value = value;
        }
    }

    private static final long MAX_MOOV = 128L * 1024 * 1024;

    // ------------------------------------------------------------------ detection

    /** true for ISO-BMFF video brands (not HEIF/AVIF still images). */
    static boolean isVideoHeader(byte[] h, int n) {
        if (n < 12 || h[4] != 'f' || h[5] != 't' || h[6] != 'y' || h[7] != 'p') return false;
        String brand = new String(h, 8, 4, StandardCharsets.ISO_8859_1);
        return !isHeifBrand(brand);
    }

    static boolean isHeifHeader(byte[] h, int n) {
        if (n < 12 || h[4] != 'f' || h[5] != 't' || h[6] != 'y' || h[7] != 'p') return false;
        return isHeifBrand(new String(h, 8, 4, StandardCharsets.ISO_8859_1));
    }

    private static boolean isHeifBrand(String b) {
        return b.startsWith("he") || b.equals("mif1") || b.equals("msf1") || b.startsWith("avi");
    }

    // ------------------------------------------------------------------ box model

    private static final class Box {
        long start, size, header;
        String type;
    }

    private static boolean isContainer(String t) {
        return t.equals("trak") || t.equals("mdia") || t.equals("minf") || t.equals("stbl");
    }

    private static List<Box> topLevel(Src s) throws IOException {
        long len = s.length();
        List<Box> list = new ArrayList<>();
        long pos = 0;
        byte[] h = new byte[16];
        while (pos + 8 <= len) {
            s.readAt(pos, h, 0, 8);
            long size = u32(h, 0);
            Box b = new Box();
            b.start = pos;
            b.type = new String(h, 4, 4, StandardCharsets.ISO_8859_1);
            b.header = 8;
            if (size == 1) {
                if (pos + 16 > len) throw new IOException("Corrupt MP4");
                s.readAt(pos + 8, h, 8, 8);
                size = u64(h, 8);
                b.header = 16;
            } else if (size == 0) {
                size = len - pos;
            }
            if (size < b.header || pos + size > len) throw new IOException("Corrupt MP4");
            b.size = size;
            list.add(b);
            pos += size;
        }
        if (list.isEmpty()) throw new IOException("Not an MP4");
        return list;
    }

    private static boolean dropTop(String t) {
        return t.equals("meta") || t.equals("uuid") || t.equals("XMP_") || t.equals("udta") || t.equals("thmb");
    }

    private static byte[] readBox(Src s, Box b) throws IOException {
        if (b.size > MAX_MOOV) throw new IOException("moov too large");
        byte[] d = new byte[(int) b.size];
        s.readAt(b.start, d, 0, d.length);
        return d;
    }

    private static long u32(byte[] a, int o) {
        return ((a[o] & 0xFFL) << 24) | ((a[o + 1] & 0xFFL) << 16) | ((a[o + 2] & 0xFFL) << 8) | (a[o + 3] & 0xFFL);
    }

    private static long u64(byte[] a, int o) {
        return (u32(a, o) << 32) | u32(a, o + 4);
    }

    private static void w32(byte[] a, int o, long v) {
        a[o] = (byte) (v >>> 24);
        a[o + 1] = (byte) (v >>> 16);
        a[o + 2] = (byte) (v >>> 8);
        a[o + 3] = (byte) v;
    }

    private static void w64(byte[] a, int o, long v) {
        w32(a, o, v >>> 32);
        w32(a, o + 4, v & 0xFFFFFFFFL);
    }

    // ------------------------------------------------------------------ scan (preview)

    static List<Found> scan(Src s) throws IOException {
        List<Found> out = new ArrayList<>();
        List<Box> top = topLevel(s);
        for (Box b : top) {
            if (b.type.equals("moov")) {
                byte[] d = readBox(s, b);
                scanBoxes(d, (int) b.header, d.length, "moov", out);
            } else if (b.type.equals("uuid") || b.type.equals("XMP_")) {
                out.add(new Found("OTHER", "XMP / uuid", kb(b.size)));
            } else if (b.type.equals("meta")) {
                out.add(new Found("OTHER", "meta", kb(b.size)));
            }
        }
        return out;
    }

    private static String kb(long n) {
        return n < 1024 ? n + " B" : (n / 1024) + " KB";
    }

    private static void scanBoxes(byte[] a, int start, int end, String parent, List<Found> out) {
        int p = start;
        while (p + 8 <= end) {
            long size = u32(a, p);
            String t = new String(a, p + 4, 4, StandardCharsets.ISO_8859_1);
            int hdr = 8;
            if (size == 1 && p + 16 <= end) { size = u64(a, p + 8); hdr = 16; }
            else if (size == 0) size = end - p;
            if (size < hdr || p + size > end) return;
            int ps = p + hdr, pe = (int) (p + size);
            if (t.equals("mvhd") || t.equals("tkhd") || t.equals("mdhd")) {
                if (t.equals("mvhd")) {
                    String d = dateOf(a, ps, pe);
                    if (d != null) out.add(new Found("DATE", "creation_time", d));
                }
            } else if (isContainer(t) || t.equals("moov")) {
                scanBoxes(a, ps, pe, t, out);
            } else if (t.equals("udta")) {
                scanUdta(a, ps, pe, out);
            } else if (t.equals("meta")) {
                scanMeta(a, ps, pe, out);
            }
            p = pe;
        }
    }

    private static void scanUdta(byte[] a, int start, int end, List<Found> out) {
        int p = start;
        while (p + 8 <= end) {
            long size = u32(a, p);
            if (size < 8 || p + size > end) return;
            int c0 = a[p + 4] & 0xFF;
            String t = new String(a, p + 4, 4, StandardCharsets.ISO_8859_1);
            int ps = p + 8, pe = (int) (p + size);
            if (c0 == 0xA9) {
                String v = udtaText(a, ps, pe);
                String k = t.substring(1);
                if (k.equals("xyz")) out.add(new Found("GPS", "GPS", v));
                else if (k.equals("mak")) out.add(new Found("CAMERA", "Make", v));
                else if (k.equals("mod")) out.add(new Found("CAMERA", "Model", v));
                else if (k.equals("day")) out.add(new Found("DATE", "Date", v));
                else if (k.equals("swr")) out.add(new Found("OTHER", "Software", v));
                else out.add(new Found("OTHER", t.substring(1), v));
            } else if (t.equals("meta")) {
                scanMeta(a, ps, pe, out);
            } else if (t.equals("loci")) {
                out.add(new Found("GPS", "GPS (3GPP)", kb(size)));
            } else {
                out.add(new Found("OTHER", t, kb(size)));
            }
            p = pe;
        }
    }

    /** udta text atoms: 2 bytes length, 2 bytes language, then text. */
    private static String udtaText(byte[] a, int ps, int pe) {
        if (pe - ps >= 4) {
            int n = ((a[ps] & 0xFF) << 8) | (a[ps + 1] & 0xFF);
            if (n <= pe - ps - 4) return new String(a, ps + 4, n, StandardCharsets.UTF_8).trim();
        }
        return "?";
    }

    private static void scanMeta(byte[] a, int start, int end, List<Found> out) {
        final int before = out.size();
        int p = start;
        if (p + 4 <= end && a[p] == 0 && a[p + 1] == 0 && a[p + 2] == 0 && a[p + 3] == 0) p += 4;   // full box header
        List<String> keys = new ArrayList<>();
        int q = p;
        while (q + 8 <= end) {
            long size = u32(a, q);
            if (size < 8 || q + size > end) return;
            String t = new String(a, q + 4, 4, StandardCharsets.ISO_8859_1);
            int ps = q + 8, pe = (int) (q + size);
            if (t.equals("keys") && ps + 8 <= pe) {
                int n = (int) u32(a, ps + 4);
                int k = ps + 8;
                for (int i = 0; i < n && k + 8 <= pe; i++) {
                    long ks = u32(a, k);
                    if (ks < 8 || k + ks > pe) break;
                    keys.add(new String(a, k + 8, (int) ks - 8, StandardCharsets.UTF_8));
                    k += ks;
                }
            } else if (t.equals("ilst")) {
                int k = ps;
                while (k + 8 <= pe) {
                    long is = u32(a, k);
                    if (is < 8 || k + is > pe) break;
                    long idx = u32(a, k + 4);
                    String name = idx >= 1 && idx <= keys.size() ? keys.get((int) idx - 1) : fourcc(a, k + 4);
                    int d = k + 8;
                    int de = (int) (k + is);
                    if (d + 16 <= de && a[d + 4] == 'd' && a[d + 5] == 'a' && a[d + 6] == 't' && a[d + 7] == 'a') {
                        String v = new String(a, d + 16, de - d - 16, StandardCharsets.UTF_8).trim();
                        String lower = name.toLowerCase(java.util.Locale.US);
                        String kind = lower.contains("location") ? "GPS"
                                : (lower.contains("make") || lower.contains("model")) ? "CAMERA"
                                : lower.contains("date") ? "DATE" : "OTHER";
                        out.add(new Found(kind, name.replace("com.apple.quicktime.", ""), v));
                    }
                    k += is;
                }
            }
            q += size;
        }
        if (out.size() == before) out.add(new Found("OTHER", "meta", kb(end - start)));
    }

    /** iTunes-style ilst item name: (c)xyz, (c)too, (c)cmt... */
    private static String fourcc(byte[] a, int o) {
        String t = new String(a, o, 4, StandardCharsets.ISO_8859_1);
        if (t.charAt(0) == '\u00A9') t = t.substring(1);
        switch (t) {
            case "xyz": return "GPS location";
            case "too": return "Software";
            case "cmt": return "Comment";
            case "des": return "Description";
            case "nam": return "Title";
            case "mak": return "Make";
            case "mod": return "Model";
            default: return t;
        }
    }

    private static String dateOf(byte[] a, int ps, int pe) {
        if (pe - ps < 12) return null;
        long secs = a[ps] == 1 ? u64(a, ps + 4) : u32(a, ps + 4);
        if (secs == 0) return null;
        long unix = secs - 2082844800L;
        if (unix < 0) return null;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date(unix * 1000L)) + " UTC";
    }

    // ------------------------------------------------------------------ strip

    private interface Shift {
        long map(long offset);
    }

    private static final class Region {
        final long start, len;

        Region(long start, long len) {
            this.start = start;
            this.len = len;
        }
    }

    /** Writes a cleaned copy of the video to out. Returns the number of bytes removed. */
    static long strip(Src s, OutputStream out) throws IOException {
        List<Box> top = topLevel(s);
        Box moov = null;
        for (Box b : top) if (b.type.equals("moov")) { moov = b; break; }
        if (moov == null) throw new IOException("No moov box");

        // pass 1: size of the cleaned moov
        byte[] oldMoov = readBox(s, moov);
        byte[] probe = rewriteMoov(oldMoov, (int) moov.header, null);
        long moovDelta = oldMoov.length - probe.length;

        List<Region> removed = new ArrayList<>();
        long total = moovDelta;
        for (Box b : top) {
            if (dropTop(b.type)) {
                removed.add(new Region(b.start, b.size));
                total += b.size;
            }
        }
        if (moovDelta > 0) removed.add(new Region(moov.start, moovDelta));
        final List<Region> regions = removed;
        Shift shift = off -> {
            long sh = 0;
            for (Region r : regions) if (r.start < off) sh += r.len;
            return off - sh;
        };

        // pass 2: patch chunk offsets (the moov size is the same as in pass 1)
        byte[] newMoov = rewriteMoov(oldMoov, (int) moov.header, shift);

        byte[] buf = new byte[65536];
        for (Box b : top) {
            if (b == moov) {
                out.write(newMoov);
            } else if (dropTop(b.type)) {
                continue;
            } else {
                long pos = b.start, left = b.size;
                while (left > 0) {
                    int n = (int) Math.min(buf.length, left);
                    s.readAt(pos, buf, 0, n);
                    out.write(buf, 0, n);
                    pos += n;
                    left -= n;
                }
            }
        }
        out.flush();
        return total;
    }

    private static byte[] rewriteMoov(byte[] moov, int hdr, Shift sh) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream(moov.length);
        rewriteChildren(moov, hdr, moov.length, "moov", sh, body);
        byte[] payload = body.toByteArray();
        return box("moov", hdr == 16, payload);
    }

    private static byte[] box(String type, boolean large, byte[] payload) {
        int hdr = large ? 16 : 8;
        byte[] r = new byte[hdr + payload.length];
        if (large) {
            w32(r, 0, 1);
            w64(r, 8, r.length);
        } else {
            w32(r, 0, r.length);
        }
        System.arraycopy(type.getBytes(StandardCharsets.ISO_8859_1), 0, r, 4, 4);
        System.arraycopy(payload, 0, r, hdr, payload.length);
        return r;
    }

    private static void rewriteChildren(byte[] a, int start, int end, String parent, Shift sh,
                                        ByteArrayOutputStream out) throws IOException {
        int p = start;
        while (p + 8 <= end) {
            long size = u32(a, p);
            String t = new String(a, p + 4, 4, StandardCharsets.ISO_8859_1);
            int hdr = 8;
            if (size == 1 && p + 16 <= end) { size = u64(a, p + 8); hdr = 16; }
            else if (size == 0) size = end - p;
            if (size < hdr || p + size > end) throw new IOException("Corrupt MP4");
            int pe = (int) (p + size);
            int ps = p + hdr;
            boolean inTrakOrMoov = parent.equals("moov") || parent.equals("trak");

            if (t.equals("udta") || (t.equals("meta") && inTrakOrMoov)) {
                // dropped
            } else if (isContainer(t)) {
                ByteArrayOutputStream sub = new ByteArrayOutputStream();
                rewriteChildren(a, ps, pe, t, sh, sub);
                byte[] nb = box(t, hdr == 16, sub.toByteArray());
                out.write(nb, 0, nb.length);
            } else if (t.equals("mvhd") || t.equals("tkhd") || t.equals("mdhd")) {
                byte[] c = new byte[pe - p];
                System.arraycopy(a, p, c, 0, c.length);
                int base = hdr;
                if (c.length > base + 4) {
                    int zeros = (c[base] == 1) ? 16 : 8;
                    for (int i = 0; i < zeros && base + 4 + i < c.length; i++) c[base + 4 + i] = 0;
                }
                out.write(c, 0, c.length);
            } else if ((t.equals("stco") || t.equals("co64")) && sh != null) {
                byte[] c = new byte[pe - p];
                System.arraycopy(a, p, c, 0, c.length);
                int base = hdr + 4;
                if (c.length >= base + 4) {
                    long n = u32(c, base);
                    int w = t.equals("stco") ? 4 : 8;
                    int o = base + 4;
                    for (long i = 0; i < n && o + w <= c.length; i++, o += w) {
                        if (w == 4) w32(c, o, sh.map(u32(c, o)));
                        else w64(c, o, sh.map(u64(c, o)));
                    }
                }
                out.write(c, 0, c.length);
            } else {
                out.write(a, p, pe - p);
            }
            p = pe;
        }
    }
}
