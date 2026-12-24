package fr.bart2216.tidybox;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfDocument;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

public class MainActivity extends Activity implements WebServer.Host {

    private static final int BG = Color.parseColor("#0E1013");
    private static final int SURFACE = Color.parseColor("#171A20");
    private static final int SURFACE2 = Color.parseColor("#20242C");
    private static final int STROKE = Color.parseColor("#2A2F39");
    private static final int TEXT = Color.parseColor("#E8EAED");
    private static final int MUTED = Color.parseColor("#9AA0A9");
    private static final int ACCENT = Color.parseColor("#4DD6A4");
    private static final int DANGER = Color.parseColor("#FF6B6B");

    private static final int RC_CLEAN = 1, RC_CONV = 2, RC_SHARE = 3, RC_FOLDER = 4;
    private static final int[] SIZES = {0, 2560, 1920, 1280, 800};

    private SharedPreferences prefs;
    private volatile Context lc;
    private String lang;
    private int tab = 0;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private volatile boolean busy;
    private Runnable pendingAfterFolder;

    // state
    private final List<Uri> cleanUris = new ArrayList<>();
    private final List<Uri> convUris = new ArrayList<>();
    private final List<WebServer.Item> shareItems = new ArrayList<>();
    private String cleanScan = "", cleanResult = "", convResult = "", shareStatus = "";
    private int fmtIdx = 0, quality = 80, sizeIdx = 0;
    private WebServer server;
    private String serverUrl = "", serverPin = "";
    private final ArrayDeque<String> serverLog = new ArrayDeque<>();

