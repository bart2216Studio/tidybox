package fr.bart2216.tidybox;

import java.nio.charset.StandardCharsets;

/** Minimal QR Code generator (byte mode, error correction M, versions 1-10). No dependency. */
final class Qr {
    private Qr() {}

    private static final int[] ECC_PER_BLOCK = {-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    private static final int[] BLOCKS = {-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5};

    private static int rawModules(int v) {
        int r = (16 * v + 128) * v + 64;
        if (v >= 2) {
            int n = v / 7 + 2;
            r -= (25 * n - 10) * n - 55;
            if (v >= 7) r -= 36;
        }
        return r;
    }

    private static int dataCodewords(int v) {
        return rawModules(v) / 8 - ECC_PER_BLOCK[v] * BLOCKS[v];
    }

    /** Returns the module matrix [row][col] (true = dark), without quiet zone. */
    static boolean[][] encode(String text) {
        byte[] d = text.getBytes(StandardCharsets.UTF_8);
        int ver = 0;
        for (int v = 1; v <= 10; v++) {
            if (4 + (v < 10 ? 8 : 16) + d.length * 8 <= dataCodewords(v) * 8) { ver = v; break; }
        }
        if (ver == 0) throw new IllegalArgumentException("text too long");

        int cap = dataCodewords(ver) * 8;
        boolean[] bits = new boolean[cap + 8];
        int[] n = {0};
        put(bits, n, 4, 4);
        put(bits, n, d.length, ver < 10 ? 8 : 16);
        for (byte b : d) put(bits, n, b & 0xFF, 8);
        put(bits, n, 0, Math.min(4, cap - n[0]));
        while (n[0] % 8 != 0) bits[n[0]++] = false;
        byte[] data = new byte[dataCodewords(ver)];
        for (int i = 0; i < n[0]; i++) if (bits[i]) data[i >>> 3] |= 1 << (7 - (i & 7));
        for (int i = n[0] / 8, pad = 0xEC; i < data.length; i++, pad ^= 0xEC ^ 0x11) data[i] = (byte) pad;

        byte[] all = addEcc(data, ver);
        int size = ver * 4 + 17;
        boolean[][] m = new boolean[size][size];
        boolean[][] fn = new boolean[size][size];
        drawFunctions(m, fn, ver);
        drawCodewords(m, fn, all);

        int best = 0;
        long bestPen = Long.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            applyMask(m, fn, mask);
            drawFormat(m, fn, mask);
            long p = penalty(m);
            if (p < bestPen) { bestPen = p; best = mask; }
            applyMask(m, fn, mask);
        }
        applyMask(m, fn, best);
        drawFormat(m, fn, best);
        return m;
    }

    private static void put(boolean[] bits, int[] n, int val, int len) {
        for (int i = len - 1; i >= 0; i--) bits[n[0]++] = ((val >>> i) & 1) != 0;
    }

