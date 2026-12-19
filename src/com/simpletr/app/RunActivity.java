package com.simpletr.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.List;

/**
 * شاشة عرض: إما تجهيز/تحديث البيئة، أو عرض جلسة سكربت (Session).
 * الجلسة تعيش خارج الشاشة، فالخروج من هنا لا يوقف السكربت.
 */
public class RunActivity extends Activity implements Handler.Callback, View.OnClickListener,
        EnvManager.StateObserver, Session.Listener {
    private static final int MSG_SCROLL = 2;
    private static final int MSG_TICK = 5;
    private static final int WHITE = 0xFFFFFFFF;
    /** حجم خط المخرجات والإدخال (أصغر قليلاً من قبل). */
    private static final float LOG_SP = 10f;
    private static final float INPUT_SP = 11.5f;

    private TextView out;
    private TextView title;
    private TextView statusPill;
    private TextView hint;
    private ScrollView scroll;
    private Button mainBtn;
    private EditText input;
    private Button sendBtn;
    private View keyBar;
    private View inputBar;
    private LinearLayout chips;
    private HorizontalScrollView chipsScroll;

    private Handler handler;
    private File script;
    private String mode;
    private Session session;
    private String chipsSig = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L10n.refresh();
        getWindow().getDecorView().setLayoutDirection(L10n.AR ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        getWindow().setStatusBarColor(Ui.SURFACE);
        getWindow().setNavigationBarColor(Ui.BG);
        handler = new Handler(Looper.getMainLooper(), this);

        mode = getIntent().getStringExtra("mode");
        if (mode == null) mode = "script";
        if ("script".equals(mode)) {
            session = Sessions.get(getIntent().getIntExtra("session", -1));
            if (session == null) {
                finish();
                return;
            }
            script = session.script;
            // المؤشر يبقى في حقل الكتابة والكيبورد ظاهر
            getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        } else {
            getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        buildUi();

        if ("script".equals(mode)) {
            if (!EnvManager.isReady(this)) {
                if (session.state == Session.IDLE) Sessions.remove(session);
                session = null;
                switchToSetup();
                return;
            }
            bind(session);
            if (!Ui.isSupported(script.getName())) {
                hint(L10n.t("hint_unsupported_file"));
                setStatus(L10n.t("suffix_unsupported"), Ui.RED_SOFT, Ui.RED);
                mainBtn.setEnabled(false);
                return;
            }
            if (session.state == Session.IDLE) {
                // ننتظر القياس ليُحسب حجم الطرفية بدقة قبل بدء السكربت
                out.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || session == null || session.state != Session.IDLE) return;
                        pushSize();
                        session.start();
                    }
                });
            }
        } else if ("setup".equals(mode)) {
            if (!EnvManager.isBusy() && !EnvManager.isReady(this)) {
                EnvManager.startInstallAsync(this);
            }
        } else if ("update".equals(mode)) {
            if (!EnvManager.isReady(this)) {
                switchToSetup();
                return;
            }
            if (!EnvManager.isBusy()) {
                EnvManager.startUpdateAsync(this);
            }
        }
    }

    private boolean isScript() {
        return "script".equals(mode) && session != null;
    }

    private void switchToSetup() {
        mode = "setup";
        title.setText(L10n.t("header_setup_env"));
        title.setTypeface(Ui.FONT, Typeface.BOLD);
        showTerminalControls(false);
        chipsScroll.setVisibility(View.GONE);
        applyLogStyle();
        if (!EnvManager.isBusy()) EnvManager.startInstallAsync(this);
        EnvManager.addObserver(this, this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if ("setup".equals(mode) || "update".equals(mode)) {
            EnvManager.addObserver(this, this);
        } else if (isScript()) {
            session.listener = this;
            render();
            applyState();
            refreshChips(true);
            handler.removeMessages(MSG_TICK);
            handler.sendEmptyMessageDelayed(MSG_TICK, 1000);
            focusInput(250);
        }
    }

    @Override
    protected void onPause() {
        EnvManager.removeObserver(this);
        handler.removeMessages(MSG_TICK);
        if (session != null && session.listener == this) session.listener = null;
        super.onPause();
    }

    // ───────────────────────── الواجهة ─────────────────────────

    private void buildUi() {
        boolean scriptMode = "script".equals(mode);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        // الشريط العلوي
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Ui.SURFACE);
        top.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));

        Button back = Ui.button(this, L10n.t("back"), Ui.CARD, Ui.TEXT, Ui.R_SM);
        back.setTag("back");
        back.setOnClickListener(this);
        back.setFocusable(false);
        top.addView(back, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38)));

        String headerName = "update".equals(mode) ? L10n.t("header_update_env")
                : ("setup".equals(mode) ? L10n.t("header_setup_env") : titleFor(session));
        title = Ui.text(this, headerName, 14.5f, Ui.TEXT, true);
        title.setTypeface(scriptMode ? Ui.MONO : Ui.FONT, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        title.setTextDirection(View.TEXT_DIRECTION_LTR);
        title.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.setMargins(Ui.dp(this, 6), 0, Ui.dp(this, 8), 0);
        top.addView(title, tl);

        statusPill = Ui.text(this, "", 11.5f, Ui.TEXT, true);
        statusPill.setSingleLine(true);
        statusPill.setPadding(Ui.dp(this, 11), Ui.dp(this, 5), Ui.dp(this, 11), Ui.dp(this, 5));
        top.addView(statusPill);
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // شريط الجلسات: تنقّل سريع بين كل السكربتات العاملة/المنتهية
        chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setBackgroundColor(Ui.SURFACE);
        chipsScroll.setFocusable(false);
        chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 8));
        chipsScroll.addView(chips);
        chipsScroll.setVisibility(View.GONE);
        root.addView(chipsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        View sep = new View(this);
        sep.setBackgroundColor(Ui.CARD_BORDER);
        root.addView(sep, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // منطقة المخرجات
        out = new TextView(this);
        out.setTextColor(Ui.TEXT);
        out.setLineSpacing(0f, 1.2f);
        out.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        out.setTextIsSelectable(true);
        out.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        applyLogStyle();
        // لمسة قصيرة على المخرجات لا تسرق المؤشر من حقل الكتابة؛ التحديد بالضغط المطوّل يعمل كالمعتاد
        out.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_UP) focusInput(120);
                return false;
            }
        });

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        scroll.addView(out, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        hint = Ui.text(this, "", 12.5f, Ui.TEXT, false);
        hint.setBackgroundColor(Ui.RED_SOFT);
        hint.setPadding(Ui.dp(this, 14), Ui.dp(this, 9), Ui.dp(this, 14), Ui.dp(this, 9));
        hint.setVisibility(View.GONE);
        root.addView(hint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // مفاتيح قليلة وهادئة
        LinearLayout keys = new LinearLayout(this);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        keys.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        keys.setBackgroundColor(Ui.SURFACE);
        keys.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), 0);
        addKey(keys, "Ctrl+C", "k:\u0003");
        addKey(keys, "Tab", "k:\t");
        addKey(keys, "\u2191", "k:\u001b[A");
        addKey(keys, "\u2193", "k:\u001b[B");
        keyBar = keys;
        Ui.elevate(this, keys, 3);
        root.addView(keys, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // سطر الإدخال
        LinearLayout inRow = new LinearLayout(this);
        inRow.setOrientation(LinearLayout.HORIZONTAL);
        inRow.setGravity(Gravity.CENTER_VERTICAL);
        inRow.setBackgroundColor(Ui.SURFACE);
        inRow.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 6));

        input = new EditText(this);
        input.setTypeface(Ui.MONO);
        input.setTextSize(INPUT_SP);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.MUTED);
        input.setHint(L10n.t("hint_type_enter"));
        input.setSingleLine(true);
        input.setTextDirection(View.TEXT_DIRECTION_LTR);
        input.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setBackground(Ui.cardBox(this, Ui.BG, Ui.CARD_BORDER, Ui.R_MD));
        input.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        input.setMinHeight(Ui.dp(this, 48));
        input.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_NULL) {
                if (ev != null && ev.getAction() != KeyEvent.ACTION_DOWN) return true;
                submitLine();
                return true;
            }
            return false;
        });
        input.setOnKeyListener((v, keyCode, ev) -> onInputKey(keyCode, ev));
        // إن فقد الحقل المؤشر لأي سبب (تبديل لغة/كيبورد، لمسة…) يعود إليه تلقائياً ما دام السكربت يعمل
        input.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus) focusInput(150);
            }
        });
        inRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sendBtn = Ui.button(this, L10n.t("send"), Ui.GREEN, Ui.ON_GREEN, Ui.R_MD);
        sendBtn.setTag("send");
        sendBtn.setOnClickListener(this);
        sendBtn.setFocusable(false);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 48));
        sl.setMarginStart(Ui.dp(this, 8));
        inRow.addView(sendBtn, sl);
        inputBar = inRow;
        root.addView(inRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // الشريط السفلي
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setBackgroundColor(Ui.SURFACE);
        bottom.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 10));
        Ui.elevate(this, bottom, 4);

        mainBtn = Ui.button(this, L10n.t("stop"), Ui.RED, WHITE, Ui.R_MD);
        mainBtn.setTag("main");
        mainBtn.setOnClickListener(this);
        mainBtn.setFocusable(false);
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, Ui.dp(this, 50), 1.4f);
        l1.setMarginEnd(Ui.dp(this, 8));
        bottom.addView(mainBtn, l1);

        Button copyBtn = Ui.button(this, L10n.t("copy"), Ui.CARD, Ui.TEXT, Ui.R_MD);
        copyBtn.setTag("copy");
        copyBtn.setOnClickListener(this);
        copyBtn.setFocusable(false);
        bottom.addView(copyBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 50), 0.8f));

        root.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(Ui.wrapResponsive(this, root, 900));
        showTerminalControls(scriptMode);
        setInputEnabled(false);
    }

    private static String titleFor(Session s) {
        if (s == null) return "";
        return s.instance > 1 ? s.name() + "  #" + s.instance : s.name();
    }

    private Button addKey(LinearLayout row, String label, String tag) {
        Button k = Ui.keyButton(this, label);
        k.setTag(tag);
        k.setOnClickListener(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dp(this, 30));
        lp.setMarginEnd(Ui.dp(this, 6));
        row.addView(k, lp);
        return k;
    }

    private void showTerminalControls(boolean show) {
        int v = show ? View.VISIBLE : View.GONE;
        if (keyBar != null) keyBar.setVisibility(v);
        if (inputBar != null) inputBar.setVisibility(v);
    }

    private void setInputEnabled(boolean enabled) {
        if (input == null) return;
        input.setEnabled(enabled);
        sendBtn.setEnabled(enabled);
        sendBtn.setAlpha(enabled ? 1f : 0.45f);
        keyBar.setAlpha(enabled ? 1f : 0.4f);
    }

    /** خط ومحاذاة السجل: سجل التجهيز عربي (يمين، خط عادي)، ومخرجات البرامج طرفية (يسار، أحادي المسافة). */
    private void applyLogStyle() {
        boolean term = "script".equals(mode);
        out.setTypeface(term ? Ui.MONO : Ui.FONT);
        out.setTextSize(term ? LOG_SP : 13f);
        out.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
        out.setGravity((term ? Gravity.LEFT : Gravity.RIGHT) | Gravity.TOP);
    }

    // ───────────────────────── المؤشر في حقل الكتابة ─────────────────────────

    private void focusInput(long delayMs) {
        if (handler == null) return;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing() || !isScript() || !session.isRunning() || input == null) return;
                if (!hasWindowFocus()) return;
                if (out != null && out.hasSelection()) return; // المستخدم يحدّد نصاً للنسخ
                if (!input.hasFocus()) input.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        }, delayMs);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) focusInput(150);
    }

    // ───────────────────────── وضع التجهيز / التحديث ─────────────────────────

    @Override
    public void onEnvStateChanged(String state, String currentStep, int percent, String logSnapshot, int exitCode) {
        if (!"setup".equals(mode) && !"update".equals(mode)) return;
        applyLogStyle();

        out.setText(logSnapshot.isEmpty() ? currentStep : logSnapshot);
        handler.sendEmptyMessageDelayed(MSG_SCROLL, 30);

        if (EnvManager.State.INSTALLING.equals(state) || EnvManager.State.UPDATING.equals(state)) {
            setStatus(percent + "%", Ui.GREEN, Ui.ON_GREEN);
            stopStyle();
            hint.setVisibility(View.GONE);
        } else if (EnvManager.State.READY.equals(state)) {
            setStatus("100%", Ui.OK, Ui.ON_GREEN);
            if (logSnapshot.isEmpty()) {
                out.setText(L10n.t("out_env_ready_dot"));
            }
            primaryStyle("update".equals(mode) ? L10n.t("btn_update_again") : L10n.t("btn_rescan"));
        } else if (EnvManager.State.FAILED.equals(state)) {
            setStatus(percent + "%", Ui.RED, WHITE);
            primaryStyle(L10n.t("retry"));
            hint(L10n.t("hint_download_install_failed"));
        } else {
            setStatus("0%", Ui.CARD, Ui.TEXT);
            primaryStyle(L10n.t("start_setup"));
        }
    }

    private void stopStyle() {
        mainBtn.setText(L10n.t("stop"));
        mainBtn.setTextColor(WHITE);
        mainBtn.setBackground(Ui.rect(this, Ui.RED, Ui.R_MD));
    }

    private void primaryStyle(String label) {
        mainBtn.setText(label);
        mainBtn.setTextColor(Ui.ON_GREEN);
        mainBtn.setBackground(Ui.rect(this, Ui.GREEN, Ui.R_MD));
    }

    // ───────────────────────── عرض الجلسة ─────────────────────────

    /** يربط الشاشة بجلسة (عند الفتح أو عند التبديل من شريط الجلسات). */
    private void bind(Session s) {
        if (session != null && session != s && session.listener == this) session.listener = null;
        session = s;
        script = s.script;
        s.listener = this;
        title.setText(titleFor(s));
        hint.setVisibility(View.GONE);
        input.setText("");
        render();
        applyState();
        refreshChips(true);
        scroll.post(new Runnable() { @Override public void run() { scroll.fullScroll(View.FOCUS_DOWN); } });
        focusInput(150);
    }

    private void pushSize() {
        if (session == null) return;
        int w = out.getWidth() > 0 ? out.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int h = scroll.getHeight() > 0 ? scroll.getHeight() : getResources().getDisplayMetrics().heightPixels / 2;
        float cw = Math.max(1f, out.getPaint().measureText("M"));
        float lh = Math.max(1f, out.getLineHeight());
        int cols = (int) ((w - out.getPaddingLeft() - out.getPaddingRight()) / cw);
        int rows = (int) (h / lh);
        session.setSize(cols, rows);
    }

    @Override
    public void onOutput(Session s) {
        if (s == session) render();
    }

    @Override
    public void onState(Session s) {
        if (s == session) applyState();
        refreshChips(false);
    }

    private void render() {
        if (!isScript()) return;
        View child = scroll.getChildAt(0);
        boolean atBottom = child == null
                || child.getBottom() - (scroll.getHeight() + scroll.getScrollY()) < Ui.dp(this, 80);
        if (out.hasSelection()) return; // لا نقطع تحديد المستخدم بإعادة ضبط النص
        out.setText(session.ansi.snapshot());
        if (atBottom) handler.sendEmptyMessageDelayed(MSG_SCROLL, 25);
    }

    private void applyState() {
        if (!isScript()) return;
        Session s = session;
        if (s.state == Session.RUNNING) {
            String ph = s.phaseLabel;
            if (ph == null || ph.isEmpty()) setStatus(L10n.t("status_running"), Ui.GREEN, Ui.ON_GREEN);
            else setStatus(ph, Ui.WARN, Ui.BG);
            stopStyle();
            setInputEnabled(true);
            hint.setVisibility(View.GONE);
            mainBtn.setEnabled(true);
            focusInput(200);
        } else if (s.state == Session.DONE) {
            setInputEnabled(false);
            int code = s.exitCode;
            if (s.stopRequested || code == 130 || code == 143) {
                setStatus(L10n.t("status_stopped"), Ui.CARD, Ui.TEXT);
                hint.setVisibility(View.GONE);
            } else if (code == 0) {
                setStatus(L10n.t("status_completed"), Ui.OK, Ui.ON_GREEN);
                hint.setVisibility(View.GONE);
            } else {
                setStatus(L10n.t("status_failed_code_prefix") + code + ")", Ui.RED, WHITE);
                hint(explain(session.ansi.snapshot().toString()));
            }
            primaryStyle(L10n.t("restart"));
        } else {
            setInputEnabled(false);
            setStatus(L10n.t("status_running"), Ui.GREEN, Ui.ON_GREEN);
        }
    }

    private String explain(String text) {
        if (text.contains("Permission denied") || text.contains("Operation not permitted")) {
            return L10n.t("err_permission_denied_path");
        }
        if (text.contains("error:")) {
            return L10n.t("err_code_error");
        }
        if (text.contains("SyntaxError") || text.contains("Traceback")) {
            return L10n.t("err_syntax_error");
        }
        return L10n.t("err_execution_stopped");
    }

    private void hint(String s) {
        hint.setText(s);
        hint.setVisibility(View.VISIBLE);
    }

    private void setStatus(String s, int color, int textColor) {
        statusPill.setText(s);
        statusPill.setTextColor(textColor);
        statusPill.setBackground(Ui.rect(this, color, 16));
    }

    // ───────────────────────── شريط الجلسات ─────────────────────────

    private void refreshChips(boolean force) {
        if (!isScript() || chips == null) return;
        List<Session> all = Sessions.all();
        if (all.size() < 2) {
            chipsScroll.setVisibility(View.GONE);
            chipsSig = "";
            return;
        }
        StringBuilder sig = new StringBuilder();
        for (Session s : all) {
            sig.append(s.id).append(':').append(s.state).append(s == session ? "*" : "").append(',');
        }
        if (!force && sig.toString().equals(chipsSig)) return;
        chipsSig = sig.toString();
        chips.removeAllViews();
        chipsScroll.setVisibility(View.VISIBLE);
        for (final Session s : all) {
            boolean sel = s == session;
            int dot = s.state == Session.RUNNING ? Ui.GREEN
                    : (s.state == Session.DONE && s.exitCode != 0 && !s.stopRequested ? Ui.RED : Ui.MUTED);
            TextView c = Ui.text(this, "\u25CF " + titleFor(s), 11.5f, sel ? Ui.TEXT : Ui.MUTED, sel);
            c.setSingleLine(true);
            c.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            c.setMaxWidth(Ui.dp(this, 190));
            c.setTextDirection(View.TEXT_DIRECTION_LTR);
            c.setPadding(Ui.dp(this, 11), Ui.dp(this, 6), Ui.dp(this, 11), Ui.dp(this, 6));
            c.setBackground(Ui.cardBox(this, sel ? Ui.GREEN_SOFT : Ui.CARD, sel ? Ui.GREEN_DARK : Ui.CARD_BORDER, Ui.R_SM));
            android.text.SpannableString sp = new android.text.SpannableString(c.getText());
            sp.setSpan(new android.text.style.ForegroundColorSpan(dot), 0, 1, 0);
            c.setText(sp);
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (s != session) bind(s);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(Ui.dp(this, 6));
            chips.addView(c, lp);
        }
    }

    // ───────────────────────── الإدخال والكيبورد ─────────────────────────

    private boolean scriptRunning() {
        return isScript() && session.isRunning();
    }

    private void submitLine() {
        if (!scriptRunning()) return;
        String t = input.getText().toString();
        input.setText("");
        session.submitLine(t);
        handler.sendEmptyMessageDelayed(MSG_SCROLL, 40);
        focusInput(0);
    }

    /** كيبورد فعلي: الأسهم/Tab/Esc/Ctrl+حرف تذهب مباشرة للسكربت. */
    private boolean onInputKey(int keyCode, KeyEvent ev) {
        if (!isScript()) return false;
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;
        boolean empty = input.getText().length() == 0;
        boolean sel = input.getSelectionStart() != input.getSelectionEnd();

        if (ev.isCtrlPressed() && keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
            boolean clipboardKey = keyCode == KeyEvent.KEYCODE_V || keyCode == KeyEvent.KEYCODE_X
                    || keyCode == KeyEvent.KEYCODE_A || (keyCode == KeyEvent.KEYCODE_C && sel);
            if (!clipboardKey) {
                if (down && scriptRunning()) session.sendRaw(String.valueOf((char) (keyCode - KeyEvent.KEYCODE_A + 1)));
                return true;
            }
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (down) submitLine();
            return true;
        }
        if (!scriptRunning()) return false;
        String seq = null;
        switch (keyCode) {
            case KeyEvent.KEYCODE_ESCAPE: seq = "\u001b"; break;
            case KeyEvent.KEYCODE_TAB: seq = "\t"; break;
            case KeyEvent.KEYCODE_PAGE_UP: seq = "\u001b[5~"; break;
            case KeyEvent.KEYCODE_PAGE_DOWN: seq = "\u001b[6~"; break;
            case KeyEvent.KEYCODE_DPAD_UP: if (empty) seq = "\u001b[A"; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (empty) seq = "\u001b[B"; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: if (empty) seq = "\u001b[D"; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (empty) seq = "\u001b[C"; break;
            case KeyEvent.KEYCODE_MOVE_HOME: if (empty) seq = "\u001b[H"; break;
            case KeyEvent.KEYCODE_MOVE_END: if (empty) seq = "\u001b[F"; break;
            case KeyEvent.KEYCODE_FORWARD_DEL: if (empty) seq = "\u001b[3~"; break;
            default: break;
        }
        if (seq == null) return false;
        if (down) session.sendRaw(seq);
        return true;
    }

    /** أي ضغطة من كيبورد فعلي تُحوَّل تلقائياً إلى حقل الإدخال ما دام السكربت يعمل. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (scriptRunning() && input != null && input.isEnabled()
                && ev.getAction() == KeyEvent.ACTION_DOWN && !input.hasFocus()) {
            int k = ev.getKeyCode();
            boolean typing = ev.isPrintingKey() || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_DEL
                    || k == KeyEvent.KEYCODE_TAB || k == KeyEvent.KEYCODE_ESCAPE
                    || (k >= KeyEvent.KEYCODE_DPAD_UP && k <= KeyEvent.KEYCODE_DPAD_RIGHT && ev.getDevice() != null
                    && ev.getDevice().getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC);
            if (typing || ev.isCtrlPressed()) input.requestFocus();
        }
        return super.dispatchKeyEvent(ev);
    }

    @Override
    public boolean handleMessage(Message m) {
        switch (m.what) {
            case MSG_SCROLL:
                scroll.fullScroll(View.FOCUS_DOWN);
                return true;
            case MSG_TICK:
                if (isScript()) {
                    refreshChips(false);
                    handler.sendEmptyMessageDelayed(MSG_TICK, 1000);
                }
                return true;
            default:
                return false;
        }
    }

    private void leave() {
        if (isScript() && session.isRunning()) {
            Toast.makeText(this, L10n.t("toast_keeps_running"), Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        leave();
    }

    @Override
    public void onClick(View v) {
        String tag = (String) v.getTag();
        if (tag == null) return;
        if ("back".equals(tag)) {
            leave();
        } else if ("send".equals(tag)) {
            submitLine();
        } else if (tag.startsWith("k:")) {
            if (!scriptRunning()) return;
            String seq = tag.substring(2);
            if ("\u0003".equals(seq) && !session.ptyMode()) {
                session.stop();
                return;
            }
            session.sendRaw(seq);
            focusInput(0);
        } else if ("main".equals(tag)) {
            if ("setup".equals(mode) || "update".equals(mode)) {
                if (EnvManager.isBusy()) {
                    EnvManager.cancelCurrentTask();
                    setStatus(L10n.t("status_stopped"), Ui.CARD, Ui.TEXT);
                    primaryStyle(L10n.t("retry"));
                } else if ("update".equals(mode)) {
                    EnvManager.startUpdateAsync(this);
                } else {
                    EnvManager.startInstallAsync(this);
                }
                return;
            }
            if (!isScript()) return;
            if (session.isRunning()) {
                session.stop();
            } else {
                out.setText("");
                hint.setVisibility(View.GONE);
                pushSize();
                session.start();
            }
        } else if ("copy".equals(tag)) {
            String text = out.getText().toString();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("output", text));
            Toast.makeText(this, L10n.t("toast_copied"), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        EnvManager.removeObserver(this);
        // مهم: لا نوقف السكربت هنا — الجلسة تستمر في الخلفية ويمكن الرجوع لها من القائمة
        if (session != null && session.listener == this) session.listener = null;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
