package fr.bart2216.tidybox;

import android.content.ContentResolver;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal LAN-only HTTP server: PIN or one-time QR login, session cookie, download of shared files,
 * streaming upload into the chosen output folder, automatic stop after inactivity.
 */
final class WebServer {

    static final class Item {
        final Uri uri;
        final String name;
        final long size;

        Item(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }

    interface Host {
        String str(int id);
        String strf(int id, Object... args);
        List<Item> items();
        Uri outTree();
        ContentResolver resolver();
        void log(String line);
        /** dir: "up" (received by the phone) or "down" (sent by the phone). */
        void transfer(String dir, String name, long size, String client);
        /** The idle timeout stopped the server. */
        void expired(int minutes);
        /** The one-time QR token was just used: a new one should be shown. */
        void qrUsed();
    }

    private static final long MAX_UPLOAD = 4L * 1024 * 1024 * 1024;

    private final Host host;
    private final SecureRandom rnd = new SecureRandom();
    private final Set<String> sessions = ConcurrentHashMap.newKeySet();
    private final String pin;
    private ServerSocket ss;
    private ExecutorService pool;
    private volatile boolean running;
    private String addr;
    private int port;
    private int failures;
    private long lockUntil;
    private volatile String qrToken;
    private volatile long lastActivity;
    private long idleMs;
    private final AtomicInteger inflight = new AtomicInteger();

    WebServer(Host host) {
        this.host = host;
        this.pin = String.format(Locale.US, "%06d", rnd.nextInt(1000000));
    }

    String pin() { return pin; }

    int port() { return port; }

    /** URL to encode in the QR code; the embedded token logs in once, then is replaced. */
    String qrUrl() { return "http://" + addr + ":" + port + "/?t=" + qrToken; }

    String newQrToken() {
        byte[] tok = new byte[12];
        rnd.nextBytes(tok);
        qrToken = hex(tok);
        return qrToken;
    }

    private void touch() { lastActivity = System.currentTimeMillis(); }

    /** idleMs &lt;= 0 disables the inactivity timeout. */
    void start(InetAddress a, long idleMs) throws IOException {
        this.idleMs = idleMs;
        addr = a.getHostAddress();
        for (int p = 8080; p < 8100 && ss == null; p++) {
            try {
                ss = new ServerSocket(p, 20, a);
                port = p;
            } catch (IOException e) {
                ss = null;
            }
        }
        if (ss == null) throw new IOException("no free port");
        pool = Executors.newFixedThreadPool(6);
        running = true;
        newQrToken();
        touch();
        if (idleMs > 0) {
            Thread w = new Thread(() -> {
                while (running) {
                    try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                    if (running && inflight.get() == 0 && System.currentTimeMillis() - lastActivity > this.idleMs) {
                        host.expired((int) (this.idleMs / 60000L));
                        return;
                    }
                }
            }, "tidybox-idle");
            w.setDaemon(true);
            w.start();
        }
        Thread t = new Thread(() -> {
            while (running) {
                try {
                    final Socket s = ss.accept();
                    pool.execute(() -> handle(s));
                } catch (Exception e) {
                    if (!running) break;
                }
            }
        }, "tidybox-http");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        sessions.clear();
        try { if (ss != null) ss.close(); } catch (IOException ignored) { }
        if (pool != null) pool.shutdownNow();
    }

    // ------------------------------------------------------------------ plumbing