    // ------------------------------------------------------------------ Reed-Solomon

    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z & 0xFF;
    }

    private static byte[] divisor(int deg) {
        byte[] r = new byte[deg];
        r[deg - 1] = 1;
        int root = 1;
        for (int i = 0; i < deg; i++) {
            for (int j = 0; j < deg; j++) {
                r[j] = (byte) mul(r[j] & 0xFF, root);
                if (j + 1 < deg) r[j] ^= r[j + 1];
            }
            root = mul(root, 2);
        }
        return r;
    }

    private static byte[] remainder(byte[] data, byte[] div) {
        byte[] r = new byte[div.length];
        for (byte b : data) {
            int f = (b ^ r[0]) & 0xFF;
            System.arraycopy(r, 1, r, 0, r.length - 1);
            r[r.length - 1] = 0;
            for (int i = 0; i < r.length; i++) r[i] ^= mul(div[i] & 0xFF, f);
        }
        return r;
    }

    private static byte[] addEcc(byte[] data, int ver) {
        int nb = BLOCKS[ver], eccLen = ECC_PER_BLOCK[ver];
        int raw = rawModules(ver) / 8;
        int nShort = nb - raw % nb;
        int shortLen = raw / nb;
        byte[][] blocks = new byte[nb][];
        byte[] div = divisor(eccLen);
        for (int i = 0, k = 0; i < nb; i++) {
            int dl = shortLen - eccLen + (i < nShort ? 0 : 1);
            byte[] dat = new byte[dl];
            System.arraycopy(data, k, dat, 0, dl);
            k += dl;
            byte[] ecc = remainder(dat, div);
            byte[] blk = new byte[shortLen + 1];
            System.arraycopy(dat, 0, blk, 0, dl);
            System.arraycopy(ecc, 0, blk, blk.length - eccLen, eccLen);
            blocks[i] = blk;
        }
        byte[] res = new byte[raw];
        int p = 0;
        for (int i = 0; i < blocks[0].length; i++) {
            for (int j = 0; j < nb; j++) {
                if (i != shortLen - eccLen || j >= nShort) res[p++] = blocks[j][i];
            }
        }
        return res;
    }

    // ------------------------------------------------------------------ drawing

    private static void set(boolean[][] m, boolean[][] fn, int x, int y, boolean dark) {
        m[y][x] = dark;
        fn[y][x] = true;
    }

    private static void drawFunctions(boolean[][] m, boolean[][] fn, int ver) {
        int size = m.length;
        for (int i = 0; i < size; i++) {
            set(m, fn, 6, i, i % 2 == 0);
            set(m, fn, i, 6, i % 2 == 0);
        }
        finder(m, fn, 3, 3);
        finder(m, fn, size - 4, 3);
        finder(m, fn, 3, size - 4);
        if (ver > 1) {
            int na = ver / 7 + 2;
            int step = (ver * 4 + na * 2 + 1) / (na * 2 - 2) * 2;
            int[] pos = new int[na];
            pos[0] = 6;
            for (int i = na - 1, p = size - 7; i >= 1; i--, p -= step) pos[i] = p;
            for (int i = 0; i < na; i++) {
                for (int j = 0; j < na; j++) {
                    if ((i == 0 && j == 0) || (i == 0 && j == na - 1) || (i == na - 1 && j == 0)) continue;
                    for (int dy = -2; dy <= 2; dy++) {
                        for (int dx = -2; dx <= 2; dx++) {
                            set(m, fn, pos[i] + dx, pos[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
                        }
                    }
                }
            }
        }
        drawFormat(m, fn, 0);
        if (ver >= 7) {
            int rem = ver;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            int bits = ver << 12 | rem;
            for (int i = 0; i < 18; i++) {
                boolean b = ((bits >>> i) & 1) != 0;
                int a = size - 11 + i % 3, c = i / 3;
                set(m, fn, a, c, b);
                set(m, fn, c, a, b);
            }
        }
    }

    private static void finder(boolean[][] m, boolean[][] fn, int cx, int cy) {
        int size = m.length;
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int d = Math.max(Math.abs(dx), Math.abs(dy));
                int x = cx + dx, y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) set(m, fn, x, y, d != 2 && d != 4);
            }
        }
    }

    private static void drawFormat(boolean[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        int data = /* ECC level M = 0 */ mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(m, fn, 8, i, bit(bits, i));
        set(m, fn, 8, 7, bit(bits, 6));
        set(m, fn, 8, 8, bit(bits, 7));
        set(m, fn, 7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) set(m, fn, 14 - i, 8, bit(bits, i));
        for (int i = 0; i < 8; i++) set(m, fn, size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) set(m, fn, 8, size - 15 + i, bit(bits, i));
        set(m, fn, 8, size - 8, true);
    }

    private static boolean bit(int v, int i) { return ((v >>> i) & 1) != 0; }

    private static void drawCodewords(boolean[][] m, boolean[][] fn, byte[] data) {
        int size = m.length;
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean up = ((right + 1) & 2) == 0;
                    int y = up ? size - 1 - vert : vert;
                    if (!fn[y][x] && i < data.length * 8) {
                        m[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean inv;
                switch (mask) {
                    case 0: inv = (x + y) % 2 == 0; break;
                    case 1: inv = y % 2 == 0; break;
                    case 2: inv = x % 3 == 0; break;
                    case 3: inv = (x + y) % 3 == 0; break;
                    case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                    case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (!fn[y][x] && inv) m[y][x] = !m[y][x];
            }
        }
    }

    /** Simplified penalty (runs, 2x2 blocks, dark balance): only used to pick a readable mask. */
    private static long penalty(boolean[][] m) {
        int size = m.length;
        long p = 0;
        int dark = 0;
        for (int y = 0; y < size; y++) {
            int runX = 1, runY = 1;
            for (int x = 0; x < size; x++) {
                if (m[y][x]) dark++;
                if (x > 0) {
                    if (m[y][x] == m[y][x - 1]) { runX++; if (runX == 5) p += 3; else if (runX > 5) p++; } else runX = 1;
                    if (m[x][y] == m[x - 1][y]) { runY++; if (runY == 5) p += 3; else if (runY > 5) p++; } else runY = 1;
                }
                if (x > 0 && y > 0 && m[y][x] == m[y][x - 1] && m[y][x] == m[y - 1][x] && m[y][x] == m[y - 1][x - 1]) p += 3;
            }
        }
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        return p + Math.max(k, 0) * 10L;
    }
}
