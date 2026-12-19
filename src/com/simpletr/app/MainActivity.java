package com.simpletr.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

public class MainActivity extends Activity implements View.OnClickListener, DialogInterface.OnClickListener, EnvManager.StateObserver {
    private static final int REQ_PICK = 1;
    private static final int REQ_PERM = 2;
    private static final int REQ_ALLFILES = 3;

    private static final int D_ADD = 1;
    private static final int D_DELETE = 2;
    private static final int D_PASTE = 3;
    private static final int D_PERM = 4;
    private static final int D_CLEAN = 5;
    private static final int D_URL = 6;
    private static final int D_DUP = 7;

    private static final long MAX_SIZE = 10L * 1024 * 1024;

    private LinearLayout list;
    private LinearLayout sessionsBox;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String sessionsSig = null;
    private final Map<Integer, TextView[]> sessionRows = new HashMap<>();
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshSessions(false);
            ui.postDelayed(this, 1000);
        }
    };
    private LinearLayout permBanner;
    private LinearLayout envStatusCard;
    private TextView envStatusLabel;
    private TextView envPercentCounter;
    private TextView progressBarFill;
    private LinearLayout progressTrack;
    private TextView envBadge;
    private Button updBtn;
    private int dialogKind;
    private String pendingPath;
    private EditText pasteName;
    private EditText pasteBody;
    private EditText urlLink;
    private EditText urlName;

    private File dir() {
        File d = new File(getFilesDir(), "scripts");
        d.mkdirs();
        return d;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L10n.refresh();
        getWindow().getDecorView().setLayoutDirection(L10n.AR ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        getWindow().setStatusBarColor(Ui.SURFACE);
        getWindow().setNavigationBarColor(Ui.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        // الشريط العلوي
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Ui.SURFACE);
        header.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));

        android.text.SpannableString brand = new android.text.SpannableString("simpleTR");
        brand.setSpan(new android.text.style.ForegroundColorSpan(Ui.GREEN), 6, 8, 0);
        TextView appTitle = Ui.text(this, "simpleTR", 21f, Ui.TEXT, true);
        appTitle.setText(brand);
        appTitle.setTextDirection(View.TEXT_DIRECTION_LTR);
        appTitle.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        // ضغطة مطوّلة على اسم التطبيق: تحقق يدوي من تحديث التطبيق نفسه (من GitHub)
        appTitle.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                toast(L10n.t("toast_checking_update"));
                UpdateChecker.check(MainActivity.this, false);
                return true;
            }
        });
        header.addView(appTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout envActions = new LinearLayout(this);
        envActions.setOrientation(LinearLayout.HORIZONTAL);
        envActions.setGravity(Gravity.CENTER_VERTICAL);

        Button cleanBtn = Ui.button(this, L10n.t("btn_clean"), Ui.CARD, Ui.RED, Ui.R_SM);
        cleanBtn.setTextSize(11.5f);
        cleanBtn.setMinHeight(Ui.dp(this, 32));
        cleanBtn.setMinimumHeight(Ui.dp(this, 32));
        cleanBtn.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        cleanBtn.setTag("clean");
        cleanBtn.setOnClickListener(this);
        envActions.addView(cleanBtn);

        updBtn = Ui.button(this, L10n.t("btn_update_env"), Ui.CARD, Ui.TEXT, Ui.R_SM);
        updBtn.setTextSize(11.5f);
        updBtn.setMinHeight(Ui.dp(this, 32));
        updBtn.setMinimumHeight(Ui.dp(this, 32));
        updBtn.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        updBtn.setTag("update");
        updBtn.setOnClickListener(this);
        LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        updLp.setMarginStart(Ui.dp(this, 6));
        envActions.addView(updBtn, updLp);

        envBadge = Ui.text(this, L10n.t("badge_setup_short"), 11.5f, Ui.BG, true);
        envBadge.setPadding(Ui.dp(this, 11), Ui.dp(this, 6), Ui.dp(this, 11), Ui.dp(this, 6));
        envBadge.setTag("setup");
        envBadge.setOnClickListener(this);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginStart(Ui.dp(this, 6));
        envActions.addView(envBadge, badgeLp);

        header.addView(envActions);
        root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // بطاقة النسبة المئوية الرقمية الرئيسية في القائمة
        envStatusCard = new LinearLayout(this);
        envStatusCard.setOrientation(LinearLayout.VERTICAL);
        envStatusCard.setBackground(Ui.cardBox(this, Ui.CARD, Ui.CARD_BORDER, Ui.R_MD));
        envStatusCard.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        Ui.elevate(this, envStatusCard, 2);
        envStatusCard.setTag("setup");
        envStatusCard.setOnClickListener(this);

        LinearLayout statusTopRow = new LinearLayout(this);
        statusTopRow.setOrientation(LinearLayout.HORIZONTAL);
        statusTopRow.setGravity(Gravity.CENTER_VERTICAL);

        envStatusLabel = Ui.text(this, L10n.t("env_status_label"), 13f, Ui.TEXT, true);
        envStatusLabel.setSingleLine(true);
        envStatusLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        envStatusLabel.setTextDirection(L10n.AR ? View.TEXT_DIRECTION_RTL : View.TEXT_DIRECTION_LTR);
        envStatusLabel.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        statusTopRow.addView(envStatusLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        envPercentCounter = Ui.text(this, "0%", 15f, Ui.GREEN, true);
        envPercentCounter.setTextDirection(View.TEXT_DIRECTION_LTR);
        statusTopRow.addView(envPercentCounter);
        envStatusCard.addView(statusTopRow);

        progressTrack = new LinearLayout(this);
        progressTrack.setOrientation(LinearLayout.HORIZONTAL);
        progressTrack.setBackgroundColor(Ui.BG);
        progressBarFill = new TextView(this);
        progressBarFill.setBackgroundColor(Ui.GREEN);
        progressTrack.addView(progressBarFill, new LinearLayout.LayoutParams(0, Ui.dp(this, 5), 0f));
        TextView progressRem = new TextView(this);
        progressTrack.addView(progressRem, new LinearLayout.LayoutParams(0, Ui.dp(this, 5), 1f));
        LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 5));
        ptLp.topMargin = Ui.dp(this, 8);
        envStatusCard.addView(progressTrack, ptLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), 0);
        root.addView(envStatusCard, cardLp);

        // شريط طلب الصلاحية
        permBanner = new LinearLayout(this);
        permBanner.setOrientation(LinearLayout.HORIZONTAL);
        permBanner.setGravity(Gravity.CENTER_VERTICAL);
        permBanner.setBackground(Ui.cardBox(this, Ui.RED_SOFT, Ui.RED, Ui.R_MD));
        permBanner.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        TextView pt = Ui.text(this, L10n.t("perm_banner_text"), 12.5f, Ui.TEXT, false);
        permBanner.addView(pt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button pb = Ui.button(this, L10n.t("allow"), Ui.RED, Ui.TEXT, Ui.R_SM);
        pb.setTextSize(12f);
        pb.setMinHeight(Ui.dp(this, 32));
        pb.setMinimumHeight(Ui.dp(this, 32));
        pb.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        pb.setTag("perm");
        pb.setOnClickListener(this);
        LinearLayout.LayoutParams pbl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pbl.setMarginStart(Ui.dp(this, 10));
        permBanner.addView(pb, pbl);
        LinearLayout.LayoutParams pbanner = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pbanner.setMargins(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), 0);
        root.addView(permBanner, pbanner);

        // القائمة — تُترك مساحة سفلية كافية حتى لا يغطيها زر الإضافة العائم
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 96));
        sessionsBox = new LinearLayout(this);
        sessionsBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(sessionsBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        content.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // زر الإضافة: زر عائم (FAB) عصري بدل شريط كامل العرض — أسهل وصولاً بإبهام واحد
        FrameLayout stage = new FrameLayout(this);
        stage.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        Button addBtn = Ui.fab(this, "+");
        addBtn.setTag("add");
        addBtn.setOnClickListener(this);
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56));
        fabLp.gravity = Gravity.BOTTOM | Gravity.END;
        fabLp.setMargins(0, 0, Ui.dp(this, 20), Ui.dp(this, 20));
        stage.addView(addBtn, fabLp);

        setContentView(Ui.wrapResponsive(this, stage, 680));

        // تحقق صامت عند بدء التطبيق: يُظهر نافذة فقط إن توفر إصدار أحدث فعلاً
        UpdateChecker.check(this, true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        EnvManager.addObserver(this, this);
        refresh();
        refreshSessions(true);
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 1000);
        permBanner.setVisibility(hasStorage() ? View.GONE : View.VISIBLE);
        SharedPreferences sp = getSharedPreferences("app", MODE_PRIVATE);
        if (!hasStorage() && !sp.getBoolean("asked", false)) {
            sp.edit().putBoolean("asked", true).apply();
            dialogKind = D_PERM;
            AlertDialog d = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(L10n.t("perm_dialog_title"))
                    .setMessage(L10n.t("perm_dialog_msg"))
                    .setPositiveButton(L10n.t("continue_btn"), this)
                    .setNegativeButton(L10n.t("later"), this)
                    .create();
            showRtl(d);
        }
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        EnvManager.removeObserver(this);
        super.onPause();
    }

    private void updateProgressBar(int percent) {
        float fillWeight = Math.max(0f, Math.min(1f, percent / 100f));
        float remWeight = Math.max(0f, 1f - fillWeight);
        progressBarFill.setLayoutParams(new LinearLayout.LayoutParams(0, Ui.dp(this, 5), fillWeight));
        View rem = progressTrack.getChildAt(1);
        if (rem != null) {
            rem.setLayoutParams(new LinearLayout.LayoutParams(0, Ui.dp(this, 5), remWeight));
        }
    }

    @Override
    public void onEnvStateChanged(String state, String currentStep, int percent, String logSnapshot, int exitCode) {
        boolean ready = EnvManager.isReady(this);
        String s = state == null ? "" : state;
        envPercentCounter.setText(percent + "%");
        updateProgressBar(percent);

        switch (s) {
            case EnvManager.State.INSTALLING:
                envBadge.setText(L10n.t("badge_setup_short"));
                envBadge.setTextColor(Ui.BG);
                envBadge.setBackground(Ui.rect(this, Ui.GREEN, 16));
                envStatusLabel.setText(currentStep.isEmpty() ? L10n.t("status_setting_up") : currentStep);
                envPercentCounter.setTextColor(Ui.GREEN);
                progressBarFill.setBackgroundColor(Ui.GREEN);
                updBtn.setVisibility(View.GONE);
                break;
            case EnvManager.State.UPDATING:
                envBadge.setText(L10n.t("btn_update_env"));
                envBadge.setTextColor(Ui.BG);
                envBadge.setBackground(Ui.rect(this, Ui.GREEN, 16));
                envStatusLabel.setText(currentStep.isEmpty() ? L10n.t("status_updating") : currentStep);
                envPercentCounter.setTextColor(Ui.GREEN);
                progressBarFill.setBackgroundColor(Ui.GREEN);
                updBtn.setVisibility(View.GONE);
                break;
            case EnvManager.State.READY:
                envBadge.setText(L10n.t("ready"));
                envBadge.setTextColor(Ui.BG);
                envBadge.setBackground(Ui.rect(this, Ui.GREEN, 16));
                envStatusLabel.setText(L10n.t("status_env_ready"));
                envPercentCounter.setText("100%");
                envPercentCounter.setTextColor(Ui.GREEN);
                progressBarFill.setBackgroundColor(Ui.GREEN);
                updateProgressBar(100);
                updBtn.setVisibility(View.VISIBLE);
                break;
            case EnvManager.State.FAILED:
                envBadge.setText(L10n.t("badge_failed_short"));
                envBadge.setTextColor(Ui.TEXT);
                envBadge.setBackground(Ui.rect(this, Ui.RED, 16));
                envStatusLabel.setText(currentStep.isEmpty() ? L10n.t("status_failed_short") : currentStep);
                envPercentCounter.setTextColor(Ui.RED);
                progressBarFill.setBackgroundColor(Ui.RED);
                updBtn.setVisibility(ready ? View.VISIBLE : View.GONE);
                break;
            default:
                envBadge.setText(L10n.t("badge_setup_short"));
                envBadge.setTextColor(Ui.BG);
                envBadge.setBackground(Ui.rect(this, Ui.GREEN, 16));
                envStatusLabel.setText(L10n.t("status_need_setup"));
                envPercentCounter.setTextColor(Ui.GREEN);
                progressBarFill.setBackgroundColor(Ui.GREEN);
                updBtn.setVisibility(View.GONE);
                refresh();
                break;
        }
    }

    private boolean ensureEnvReadyOrRedirect() {
        if (EnvManager.isReady(this)) return true;
        toast(L10n.t("toast_need_setup_first"));
        Intent i = new Intent(this, RunActivity.class);
        i.putExtra("mode", "setup");
        startActivity(i);
        return false;
    }

    // ───────────── الصلاحيات ─────────────

    private boolean hasStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return (Boolean) Environment.class.getMethod("isExternalStorageManager").invoke(null);
            } catch (Exception e) {
                return false;
            }
        }
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivityForResult(new Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
                        Uri.parse("package:" + getPackageName())), REQ_ALLFILES);
            } catch (Exception e) {
                try {
                    startActivityForResult(new Intent("android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION"), REQ_ALLFILES);
                } catch (Exception e2) {
                    toast(L10n.t("toast_open_settings_perm"));
                }
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        permBanner.setVisibility(hasStorage() ? View.GONE : View.VISIBLE);
    }

    // ───────────── النقرات ─────────────

    @Override
    public void onClick(View v) {
        String tag = (String) v.getTag();
        if (tag == null) return;
        if (tag.equals("clean")) {
            dialogKind = D_CLEAN;
            AlertDialog d = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(L10n.t("clean_dialog_title"))
                    .setItems(new String[]{
                            L10n.t("clean_opt_env"),
                            L10n.t("clean_opt_all"),
                            L10n.t("clean_opt_cache")
                    }, this)
                    .setNegativeButton(L10n.t("cancel"), null)
                    .create();
            showRtl(d);
        } else if (tag.equals("update")) {
            if (!ensureEnvReadyOrRedirect()) return;
            Intent i = new Intent(this, RunActivity.class);
            i.putExtra("mode", "update");
            startActivity(i);
        } else if (tag.equals("setup")) {
            Intent i = new Intent(this, RunActivity.class);
            i.putExtra("mode", EnvManager.State.UPDATING.equals(EnvManager.getState(this)) ? "update" : "setup");
            startActivity(i);
        } else if (tag.equals("add")) {
            if (!ensureEnvReadyOrRedirect()) return;
            dialogKind = D_ADD;
            AlertDialog d = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(L10n.t("add_file_dialog_title"))
                    .setItems(new String[]{L10n.t("add_opt_import"), L10n.t("add_opt_write"), L10n.t("add_opt_download")}, this)
                    .create();
            showRtl(d);
        } else if (tag.equals("perm")) {
            requestStorage();
        } else if (tag.startsWith("run:")) {
            if (!ensureEnvReadyOrRedirect()) return;
            String path = tag.substring(4);
            File f = new File(path);
            if (!Ui.isSupported(f.getName())) {
                toast(L10n.t("toast_unsupported_type"));
                return;
            }
            List<Session> running = Sessions.runningFor(f);
            if (running.isEmpty()) {
                openSession(Sessions.create(this, f));
            } else {
                // تنبيه: توجد نسخة أخرى من نفس السكربت تعمل الآن
                pendingPath = path;
                dialogKind = D_DUP;
                AlertDialog d = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle(L10n.t("dup_title"))
                        .setMessage(L10n.t("dup_msg_a") + f.getName() + L10n.t("dup_msg_b") + running.size() + L10n.t("dup_msg_c"))
                        .setPositiveButton(L10n.t("dup_new"), this)
                        .setNeutralButton(L10n.t("dup_open"), this)
                        .setNegativeButton(L10n.t("cancel"), this)
                        .create();
                showRtl(d);
            }
        } else if (tag.startsWith("sess:")) {
            Session s = Sessions.get(parseId(tag));
            if (s != null) openSession(s);
        } else if (tag.startsWith("sstop:")) {
            Session s = Sessions.get(parseId(tag));
            if (s != null) s.stop();
            refreshSessions(true);
        } else if (tag.startsWith("sdel:")) {
            Session s = Sessions.get(parseId(tag));
            if (s != null) Sessions.remove(s);
            refreshSessions(true);
        } else if (tag.equals("sstopall")) {
            Sessions.stopAll();
            refreshSessions(true);
        } else if (tag.equals("sclear")) {
            Sessions.clearFinished();
            refreshSessions(true);
        } else if (tag.startsWith("del:")) {
            pendingPath = tag.substring(4);
            dialogKind = D_DELETE;
            AlertDialog d = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(L10n.t("delete_dialog_title"))
                    .setMessage(L10n.t("delete_confirm_prefix") + new File(pendingPath).getName() + L10n.t("q_mark"))
                    .setPositiveButton(L10n.t("delete"), this)
                    .setNegativeButton(L10n.t("cancel"), this)
                    .create();
            showRtl(d);
        }
    }

    @Override
    public void onClick(DialogInterface dialog, int which) {
        switch (dialogKind) {
            case D_ADD:
                if (which == 0) {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(i, REQ_PICK);
                } else if (which == 1) {
                    showPasteDialog();
                } else {
                    showUrlDialog();
                }
                break;
            case D_DELETE:
                if (which == DialogInterface.BUTTON_POSITIVE && pendingPath != null) {
                    new File(pendingPath).delete();
                    refresh();
                }
                break;
            case D_PASTE:
                if (which == DialogInterface.BUTTON_POSITIVE) {
                    String body = pasteBody.getText().toString();
                    if (body.trim().length() == 0) {
                        toast(L10n.t("toast_file_empty"));
                        break;
                    }
                    String name = pasteName.getText().toString().trim();
                    if (name.length() == 0) name = "script.sh";
                    save(name, body.getBytes(Charset.forName("UTF-8")));
                }
                break;
            case D_URL:
                if (which == DialogInterface.BUTTON_POSITIVE) {
                    String link = urlLink.getText().toString().trim();
                    if (link.isEmpty()) {
                        toast(L10n.t("toast_enter_url"));
                        break;
                    }
                    if (!link.startsWith("http://") && !link.startsWith("https://")) {
                        toast(L10n.t("toast_url_scheme"));
                        break;
                    }
                    String chosen = urlName.getText().toString().trim();
                    downloadFromUrl(link, chosen.isEmpty() ? null : chosen);
                }
                break;
            case D_DUP:
                if (pendingPath != null) {
                    File f = new File(pendingPath);
                    if (which == DialogInterface.BUTTON_POSITIVE) {
                        openSession(Sessions.create(this, f));
                    } else if (which == DialogInterface.BUTTON_NEUTRAL) {
                        List<Session> r = Sessions.runningFor(f);
                        if (!r.isEmpty()) openSession(r.get(r.size() - 1));
                    }
                }
                break;
            case D_PERM:
                if (which == DialogInterface.BUTTON_POSITIVE) requestStorage();
                break;
            case D_CLEAN:
                if (which == 0 || which == 1) {
                    Sessions.stopAll();
                    EnvManager.resetAll(this, which == 1);
                    toast(L10n.t("toast_cleaning"));
                } else if (which == 2) {
                    EnvManager.clearDownloadCache(this);
                    toast(L10n.t("toast_cache_cleared"));
                }
                break;
            default:
                break;
        }
    }

    private void showPasteDialog() {
        dialogKind = D_PASTE;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 10), Ui.dp(this, 20), 0);

        pasteName = new EditText(this);
        pasteName.setHint(L10n.t("hint_filename"));
        pasteName.setSingleLine(true);
        Ui.field(this, pasteName);
        pasteName.setTextDirection(View.TEXT_DIRECTION_LTR);
        box.addView(pasteName);

        pasteBody = new EditText(this);
        pasteBody.setHint(L10n.t("hint_content"));
        Ui.field(this, pasteBody);
        pasteBody.setTypeface(Ui.MONO);
        pasteBody.setTextSize(12f);
        pasteBody.setMinLines(7);
        pasteBody.setMaxLines(14);
        pasteBody.setGravity(Gravity.TOP);
        pasteBody.setTextDirection(View.TEXT_DIRECTION_LTR);
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pbp.topMargin = Ui.dp(this, 10);
        box.addView(pasteBody, pbp);

        AlertDialog d = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(L10n.t("new_file_dialog_title"))
                .setView(box)
                .setPositiveButton(L10n.t("save"), this)
                .setNegativeButton(L10n.t("cancel"), this)
                .create();
        showRtl(d);
    }

    // ───────────── تنزيل من رابط ─────────────

    private void showUrlDialog() {
        dialogKind = D_URL;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 10), Ui.dp(this, 20), 0);

        urlLink = new EditText(this);
        urlLink.setHint(L10n.t("hint_script_url"));
        urlLink.setSingleLine(true);
        Ui.field(this, urlLink);
        urlLink.setTextDirection(View.TEXT_DIRECTION_LTR);
        urlLink.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        urlLink.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(urlLink);

        urlName = new EditText(this);
        urlName.setHint(L10n.t("hint_filename_optional"));
        urlName.setSingleLine(true);
        Ui.field(this, urlName);
        urlName.setTextDirection(View.TEXT_DIRECTION_LTR);
        urlName.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = Ui.dp(this, 10);
        box.addView(urlName, nlp);

        TextView hint = Ui.text(this, L10n.t("hint_note_filename_from_url"), 11.5f, Ui.MUTED, false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 8);
        box.addView(hint, hlp);

        AlertDialog d = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(L10n.t("add_opt_download"))
                .setView(box)
                .setPositiveButton(L10n.t("download"), this)
                .setNegativeButton(L10n.t("cancel"), this)
                .create();
        showRtl(d);
    }

    /** يحمّل محتوى الرابط على خيط مستقل (الشبكة ممنوعة على الخيط الرئيسي)، ثم يحفظه بالاسم الذي اختاره المستخدم. */
    private void downloadFromUrl(final String urlStr, final String chosenName) {
        toast(L10n.t("toast_downloading"));
        new Thread(() -> {
            String err = null;
            byte[] data = null;
            String finalName = chosenName;
            java.net.HttpURLConnection conn = null;
            try {
                java.net.URL url = new java.net.URL(urlStr);
                conn = (java.net.HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "simpleTR");
                int code = conn.getResponseCode();
                if (code != java.net.HttpURLConnection.HTTP_OK) {
                    err = L10n.t("err_download_failed_prefix") + code + ")";
                } else {
                    if (finalName == null || finalName.trim().isEmpty()) {
                        finalName = guessNameFromUrl(urlStr);
                    }
                    InputStream in = conn.getInputStream();
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bo.write(buf, 0, n);
                        if (bo.size() > MAX_SIZE) {
                            err = L10n.t("err_file_too_large");
                            break;
                        }
                    }
                    in.close();
                    if (err == null) data = bo.toByteArray();
                }
            } catch (Exception e) {
                err = L10n.t("err_cannot_connect");
            } finally {
                if (conn != null) conn.disconnect();
            }
            final String fErr = err;
            final byte[] fData = data;
            final String fName = finalName;
            runOnUiThread(() -> {
                if (fErr != null) {
                    toast(fErr);
                } else if (fData != null) {
                    save(fName, fData);
                }
            });
        }).start();
    }

    private static String guessNameFromUrl(String urlStr) {
        try {
            String path = new java.net.URL(urlStr).getPath();
            int slash = path.lastIndexOf('/');
            String last = slash >= 0 ? path.substring(slash + 1) : path;
            return last.trim().isEmpty() ? "script.sh" : last;
        } catch (Exception e) {
            return "script.sh";
        }
    }

    private void showRtl(AlertDialog d) {
        d.show();
        Ui.styleDialog(d);
        if (d.getWindow() != null) {
            d.getWindow().getDecorView().setLayoutDirection(L10n.AR ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        }
    }

    private void toast(String s) {
        Ui.toast(this, s);
    }

    // ───────────── استيراد الملفات ─────────────

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_ALLFILES) {
            permBanner.setVisibility(hasStorage() ? View.GONE : View.VISIBLE);
            return;
        }
        if (req != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String name = "script.sh";
        Cursor c = getContentResolver().query(uri, null, null, null, null);
        if (c != null) {
            try {
                if (c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) name = c.getString(idx);
                }
            } finally {
                c.close();
            }
        }
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > MAX_SIZE) {
                    in.close();
                    toast(L10n.t("err_file_too_large"));
                    return;
                }
            }
            in.close();
            save(name, bo.toByteArray());
        } catch (Exception e) {
            toast(L10n.t("toast_read_failed"));
        }
    }

    private void save(String name, byte[] data) {
        name = name.replace('/', '_').replace('\\', '_').trim();
        if (name.length() == 0) name = "script.sh";
        if (name.lastIndexOf('.') < 0) name = name + ".sh";
        data = normalizeLineEndings(data);
        try {
            FileOutputStream out = new FileOutputStream(new File(dir(), name));
            out.write(data);
            out.close();
            toast(L10n.t("toast_saved"));
        } catch (Exception e) {
            toast(L10n.t("toast_save_failed"));
        }
        refresh();
    }

    private static byte[] normalizeLineEndings(byte[] in) {
        int start = 0;
        if (in.length >= 3 && (in[0] & 0xFF) == 0xEF && (in[1] & 0xFF) == 0xBB && (in[2] & 0xFF) == 0xBF) start = 3;
        ByteArrayOutputStream o = new ByteArrayOutputStream(in.length);
        for (int i = start; i < in.length; i++) {
            if (in[i] == '\r') continue;
            o.write(in[i]);
        }
        return o.toByteArray();
    }

    // ───────────── السكربتات العاملة (الجلسات) ─────────────

    private static int parseId(String tag) {
        try { return Integer.parseInt(tag.substring(tag.indexOf(':') + 1)); } catch (Exception e) { return -1; }
    }

    private void openSession(Session s) {
        Intent i = new Intent(this, RunActivity.class);
        i.putExtra("mode", "script");
        i.putExtra("session", s.id);
        startActivity(i);
    }

    private static String clock(long ms) {
        long sec = ms / 1000;
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, s) : String.format(Locale.US, "%02d:%02d", m, s);
    }

    private String statusText(Session s) {
        String st;
        if (s.isRunning()) {
            st = (s.phaseLabel == null || s.phaseLabel.isEmpty()) ? L10n.t("status_running") : s.phaseLabel;
        } else if (s.isDone()) {
            if (s.stopRequested || s.exitCode == 130 || s.exitCode == 143) st = L10n.t("status_stopped");
            else if (s.exitCode == 0) st = L10n.t("status_completed");
            else st = L10n.t("status_failed_code_prefix") + s.exitCode + ")";
        } else {
            st = L10n.t("status_running");
        }
        return st + "  \u00B7  " + clock(s.elapsedMs());
    }

    private int statusColor(Session s) {
        if (s.isRunning()) return Ui.GREEN;
        if (s.isDone() && !(s.stopRequested || s.exitCode == 0 || s.exitCode == 130 || s.exitCode == 143)) return Ui.RED;
        return Ui.MUTED;
    }

    /** يحدّث لوحة السكربتات العاملة: يعيد بناءها فقط عند تغيّر البنية، وإلا يحدّث النصوص في مكانها. */
    private void refreshSessions(boolean force) {
        if (sessionsBox == null) return;
        List<Session> all = Sessions.all();
        StringBuilder sig = new StringBuilder();
        for (Session s : all) sig.append(s.id).append(':').append(s.state).append(',');
        String sg = sig.toString();
        if (force || !sg.equals(sessionsSig)) {
            boolean structural = sessionsSig != null && !sg.equals(sessionsSig);
            sessionsSig = sg;
            buildSessionsPanel(all);
            if (structural) refresh(); // لتحديث شارة «يعمل ×N» على بطاقات السكربتات
        }
        for (Session s : all) {
            TextView[] t = sessionRows.get(s.id);
            if (t == null) continue;
            t[0].setText(statusText(s));
            t[0].setTextColor(statusColor(s));
            String ll = s.lastLine();
            t[1].setText(ll.isEmpty() ? "…" : ll);
        }
    }

    private void buildSessionsPanel(List<Session> all) {
        sessionsBox.removeAllViews();
        sessionRows.clear();
        if (all.isEmpty()) return;

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView ht = Ui.text(this, L10n.t("sessions_title") + " (" + all.size() + ")", 13f, Ui.TEXT, true);
        head.addView(ht, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (Sessions.runningCount() > 0) head.addView(smallBtn(L10n.t("sessions_stop_all"), "sstopall", Ui.RED_SOFT, Ui.RED));
        if (Sessions.hasFinished()) {
            View b = smallBtn(L10n.t("sessions_clear_done"), "sclear", Ui.CARD, Ui.MUTED);
            ((LinearLayout.LayoutParams) b.getLayoutParams()).setMarginStart(Ui.dp(this, 6));
            head.addView(b);
        }
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hl.bottomMargin = Ui.dp(this, 8);
        sessionsBox.addView(head, hl);

        for (Session s : all) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackground(Ui.cardBox(this, Ui.CARD, s.isRunning() ? Ui.GREEN_DARK : Ui.CARD_BORDER, Ui.R_MD));
            card.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
            card.setTag("sess:" + s.id);
            card.setOnClickListener(this);

            LinearLayout mid = new LinearLayout(this);
            mid.setOrientation(LinearLayout.VERTICAL);
            String nm = s.instance > 1 ? s.name() + "  #" + s.instance : s.name();
            TextView n = Ui.text(this, nm, 13.5f, Ui.TEXT, true);
            n.setTypeface(Ui.MONO, android.graphics.Typeface.BOLD);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            n.setTextDirection(View.TEXT_DIRECTION_LTR);
            n.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            mid.addView(n);
            TextView st = Ui.text(this, statusText(s), 11.5f, statusColor(s), true);
            st.setSingleLine(true);
            mid.addView(st);
            TextView pv = Ui.text(this, "…", 11f, Ui.MUTED, false);
            pv.setTypeface(Ui.MONO);
            pv.setSingleLine(true);
            pv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pv.setTextDirection(View.TEXT_DIRECTION_LTR);
            pv.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            mid.addView(pv);
            sessionRows.put(s.id, new TextView[]{st, pv});
            LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ml.setMarginEnd(Ui.dp(this, 8));
            card.addView(mid, ml);

            Button act = s.isRunning()
                    ? Ui.button(this, L10n.t("stop"), Ui.RED_SOFT, Ui.RED, Ui.R_SM)
                    : Ui.button(this, "\u2715", Ui.CARD, Ui.MUTED, Ui.R_SM);
            act.setMinHeight(Ui.dp(this, 36));
            act.setMinimumHeight(Ui.dp(this, 36));
            act.setTextSize(12.5f);
            act.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
            act.setTag((s.isRunning() ? "sstop:" : "sdel:") + s.id);
            act.setOnClickListener(this);
            card.addView(act, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 36)));

            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cl.bottomMargin = Ui.dp(this, 8);
            sessionsBox.addView(card, cl);
        }
        View gap = new View(this);
        sessionsBox.addView(gap, new LinearLayout.LayoutParams(1, Ui.dp(this, 6)));
    }

    private Button smallBtn(String label, String tag, int bg, int fg) {
        Button b = Ui.button(this, label, bg, fg, Ui.R_SM);
        b.setTextSize(11.5f);
        b.setMinHeight(Ui.dp(this, 30));
        b.setMinimumHeight(Ui.dp(this, 30));
        b.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        b.setTag(tag);
        b.setOnClickListener(this);
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 30)));
        return b;
    }

    // ───────────── عرض القائمة ─────────────

    private void refresh() {
        list.removeAllViews();
        File[] files = dir().listFiles();
        if (files == null || files.length == 0) {
            showEmpty();
            return;
        }
        Arrays.sort(files);
        for (int i = 0; i < files.length; i++) {
            list.addView(card(files[i], i + 1));
        }
    }

    private void showEmpty() {
        boolean ready = EnvManager.isReady(this);
        LinearLayout e = new LinearLayout(this);
        e.setOrientation(LinearLayout.VERTICAL);
        e.setGravity(Gravity.CENTER_HORIZONTAL);
        e.setPadding(Ui.dp(this, 24), Ui.dp(this, 64), Ui.dp(this, 24), 0);

        TextView icon = Ui.text(this, ready ? "✓" : "!", 22f, ready ? Ui.GREEN : Ui.RED, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(Ui.cardBox(this, Ui.CARD, ready ? Ui.GREEN : Ui.RED, Ui.R_LG));
        e.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 64)));

        TextView t = Ui.text(this, ready ? L10n.t("empty_no_files") : L10n.t("empty_need_setup"), 17f, Ui.TEXT, true);
        t.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        e.addView(t);

        TextView s = Ui.text(this, ready
                        ? L10n.t("empty_hint_ready")
                        : L10n.t("empty_hint_not_ready"),
                13.5f, Ui.MUTED, false);
        s.setGravity(Gravity.CENTER);
        e.addView(s);
        list.addView(e);
    }

    private View card(File f, int index) {
        String name = f.getName();
        boolean ok = Ui.isSupported(name);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.cardBox(this, Ui.CARD, Ui.CARD_BORDER, Ui.R_MD));
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        Ui.elevate(this, card, 1);
        card.setTag("run:" + f.getAbsolutePath());
        card.setOnClickListener(this);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.bottomMargin = Ui.dp(this, 12);
        card.setLayoutParams(cl);

        // شارة نوع الملف (SH / PY / C ...) بدل الرقم
        String ex = Ui.ext(name).toUpperCase(java.util.Locale.ROOT);
        if (ex.length() > 4) ex = ex.substring(0, 4);
        TextView orderBadge = Ui.text(this, ex, ex.length() > 3 ? 10.5f : 12f, ok ? Ui.GREEN : Ui.MUTED, true);
        orderBadge.setGravity(Gravity.CENTER);
        orderBadge.setTypeface(Ui.MONO, android.graphics.Typeface.BOLD);
        orderBadge.setBackground(Ui.rect(this, ok ? Ui.GREEN_SOFT : Ui.BG, Ui.R_SM));
        card.addView(orderBadge, new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ml.setMargins(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
        TextView n = Ui.text(this, name, 14.5f, Ui.TEXT, true);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        n.setTextDirection(View.TEXT_DIRECTION_LTR);
        n.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        mid.addView(n);
        TextView m = Ui.text(this, ok ? Ui.size(f.length()) : Ui.size(f.length()) + L10n.t("dot_suffix_unsupported"),
                11.5f, ok ? Ui.MUTED : Ui.RED, false);
        mid.addView(m);
        int runN = Sessions.runningFor(f).size();
        if (runN > 0) {
            TextView rb = Ui.text(this, L10n.t("running_badge_prefix") + runN, 11.5f, Ui.GREEN, true);
            mid.addView(rb);
        }
        card.addView(mid, ml);

        Button run = Ui.button(this, L10n.t("run"), ok ? Ui.GREEN : Ui.CARD, ok ? Ui.ON_GREEN : Ui.MUTED, Ui.R_PILL);
        run.setMinHeight(Ui.dp(this, 40));
        run.setMinimumHeight(Ui.dp(this, 40));
        run.setTag("run:" + f.getAbsolutePath());
        run.setOnClickListener(this);
        card.addView(run, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 40)));

        // زر حذف مدمج كأيقونة فقط — يقلّل الازدحام البصري ويسهّل المسح السريع للقائمة
        Button del = Ui.button(this, "\u2715", Ui.CARD, Ui.MUTED, Ui.R_PILL);
        del.setTextSize(15f);
        del.setMinWidth(Ui.dp(this, 40));
        del.setMinimumWidth(Ui.dp(this, 40));
        del.setMinHeight(Ui.dp(this, 40));
        del.setMinimumHeight(Ui.dp(this, 40));
        del.setPadding(0, 0, 0, 0);
        del.setTag("del:" + f.getAbsolutePath());
        del.setOnClickListener(this);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
        dl.setMarginStart(Ui.dp(this, 8));
        card.addView(del, dl);
        return card;
    }
}