    // views
    private FrameLayout content;
    private View[] tabViews = new View[3];
    private ImageView[] navIcons = new ImageView[3];
    private TextView[] navLabels = new TextView[3];
    private TextView folderValue;
    private TextView cleanInfoTv, cleanResultTv, cleanBtn;
    private TextView convInfoTv, convResultTv, convBtn, qualityTv;
    private View qualityBox;
    private TextView shareCountTv, shareListTv, shareToggleBtn, shareStatusTv, urlTv, pinTv, logTv;
    private View serverBox;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("tidybox", MODE_PRIVATE);
        lang = prefs.getString("lang", "en");
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(SURFACE);
        getWindow().getDecorView().setBackgroundColor(BG);
        buildUi();
    }

    @Override
    protected void onDestroy() {
        stopServer();
        bg.shutdown();
        super.onDestroy();
    }

    private Context localized() {
        Configuration c = new Configuration(getResources().getConfiguration());
        c.setLocale(new Locale(lang));
        return createConfigurationContext(c);
    }

    @Override
    public String str(int id) { return lc.getString(id); }

    @Override
    public String strf(int id, Object... args) { return lc.getString(id, args); }

    private String s(int id) { return str(id); }

    // ------------------------------------------------------------------ Host (server callbacks)

    @Override
    public List<WebServer.Item> items() {
        synchronized (shareItems) { return new ArrayList<>(shareItems); }
    }

    @Override
    public Uri outTree() {
        String v = prefs.getString("out", null);
        return v == null ? null : Uri.parse(v);
    }

    @Override
    public android.content.ContentResolver resolver() { return getContentResolver(); }

    @Override
    public void log(final String line) {
        runOnUiThread(() -> {
            serverLog.addFirst(line);
            while (serverLog.size() > 8) serverLog.removeLast();
            refreshShare();
        });
    }

    // ------------------------------------------------------------------ UI building

    private void buildUi() {
        lc = localized();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);

        page.addView(buildHeader());
        page.addView(buildFolderStrip(), lp(14, 4, 14, 0));

        content = new FrameLayout(this);
        tabViews[0] = scroll(buildCleanTab());
        tabViews[1] = scroll(buildConvertTab());
        tabViews[2] = scroll(buildShareTab());
        for (View v : tabViews) content.addView(v, new FrameLayout.LayoutParams(-1, -1));
        page.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        page.addView(buildNav());

        setContentView(page);
        showTab(tab);
        refreshFolder();
        refreshClean();
        refreshConvert();
        refreshShare();
        refreshButtons();
    }

    private View buildHeader() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(18), dp(14), dp(14), dp(6));
        TextView title = text("Tidybox", 24, TEXT, true);
        h.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView pill = text(lang.equals("en") ? "Français" : "English", 13, ACCENT, true);
        pill.setPadding(dp(14), dp(8), dp(14), dp(8));
        pill.setBackground(strokeRound(Color.TRANSPARENT, STROKE, 20));
        pill.setOnClickListener(v -> {
            lang = lang.equals("en") ? "fr" : "en";
            prefs.edit().putString("lang", lang).apply();
            buildUi();
        });
        h.addView(pill);
        return h;
    }

    private View buildFolderStrip() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(8), dp(10));
        row.setBackground(round(SURFACE, 14));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(s(R.string.folder_label), 12, MUTED, false));
        folderValue = text("", 14, TEXT, true);
        folderValue.setSingleLine(true);
        folderValue.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(folderValue);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView change = text(s(R.string.change), 14, ACCENT, true);
        change.setPadding(dp(14), dp(10), dp(14), dp(10));
        change.setOnClickListener(v -> pickFolder(null));
        row.addView(change);
        return row;
    }

    private View buildNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(SURFACE);
        nav.setPadding(0, dp(4), 0, dp(4));
        int[] icons = {R.drawable.ic_shield, R.drawable.ic_convert, R.drawable.ic_wifi};
        int[] labels = {R.string.tab_clean, R.string.tab_convert, R.string.tab_share};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout it = new LinearLayout(this);
            it.setOrientation(LinearLayout.VERTICAL);
            it.setGravity(Gravity.CENTER_HORIZONTAL);
            it.setPadding(0, dp(8), 0, dp(8));
            ImageView iv = new ImageView(this);
            iv.setImageResource(icons[i]);
            it.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView tv = text(s(labels[i]), 12, MUTED, true);
            tv.setGravity(Gravity.CENTER);
            it.addView(tv);
            it.setOnClickListener(v -> showTab(idx));
            nav.addView(it, new LinearLayout.LayoutParams(0, -2, 1f));
            navIcons[i] = iv;
            navLabels[i] = tv;
        }
        return nav;
    }

    private void showTab(int idx) {
        tab = idx;
        for (int i = 0; i < 3; i++) {
            if (tabViews[i] != null) tabViews[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            int c = i == idx ? ACCENT : MUTED;
            if (navIcons[i] != null) navIcons[i].setColorFilter(c);
            if (navLabels[i] != null) navLabels[i].setTextColor(c);
        }
    }

    private View scroll(View inner) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(inner, new ViewGroup.LayoutParams(-1, -2));
        return sv;
    }

    private LinearLayout tabRoot() {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(14), dp(10), dp(14), dp(24));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        c.setBackground(round(SURFACE, 18));
        return c;
    }

    private View buildCleanTab() {
        LinearLayout t = tabRoot();
        LinearLayout c = card();
        c.addView(text(s(R.string.clean_title), 20, TEXT, true));
        c.addView(text(s(R.string.clean_desc), 14, MUTED, false), lp(0, 6, 0, 0));
        TextView pick = btn(s(R.string.choose_photos), false);
        pick.setOnClickListener(v -> pick(RC_CLEAN, true));
        c.addView(pick, lp(0, 16, 0, 0));
        cleanInfoTv = text("", 13, MUTED, false);
        c.addView(cleanInfoTv, lp(0, 10, 0, 0));
        cleanBtn = btn(s(R.string.clean_run), true);
        cleanBtn.setOnClickListener(v -> startClean());
        c.addView(cleanBtn, lp(0, 14, 0, 0));
        t.addView(c);
        cleanResultTv = text("", 13, TEXT, false);
        cleanResultTv.setPadding(dp(16), dp(14), dp(16), dp(14));
        cleanResultTv.setBackground(round(SURFACE, 18));
        cleanResultTv.setVisibility(View.GONE);
        cleanResultTv.setTextIsSelectable(true);
        t.addView(cleanResultTv, lp(0, 12, 0, 0));
        return t;
    }

    private View buildConvertTab() {
        LinearLayout t = tabRoot();
        LinearLayout c = card();
        c.addView(text(s(R.string.convert_title), 20, TEXT, true));
        c.addView(text(s(R.string.convert_desc), 14, MUTED, false), lp(0, 6, 0, 0));
        TextView pick = btn(s(R.string.choose_images), false);
        pick.setOnClickListener(v -> pick(RC_CONV, true));
        c.addView(pick, lp(0, 16, 0, 0));
        convInfoTv = text("", 13, MUTED, false);
        c.addView(convInfoTv, lp(0, 10, 0, 0));

        c.addView(text(s(R.string.format_label), 13, MUTED, true), lp(0, 16, 0, 6));
        c.addView(segmented(new String[]{"JPEG", "PNG", "WebP", "PDF"}, fmtIdx, i -> {
            fmtIdx = i;
            refreshConvert();
        }));

        LinearLayout qb = new LinearLayout(this);
        qb.setOrientation(LinearLayout.VERTICAL);
        qualityTv = text("", 13, MUTED, true);
        qb.addView(qualityTv, lp(0, 14, 0, 4));
        SeekBar sb = new SeekBar(this);
        sb.setMax(80);
        sb.setProgress(quality - 20);
        sb.setProgressTintList(ColorStateList.valueOf(ACCENT));
        sb.setThumbTintList(ColorStateList.valueOf(ACCENT));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean u) {
                quality = p + 20;
                refreshConvert();
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        qb.addView(sb);
        qualityBox = qb;
        c.addView(qb);

        c.addView(text(s(R.string.max_side), 13, MUTED, true), lp(0, 14, 0, 6));
        String[] sl = {s(R.string.original), "2560", "1920", "1280", "800"};
        c.addView(segmented(sl, sizeIdx, i -> sizeIdx = i));
        c.addView(text(s(R.string.pdf_hint), 12, MUTED, false), lp(0, 6, 0, 0));

        convBtn = btn(s(R.string.convert_run), true);
        convBtn.setOnClickListener(v -> startConvert());
        c.addView(convBtn, lp(0, 16, 0, 0));
        t.addView(c);
        convResultTv = text("", 13, TEXT, false);
        convResultTv.setPadding(dp(16), dp(14), dp(16), dp(14));
        convResultTv.setBackground(round(SURFACE, 18));
        convResultTv.setVisibility(View.GONE);
        convResultTv.setTextIsSelectable(true);
        t.addView(convResultTv, lp(0, 12, 0, 0));
        return t;
    }

    private View buildShareTab() {
        LinearLayout t = tabRoot();
        LinearLayout c = card();
        c.addView(text(s(R.string.share_title), 20, TEXT, true));
        c.addView(text(s(R.string.share_desc), 14, MUTED, false), lp(0, 6, 0, 0));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView pick = btn(s(R.string.choose_files), false);
        pick.setOnClickListener(v -> pick(RC_SHARE, false));
        row.addView(pick, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView clr = btn(s(R.string.clear), false);
        clr.setOnClickListener(v -> {
            synchronized (shareItems) { shareItems.clear(); }
            refreshShare();
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.leftMargin = dp(8);
        row.addView(clr, cp);
        c.addView(row, lp(0, 16, 0, 0));
        shareCountTv = text("", 13, MUTED, true);
        c.addView(shareCountTv, lp(0, 10, 0, 0));
        shareListTv = text("", 13, TEXT, false);
        c.addView(shareListTv, lp(0, 4, 0, 0));
        shareToggleBtn = btn("", true);
        shareToggleBtn.setOnClickListener(v -> toggleServer());
        c.addView(shareToggleBtn, lp(0, 14, 0, 0));
        shareStatusTv = text("", 13, DANGER, false);
        c.addView(shareStatusTv, lp(0, 8, 0, 0));
        t.addView(c);

        LinearLayout sb = card();
        sb.addView(text(s(R.string.open_address), 13, MUTED, true));
        urlTv = text("", 20, ACCENT, true);
        urlTv.setTextIsSelectable(true);
        sb.addView(urlTv, lp(0, 4, 0, 0));
        sb.addView(text(s(R.string.pin_label), 13, MUTED, true), lp(0, 14, 0, 0));
        pinTv = text("", 34, TEXT, true);
        pinTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pinTv.setLetterSpacing(0.2f);
        sb.addView(pinTv);
        sb.addView(text(s(R.string.keep_open), 12, MUTED, false), lp(0, 12, 0, 0));
        logTv = text("", 13, TEXT, false);
        sb.addView(logTv, lp(0, 12, 0, 0));
        serverBox = sb;
        t.addView(sb, lp(0, 12, 0, 0));
        return t;
    }

    // ------------------------------------------------------------------ refresh

    private void refreshFolder() {
        if (folderValue == null) return;
        String n = folderName();
        folderValue.setText(n == null ? s(R.string.folder_none) : n);
        folderValue.setTextColor(n == null ? DANGER : TEXT);
    }

    private void refreshClean() {
        if (cleanInfoTv == null) return;
        String info = cleanUris.isEmpty() ? "" : strf(R.string.selected_n, cleanUris.size())
                + (cleanScan.isEmpty() ? "" : "\n" + cleanScan);
        cleanInfoTv.setText(info);
        cleanInfoTv.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
        cleanResultTv.setText(cleanResult);
        cleanResultTv.setVisibility(cleanResult.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void refreshConvert() {
        if (convInfoTv == null) return;
        String info = convUris.isEmpty() ? "" : strf(R.string.selected_n, convUris.size());
        convInfoTv.setText(info);
        convInfoTv.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
        qualityTv.setText(strf(R.string.quality, quality));
        qualityBox.setAlpha(fmtIdx == 1 || fmtIdx == 3 ? 0.4f : 1f);
        convResultTv.setText(convResult);
        convResultTv.setVisibility(convResult.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void refreshShare() {
        if (shareCountTv == null) return;
        List<WebServer.Item> it = items();
        shareCountTv.setText(strf(R.string.files_n, it.size()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < it.size() && i < 6; i++) sb.append("• ").append(it.get(i).name).append("\n");
        if (it.size() > 6) sb.append("… +").append(it.size() - 6);
        shareListTv.setText(sb.toString().trim());
        shareListTv.setVisibility(it.isEmpty() ? View.GONE : View.VISIBLE);
        shareToggleBtn.setText(server == null ? s(R.string.start_server) : s(R.string.stop_server));
        shareStatusTv.setText(shareStatus);
        shareStatusTv.setVisibility(shareStatus.isEmpty() ? View.GONE : View.VISIBLE);
        serverBox.setVisibility(server == null ? View.GONE : View.VISIBLE);
        urlTv.setText(serverUrl);
        pinTv.setText(serverPin);
        StringBuilder lg = new StringBuilder();
        for (String l : serverLog) lg.append(l).append("\n");
        logTv.setText(lg.toString().trim());
        logTv.setVisibility(serverLog.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void refreshButtons() {
        if (cleanBtn != null) enable(cleanBtn, !busy && !cleanUris.isEmpty());
        if (convBtn != null) enable(convBtn, !busy && !convUris.isEmpty());
    }

    // ------------------------------------------------------------------ picking

    private void pick(int req, boolean imagesOnly) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(imagesOnly ? "image/*" : "*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, req);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No file picker", Toast.LENGTH_SHORT).show();
        }
    }

    private void pickFolder(Runnable after) {
        pendingAfterFolder = after;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, RC_FOLDER);
        } catch (ActivityNotFoundException e) {
            pendingAfterFolder = null;
            Toast.makeText(this, "No file picker", Toast.LENGTH_SHORT).show();
        }
    }

    private void ensureOut(Runnable r) {
        if (outTree() != null) { r.run(); return; }
        Toast.makeText(this, s(R.string.no_folder), Toast.LENGTH_SHORT).show();
        pickFolder(r);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == RC_FOLDER) {
            Runnable after = pendingAfterFolder;
            pendingAfterFolder = null;
            if (res == RESULT_OK && data != null && data.getData() != null) {
                Uri u = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(u,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (Exception ignored) { }
                prefs.edit().putString("out", u.toString()).apply();
                refreshFolder();
                if (after != null) after.run();
            }
            return;
        }
        if (res != RESULT_OK || data == null) return;
        List<Uri> picked = new ArrayList<>();
        ClipData cd = data.getClipData();
        if (cd != null) {
            for (int i = 0; i < cd.getItemCount(); i++) picked.add(cd.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            picked.add(data.getData());
        }
        if (picked.isEmpty()) return;
        if (req == RC_CLEAN) {
            cleanUris.clear();
            cleanUris.addAll(picked);
            cleanScan = "";
            cleanResult = "";
            refreshClean();
            refreshButtons();
            scanSelection();
        } else if (req == RC_CONV) {
            convUris.clear();
            convUris.addAll(picked);
            convResult = "";
            refreshConvert();
            refreshButtons();
        } else if (req == RC_SHARE) {
            synchronized (shareItems) {
                for (Uri u : picked) {
                    boolean dup = false;
                    for (WebServer.Item e : shareItems) if (e.uri.equals(u)) dup = true;
                    if (!dup) shareItems.add(new WebServer.Item(u, nameOf(u), sizeOf(u)));
                }
            }
            refreshShare();
        }
    }

    // ------------------------------------------------------------------ clean

    private static final int M_GPS = 1, M_CAM = 2, M_DATE = 4, M_OTHER = 8;

    private int scanMeta(Uri u) {
        int m = 0;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            ExifInterface e = new ExifInterface(in);
            float[] ll = new float[2];
            if (e.getLatLong(ll)) m |= M_GPS;
            if (e.getAttribute(ExifInterface.TAG_MAKE) != null || e.getAttribute(ExifInterface.TAG_MODEL) != null) m |= M_CAM;
            if (e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) != null || e.getAttribute(ExifInterface.TAG_DATETIME) != null) m |= M_DATE;
            if (e.getAttribute(ExifInterface.TAG_SOFTWARE) != null || e.getAttribute(ExifInterface.TAG_ARTIST) != null
                    || e.getAttribute(ExifInterface.TAG_COPYRIGHT) != null || e.getAttribute(ExifInterface.TAG_USER_COMMENT) != null
                    || e.getAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID) != null) m |= M_OTHER;
        } catch (Exception ignored) { }
        return m;
    }

    private String labels(int m) {
        List<String> l = new ArrayList<>();
        if ((m & M_GPS) != 0) l.add(s(R.string.meta_gps));
        if ((m & M_CAM) != 0) l.add(s(R.string.meta_camera));
        if ((m & M_DATE) != 0) l.add(s(R.string.meta_date));
        if ((m & M_OTHER) != 0) l.add(s(R.string.meta_other));
        return l.isEmpty() ? s(R.string.nothing_found) : TextUtils.join(", ", l);
    }

    private void scanSelection() {
        final List<Uri> list = new ArrayList<>(cleanUris);
        bg.execute(() -> {
            int gps = 0, other = 0;
            for (Uri u : list) {
                int m = scanMeta(u);
                if ((m & M_GPS) != 0) gps++;
                if ((m & ~M_GPS) != 0) other++;
            }
            final String info = strf(R.string.scan_summary, list.size(), gps, other);
            runOnUiThread(() -> { cleanScan = info; refreshClean(); });
        });
    }

    private void startClean() {
        if (busy || cleanUris.isEmpty()) return;
        ensureOut(() -> {
            busy = true;
            refreshButtons();
            final List<Uri> list = new ArrayList<>(cleanUris);
            bg.execute(() -> {
                StringBuilder sb = new StringBuilder();
                int ok = 0, fail = 0;
                for (int i = 0; i < list.size(); i++) {
                    final String prog = strf(R.string.working, i + 1, list.size());
                    runOnUiThread(() -> { cleanResult = prog; refreshClean(); });
                    try {
                        sb.append(cleanOne(list.get(i))).append("\n\n");
                        ok++;
                    } catch (Throwable e) {
                        sb.append("✗ ").append(nameOf(list.get(i))).append(" — ").append(msg(e)).append("\n\n");
                        fail++;
                    }
                }
                final String res = strf(R.string.done_n, ok, fail) + "\n\n" + sb.toString().trim();
                runOnUiThread(() -> { busy = false; cleanResult = res; refreshClean(); refreshButtons(); });
            });
        });
    }

    private String cleanOne(Uri src) throws Exception {
        String name = nameOf(src);
        long inSize = sizeOf(src);
        int type = sniff(src);
        if (type == 3) throw new IOException(s(R.string.unsupported));
        int meta = scanMeta(src);
        String base = baseName(name);
        OutFile out = null;
        String outName = null;
        try {
            if (type == 1 && readOrientation(src) <= 1) {
                outName = base + "_clean.jpg";
                out = createOut("image/jpeg", outName);
                try (InputStream is = new BufferedInputStream(getContentResolver().openInputStream(src))) {
                    Strip.jpeg(is, out.os);
                }
            } else if (type == 2) {
                outName = base + "_clean.png";
                out = createOut("image/png", outName);
                try (InputStream is = new BufferedInputStream(getContentResolver().openInputStream(src))) {
                    Strip.png(is, out.os);
                }
            } else {
                Bitmap b = decode(src, 0);
                try {
                    boolean alpha = b.hasAlpha();
                    outName = base + (alpha ? "_clean.png" : "_clean.jpg");
                    out = createOut(alpha ? "image/png" : "image/jpeg", outName);
                    if (!b.compress(alpha ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 95, out.os)) {
                        throw new IOException("compress failed");
                    }
                } finally {
                    b.recycle();
                }
            }
            out.close();
        } catch (Exception e) {
            if (out != null) out.abort();
            throw e;
        }
        return "✓ " + name + "\n" + outName + " · " + size(inSize) + " → " + size(out.size())
                + "\n" + strf(R.string.removed, labels(meta));
    }

    // ------------------------------------------------------------------ convert

    private void startConvert() {
        if (busy || convUris.isEmpty()) return;
        ensureOut(() -> {
            busy = true;
            refreshButtons();
            final List<Uri> list = new ArrayList<>(convUris);
            final int f = fmtIdx, q = quality, side = SIZES[sizeIdx];
            bg.execute(() -> {
                StringBuilder sb = new StringBuilder();
                int ok = 0, fail = 0;
                if (f == 3) {
                    try {
                        sb.append(convertPdf(list, side));
                        ok = 1;
                    } catch (Throwable e) {
                        sb.append("✗ PDF — ").append(msg(e));
                        fail = 1;
                    }
                } else {
                    for (int i = 0; i < list.size(); i++) {
                        final String prog = strf(R.string.working, i + 1, list.size());
                        runOnUiThread(() -> { convResult = prog; refreshConvert(); });
                        try {
                            sb.append(convertOne(list.get(i), f, q, side)).append("\n\n");
                            ok++;
                        } catch (Throwable e) {
                            sb.append("✗ ").append(nameOf(list.get(i))).append(" — ").append(msg(e)).append("\n\n");
                            fail++;
                        }
                    }
                }
                final String res = strf(R.string.done_n, ok, fail) + "\n\n" + sb.toString().trim();
                runOnUiThread(() -> { busy = false; convResult = res; refreshConvert(); refreshButtons(); });
            });
        });
    }

    private String convertOne(Uri src, int f, int q, int maxSide) throws Exception {
        String name = nameOf(src);
        long inSize = sizeOf(src);
        Bitmap b = decode(src, maxSide);
        OutFile out = null;
        String outName = null;
        try {
            Bitmap.CompressFormat cf;
            String mime, ext;
            if (f == 1) {
                cf = Bitmap.CompressFormat.PNG; mime = "image/png"; ext = "png";
            } else if (f == 2) {
                cf = Build.VERSION.SDK_INT >= 30 ? Bitmap.CompressFormat.WEBP_LOSSY : Bitmap.CompressFormat.WEBP;
                mime = "image/webp"; ext = "webp";
            } else {
                cf = Bitmap.CompressFormat.JPEG; mime = "image/jpeg"; ext = "jpg";
                b = flatten(b);
            }
            outName = baseName(name) + "_conv." + ext;
            out = createOut(mime, outName);
            if (!b.compress(cf, q, out.os)) throw new IOException("compress failed");
            out.close();
        } catch (Exception e) {
            if (out != null) out.abort();
            throw e;
        } finally {
            b.recycle();
        }
        long o = out.size();
        String pct = inSize > 0 ? " (" + (o <= inSize ? "−" : "+") + Math.abs(100 - o * 100 / inSize) + "%)" : "";
        return "✓ " + name + "\n" + outName + " · " + size(inSize) + " → " + size(o) + pct;
    }

    private String convertPdf(List<Uri> list, int maxSide) throws Exception {
        int side = (maxSide == 0 || maxSide > 1600) ? 1600 : maxSide;
        PdfDocument doc = new PdfDocument();
        List<Bitmap> keep = new ArrayList<>();
        OutFile out = null;
        long total = 0;
        String outName = "tidybox_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".pdf";
        try {
            int page = 1;
            for (Uri u : list) {
                final String prog = strf(R.string.working, page, list.size());
                runOnUiThread(() -> { convResult = prog; refreshConvert(); });
                Bitmap b = decode(u, side);
                keep.add(b);
                PdfDocument.PageInfo pi = new PdfDocument.PageInfo.Builder(b.getWidth(), b.getHeight(), page++).create();
                PdfDocument.Page p = doc.startPage(pi);
                p.getCanvas().drawColor(Color.WHITE);
                p.getCanvas().drawBitmap(b, 0, 0, null);
                doc.finishPage(p);
                long sz = sizeOf(u);
                if (sz > 0) total += sz;
            }
            out = createOut("application/pdf", outName);
            doc.writeTo(out.os);
            out.close();
        } catch (Exception e) {
            if (out != null) out.abort();
            throw e;
        } finally {
            doc.close();
            for (Bitmap k : keep) k.recycle();
        }
        return "✓ PDF · " + list.size() + "\n" + outName + " · " + size(total) + " → " + size(out.size());
    }

    // ------------------------------------------------------------------ image helpers

    private int sniff(Uri u) throws IOException {
        byte[] h = new byte[12];
        try (InputStream in = getContentResolver().openInputStream(u)) {
            int n = 0;
            while (n < 12) {
                int r = in.read(h, n, 12 - n);
                if (r < 0) break;
                n += r;
            }
            if (n < 4) return 0;
            if ((h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8) return 1;
            if ((h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return 2;
            if (h[0] == 'G' && h[1] == 'I' && h[2] == 'F') return 3;
            return 0;
        }
    }

    private int readOrientation(Uri u) {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            return new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Exception e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    private Bitmap decode(Uri u, int maxSide) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new IOException("not an image");
        int sample = 1;
        if (maxSide > 0) {
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        }
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        Bitmap b;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            b = BitmapFactory.decodeStream(in, null, o);
        }
        if (b == null) throw new IOException("decode failed");
        b = applyOrientation(b, readOrientation(u));
        if (maxSide > 0) {
            int mx = Math.max(b.getWidth(), b.getHeight());
            if (mx > maxSide) {
                float k = maxSide / (float) mx;
                Bitmap sc = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                        Math.max(1, Math.round(b.getHeight() * k)), true);
                if (sc != b) b.recycle();
                b = sc;
            }
        }
        return b;
    }

    private Bitmap applyOrientation(Bitmap b, int orientation) {
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: m.postRotate(90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: m.postRotate(-90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(-90); break;
            default: return b;
        }
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    private Bitmap flatten(Bitmap b) {
        if (!b.hasAlpha()) return b;
        Bitmap o = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(o);
        c.drawColor(Color.WHITE);
        c.drawBitmap(b, 0, 0, null);
        b.recycle();
        return o;
    }

    // ------------------------------------------------------------------ output files (SAF)

    private static final class CountingOutputStream extends FilterOutputStream {
        long count;

        CountingOutputStream(OutputStream out) { super(out); }

        @Override public void write(int b) throws IOException { out.write(b); count++; }

        @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); count += len; }
    }

    private final class OutFile {
        final Uri uri;
        final CountingOutputStream os;

        OutFile(Uri uri, CountingOutputStream os) { this.uri = uri; this.os = os; }

        void close() throws IOException { os.close(); }

        long size() { return os.count; }

        void abort() {
            try { os.close(); } catch (Exception ignored) { }
            try { DocumentsContract.deleteDocument(getContentResolver(), uri); } catch (Exception ignored) { }
        }
    }

    private OutFile createOut(String mime, String name) throws IOException {
        Uri tree = outTree();
        if (tree == null) throw new IOException(s(R.string.no_folder));
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri doc = DocumentsContract.createDocument(getContentResolver(), parent, mime, name);
        if (doc == null) throw new IOException("cannot create file");
        OutputStream os = getContentResolver().openOutputStream(doc, "w");
        if (os == null) {
            try { DocumentsContract.deleteDocument(getContentResolver(), doc); } catch (Exception ignored) { }
            throw new IOException("cannot open file");
        }
        return new OutFile(doc, new CountingOutputStream(new BufferedOutputStream(os, 65536)));
    }

    private String folderName() {
        Uri tree = outTree();
        if (tree == null) return null;
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor c = getContentResolver().query(doc,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) return c.getString(0);
            }
        } catch (Exception ignored) { }
        return tree.getLastPathSegment();
    }

    private String nameOf(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { }
        return "file";
    }

    private long sizeOf(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) { }
        return -1;
    }

    private static String baseName(String n) {
        int i = n.lastIndexOf('.');
        String b = i > 0 ? n.substring(0, i) : n;
        b = b.replace('/', '_').replace('\\', '_').trim();
        return b.isEmpty() ? "image" : b;
    }

    private static String size(long n) {
        if (n < 0) return "?";
        if (n < 1024) return n + " B";
        double v = n / 1024.0;
        if (v < 1024) return String.format(Locale.US, "%.0f KB", v);
        v /= 1024;
        if (v < 1024) return String.format(Locale.US, "%.1f MB", v);
        return String.format(Locale.US, "%.2f GB", v / 1024);
    }

    private static String msg(Throwable e) {
        if (e instanceof OutOfMemoryError) return "out of memory";
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    // ------------------------------------------------------------------ Wi-Fi server

    private static InetAddress findLan() {
        InetAddress best = null;
        int bestScore = -1;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName().toLowerCase(Locale.US);
                int score;
                if (n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap") || n.startsWith("eth")) score = 2;
                else if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun")
                        || n.startsWith("dummy") || n.startsWith("v4-")) continue;
                else score = 1;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress() && score > bestScore) {
                        best = a;
                        bestScore = score;
                    }
                }
            }
        } catch (Exception ignored) { }
        return best;
    }

    private void toggleServer() {
        if (server != null) {
            stopServer();
            refreshShare();
            return;
        }
        final InetAddress a = findLan();
        if (a == null) {
            shareStatus = s(R.string.no_wifi);
            refreshShare();
            return;
        }
        ensureOut(() -> {
            try {
                WebServer w = new WebServer(this);
                w.start(a);
                server = w;
                serverUrl = "http://" + a.getHostAddress() + ":" + w.port();
                serverPin = w.pin();
                serverLog.clear();
                shareStatus = "";
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } catch (Exception e) {
                shareStatus = strf(R.string.server_error, msg(e));
            }
            refreshShare();
        });
    }

    private void stopServer() {
        if (server != null) {
            server.stop();
            server = null;
        }
        serverUrl = "";
        serverPin = "";
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // ------------------------------------------------------------------ view helpers

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable round(int color, int rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    private GradientDrawable strokeRound(int fill, int stroke, int rDp) {
        GradientDrawable g = round(fill, rDp);
        g.setStroke(dp(1), stroke);
        return g;
    }

    private TextView btn(String label, boolean filled) {
        TextView b = text(label, 15, filled ? BG : ACCENT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        b.setBackground(filled ? round(ACCENT, 14) : strokeRound(Color.TRANSPARENT, STROKE, 14));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private void enable(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.4f);
    }

    private LinearLayout.LayoutParams lp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    private View segmented(String[] labels, int sel, IntConsumer cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(round(SURFACE2, 12));
        row.setPadding(dp(3), dp(3), dp(3), dp(3));
        final TextView[] tvs = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView t = text(labels[i], 13, MUTED, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(10), 0, dp(10));
            t.setOnClickListener(v -> {
                styleSegments(tvs, idx);
                cb.accept(idx);
            });
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            tvs[i] = t;
        }
        styleSegments(tvs, sel);
        return row;
    }

    private void styleSegments(TextView[] tvs, int sel) {
        for (int i = 0; i < tvs.length; i++) {
            boolean on = i == sel;
            tvs[i].setTextColor(on ? BG : MUTED);
            tvs[i].setBackground(on ? round(ACCENT, 10) : null);
        }
    }
}
