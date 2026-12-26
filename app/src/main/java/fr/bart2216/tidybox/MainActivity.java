package fr.bart2216.tidybox;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.os.ParcelFileDescriptor;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.widget.EditText;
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
import java.io.FileInputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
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

import org.json.JSONArray;
import org.json.JSONObject;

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
    private static final int[] IDLE_MIN = {0, 5, 15, 30};
    private static final int TABS = 4;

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
    private int fmtIdx = 0, quality = 80, sizeIdx = 0, idleIdx = 2;
    private String cleanDetail = "";
    private boolean detailOpen = true;
    private Bitmap qrBitmap;
    private WebServer server;
    private String serverUrl = "", serverPin = "";
    private final ArrayDeque<String> serverLog = new ArrayDeque<>();

    // views
    private FrameLayout content;
    private View[] tabViews = new View[TABS];
    private ImageView[] navIcons = new ImageView[TABS];
    private TextView[] navLabels = new TextView[TABS];
    private TextView folderValue;
    private TextView cleanInfoTv, cleanResultTv, cleanBtn, cleanDetailTv, cleanDetailBtn;
    private EditText customEt, renameEt;
    private TextView historyTv, expiryNote;
    private ImageView qrView;
    private final TextView[] statVals = new TextView[7];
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
        idleIdx = Math.max(0, Math.min(IDLE_MIN.length - 1, prefs.getInt("idle", 2)));
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(SURFACE);
        getWindow().getDecorView().setBackgroundColor(BG);
        buildUi();
        if (savedInstanceState == null) handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** « Partager vers Tidybox » (ACTION_SEND / SEND_MULTIPLE) and shortcut / widget tab requests. */
    @SuppressWarnings("deprecation")
    private void handleIntent(Intent it) {
        if (it == null) return;
        String act = it.getAction();
        if (Intent.ACTION_SEND.equals(act) || Intent.ACTION_SEND_MULTIPLE.equals(act)) {
            List<Uri> uris = new ArrayList<>();
            try {
                Uri one = it.getParcelableExtra(Intent.EXTRA_STREAM);
                if (one != null) uris.add(one);
                ArrayList<Uri> many = it.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (many != null) uris.addAll(many);
            } catch (Exception ignored) { }
            ClipData cd = it.getClipData();
            if (uris.isEmpty() && cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) if (cd.getItemAt(i).getUri() != null) uris.add(cd.getItemAt(i).getUri());
            }
            it.setAction(null);
            if (!uris.isEmpty()) askAction(uris);
        } else if ("fr.bart2216.tidybox.OPEN_TAB".equals(act)) {
            String t = it.getStringExtra("tab");
            it.setAction(null);
            if ("convert".equals(t)) showTab(1);
            else if ("share".equals(t)) showTab(2);
            else if ("stats".equals(t)) showTab(3);
            else showTab(0);
        }
    }

    private void askAction(final List<Uri> uris) {
        final String[] items = {s(R.string.act_clean), s(R.string.act_convert), s(R.string.act_share)};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(strf(R.string.share_to_title, uris.size()))
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        cleanUris.clear();
                        cleanUris.addAll(uris);
                        cleanScan = "";
                        cleanDetail = "";
                        cleanResult = "";
                        refreshClean();
                        refreshButtons();
                        scanSelection();
                        showTab(0);
                    } else if (which == 1) {
                        List<Uri> imgs = new ArrayList<>();
                        for (Uri u : uris) {
                            String mt = getContentResolver().getType(u);
                            if (mt == null || mt.startsWith("image/")) imgs.add(u);
                        }
                        if (imgs.isEmpty()) {
                            Toast.makeText(this, s(R.string.no_image), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        convUris.clear();
                        convUris.addAll(imgs);
                        convResult = "";
                        refreshConvert();
                        refreshButtons();
                        showTab(1);
                    } else {
                        synchronized (shareItems) {
                            for (Uri u : uris) {
                                boolean dup = false;
                                for (WebServer.Item e : shareItems) if (e.uri.equals(u)) dup = true;
                                if (!dup) shareItems.add(new WebServer.Item(u, nameOf(u), sizeOf(u)));
                            }
                        }
                        refreshShare();
                        showTab(2);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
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

    @Override
    public void transfer(final String dir, final String name, final long size, final String client) {
        addStat("st_tx_files", 1);
        addStat("st_tx_bytes", Math.max(0, size));
        synchronized (prefs) {
            try {
                JSONArray old = new JSONArray(prefs.getString("hist", "[]"));
                JSONArray n = new JSONArray();
                JSONObject o = new JSONObject();
                o.put("t", System.currentTimeMillis());
                o.put("d", dir);
                o.put("n", name);
                o.put("s", size);
                o.put("c", client);
                n.put(o);
                for (int i = 0; i < old.length() && i < 49; i++) n.put(old.get(i));
                prefs.edit().putString("hist", n.toString()).apply();
            } catch (Exception ignored) { }
        }
        runOnUiThread(() -> { refreshShare(); refreshStats(); });
    }

    @Override
    public void expired(final int minutes) {
        runOnUiThread(() -> {
            if (server == null) return;
            stopServer();
            shareStatus = strf(R.string.server_expired, minutes);
            refreshShare();
        });
    }

    @Override
    public void qrUsed() {
        runOnUiThread(() -> {
            if (server == null) return;
            server.newQrToken();
            drawQr();
        });
    }

    private synchronized void addStat(String key, long v) {
        prefs.edit().putLong(key, prefs.getLong(key, 0) + v).apply();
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
        tabViews[3] = scroll(buildStatsTab());
        for (View v : tabViews) content.addView(v, new FrameLayout.LayoutParams(-1, -1));
        page.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        page.addView(buildNav());

        setContentView(page);
        showTab(tab);
        refreshFolder();
        refreshClean();
        refreshConvert();
        refreshShare();
        refreshStats();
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
        int[] icons = {R.drawable.ic_shield, R.drawable.ic_convert, R.drawable.ic_wifi, R.drawable.ic_stats};
        int[] labels = {R.string.tab_clean, R.string.tab_convert, R.string.tab_share, R.string.tab_stats};
        for (int i = 0; i < TABS; i++) {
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
        for (int i = 0; i < TABS; i++) {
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
        TextView pick = btn(s(R.string.choose_media), false);
        pick.setOnClickListener(v -> pick(RC_CLEAN, 2));
        c.addView(pick, lp(0, 16, 0, 0));
        cleanInfoTv = text("", 13, MUTED, false);
        c.addView(cleanInfoTv, lp(0, 10, 0, 0));
        cleanDetailBtn = text("", 13, ACCENT, true);
        cleanDetailBtn.setPadding(0, dp(8), 0, dp(8));
        cleanDetailBtn.setOnClickListener(v -> { detailOpen = !detailOpen; refreshClean(); });
        c.addView(cleanDetailBtn);
        cleanDetailTv = text("", 12, TEXT, false);
        cleanDetailTv.setPadding(dp(12), dp(10), dp(12), dp(10));
        cleanDetailTv.setBackground(round(SURFACE2, 12));
        cleanDetailTv.setTextIsSelectable(true);
        c.addView(cleanDetailTv);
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
        pick.setOnClickListener(v -> pick(RC_CONV, 1));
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
        c.addView(text(s(R.string.custom_size), 13, MUTED, true), lp(0, 14, 0, 6));
        customEt = input(s(R.string.custom_size_hint), "0123456789xX×*");
        c.addView(customEt);
        c.addView(text(s(R.string.custom_size_help), 12, MUTED, false), lp(0, 4, 0, 0));
        c.addView(text(s(R.string.rename_label), 13, MUTED, true), lp(0, 14, 0, 6));
        renameEt = input(s(R.string.rename_hint), null);
        c.addView(renameEt);
        c.addView(text(s(R.string.rename_help), 12, MUTED, false), lp(0, 4, 0, 0));
        c.addView(text(s(R.string.pdf_hint), 12, MUTED, false), lp(0, 10, 0, 0));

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
        pick.setOnClickListener(v -> pick(RC_SHARE, 0));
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
        c.addView(text(s(R.string.idle_label), 13, MUTED, true), lp(0, 16, 0, 6));
        String[] il = new String[IDLE_MIN.length];
        for (int i = 0; i < il.length; i++) il[i] = IDLE_MIN[i] == 0 ? s(R.string.idle_off) : strf(R.string.idle_min, IDLE_MIN[i]);
        c.addView(segmented(il, idleIdx, i -> {
            idleIdx = i;
            prefs.edit().putInt("idle", i).apply();
        }));
        c.addView(text(s(R.string.idle_hint), 12, MUTED, false), lp(0, 4, 0, 0));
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
        sb.addView(text(s(R.string.qr_label), 13, MUTED, true), lp(0, 16, 0, 0));
        qrView = new ImageView(this);
        qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrView.setBackgroundColor(Color.WHITE);
        qrView.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(dp(220), dp(220));
        qp.topMargin = dp(8);
        sb.addView(qrView, qp);
        sb.addView(text(s(R.string.qr_note), 12, MUTED, false), lp(0, 6, 0, 0));
        sb.addView(text(s(R.string.keep_open), 12, MUTED, false), lp(0, 12, 0, 0));
        logTv = text("", 13, TEXT, false);
        sb.addView(logTv, lp(0, 12, 0, 0));
        serverBox = sb;
        t.addView(sb, lp(0, 12, 0, 0));

        LinearLayout hc = card();
        hc.addView(text(s(R.string.history_title), 16, TEXT, true));
        historyTv = text("", 12, TEXT, false);
        hc.addView(historyTv, lp(0, 8, 0, 0));
        TextView hclr = btn(s(R.string.history_clear), false);
        hclr.setOnClickListener(v -> {
            synchronized (prefs) { prefs.edit().remove("hist").apply(); }
            refreshShare();
        });
        hc.addView(hclr, lp(0, 12, 0, 0));
        t.addView(hc, lp(0, 12, 0, 0));
        return t;
    }

    private View buildStatsTab() {
        LinearLayout t = tabRoot();
        LinearLayout c = card();
        c.addView(text(s(R.string.stats_title), 20, TEXT, true));
        c.addView(text(s(R.string.stats_desc), 14, MUTED, false), lp(0, 6, 0, 10));
        int[] labels = {R.string.stat_cleaned, R.string.stat_removed, R.string.stat_converted, R.string.stat_saved,
                R.string.stat_transfers, R.string.stat_transferred, R.string.stat_total};
        for (int i = 0; i < labels.length; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, dp(10));
            TextView l = text(s(labels[i]), 14, MUTED, false);
            row.addView(l, new LinearLayout.LayoutParams(0, -2, 1f));
            boolean last = i == labels.length - 1;
            statVals[i] = text("", last ? 20 : 16, last ? ACCENT : TEXT, true);
            row.addView(statVals[i]);
            c.addView(row);
        }
        TextView reset = btn(s(R.string.stats_reset), false);
        reset.setOnClickListener(v -> {
            prefs.edit().remove("st_clean_files").remove("st_clean_bytes").remove("st_conv_files")
                    .remove("st_conv_saved").remove("st_tx_files").remove("st_tx_bytes").apply();
            refreshStats();
        });
        c.addView(reset, lp(0, 12, 0, 0));
        t.addView(c);
        return t;
    }

    private EditText input(String hint, String digits) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(MUTED);
        e.setTextColor(TEXT);
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setBackground(strokeRound(SURFACE2, STROKE, 12));
        if (digits != null) e.setKeyListener(DigitsKeyListener.getInstance(digits));
        else e.setInputType(InputType.TYPE_CLASS_TEXT);
        return e;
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
        boolean hasDetail = !cleanDetail.isEmpty();
        cleanDetailBtn.setText(s(detailOpen ? R.string.details_hide : R.string.details_show));
        cleanDetailBtn.setVisibility(hasDetail ? View.VISIBLE : View.GONE);
        cleanDetailTv.setText(cleanDetail);
        cleanDetailTv.setVisibility(hasDetail && detailOpen ? View.VISIBLE : View.GONE);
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
        refreshHistory();
    }

    private void drawQr() {
        if (qrView == null) return;
        if (server == null) {
            qrView.setImageDrawable(null);
            if (qrBitmap != null) { qrBitmap.recycle(); qrBitmap = null; }
            return;
        }
        try {
            boolean[][] m = Qr.encode(server.qrUrl());
            int n = m.length, quiet = 2, scale = 10, dim = (n + quiet * 2) * scale;
            Bitmap b = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.WHITE);
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    if (!m[y][x]) continue;
                    for (int dy = 0; dy < scale; dy++) {
                        for (int dx = 0; dx < scale; dx++) b.setPixel((x + quiet) * scale + dx, (y + quiet) * scale + dy, Color.BLACK);
                    }
                }
            }
            Bitmap old = qrBitmap;
            qrBitmap = b;
            qrView.setImageBitmap(b);
            if (old != null) old.recycle();
        } catch (Exception ignored) {
            qrView.setImageDrawable(null);
        }
    }

    private static final java.text.SimpleDateFormat HIST_FMT = new java.text.SimpleDateFormat("dd/MM HH:mm", Locale.US);

    private void refreshHistory() {
        if (historyTv == null) return;
        StringBuilder sb = new StringBuilder();
        synchronized (prefs) {
            try {
                JSONArray a = new JSONArray(prefs.getString("hist", "[]"));
                for (int i = 0; i < a.length() && i < 12; i++) {
                    JSONObject o = a.getJSONObject(i);
                    boolean in = "up".equals(o.optString("d"));
                    sb.append(HIST_FMT.format(new Date(o.optLong("t")))).append(" · ")
                            .append(in ? "↓ " + s(R.string.hist_in) : "↑ " + s(R.string.hist_out)).append(" · ")
                            .append(o.optString("n")).append(" · ").append(size(o.optLong("s", -1)))
                            .append(" · ").append(o.optString("c")).append("\n");
                }
            } catch (Exception ignored) { }
        }
        historyTv.setText(sb.length() == 0 ? s(R.string.history_empty) : sb.toString().trim());
    }

    private void refreshStats() {
        if (statVals[0] == null) return;
        long cf = prefs.getLong("st_clean_files", 0), cb = prefs.getLong("st_clean_bytes", 0);
        long vf = prefs.getLong("st_conv_files", 0), vb = prefs.getLong("st_conv_saved", 0);
        long tf = prefs.getLong("st_tx_files", 0), tb = prefs.getLong("st_tx_bytes", 0);
        statVals[0].setText(String.valueOf(cf));
        statVals[1].setText(size(cb));
        statVals[2].setText(String.valueOf(vf));
        statVals[3].setText(size(vb));
        statVals[4].setText(String.valueOf(tf));
        statVals[5].setText(size(tb));
        statVals[6].setText(size(cb + vb));
    }

    private void refreshButtons() {
        if (cleanBtn != null) enable(cleanBtn, !busy && !cleanUris.isEmpty());
        if (convBtn != null) enable(convBtn, !busy && !convUris.isEmpty());
    }

    // ------------------------------------------------------------------ picking

    /** kind: 0 = any file, 1 = images, 2 = images and videos. */
    private void pick(int req, int kind) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (kind == 1) {
            i.setType("image/*");
        } else if (kind == 2) {
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        } else {
            i.setType("*/*");
        }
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
            cleanDetail = "";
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

    /** Metadata found in one file: a bit mask by category plus readable "label: value" lines. */
    private static final class Meta {
        int mask;
        final List<String> lines = new ArrayList<>();

        void add(int bit, String label, String value) {
            mask |= bit;
            lines.add(label + ": " + value);
        }
    }

    private Meta scanMeta(Uri u, int type) {
        Meta m = new Meta();
        if (type == 4) {
            try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(u, "r")) {
                for (Mp4.Found f : Mp4.scan(new ChanSrc(new FileInputStream(pfd.getFileDescriptor()).getChannel()))) {
                    int bit = f.kind.equals("GPS") ? M_GPS : f.kind.equals("CAMERA") ? M_CAM : f.kind.equals("DATE") ? M_DATE : M_OTHER;
                    String label = f.kind.equals("GPS") ? s(R.string.lbl_gps) : f.label;
                    if (f.label.equals("Make")) label = s(R.string.lbl_make);
                    else if (f.label.equals("Model")) label = s(R.string.lbl_model);
                    else if (f.label.equals("Date") || f.label.equals("creation_time")) label = s(R.string.lbl_date);
                    else if (f.label.equals("Software")) label = s(R.string.lbl_software);
                    else if (f.label.equals("Comment")) label = s(R.string.lbl_comment);
                    else if (f.label.equals("Description")) label = s(R.string.lbl_description);
                    m.add(bit, label, f.value);
                }
            } catch (Exception ignored) { }
            return m;
        }
        try (InputStream in = getContentResolver().openInputStream(u)) {
            ExifInterface e = new ExifInterface(in);
            float[] ll = new float[2];
            if (e.getLatLong(ll)) {
                m.add(M_GPS, s(R.string.lbl_gps), String.format(Locale.US, "%.5f, %.5f", ll[0], ll[1]));
            }
            String mk = e.getAttribute(ExifInterface.TAG_MAKE), md = e.getAttribute(ExifInterface.TAG_MODEL);
            if (mk != null) m.add(M_CAM, s(R.string.lbl_make), mk.trim());
            if (md != null) m.add(M_CAM, s(R.string.lbl_model), md.trim());
            String dt = e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (dt == null) dt = e.getAttribute(ExifInterface.TAG_DATETIME);
            if (dt != null) m.add(M_DATE, s(R.string.lbl_date), dt.trim());
            String v;
            if ((v = e.getAttribute(ExifInterface.TAG_SOFTWARE)) != null) m.add(M_OTHER, s(R.string.lbl_software), v.trim());
            if ((v = e.getAttribute(ExifInterface.TAG_ARTIST)) != null) m.add(M_OTHER, s(R.string.lbl_artist), v.trim());
            if ((v = e.getAttribute(ExifInterface.TAG_COPYRIGHT)) != null) m.add(M_OTHER, s(R.string.lbl_copyright), v.trim());
            if ((v = e.getAttribute(ExifInterface.TAG_USER_COMMENT)) != null) m.add(M_OTHER, s(R.string.lbl_comment), v.trim());
            if ((v = e.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)) != null) m.add(M_OTHER, s(R.string.lbl_description), v.trim());
            if ((v = e.getAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID)) != null) m.add(M_OTHER, s(R.string.lbl_id), v.trim());
            if (e.hasThumbnail()) {
                byte[] th = e.getThumbnail();
                m.add(M_OTHER, s(R.string.lbl_thumb), th == null ? "" : size(th.length));
            }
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

    /** Scans the selection and builds the before / after preview (readable detail, not just a count). */
    private void scanSelection() {
        final List<Uri> list = new ArrayList<>(cleanUris);
        bg.execute(() -> {
            int gps = 0, other = 0;
            StringBuilder det = new StringBuilder();
            int shown = 0;
            for (Uri u : list) {
                int type;
                try { type = sniff(u); } catch (IOException e) { type = 0; }
                Meta m = scanMeta(u, type);
                if ((m.mask & M_GPS) != 0) gps++;
                if ((m.mask & ~M_GPS) != 0) other++;
                if (shown < 12) {
                    shown++;
                    det.append("▸ ").append(nameOf(u)).append("\n");
                    det.append("   ").append(s(R.string.detail_before)).append(":");
                    if (m.lines.isEmpty()) det.append(" ").append(s(R.string.nothing_found));
                    for (String l : m.lines) det.append("\n     • ").append(l);
                    det.append("\n   ").append(s(R.string.detail_after)).append(": ")
                            .append(s(R.string.detail_after_none)).append("\n\n");
                }
            }
            if (list.size() > shown) det.append(strf(R.string.detail_more, list.size() - shown));
            final String info = strf(R.string.scan_summary, list.size(), gps, other);
            final String detail = det.toString().trim();
            runOnUiThread(() -> { cleanScan = info; cleanDetail = detail; refreshClean(); });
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
                long removedTotal = 0;
                for (int i = 0; i < list.size(); i++) {
                    final String prog = strf(R.string.working, i + 1, list.size());
                    runOnUiThread(() -> { cleanResult = prog; refreshClean(); });
                    try {
                        long[] removed = new long[1];
                        sb.append(cleanOne(list.get(i), removed)).append("\n\n");
                        removedTotal += removed[0];
                        ok++;
                    } catch (Throwable e) {
                        sb.append("✗ ").append(nameOf(list.get(i))).append(" — ").append(msg(e)).append("\n\n");
                        fail++;
                    }
                }
                addStat("st_clean_files", ok);
                addStat("st_clean_bytes", removedTotal);
                final String res = strf(R.string.report_clean, ok, size(removedTotal), fail) + "\n\n" + sb.toString().trim();
                runOnUiThread(() -> { busy = false; cleanResult = res; refreshClean(); refreshButtons(); refreshStats(); });
            });
        });
    }

    private String cleanOne(Uri src, long[] removedOut) throws Exception {
        String name = nameOf(src);
        long inSize = sizeOf(src);
        int type = sniff(src);
        if (type == 3) throw new IOException(s(R.string.unsupported));
        int meta = scanMeta(src, type).mask;
        String base = baseName(name);
        OutFile out = null;
        String outName = null;
        long removed = -1;
        boolean lossless = true;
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
            } else if (type == 4) {
                String ext = extOf(name, "mp4");
                outName = base + "_clean." + ext;
                out = createOut(ext.equals("mov") ? "video/quicktime" : "video/mp4", outName);
                try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(src, "r")) {
                    removed = Mp4.strip(new ChanSrc(new FileInputStream(pfd.getFileDescriptor()).getChannel()), out.os);
                }
            } else {
                lossless = false;
                Bitmap b = decode(src, 0, 0);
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
        if (removed < 0) removed = lossless ? Math.max(0, inSize - out.size()) : 0;
        removedOut[0] = removed;
        return "✓ " + name + (type == 4 ? " (" + s(R.string.video_ok) + ")" : "") + "\n" + outName + " · "
                + size(inSize) + " → " + size(out.size())
                + "\n" + strf(R.string.removed, labels(meta))
                + (lossless ? " · " + size(removed) : "\n" + s(R.string.reencoded));
    }

    private static String extOf(String n, String def) {
        int i = n.lastIndexOf('.');
        if (i > 0 && i < n.length() - 1) {
            String e = n.substring(i + 1).toLowerCase(Locale.US);
            if (e.equals("mov") || e.equals("mp4") || e.equals("m4v") || e.equals("3gp")) return e;
        }
        return def;
    }

    /** Random access over a ParcelFileDescriptor channel, for the MP4 code. */
    private static final class ChanSrc implements Mp4.Src {
        private final FileChannel ch;

        ChanSrc(FileChannel ch) { this.ch = ch; }

        @Override public long length() throws IOException { return ch.size(); }

        @Override public void readAt(long pos, byte[] b, int off, int len) throws IOException {
            ByteBuffer bb = ByteBuffer.wrap(b, off, len);
            long p = pos;
            while (bb.hasRemaining()) {
                int n = ch.read(bb, p);
                if (n < 0) throw new EOFException();
                p += n;
            }
        }
    }

    // ------------------------------------------------------------------ convert

    /** Parses "1000" (longest side) or "1280x720" (fit inside). Returns null if empty, throws if invalid. */
    private static int[] parseCustom(String raw) {
        String t = raw == null ? "" : raw.trim().toLowerCase(Locale.US).replace('×', 'x').replace('*', 'x');
        if (t.isEmpty()) return null;
        try {
            int w, h;
            if (t.contains("x")) {
                String[] p = t.split("x");
                if (p.length != 2) throw new NumberFormatException();
                w = Integer.parseInt(p[0]);
                h = Integer.parseInt(p[1]);
            } else {
                w = h = Integer.parseInt(t);
            }
            if (w < 1 || h < 1 || w > 20000 || h > 20000) throw new NumberFormatException();
            return new int[]{w, h};
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("size");
        }
    }

    private static String gain(long in, long out) {
        if (in <= 0) return "";
        double g = (1.0 - (double) out / in) * 100.0;
        return String.format(Locale.US, "%s%.1f%%", g >= 0 ? "−" : "+", Math.abs(g));
    }

    /** IMG_### → IMG_007 ; {name} = original base name ; no # → pattern_001. Returns null for an empty pattern. */
    private static String patternName(String pattern, String origBase, int idx, int total) {
        String p = pattern == null ? "" : pattern.trim();
        if (p.isEmpty()) return null;
        p = p.replace("{name}", origBase);
        int a = p.indexOf('#');
        String num;
        if (a >= 0) {
            int z = a;
            while (z < p.length() && p.charAt(z) == '#') z++;
            int width = z - a;
            num = String.format(Locale.US, "%0" + width + "d", idx);
            p = p.substring(0, a) + num + p.substring(z);
        } else {
            int width = Math.max(3, String.valueOf(total).length());
            p = p + "_" + String.format(Locale.US, "%0" + width + "d", idx);
        }
        p = p.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (p.startsWith(".")) p = p.substring(1);
        if (p.length() > 100) p = p.substring(0, 100);
        return p.isEmpty() ? null : p;
    }

    private void startConvert() {
        if (busy || convUris.isEmpty()) return;
        final int[] custom;
        try {
            custom = parseCustom(customEt.getText().toString());
        } catch (IllegalArgumentException e) {
            Toast.makeText(this, s(R.string.custom_size_invalid), Toast.LENGTH_SHORT).show();
            return;
        }
        final int[] box = custom != null ? custom : new int[]{SIZES[sizeIdx], SIZES[sizeIdx]};
        final String pattern = renameEt.getText().toString();
        ensureOut(() -> {
            busy = true;
            refreshButtons();
            final List<Uri> list = new ArrayList<>(convUris);
            final int f = fmtIdx, q = quality;
            bg.execute(() -> {
                StringBuilder sb = new StringBuilder();
                int ok = 0, fail = 0;
                long totalIn = 0, totalOut = 0;
                if (f == 3) {
                    try {
                        long[] io = new long[2];
                        sb.append(convertPdf(list, box, pattern, io));
                        totalIn = io[0];
                        totalOut = io[1];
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
                            long[] io = new long[2];
                            sb.append(convertOne(list.get(i), f, q, box, pattern, i + 1, list.size(), io)).append("\n\n");
                            totalIn += Math.max(0, io[0]);
                            totalOut += io[1];
                            ok++;
                        } catch (Throwable e) {
                            sb.append("✗ ").append(nameOf(list.get(i))).append(" — ").append(msg(e)).append("\n\n");
                            fail++;
                        }
                    }
                }
                addStat("st_conv_files", ok);
                addStat("st_conv_saved", Math.max(0, totalIn - totalOut));
                String head = strf(R.string.done_n, ok, fail);
                if (ok > 0 && totalIn > 0) head += "\n" + strf(R.string.conv_total, size(totalIn), size(totalOut), gain(totalIn, totalOut));
                final String res = head + "\n\n" + sb.toString().trim();
                runOnUiThread(() -> { busy = false; convResult = res; refreshConvert(); refreshButtons(); refreshStats(); });
            });
        });
    }

    private String convertOne(Uri src, int f, int q, int[] box, String pattern, int idx, int total, long[] io) throws Exception {
        String name = nameOf(src);
        long inSize = sizeOf(src);
        Bitmap b = decode(src, box[0], box[1]);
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
            String pn = patternName(pattern, baseName(name), idx, total);
            outName = (pn != null ? pn : baseName(name) + "_conv") + "." + ext;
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
        io[0] = inSize;
        io[1] = o;
        return "✓ " + name + "\n" + outName + " · " + size(inSize) + " → " + size(o)
                + (inSize > 0 ? "  (" + gain(inSize, o) + ")" : "");
    }

    private String convertPdf(List<Uri> list, int[] box, String pattern, long[] io) throws Exception {
        int bw = box[0] == 0 || box[0] > 1600 ? 1600 : box[0];
        int bh = box[1] == 0 || box[1] > 1600 ? 1600 : box[1];
        PdfDocument doc = new PdfDocument();
        List<Bitmap> keep = new ArrayList<>();
        OutFile out = null;
        long total = 0;
        String pn = patternName(pattern, "tidybox", 1, 1);
        String outName = (pn != null ? pn : "tidybox_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date())) + ".pdf";
        if (pn != null && pattern.indexOf('#') < 0) outName = pattern.trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_") + ".pdf";
        try {
            int page = 1;
            for (Uri u : list) {
                final String prog = strf(R.string.working, page, list.size());
                runOnUiThread(() -> { convResult = prog; refreshConvert(); });
                Bitmap b = decode(u, bw, bh);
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
        io[0] = total;
        io[1] = out.size();
        return "✓ PDF · " + list.size() + "\n" + outName + " · " + size(total) + " → " + size(out.size())
                + (total > 0 ? "  (" + gain(total, out.size()) + ")" : "");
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
            if (Mp4.isVideoHeader(h, n)) return 4;
            if (Mp4.isHeifHeader(h, n)) return 5;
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

    /** Decodes the image, applies its EXIF rotation and fits it inside maxW x maxH (never upscales; 0 = no limit). */
    private Bitmap decode(Uri u, int maxW, int maxH) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        if (o.outWidth <= 0 || o.outHeight <= 0) {
            if (sniff(u) == 5 && Build.VERSION.SDK_INT < 28) throw new IOException(s(R.string.heic_unsupported));
            throw new IOException("not an image");
        }
        int orient = readOrientation(u);
        boolean swap = orient >= ExifInterface.ORIENTATION_TRANSPOSE && orient <= ExifInterface.ORIENTATION_ROTATE_270;
        int w = swap ? o.outHeight : o.outWidth, h = swap ? o.outWidth : o.outHeight;
        int sample = 1;
        if (maxW > 0 && maxH > 0) {
            double k = Math.min(1.0, Math.min(maxW / (double) w, maxH / (double) h));
            int tw = Math.max(1, (int) Math.round(w * k)), th = Math.max(1, (int) Math.round(h * k));
            while (w / (sample * 2) >= tw && h / (sample * 2) >= th) sample *= 2;
        }
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        Bitmap b;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            b = BitmapFactory.decodeStream(in, null, o);
        }
        if (b == null) throw new IOException("decode failed");
        b = applyOrientation(b, orient);
        if (maxW > 0 && maxH > 0) {
            double k = Math.min(1.0, Math.min(maxW / (double) b.getWidth(), maxH / (double) b.getHeight()));
            if (k < 1.0) {
                Bitmap sc = Bitmap.createScaledBitmap(b, Math.max(1, (int) Math.round(b.getWidth() * k)),
                        Math.max(1, (int) Math.round(b.getHeight() * k)), true);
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
                w.start(a, IDLE_MIN[idleIdx] * 60000L);
                server = w;
                serverUrl = "http://" + a.getHostAddress() + ":" + w.port();
                serverPin = w.pin();
                serverLog.clear();
                shareStatus = "";
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                drawQr();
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
        drawQr();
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