    private static final class Req {
        String method, path, query;
        final Map<String, String> h = new HashMap<>();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                int n = sb.length();
                if (n > 0 && sb.charAt(n - 1) == '\r') sb.setLength(n - 1);
                return sb.toString();
            }
            if (sb.length() >= 8192) throw new IOException("line too long");
            sb.append((char) c);
        }
        return null;
    }

    private Req readRequest(InputStream in) throws IOException {
        String line = readLine(in);
        if (line == null || line.isEmpty()) return null;
        String[] p = line.split(" ");
        if (p.length != 3) return null;
        Req r = new Req();
        r.method = p[0];
        String target = p[1];
        int q = target.indexOf('?');
        r.path = q < 0 ? target : target.substring(0, q);
        r.query = q < 0 ? "" : target.substring(q + 1);
        boolean end = false;
        for (int i = 0; i < 64; i++) {
            String h = readLine(in);
            if (h == null) return null;
            if (h.isEmpty()) { end = true; break; }
            int c = h.indexOf(':');
            if (c > 0) r.h.put(h.substring(0, c).trim().toLowerCase(Locale.US), h.substring(c + 1).trim());
        }
        return end ? r : null;
    }

    private void handle(Socket s) {
        inflight.incrementAndGet();
        try {
            InetAddress ra = s.getInetAddress();
            if (!(ra.isSiteLocalAddress() || ra.isLinkLocalAddress() || ra.isLoopbackAddress())) return;
            s.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 8192);
            Req r = readRequest(in);
            if (r == null) return;
            route(r, in, out, ra.getHostAddress(), s);
            out.flush();
        } catch (Exception ignored) {
        } finally {
            inflight.decrementAndGet();
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    // Only logins, page loads and transfers count as activity (not the page's 5 s file-list refresh),
    // so an open but idle browser tab cannot keep the server alive.
    private void route(Req r, InputStream in, OutputStream out, String client, Socket s) throws IOException {
        String hostHdr = r.h.get("host");
        if (hostHdr == null || !hostHdr.equals(addr + ":" + port)) { text(out, 400, "Bad request"); return; }
        boolean get = r.method.equals("GET");
        boolean post = r.method.equals("POST");
        if (!get && !post) { text(out, 405, "Method not allowed"); return; }

        if (post && r.path.equals("/login")) { touch(); login(r, in, out, client); return; }

        String qt = get && r.path.equals("/") ? param(r.query, "t") : null;
        if (qt != null) { touch(); qrLogin(qt, out, client); return; }

        boolean authed = authed(r);
        if (get && r.path.equals("/")) {
            touch();
            if (authed) mainPage(out); else loginPage(out, 200, "");
            return;
        }
        if (!authed) { text(out, 401, "Unauthorized"); return; }

        if (get && r.path.equals("/files")) { files(out); return; }
        if (get && r.path.startsWith("/dl/")) {
            int idx;
            try { idx = Integer.parseInt(r.path.substring(4)); } catch (NumberFormatException e) { text(out, 404, "Not found"); return; }
            s.setSoTimeout(60000);
            touch();
            download(out, idx, client);
            touch();
            return;
        }
        if (post && r.path.equals("/up")) {
            s.setSoTimeout(60000);
            touch();
            upload(r, in, out, client);
            touch();
            return;
        }
        text(out, 404, "Not found");
    }

    private boolean authed(Req r) {
        String c = r.h.get("cookie");
        if (c == null) return false;
        for (String part : c.split(";")) {
            String t = part.trim();
            if (t.startsWith("sid=") && sessions.contains(t.substring(4))) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ auth

    private synchronized int checkPin(String given) {
        long now = System.currentTimeMillis();
        if (now < lockUntil) return -1;
        boolean ok = MessageDigest.isEqual(pin.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
        if (ok) { failures = 0; return 1; }
        failures++;
        if (failures >= 5) { lockUntil = now + 60000; failures = 0; }
        return 0;
    }

    private void login(Req r, InputStream in, OutputStream out, String client) throws IOException {
        long len = parseLong(r.h.get("content-length"), -1);
        if (len < 0 || len > 256) { text(out, 400, "Bad request"); return; }
        byte[] body = new byte[(int) len];
        int n = 0;
        while (n < body.length) {
            int k = in.read(body, n, body.length - n);
            if (k < 0) throw new EOFException();
            n += k;
        }
        String given = param(new String(body, StandardCharsets.UTF_8), "pin");
        int res = checkPin(given == null ? "" : given.trim());
        if (res == 1) {
            byte[] tok = new byte[16];
            rnd.nextBytes(tok);
            String sid = hex(tok);
            sessions.add(sid);
            host.log(host.strf(R.string.log_login, client));
            send(out, 303, "text/plain; charset=utf-8", new byte[0],
                    "Location: /", "Set-Cookie: sid=" + sid + "; Path=/; HttpOnly; SameSite=Strict");
        } else if (res == 0) {
            host.log(host.strf(R.string.log_badpin, client));
            loginPage(out, 403, host.str(R.string.web_wrong));
        } else {
            loginPage(out, 429, host.str(R.string.web_locked));
        }
    }

    private void qrLogin(String given, OutputStream out, String client) throws IOException {
        boolean ok;
        synchronized (this) {
            String cur = qrToken;
            ok = cur != null && MessageDigest.isEqual(cur.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
            if (ok) qrToken = null;   // one-time
        }
        if (!ok) { loginPage(out, 403, host.str(R.string.web_qr_used)); return; }
        byte[] tok = new byte[16];
        rnd.nextBytes(tok);
        String sid = hex(tok);
        sessions.add(sid);
        host.log(host.strf(R.string.log_login, client));
        host.qrUsed();
        send(out, 303, "text/plain; charset=utf-8", new byte[0],
                "Location: /", "Set-Cookie: sid=" + sid + "; Path=/; HttpOnly; SameSite=Strict");
    }

    // ------------------------------------------------------------------ files

    private void files(OutputStream out) throws IOException {
        JSONArray a = new JSONArray();
        List<Item> items = host.items();
        try {
            for (int i = 0; i < items.size(); i++) {
                JSONObject o = new JSONObject();
                o.put("i", i);
                o.put("name", items.get(i).name);
                o.put("size", items.get(i).size);
                a.put(o);
            }
        } catch (Exception ignored) { }
        send(out, 200, "application/json; charset=utf-8", a.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void download(OutputStream out, int idx, String client) throws IOException {
        List<Item> items = host.items();
        if (idx < 0 || idx >= items.size()) { text(out, 404, "Not found"); return; }
        Item it = items.get(idx);
        InputStream in;
        try {
            in = host.resolver().openInputStream(it.uri);
        } catch (Exception e) {
            in = null;
        }
        if (in == null) { text(out, 404, "Not found"); return; }
        try {
            String ascii = it.name.replaceAll("[^A-Za-z0-9._ -]", "_");
            String enc = URLEncoder.encode(it.name, "UTF-8").replace("+", "%20");
            StringBuilder h = new StringBuilder();
            h.append("HTTP/1.1 200 OK\r\n");
            h.append("Content-Type: application/octet-stream\r\n");
            if (it.size >= 0) h.append("Content-Length: ").append(it.size).append("\r\n");
            h.append("Content-Disposition: attachment; filename=\"").append(ascii)
                    .append("\"; filename*=UTF-8''").append(enc).append("\r\n");
            common(h);
            h.append("\r\n");
            out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            host.log(host.strf(R.string.log_down, it.name));
            host.transfer("down", it.name, it.size, client);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    private void upload(Req r, InputStream in, OutputStream out, String client) throws IOException {
        if (!"tidybox".equals(r.h.get("x-requested-with"))) { text(out, 403, "Forbidden"); return; }
        long len = parseLong(r.h.get("content-length"), -1);
        if (len < 0) { text(out, 411, "Length required"); return; }
        if (len > MAX_UPLOAD) { text(out, 413, "Too large"); return; }
        Uri tree = host.outTree();
        if (tree == null) { text(out, 503, "No output folder"); return; }
        String name = sanitize(param(r.query, "name"));
        ContentResolver cr = host.resolver();
        Uri doc = null;
        try {
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            doc = DocumentsContract.createDocument(cr, parent, mimeOf(name), name);
            if (doc == null) throw new IOException("create failed");
            OutputStream os = cr.openOutputStream(doc, "w");
            if (os == null) throw new IOException("open failed");
            try {
                byte[] buf = new byte[65536];
                long left = len;
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new EOFException();
                    os.write(buf, 0, n);
                    left -= n;
                }
            } finally {
                os.close();
            }
            host.log(host.strf(R.string.log_up, name));
            host.transfer("up", name, len, client);
            text(out, 200, "OK");
        } catch (Exception e) {
            if (doc != null) {
                try { DocumentsContract.deleteDocument(cr, doc); } catch (Exception ignored) { }
            }
            text(out, 500, "Error");
        }
    }

    // ------------------------------------------------------------------ pages

    private static final String CSS =
            "body{margin:0;background:#0e1013;color:#e8eaed;font:16px system-ui,sans-serif}"
            + "main{max-width:640px;margin:0 auto;padding:20px}h1{font-size:22px}h2{font-size:16px;margin:0 0 8px;color:#9aa0a9}"
            + "section{background:#171a20;border:1px solid #2a2f39;border-radius:16px;padding:16px;margin:16px 0}"
            + "ul{list-style:none;padding:0;margin:0}li{display:flex;flex-wrap:wrap;justify-content:space-between;gap:8px 12px;padding:10px 0;border-bottom:1px solid #2a2f39}"
            + "li:last-child{border-bottom:0}a{color:#4dd6a4;word-break:break-all}.s{color:#9aa0a9;white-space:nowrap}"
            + "#drop{border:2px dashed #2a2f39;border-radius:14px;padding:28px;text-align:center;color:#9aa0a9;cursor:pointer}"
            + "#drop.over{border-color:#4dd6a4;color:#4dd6a4}"
            + "#pick{display:none}progress{width:100%;accent-color:#4dd6a4}em{color:#9aa0a9;font-style:normal}"
            + "input[name=pin]{width:100%;box-sizing:border-box;background:#20242c;color:#e8eaed;border:1px solid #2a2f39;border-radius:12px;padding:14px;font-size:22px;letter-spacing:6px;text-align:center}"
            + "button{margin-top:12px;width:100%;background:#4dd6a4;color:#0e1013;border:0;border-radius:12px;padding:14px;font-weight:700;font-size:16px}"
            + ".err{color:#ff6b6b}";

    private static final String SCRIPT =
            "(function(){const T=%T%;const $=id=>document.getElementById(id);"
            + "function fmt(n){if(n<0)return'';const u=['B','KB','MB','GB'];let i=0;while(n>=1024&&i<3){n/=1024;i++}return n.toFixed(i?1:0)+' '+u[i]}"
            + "function load(){fetch('/files').then(r=>r.json()).then(a=>{const ul=$('files');ul.textContent='';"
            + "if(!a.length){const li=document.createElement('li');li.textContent=T.none;ul.appendChild(li);return}"
            + "a.forEach(f=>{const li=document.createElement('li');const l=document.createElement('a');l.href='/dl/'+f.i;l.textContent=f.name;"
            + "const s=document.createElement('span');s.className='s';s.textContent=fmt(f.size);li.append(l,s);ul.appendChild(li)})}).catch(()=>{})}"
            + "function up(file){return new Promise(res=>{const li=document.createElement('li');const n=document.createElement('span');n.textContent=file.name;"
            + "const p=document.createElement('progress');p.max=100;p.value=0;const st=document.createElement('em');li.append(n,p,st);$('ups').appendChild(li);"
            + "const x=new XMLHttpRequest();x.open('POST','/up?name='+encodeURIComponent(file.name));x.setRequestHeader('X-Requested-With','tidybox');"
            + "x.upload.onprogress=e=>{if(e.lengthComputable)p.value=e.loaded*100/e.total};"
            + "x.onload=()=>{st.textContent=x.status===200?T.done:T.fail;res()};x.onerror=()=>{st.textContent=T.fail;res()};x.send(file)})}"
            + "async function upAll(fs){for(const f of Array.from(fs))await up(f)}"
            + "$('drop').onclick=()=>$('pick').click();$('pick').onchange=()=>{upAll($('pick').files);$('pick').value=''};"
            + "$('drop').ondragover=e=>{e.preventDefault();$('drop').classList.add('over')};$('drop').ondragleave=()=>$('drop').classList.remove('over');"
            + "$('drop').ondrop=e=>{e.preventDefault();$('drop').classList.remove('over');upAll(e.dataTransfer.files)};"
            + "load();setInterval(load,5000)})();";

    private void loginPage(OutputStream out, int code, String error) throws IOException {
        String html = "<!doctype html><html lang='" + host.str(R.string.web_lang) + "'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'><meta name='color-scheme' content='dark'>"
                + "<title>Tidybox</title><style>" + CSS + "</style></head><body><main><h1>Tidybox</h1><section>"
                + "<form method='POST' action='/login'><p>" + esc(host.str(R.string.web_login)) + "</p>"
                + "<input name='pin' type='password' inputmode='numeric' pattern='[0-9]{6}' maxlength='6' autocomplete='off' autofocus>"
                + (error.isEmpty() ? "" : "<p class='err'>" + esc(error) + "</p>")
                + "<button type='submit'>" + esc(host.str(R.string.web_unlock)) + "</button></form></section></main></body></html>";
        send(out, code, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8),
                "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'");
    }

    private void mainPage(OutputStream out) throws IOException {
        byte[] nb = new byte[16];
        rnd.nextBytes(nb);
        String nonce = hex(nb);
        String t;
        try {
            JSONObject o = new JSONObject();
            o.put("none", host.str(R.string.web_none));
            o.put("done", host.str(R.string.web_done));
            o.put("fail", host.str(R.string.web_fail));
            t = o.toString().replace("<", "\\u003c");
        } catch (Exception e) {
            t = "{}";
        }
        String html = "<!doctype html><html lang='" + host.str(R.string.web_lang) + "'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'><meta name='color-scheme' content='dark'>"
                + "<title>Tidybox</title><style>" + CSS + "</style></head><body><main><h1>Tidybox</h1>"
                + "<section><h2>" + esc(host.str(R.string.web_download)) + "</h2><ul id='files'></ul></section>"
                + "<section><h2>" + esc(host.str(R.string.web_upload)) + "</h2><div id='drop'>"
                + esc(host.str(R.string.web_drop)) + "</div><input type='file' id='pick' multiple><ul id='ups'></ul></section></main>"
                + "<script nonce='" + nonce + "'>" + SCRIPT.replace("%T%", t) + "</script></body></html>";
        send(out, 200, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8),
                "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-" + nonce
                        + "'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'");
    }

    // ------------------------------------------------------------------ helpers

    private static void common(StringBuilder h) {
        h.append("Cache-Control: no-store\r\n");
        h.append("X-Content-Type-Options: nosniff\r\n");
        h.append("Referrer-Policy: no-referrer\r\n");
        h.append("X-Frame-Options: DENY\r\n");
        h.append("Cross-Origin-Resource-Policy: same-origin\r\n");
        h.append("Connection: close\r\n");
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 303: return "See Other";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 411: return "Length Required";
            case 413: return "Payload Too Large";
            case 429: return "Too Many Requests";
            case 503: return "Service Unavailable";
            default: return "Error";
        }
    }

    private void send(OutputStream out, int code, String type, byte[] body, String... extra) throws IOException {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(body.length).append("\r\n");
        common(h);
        for (String e : extra) h.append(e).append("\r\n");
        h.append("\r\n");
        out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private void text(OutputStream out, int code, String msg) throws IOException {
        send(out, code, "text/plain; charset=utf-8", msg.getBytes(StandardCharsets.UTF_8));
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("'", "&#39;").replace("\"", "&quot;");
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xFF));
        return sb.toString();
    }

    private static long parseLong(String s, long def) {
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static String param(String query, String key) {
        if (query == null) return null;
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(key)) {
                try { return URLDecoder.decode(kv.substring(i + 1), "UTF-8"); } catch (Exception e) { return null; }
            }
        }
        return null;
    }

    private static String sanitize(String n) {
        if (n == null) n = "";
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.length() > 120) n = n.substring(n.length() - 120);
        return n.isEmpty() ? "file" : n;
    }

    private static String mimeOf(String name) {
        int i = name.lastIndexOf('.');
        if (i > 0 && i < name.length() - 1) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(i + 1).toLowerCase(Locale.US));
            if (m != null) return m;
        }
        return "application/octet-stream";
    }
}
