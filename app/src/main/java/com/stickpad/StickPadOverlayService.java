package com.stickpad;

import android.Manifest;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class StickPadOverlayService extends Service {

    private static final String PREFS_POS = "stickpad_window_state";
    private static final String KEY_X = "win_x";
    private static final String KEY_Y = "win_y";
    private static final String KEY_W = "win_w";
    private static final String KEY_H = "win_h";
    private static final String KEY_SENS = "pad_sens";
    private static final String KEY_SCROLL_SENS = "scroll_sens";
    private static final String KEY_CLIPS = "clip_history_json";
    private static final String KEY_DOCKED = "win_docked_bottom";

    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private LinearLayout root;
    private LinearLayout keysContainer;
    private LinearLayout rightToolbar;
    private ScrollView toolScroll;
    private TextView titleView;
    private TextView micBtn;
    private int savedToolbarScrollY = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isDark = true;
    private boolean isQwerty = true;
    private boolean isLocked = false;
    private boolean isTransparent = false;
    private boolean isDockedBottom = false;
    private boolean showShortcuts = false;
    private boolean showTrackpad = false;
    private boolean showClipboard = false;
    private boolean showNumpad = false;
    private boolean showSysControls = false;
    private int seekSeconds = 10;
    private String calcExpression = "";
    private String calcResult = "";
    private boolean isListening = false;
    private float padSensitivity = 2.0f;
    private boolean showSensBar = false;
    private float scrollSensitivity = 4.0f;
    private boolean showScrollSensBar = false;

    // Saved floating window geometry when docked to bottom
    private int floatX = 0, floatY = 0, floatW = 0, floatH = 0;

    private int shiftState = 0;
    private boolean ctrlActive = false;
    private boolean altActive = false;
    private long lastShiftTap = 0;
    private long lastSpaceTap = 0;

    // Word Predictor state
    private String currentWord = "";
    private LinearLayout suggestionBar;

    // Shortcut Maker draft state
    private String draftLabel = "";
    private String draftValue = "";
    private int activeDraftField = 1;
    private boolean draftShift = false;
    private boolean draftSym = false;
    private boolean draftCtrl = false;
    private boolean draftAlt = false;

    // Clipboard history
    private ClipboardManager clipboardManager;
    private final List<String> clipHistory = new ArrayList<>();
    private final ClipboardManager.OnPrimaryClipChangedListener clipListener = () -> {
        captureCurrentClip();
        if (showClipboard) renderClipboardView();
    };

    private SpeechRecognizer speechRecognizer;
    private String lastPartialText = "";

    private final Runnable repeatBackspace = new Runnable() {
        @Override
        public void run() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendBackspace();
            if (!currentWord.isEmpty()) {
                currentWord = currentWord.substring(0, currentWord.length() - 1);
                refreshSuggestions();
            }
            handler.postDelayed(this, 65);
        }
    };

    private final Runnable repeatDelete = new Runnable() {
        @Override
        public void run() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendDelete();
            handler.postDelayed(this, 65);
        }
    };

    private final Runnable micSilenceTimeout = new Runnable() {
        @Override
        public void run() {
            if (isListening) {
                Toast.makeText(StickPadOverlayService.this, "Mic stopped (7s silence)", Toast.LENGTH_SHORT).show();
                stopVoiceListening();
            }
        }
    };

    private void resetMicSilenceTimer() {
        handler.removeCallbacks(micSilenceTimeout);
        if (isListening) {
            handler.postDelayed(micSilenceTimeout, 7000);
        }
    }

    private void updateHeaderAndMicState() {
        if (titleView != null) {
            String titleTxt = isListening ? "● Listening..." :
                    (showTrackpad ? "StickPad Trackpad" :
                            (showClipboard ? "Clipboard History" :
                                    (showNumpad ? "StickPad Numpad & Calc" :
                                            (showSysControls ? "Volume & Brightness" :
                                                    (isDockedBottom ? "StickPad (Docked Bottom)" : "StickPad  •  Drag to move")))));
            titleView.setText(titleTxt);
            titleView.setTextColor(isListening
                    ? Color.parseColor("#FFFF5555")
                    : (isDark ? Color.parseColor("#99FFFFFF") : Color.parseColor("#99000000")));
        }
        if (micBtn != null) {
            micBtn.setText(isListening ? "□" : "⏯");
        }
    }

    private void toggleDockBottom() {
        if (windowManager == null || params == null || root == null) return;
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(dm);

        if (!isDockedBottom) {
            // Save current floating bounds before docking
            floatX = params.x;
            floatY = params.y;
            floatW = params.width;
            floatH = params.height;

            isDockedBottom = true;
            params.gravity = Gravity.BOTTOM | Gravity.START;
            params.x = 0;
            params.y = 0;
            params.width = dm.widthPixels;
            params.height = Math.min(dp(320), Math.round(dm.heightPixels * 0.44f));
        } else {
            isDockedBottom = false;
            params.gravity = Gravity.TOP | Gravity.START;
            params.width = floatW > 0 ? floatW : Math.min(dp(580), dm.widthPixels - dp(24));
            params.height = floatH > 0 ? floatH : dp(330);
            params.x = floatX;
            params.y = floatY;
        }
        try {
            windowManager.updateViewLayout(root, params);
        } catch (Exception ignored) {}
        saveWindowState();
        StickPadIME ime = StickPadIME.getInstance();
        if (ime != null) {
            ime.setInputView(ime.onCreateInputView());
            ime.updateInputViewShown();
        }
        buildUI();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundBg(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) gd.setStroke(dp(strokeDp), strokeColor);
        return gd;
    }

    private ValueAnimator bgGradientAnim;

    private void applyAppleGradientBg(View target) {
        if (bgGradientAnim != null) {
            bgGradientAnim.cancel();
            bgGradientAnim = null;
        }
        int c1 = isDark ? Color.parseColor("#E61C1C1E") : Color.parseColor("#E8D1D5DB");
        int c2 = isDark ? Color.parseColor("#E624262E") : Color.parseColor("#E8E2E6F0");
        int border = isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000");

        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        gd.setCornerRadius(isDockedBottom ? dp(0) : dp(18));
        gd.setStroke(dp(1), border);
        target.setBackground(gd);
    }

    private void pulseGradient() {
        if (root == null) return;
        if (bgGradientAnim != null && bgGradientAnim.isRunning()) return;

        final int baseA = isDark ? Color.parseColor("#E61C1C1E") : Color.parseColor("#E8D1D5DB");
        final int baseB = isDark ? Color.parseColor("#E624262E") : Color.parseColor("#E8E2E6F0");
        final int glowB = isDark ? Color.parseColor("#E61E2B45") : Color.parseColor("#E8C8DAF8");
        final int border = isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000");

        bgGradientAnim = ValueAnimator.ofFloat(0f, 1f);
        bgGradientAnim.setDuration(420);
        bgGradientAnim.setRepeatCount(1);
        bgGradientAnim.setRepeatMode(ValueAnimator.REVERSE);
        bgGradientAnim.setInterpolator(new AccelerateDecelerateInterpolator());
        ArgbEvaluator eval = new ArgbEvaluator();
        bgGradientAnim.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            int curEnd = (int) eval.evaluate(f, baseB, glowB);
            GradientDrawable gd = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR, new int[]{baseA, curEnd});
            gd.setCornerRadius(isDockedBottom ? dp(0) : dp(18));
            gd.setStroke(dp(1), border);
            if (root != null) root.setBackground(gd);
        });
        bgGradientAnim.start();
    }

    private void attachPressAnimation(View v) {
        v.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate()
                        .scaleX(0.91f)
                        .scaleY(0.91f)
                        .alpha(0.78f)
                        .setDuration(85)
                        .setInterpolator(new AccelerateDecelerateInterpolator())
                        .start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(130)
                        .setInterpolator(new AccelerateDecelerateInterpolator())
                        .start();
            }
            return false;
        });
    }

    private int toKeyCode(String s) {
        if (s == null || s.isEmpty()) return KeyEvent.KEYCODE_UNKNOWN;
        String up = s.trim().toUpperCase();
        if (up.equals("DEL") || up.equals("DELETE")) return KeyEvent.KEYCODE_FORWARD_DEL;
        if (up.equals("BKSP") || up.equals("BACKSPACE")) return KeyEvent.KEYCODE_DEL;
        if (up.equals("ENTER") || up.equals("RETURN")) return KeyEvent.KEYCODE_ENTER;
        if (up.equals("SPACE")) return KeyEvent.KEYCODE_SPACE;
        if (up.equals("TAB")) return KeyEvent.KEYCODE_TAB;
        if (up.equals("ESC")) return KeyEvent.KEYCODE_ESCAPE;
        if (up.length() == 1) {
            char c = up.charAt(0);
            if (c >= 'A' && c <= 'Z') return KeyEvent.KEYCODE_A + (c - 'A');
            if (c >= '0' && c <= '9') return KeyEvent.KEYCODE_0 + (c - '0');
        }
        return KeyEvent.KEYCODE_UNKNOWN;
    }

    private String getNextListPrefix(String textBefore) {
        if (textBefore == null || textBefore.isEmpty()) return null;
        String[] lines = textBefore.split("\n", -1);
        int len = lines.length;
        if (len == 0) return null;

        Pattern pat = Pattern.compile("^(\\s*)(\\d+)([.)\\-:]?\\s+)");
        Matcher mCurr = pat.matcher(lines[len - 1]);
        if (!mCurr.find()) return null;

        String indent = mCurr.group(1);
        int currNum = Integer.parseInt(mCurr.group(2));
        String delim = mCurr.group(3);
        int step = 1;

        if (len >= 2) {
            Matcher mPrev = pat.matcher(lines[len - 2]);
            if (mPrev.find()) {
                int prevNum = Integer.parseInt(mPrev.group(2));
                int diff = currNum - prevNum;
                if (diff != 0) step = diff;
            }
        }

        int nextNum = currNum + step;
        if (nextNum < 0) return null;
        return indent + nextNum + delim;
    }

    private void executeShortcut(String rawValue) {
        StickPadIME ime = StickPadIME.getInstance();
        if (ime == null || rawValue == null || rawValue.isEmpty()) return;

        String trimmed = rawValue.trim();
        String upper = trimmed.toUpperCase();

        boolean isCombo = upper.contains("CTRL+")
                || upper.contains("ALT+")
                || upper.contains("SHIFT+")
                || upper.equals("DEL")
                || upper.equals("DELETE")
                || upper.equals("BACKSPACE")
                || upper.equals("ENTER")
                || upper.equals("TAB")
                || upper.equals("ESC");

        if (!isCombo) {
            ime.commitText(rawValue);
            return;
        }

        int meta = 0;
        String[] parts = trimmed.split("\\+");
        String keyPart = "";
        for (String p : parts) {
            String tok = p.trim().toUpperCase();
            if (tok.equals("CTRL") || tok.equals("CONTROL")) {
                meta |= KeyEvent.META_CTRL_ON;
            } else if (tok.equals("ALT")) {
                meta |= KeyEvent.META_ALT_ON;
            } else if (tok.equals("SHIFT")) {
                meta |= KeyEvent.META_SHIFT_ON;
            } else {
                keyPart = p.trim();
            }
        }

        int kc = toKeyCode(keyPart);
        if (kc != KeyEvent.KEYCODE_UNKNOWN) {
            if (meta == KeyEvent.META_CTRL_ON && (
                    kc == KeyEvent.KEYCODE_A || kc == KeyEvent.KEYCODE_C
                    || kc == KeyEvent.KEYCODE_X || kc == KeyEvent.KEYCODE_V
                    || kc == KeyEvent.KEYCODE_Z || kc == KeyEvent.KEYCODE_Y)) {
                ime.performCtrlAction(kc);
            } else {
                ime.sendKeyWithMeta(kc, meta);
            }
        }
    }

    private void loadClipHistory() {
        clipHistory.clear();
        SharedPreferences sp = getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE);
        try {
            JSONArray arr = new JSONArray(sp.getString(KEY_CLIPS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String item = arr.optString(i, "");
                if (!item.isEmpty()) clipHistory.add(item);
            }
        } catch (Exception ignored) {}
        captureCurrentClip();
    }

    private void saveClipHistory() {
        JSONArray arr = new JSONArray();
        for (String s : clipHistory) arr.put(s);
        getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CLIPS, arr.toString())
                .apply();
    }

    private void captureCurrentClip() {
        if (clipboardManager == null || !clipboardManager.hasPrimaryClip()) return;
        ClipData cd = clipboardManager.getPrimaryClip();
        if (cd == null || cd.getItemCount() == 0 || cd.getItemAt(0).getText() == null) return;
        String txt = cd.getItemAt(0).getText().toString();
        if (txt.trim().isEmpty()) return;
        clipHistory.remove(txt);
        clipHistory.add(0, txt);
        while (clipHistory.size() > 12) clipHistory.remove(clipHistory.size() - 1);
        saveClipHistory();
    }

    private void saveWindowState() {
        if (params == null) return;
        SharedPreferences.Editor ed = getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE).edit();
        if (isDockedBottom) {
            ed.putInt(KEY_X, floatX)
                    .putInt(KEY_Y, floatY)
                    .putInt(KEY_W, floatW)
                    .putInt(KEY_H, floatH);
        } else {
            ed.putInt(KEY_X, params.x)
                    .putInt(KEY_Y, params.y)
                    .putInt(KEY_W, params.width)
                    .putInt(KEY_H, params.height);
        }
        ed.putBoolean(KEY_DOCKED, isDockedBottom)
                .putFloat(KEY_SCROLL_SENS, scrollSensitivity)
                .putFloat(KEY_SENS, padSensitivity)
                .apply();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
            clipboardManager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboardManager != null) {
                clipboardManager.addPrimaryClipChangedListener(clipListener);
            }
            loadClipHistory();

            int overlayType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

            DisplayMetrics realMetrics = new DisplayMetrics();
            windowManager.getDefaultDisplay().getRealMetrics(realMetrics);
            int sw = realMetrics.widthPixels;
            int sh = realMetrics.heightPixels;

            SharedPreferences sp = getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE);
            int defaultW = Math.min(dp(580), sw - dp(24));
            int defaultH = dp(330);
            floatW = sp.getInt(KEY_W, defaultW);
            floatH = sp.getInt(KEY_H, defaultH);
            floatX = sp.getInt(KEY_X, Math.max(0, (sw - floatW) / 2));
            floatY = sp.getInt(KEY_Y, Math.max(0, sh - floatH - dp(24)));
            isDockedBottom = sp.getBoolean(KEY_DOCKED, false);
            padSensitivity = sp.getFloat(KEY_SENS, 2.0f);
            scrollSensitivity = sp.getFloat(KEY_SCROLL_SENS, 4.0f);

            if (isDockedBottom) {
                params = new WindowManager.LayoutParams(
                        sw, Math.min(dp(320), Math.round(sh * 0.44f)), overlayType, flags, PixelFormat.TRANSLUCENT);
                params.gravity = Gravity.BOTTOM | Gravity.START;
                params.x = 0;
                params.y = 0;
            } else {
                params = new WindowManager.LayoutParams(
                        floatW, floatH, overlayType, flags, PixelFormat.TRANSLUCENT);
                params.gravity = Gravity.TOP | Gravity.START;
                params.x = floatX;
                params.y = floatY;
            }

            buildUI();
            windowManager.addView(root, params);
        } catch (Exception e) {
            Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        saveWindowState();
        stopVoiceListening();
        if (clipboardManager != null) {
            try {
                clipboardManager.removePrimaryClipChangedListener(clipListener);
            } catch (Exception ignored) {}
        }
        StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
        if (acc != null) acc.hideCursor();
        handler.removeCallbacks(repeatBackspace);
        handler.removeCallbacks(repeatDelete);
        handler.removeCallbacks(micSilenceTimeout);
        if (bgGradientAnim != null) bgGradientAnim.cancel();
        if (root != null && windowManager != null) {
            try {
                windowManager.removeView(root);
            } catch (Exception ignored) {}
            root = null;
        }
    }

    private void buildUI() {
        if (root == null) {
            root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
        } else {
            root.removeAllViews();
        }
        applyAppleGradientBg(root);
        root.setPadding(dp(8), dp(6), dp(8), dp(8));
        root.setAlpha(isTransparent ? 0.58f : 1.0f);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(4), dp(8), dp(4));

        titleView = new TextView(this);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        updateHeaderAndMicState();
        topBar.addView(titleView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Stick to bottom / detach button
        TextView dockBtn = new TextView(this);
        dockBtn.setText(isDockedBottom ? "⤒" : "⤓");
        dockBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        dockBtn.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        dockBtn.setPadding(dp(10), dp(2), dp(10), dp(2));
        attachPressAnimation(dockBtn);
        dockBtn.setOnClickListener(v -> toggleDockBottom());
        topBar.addView(dockBtn);

    TextView hideBtn = new TextView(this);
     hideBtn.setText("⌄");
     hideBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
     hideBtn.setTextColor(isDark ? Color.WHITE : Color.BLACK);
     hideBtn.setPadding(dp(10), dp(2), dp(10), dp(2));
     attachPressAnimation(hideBtn);
     hideBtn.setOnClickListener(v -> {
         saveWindowState();
         StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
         if (acc != null) acc.hideCursor();
         StickPadIME ime = StickPadIME.getInstance();
         if (ime != null) ime.requestHideSelf(0);
         stopSelf();
     });
     topBar.addView(hideBtn);


        if (!isDockedBottom) {
            TextView resizeHandle = new TextView(this);
            resizeHandle.setText("⤢");
            resizeHandle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            resizeHandle.setTextColor(isDark ? Color.WHITE : Color.BLACK);
            resizeHandle.setPadding(dp(10), dp(2), dp(6), dp(2));
            attachResizeListener(resizeHandle);
            topBar.addView(resizeHandle);
            attachDragListener(topBar);
        }

        root.addView(topBar);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        keysContainer = new LinearLayout(this);
        keysContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(keysContainer, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        if (toolScroll != null) {
            savedToolbarScrollY = toolScroll.getScrollY();
        }
        toolScroll = new ScrollView(this);
        toolScroll.setVerticalScrollBarEnabled(false);
        toolScroll.setPadding(dp(4), dp(4), dp(4), dp(4));
        toolScroll.setBackground(roundBg(
                isDark ? Color.parseColor("#E62C2C2E") : Color.parseColor("#E6E5E5EA"),
                14,
                isDark ? Color.parseColor("#2AFFFFFF") : Color.parseColor("#1A000000"),
                1));

        rightToolbar = new LinearLayout(this);
        rightToolbar.setOrientation(LinearLayout.VERTICAL);
        toolScroll.addView(rightToolbar);

        LinearLayout.LayoutParams toolLp = new LinearLayout.LayoutParams(
                dp(62), LinearLayout.LayoutParams.MATCH_PARENT);
        toolLp.setMargins(dp(6), 0, 0, 0);
        body.addView(toolScroll, toolLp);

        toolScroll.post(() -> toolScroll.scrollTo(0, savedToolbarScrollY));

        root.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        if (showTrackpad) {
            renderTrackpadView();
        } else if (showClipboard) {
            renderClipboardView();
        } else if (showShortcuts) {
            renderShortcutsView();
        } else if (showNumpad) {
            renderNumpadView();
        } else if (showSysControls) {
            renderSysControlsView();
        } else {
            renderKeys();
        }
        renderToolbar();
    }

    // MULTI-ITEM CLIPBOARD HISTORY PANEL
    private void renderClipboardView() {
        keysContainer.removeAllViews();
        captureCurrentClip();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(2), dp(4), dp(6));

        TextView lbl = new TextView(this);
        lbl.setText("Tap item to paste  •  Hold to delete");
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lbl.setTextColor(isDark ? Color.parseColor("#BBFFFFFF") : Color.parseColor("#BB000000"));
        header.addView(lbl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearAll = makeActionKey("CLEAR ALL", 0f, v -> {
            clipHistory.clear();
            saveClipHistory();
            renderClipboardView();
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28));
        clearAll.setPadding(dp(8), 0, dp(8), 0);
        clearAll.setLayoutParams(cLp);
        header.addView(clearAll);
        keysContainer.addView(header);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        if (clipHistory.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No copied items yet.");
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(24), dp(12), dp(24));
            empty.setTextColor(isDark ? Color.parseColor("#88FFFFFF") : Color.parseColor("#88000000"));
            list.addView(empty);
        } else {
            for (int i = 0; i < clipHistory.size(); i++) {
                final int idx = i;
                final String item = clipHistory.get(i);
                TextView row = new TextView(this);
                row.setText(item.length() > 80 ? item.substring(0, 80) + "…" : item);
                row.setMaxLines(2);
                row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                row.setTextColor(isDark ? Color.WHITE : Color.parseColor("#111111"));
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                row.setBackground(roundBg(
                        isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 8,
                        isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rLp.setMargins(0, dp(2), 0, dp(2));
                row.setLayoutParams(rLp);
                row.setOnClickListener(v -> {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.commitText(item);
                });
                row.setOnLongClickListener(v -> {
                    clipHistory.remove(idx);
                    saveClipHistory();
                    renderClipboardView();
                    return true;
                });
                list.addView(row);
            }
        }
        scroll.addView(list);
        keysContainer.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    // NUMPAD + BUILT-IN CALCULATOR
    private void renderNumpadView() {
        keysContainer.removeAllViews();

        LinearLayout calcBar = new LinearLayout(this);
        calcBar.setOrientation(LinearLayout.HORIZONTAL);
        calcBar.setGravity(Gravity.CENTER_VERTICAL);
        calcBar.setPadding(dp(6), dp(4), dp(6), dp(4));
        calcBar.setBackground(roundBg(
                isDark ? Color.parseColor("#FF1F1F24") : Color.WHITE, 10,
                isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        cbLp.setMargins(dp(2), 0, dp(2), dp(4));
        calcBar.setLayoutParams(cbLp);

        TextView calcDisplay = new TextView(this);
        String disp = calcExpression.isEmpty() ? "Calc: tap numbers/ops" :
                (calcResult.isEmpty() ? calcExpression : calcExpression + " = " + calcResult);
        calcDisplay.setText(disp);
        calcDisplay.setSingleLine(true);
        calcDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        calcDisplay.setTextColor(isDark ? Color.parseColor("#FFE5E5EA") : Color.parseColor("#FF1C1C1E"));
        calcBar.addView(calcDisplay, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView insertResBtn = makeActionKey("→", 0f, v -> {
            String out = !calcResult.isEmpty() ? calcResult : calcExpression;
            if (!out.isEmpty()) {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime != null) ime.commitText(out);
            }
        });
        insertResBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(28)));
        insertResBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
        insertResBtn.setTextColor(Color.WHITE);
        calcBar.addView(insertResBtn);

        TextView clearCalcBtn = makeActionKey("C", 0f, v -> {
            calcExpression = "";
            calcResult = "";
            calcDisplay.setText("Calc: tap numbers/ops");
        });
        LinearLayout.LayoutParams clrLp = new LinearLayout.LayoutParams(dp(34), dp(28));
        clrLp.setMargins(dp(4), 0, 0, 0);
        clearCalcBtn.setLayoutParams(clrLp);
        calcBar.addView(clearCalcBtn);

        keysContainer.addView(calcBar);

        String[][] pad = {
                {"7", "8", "9", "÷", "⌫"},
                {"4", "5", "6", "×", ":"},
                {"1", "2", "3", "-", ","},
                {"%", "0", ".", "+", "="}
        };

        for (String[] rowKeys : pad) {
            LinearLayout row = newRow();
            for (String k : rowKeys) {
                final String key = k;
                if (key.equals("⌫")) {
                    TextView bksp = makeActionKey("⌫", 1f, null);
                    bksp.setOnTouchListener((v, e) -> {
                        if (e.getAction() == MotionEvent.ACTION_DOWN) {
                            StickPadIME ime = StickPadIME.getInstance();
                            if (ime != null) ime.sendBackspace();
                            if (!calcExpression.isEmpty()) {
                                calcExpression = calcExpression.substring(0, calcExpression.length() - 1);
                                calcResult = "";
                                calcDisplay.setText(calcExpression.isEmpty() ? "Calc: tap numbers/ops" : calcExpression);
                            }
                            handler.postDelayed(repeatBackspace, 380);
                            return true;
                        } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                            handler.removeCallbacks(repeatBackspace);
                            return true;
                        }
                        return false;
                    });
                    row.addView(bksp);
                } else if (key.equals("=")) {
                    TextView eqBtn = makeActionKey("=", 1f, v -> {
                        if (!calcExpression.isEmpty()) {
                            String res = evalExpression(calcExpression);
                            if (res != null) {
                                calcResult = res;
                                calcDisplay.setText(calcExpression + " = " + calcResult);
                            } else {
                                Toast.makeText(this, "Invalid expression", Toast.LENGTH_SHORT).show();
                            }
                        } else {
                            StickPadIME ime = StickPadIME.getInstance();
                            if (ime != null) ime.commitText("=");
                        }
                    });
                    eqBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 9, Color.WHITE, 1));
                    eqBtn.setTextColor(Color.WHITE);
                    row.addView(eqBtn);
                } else {
                    TextView btn = makeCharKey(key, 1f);
                    btn.setOnClickListener(v -> {
                        pulseGradient();
                        StickPadIME ime = StickPadIME.getInstance();
                        if (ime != null) ime.commitText(key);

                        if (!key.equals(":") && !key.equals(",")) {
                            if (!calcResult.isEmpty() && "+-×÷%".contains(key)) {
                                calcExpression = calcResult + key;
                            } else if (!calcResult.isEmpty()) {
                                calcExpression = key;
                            } else {
                                calcExpression += key;
                            }
                            calcResult = "";
                            calcDisplay.setText(calcExpression);
                        }
                    });
                    row.addView(btn);
                }
            }
            keysContainer.addView(row, rowParams());
        }

        LinearLayout bottom = newRow();
        bottom.addView(makeActionKey("(", 0.8f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.commitText("(");
            calcExpression += "(";
            calcResult = "";
            calcDisplay.setText(calcExpression);
        }));
        bottom.addView(makeActionKey(")", 0.8f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.commitText(")");
            calcExpression += ")";
            calcResult = "";
            calcDisplay.setText(calcExpression);
        }));
        bottom.addView(makeActionKey("SPACE", 2.0f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.commitText(" ");
        }));
        bottom.addView(makeActionKey("↵", 1.2f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendEnter();
        }));
        keysContainer.addView(bottom, rowParams());
    }

    private String evalExpression(String raw) {
        try {
            final String expr = raw.replace("×", "*").replace("÷", "/").replace(" ", "");
            double val = new Object() {
                int pos = -1, ch;
                void nextChar() { ch = (++pos < expr.length()) ? expr.charAt(pos) : -1; }
                boolean eat(int charToEat) {
                    while (ch == ' ') nextChar();
                    if (ch == charToEat) { nextChar(); return true; }
                    return false;
                }
                double parse() {
                    nextChar();
                    double x = parseExpression();
                    if (pos < expr.length()) throw new RuntimeException("Unexpected: " + (char) ch);
                    return x;
                }
                double parseExpression() {
                    double x = parseTerm();
                    for (;;) {
                        if (eat('+')) x += parseTerm();
                        else if (eat('-')) x -= parseTerm();
                        else return x;
                    }
                }
                double parseTerm() {
                    double x = parseFactor();
                    for (;;) {
                        if (eat('*')) x *= parseFactor();
                        else if (eat('/')) x /= parseFactor();
                        else if (eat('%')) x %= parseFactor();
                        else return x;
                    }
                }
                double parseFactor() {
                    if (eat('+')) return +parseFactor();
                    if (eat('-')) return -parseFactor();
                    double x;
                    int startPos = this.pos;
                    if (eat('(')) {
                        x = parseExpression();
                        eat(')');
                    } else if ((ch >= '0' && ch <= '9') || ch == '.') {
                        while ((ch >= '0' && ch <= '9') || ch == '.') nextChar();
                        x = Double.parseDouble(expr.substring(startPos, this.pos));
                    } else {
                        throw new RuntimeException("Unexpected: " + (char) ch);
                    }
                    return x;
                }
            }.parse();

            if (Double.isNaN(val) || Double.isInfinite(val)) return "Error";
            if (val == Math.rint(val)) return String.valueOf((long) val);
            return String.format("%.4f", val).replaceAll("0+$", "").replaceAll("\\.$", "");
        } catch (Exception e) {
            return null;
        }
    }

    private void refreshSuggestions() {
        if (suggestionBar == null) return;
        suggestionBar.removeAllViews();

        List<String> list = WordPredictor.getSuggestions(this, currentWord, 3);
        for (String s : list) {
            TextView chip = new TextView(this);
            chip.setText(s.length() > 16 ? s.substring(0, 16) + "…" : s);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setTextColor(isDark ? Color.WHITE : Color.BLACK);
            chip.setBackground(roundBg(
                    isDark ? Color.parseColor("#FF2A2A35") : Color.parseColor("#FFE4E7F2"), 6,
                    isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime != null) {
                    for (int i = 0; i < currentWord.length(); i++) ime.sendBackspace();
                    ime.commitText(s + " ");
                    WordPredictor.recordWord(this, s);
                    currentWord = "";
                    refreshSuggestions();
                }
            });
            suggestionBar.addView(chip);
        }

        if (currentWord.length() >= 2) {
            TextView addWordBtn = new TextView(this);
            addWordBtn.setText("+ " + currentWord);
            addWordBtn.setGravity(Gravity.CENTER);
            addWordBtn.setSingleLine(true);
            addWordBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            addWordBtn.setTypeface(Typeface.DEFAULT_BOLD);
            addWordBtn.setTextColor(Color.WHITE);
            addWordBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
            addWordBtn.setPadding(dp(8), 0, dp(8), 0);
            LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
            addLp.setMargins(dp(2), 0, dp(2), 0);
            addWordBtn.setLayoutParams(addLp);
            addWordBtn.setOnClickListener(v -> {
                WordPredictor.addCustomWord(this, currentWord);
                Toast.makeText(this, "Saved word: " + currentWord, Toast.LENGTH_SHORT).show();
                refreshSuggestions();
            });
            suggestionBar.addView(addWordBtn);
        }
    }

    // Trackpad + Swipe Area + Arrow Bar
    private void renderTrackpadView() {
        keysContainer.removeAllViews();

        StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
        if (acc == null) {
            TextView prompt = new TextView(this);
            prompt.setText("Enable StickPad Accessibility Service to move & click across all apps.");
            prompt.setGravity(Gravity.CENTER);
            prompt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            prompt.setTextColor(isDark ? Color.WHITE : Color.BLACK);
            prompt.setPadding(dp(12), dp(16), dp(12), dp(12));
            keysContainer.addView(prompt);

            TextView openAcc = makeActionKey("OPEN ACCESSIBILITY SETTINGS", 0f, v -> {
                Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            });
            openAcc.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
            openAcc.setTextColor(Color.WHITE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
            lp.setMargins(dp(16), dp(4), dp(16), dp(8));
            openAcc.setLayoutParams(lp);
            keysContainer.addView(openAcc);
            return;
        }

        acc.showCursor();

        LinearLayout topCtrl = new LinearLayout(this);
        topCtrl.setOrientation(LinearLayout.HORIZONTAL);
        topCtrl.setGravity(Gravity.CENTER_VERTICAL);
        topCtrl.setPadding(dp(2), 0, dp(2), dp(2));

        final TextView sensToggleBtn = makeActionKey("", 0f, null);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28));
        stLp.setMargins(0, 0, dp(6), 0);
        sensToggleBtn.setPadding(dp(10), 0, dp(10), 0);
        sensToggleBtn.setLayoutParams(stLp);

        final TextView scrollSensToggleBtn = makeActionKey("", 0f, null);
        LinearLayout.LayoutParams sstLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28));
        scrollSensToggleBtn.setPadding(dp(10), 0, dp(10), 0);
        scrollSensToggleBtn.setLayoutParams(sstLp);

        LinearLayout mainPad = new LinearLayout(this);
        mainPad.setOrientation(LinearLayout.HORIZONTAL);
        mainPad.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        int curStep = Math.round((padSensitivity - 0.4f) * 10f);
        final View sensPill = makeVerticalPillSlider(
                "🖱",
                46,
                Math.max(0, Math.min(46, curStep)),
                false,
                val -> {
                    padSensitivity = 0.4f + (val / 10f);
                    sensToggleBtn.setText("✕ Pad " + String.format("%.1fx", padSensitivity));
                    saveWindowState();
                }
        );
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                dp(56), LinearLayout.LayoutParams.MATCH_PARENT);
        spLp.setMargins(0, dp(2), dp(6), dp(2));
        sensPill.setVisibility(showSensBar ? View.VISIBLE : View.GONE);
        mainPad.addView(sensPill, spLp);

        int curScrStep = Math.round((scrollSensitivity - 1.0f) * 10f);
        final View scrPill = makeVerticalPillSlider(
                "⇅",
                90,
                Math.max(0, Math.min(90, curScrStep)),
                false,
                val -> {
                    scrollSensitivity = 1.0f + (val / 10f);
                    scrollSensToggleBtn.setText("✕ Scr " + String.format("%.1fx", scrollSensitivity));
                    saveWindowState();
                }
        );
        LinearLayout.LayoutParams scrLp = new LinearLayout.LayoutParams(
                dp(56), LinearLayout.LayoutParams.MATCH_PARENT);
        scrLp.setMargins(0, dp(2), dp(6), dp(2));
        scrPill.setVisibility(showScrollSensBar ? View.VISIBLE : View.GONE);
        mainPad.addView(scrPill, scrLp);

        final Runnable refreshSensButtons = () -> {
            sensToggleBtn.setText(showSensBar
                    ? "✕ Pad " + String.format("%.1fx", padSensitivity)
                    : "⚙ Pad " + String.format("%.1fx", padSensitivity));
            scrollSensToggleBtn.setText(showScrollSensBar
                    ? "✕ Scr " + String.format("%.1fx", scrollSensitivity)
                    : "⇅ Scr " + String.format("%.1fx", scrollSensitivity));
            sensPill.setVisibility(showSensBar ? View.VISIBLE : View.GONE);
            scrPill.setVisibility(showScrollSensBar ? View.VISIBLE : View.GONE);
        };
        refreshSensButtons.run();

        attachPressAnimation(sensToggleBtn);
        sensToggleBtn.setOnClickListener(v -> {
            pulseGradient();
            showSensBar = !showSensBar;
            if (showSensBar) showScrollSensBar = false;
            refreshSensButtons.run();
        });

        attachPressAnimation(scrollSensToggleBtn);
        scrollSensToggleBtn.setOnClickListener(v -> {
            pulseGradient();
            showScrollSensBar = !showScrollSensBar;
            if (showScrollSensBar) showSensBar = false;
            refreshSensButtons.run();
        });

        topCtrl.addView(sensToggleBtn);
        topCtrl.addView(scrollSensToggleBtn);
        keysContainer.addView(topCtrl);

        LinearLayout padCol = new LinearLayout(this);
        padCol.setOrientation(LinearLayout.VERTICAL);
        padCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView trackArea = new TextView(this);
        trackArea.setText("TRACKPAD\n(Drag to move cursor • Tap to click)");
        trackArea.setGravity(Gravity.CENTER);
        trackArea.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        trackArea.setTextColor(isDark ? Color.parseColor("#88FFFFFF") : Color.parseColor("#88000000"));
        trackArea.setBackground(roundBg(
                isDark ? Color.parseColor("#FF202028") : Color.parseColor("#FFE8EAF4"), 10,
                isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#33000000"), 1));
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 3f);
        tpLp.setMargins(0, dp(2), 0, dp(3));
        trackArea.setLayoutParams(tpLp);
        trackArea.setOnTouchListener(new View.OnTouchListener() {
            float lastX, lastY, totalMove;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        lastX = e.getRawX();
                        lastY = e.getRawY();
                        totalMove = 0f;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - lastX;
                        float dy = e.getRawY() - lastY;
                        totalMove += Math.abs(dx) + Math.abs(dy);
                        acc.moveCursor(dx * padSensitivity, dy * padSensitivity);
                        lastX = e.getRawX();
                        lastY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (totalMove < dp(8)) acc.performTap();
                        return true;
                }
                return false;
            }
        });

        TextView swipeArea = new TextView(this);
        swipeArea.setText("SWIPE / SCROLL AREA");
        swipeArea.setGravity(Gravity.CENTER);
        swipeArea.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        swipeArea.setTextColor(isDark ? Color.parseColor("#BBFFFFFF") : Color.parseColor("#BB000000"));
        swipeArea.setBackground(roundBg(
                isDark ? Color.parseColor("#FF2B2B3A") : Color.parseColor("#FFD9DCEE"), 8,
                isDark ? Color.parseColor("#554A6CF7") : Color.parseColor("#554A6CF7"), 1));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        swLp.setMargins(0, dp(2), 0, dp(2));
        swipeArea.setLayoutParams(swLp);

        swipeArea.setOnTouchListener(new View.OnTouchListener() {
            float startX, startY;
            boolean holdTriggered = false;
            boolean moved = false;
            final Runnable holdTask = () -> {
                if (!moved) {
                    holdTriggered = true;
                    acc.performLongPress();
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = e.getRawX();
                        startY = e.getRawY();
                        holdTriggered = false;
                        moved = false;
                        handler.postDelayed(holdTask, 380);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!moved && (Math.abs(e.getRawX() - startX) > dp(10)
                                || Math.abs(e.getRawY() - startY) > dp(10))) {
                            moved = true;
                            handler.removeCallbacks(holdTask);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        handler.removeCallbacks(holdTask);
                        if (!holdTriggered) {
                            float dx = (e.getRawX() - startX) * scrollSensitivity;
                            float dy = (e.getRawY() - startY) * scrollSensitivity;
                            if (Math.abs(dx) > dp(12) || Math.abs(dy) > dp(12)) {
                                acc.performSwipeFromCursor(dx, dy, 260);
                            } else if (!moved) {
                                acc.performTap();
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        handler.removeCallbacks(holdTask);
                        return true;
                }
                return false;
            }
        });

        padCol.addView(trackArea);
        padCol.addView(swipeArea);
        mainPad.addView(padCol);
        keysContainer.addView(mainPad);

        LinearLayout arrowBar = new LinearLayout(this);
        arrowBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        abLp.setMargins(0, dp(3), 0, 0);
        arrowBar.setLayoutParams(abLp);

        arrowBar.addView(makeActionKey("▲", 0.7f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendArrowKey(KeyEvent.KEYCODE_DPAD_UP);
        }));
        arrowBar.addView(makeActionKey("▼", 0.7f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendArrowKey(KeyEvent.KEYCODE_DPAD_DOWN);
        }));
        arrowBar.addView(makeActionKey("◄", 1.3f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendArrowKey(KeyEvent.KEYCODE_DPAD_LEFT);
        }));
        arrowBar.addView(makeActionKey("►", 1.3f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendArrowKey(KeyEvent.KEYCODE_DPAD_RIGHT);
        }));

        keysContainer.addView(arrowBar);
    }

    // 2-Column Shortcut Maker with compact QWERTY rows
    private void renderShortcutsView() {
        keysContainer.removeAllViews();

        LinearLayout twoCol = new LinearLayout(this);
        twoCol.setOrientation(LinearLayout.HORIZONTAL);
        twoCol.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setPadding(dp(2), dp(2), dp(4), dp(2));
        leftCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1.55f));

        LinearLayout fieldRow = new LinearLayout(this);
        fieldRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams frLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(30));
        frLp.setMargins(0, 0, 0, dp(3));
        fieldRow.setLayoutParams(frLp);

        TextView labelBox = new TextView(this);
        labelBox.setText(draftLabel.isEmpty() ? "Label..." : draftLabel);
        labelBox.setSingleLine(true);
        labelBox.setGravity(Gravity.CENTER_VERTICAL);
        labelBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        labelBox.setPadding(dp(6), 0, dp(6), 0);
        labelBox.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        labelBox.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 6,
                activeDraftField == 0 ? Color.parseColor("#FF4A6CF7") : Color.parseColor("#44FFFFFF"),
                activeDraftField == 0 ? 2 : 1));
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lbLp.setMargins(0, 0, dp(3), 0);
        labelBox.setLayoutParams(lbLp);
        labelBox.setOnClickListener(v -> { activeDraftField = 0; renderShortcutsView(); });
        fieldRow.addView(labelBox);

        TextView valueBox = new TextView(this);
        valueBox.setText(draftValue.isEmpty() ? "Value / Combo..." : draftValue);
        valueBox.setSingleLine(true);
        valueBox.setGravity(Gravity.CENTER_VERTICAL);
        valueBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        valueBox.setPadding(dp(6), 0, dp(6), 0);
        valueBox.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        valueBox.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 6,
                activeDraftField == 1 ? Color.parseColor("#FF4A6CF7") : Color.parseColor("#44FFFFFF"),
                activeDraftField == 1 ? 2 : 1));
        valueBox.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.3f));
        valueBox.setOnClickListener(v -> { activeDraftField = 1; renderShortcutsView(); });
        fieldRow.addView(valueBox);
        leftCol.addView(fieldRow);

        LinearLayout modRow = new LinearLayout(this);
        modRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams modLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(28));
        modLp.setMargins(0, 0, 0, dp(2));
        modRow.setLayoutParams(modLp);

        TextView mCtrl = makeActionKey(draftCtrl ? "CTRL*" : "CTRL", 1f, v -> {
            draftCtrl = !draftCtrl;
            if (draftCtrl) appendDraftText("CTRL+");
            renderShortcutsView();
        });
        if (draftCtrl) mCtrl.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
        modRow.addView(mCtrl);

        TextView mShift = makeActionKey(draftShift ? "SHIFT*" : "SHIFT", 1f, v -> {
            draftShift = !draftShift;
            if (draftShift) appendDraftText("SHIFT+");
            renderShortcutsView();
        });
        if (draftShift) mShift.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
        modRow.addView(mShift);

        TextView mAlt = makeActionKey(draftAlt ? "ALT*" : "ALT", 1f, v -> {
            draftAlt = !draftAlt;
            if (draftAlt) appendDraftText("ALT+");
            renderShortcutsView();
        });
        if (draftAlt) mAlt.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
        modRow.addView(mAlt);

        modRow.addView(makeActionKey("DEL", 0.9f, v -> {
            appendDraftText("DEL");
            renderShortcutsView();
        }));
        leftCol.addView(modRow);

        String[][] miniRows = draftSym ? new String[][]{
                {"1","2","3","4","5","6","7","8","9","0"},
                {"@","#","$","%","&","*","-","+","(",")"},
                {".",",","?","!",":",";","/","_","'","\""}
        } : new String[][]{
                {"q","w","e","r","t","y","u","i","o","p"},
                {"a","s","d","f","g","h","j","k","l"},
                {"z","x","c","v","b","n","m"}
        };

        LinearLayout miniKeysWrap = new LinearLayout(this);
        miniKeysWrap.setOrientation(LinearLayout.VERTICAL);
        miniKeysWrap.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        for (String[] rKeys : miniRows) {
            LinearLayout mr = new LinearLayout(this);
            mr.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(26));
            mrLp.setMargins(0, dp(1), 0, dp(1));
            mr.setLayoutParams(mrLp);
            for (String raw : rKeys) {
                final String ch = (draftShift && !draftSym) ? raw.toUpperCase() : raw;
                TextView mk = new TextView(this);
                mk.setText(ch);
                mk.setGravity(Gravity.CENTER);
                mk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                mk.setTextColor(isDark ? Color.WHITE : Color.BLACK);
                mk.setBackground(roundBg(
                        isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 5,
                        isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
                LinearLayout.LayoutParams mkLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                mkLp.setMargins(dp(1), dp(1), dp(1), dp(1));
                mk.setLayoutParams(mkLp);
                mk.setOnClickListener(v -> {
                    appendDraftText(ch);
                    draftShift = false;
                    draftCtrl = false;
                    draftAlt = false;
                    renderShortcutsView();
                });
                mr.addView(mk);
            }
            miniKeysWrap.addView(mr);
        }
        leftCol.addView(miniKeysWrap);

        LinearLayout miniActions = new LinearLayout(this);
        miniActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams maLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(30));
        maLp.setMargins(0, dp(3), 0, 0);
        miniActions.setLayoutParams(maLp);

        miniActions.addView(makeActionKey(draftSym ? "ABC" : "123", 0.7f, v -> {
            draftSym = !draftSym;
            renderShortcutsView();
        }));
        miniActions.addView(makeActionKey("SPC", 0.8f, v -> {
            appendDraftText(" ");
            renderShortcutsView();
        }));
        miniActions.addView(makeActionKey("⌫", 0.6f, v -> {
            if (activeDraftField == 0 && draftLabel.length() > 0)
                draftLabel = draftLabel.substring(0, draftLabel.length() - 1);
            else if (activeDraftField == 1 && draftValue.length() > 0)
                draftValue = draftValue.substring(0, draftValue.length() - 1);
            renderShortcutsView();
        }));
        miniActions.addView(makeActionKey("CLIP", 0.7f, v -> {
            captureCurrentClip();
            if (!clipHistory.isEmpty()) {
                appendDraftText(clipHistory.get(0));
                renderShortcutsView();
            }
        }));
        TextView saveBtn = makeActionKey("SAVE", 0.8f, v -> {
            String val = draftValue.trim();
            if (val.isEmpty()) {
                Toast.makeText(this, "Enter or paste a value", Toast.LENGTH_SHORT).show();
                return;
            }
            String lbl = draftLabel.trim().isEmpty()
                    ? (val.length() > 14 ? val.substring(0, 14) + "…" : val)
                    : draftLabel.trim();
            ShortcutManager.add(this, lbl, val);
            draftLabel = "";
            draftValue = "";
            draftCtrl = false;
            draftAlt = false;
            draftShift = false;
            renderShortcutsView();
        });
        saveBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 6, Color.WHITE, 1));
        saveBtn.setTextColor(Color.WHITE);
        miniActions.addView(saveBtn);
        leftCol.addView(miniActions);

        View div = new View(this);
        div.setBackgroundColor(isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#33000000"));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                dp(1), LinearLayout.LayoutParams.MATCH_PARENT);
        dLp.setMargins(dp(4), dp(2), dp(4), dp(2));

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setPadding(dp(2), dp(2), dp(2), dp(2));
        rightCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView savedTitle = new TextView(this);
        savedTitle.setText("Saved (Hold del)");
        savedTitle.setTypeface(Typeface.DEFAULT_BOLD);
        savedTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        savedTitle.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        rightCol.addView(savedTitle);

        ScrollView scroll = new ScrollView(this);
        LinearLayout listLayout = new LinearLayout(this);
        listLayout.setOrientation(LinearLayout.VERTICAL);

        List<ShortcutManager.Shortcut> list = ShortcutManager.loadAll(this);
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No saved shortcuts.");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setPadding(dp(4), dp(12), dp(4), dp(12));
            empty.setTextColor(isDark ? Color.parseColor("#88FFFFFF") : Color.parseColor("#88000000"));
            listLayout.addView(empty);
        } else {
            for (int i = 0; i < list.size(); i++) {
                final int idx = i;
                final ShortcutManager.Shortcut s = list.get(i);
                TextView chip = new TextView(this);
                chip.setText(s.label);
                chip.setGravity(Gravity.CENTER);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                chip.setTextColor(isDark ? Color.WHITE : Color.parseColor("#111111"));
                chip.setBackground(roundBg(
                        isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 7,
                        isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"), 1));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(34));
                clp.setMargins(0, dp(2), 0, dp(2));
                chip.setLayoutParams(clp);
                chip.setOnClickListener(v -> executeShortcut(s.value));
                chip.setOnLongClickListener(v -> {
                    ShortcutManager.remove(this, idx);
                    Toast.makeText(this, "Deleted shortcut", Toast.LENGTH_SHORT).show();
                    renderShortcutsView();
                    return true;
                });
                listLayout.addView(chip);
            }
        }
        scroll.addView(listLayout);
        rightCol.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        twoCol.addView(leftCol);
        twoCol.addView(div, dLp);
        twoCol.addView(rightCol);
        keysContainer.addView(twoCol);
    }

    private void appendDraftText(String txt) {
        if (activeDraftField == 0) draftLabel += txt;
        else draftValue += txt;
    }

    private void renderKeys() {
        keysContainer.removeAllViews();

        suggestionBar = new LinearLayout(this);
        suggestionBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sugLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(30));
        sugLp.setMargins(0, 0, 0, dp(3));
        keysContainer.addView(suggestionBar, sugLp);
        refreshSuggestions();

        if (isQwerty) {
            addKeyRow(new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"}, 1f);

            LinearLayout qwertyZone = new LinearLayout(this);
            qwertyZone.setOrientation(LinearLayout.VERTICAL);
            qwertyZone.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 3f));

            LinearLayout r1 = newRow();
            for (String k : new String[]{"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"}) {
                r1.addView(makeCharKey(k, getKeyWeight(k)));
            }
            qwertyZone.addView(r1, rowParams());

            LinearLayout r2 = newRow();
            for (String k : new String[]{"a", "s", "d", "f", "g", "h", "j", "k", "l"}) {
                r2.addView(makeCharKey(k, getKeyWeight(k)));
            }
            qwertyZone.addView(r2, rowParams());

            LinearLayout r3 = newRow();
            TextView rowShift = makeActionKey(shiftState == 2 ? "S+" : (shiftState == 1 ? "S*" : "S"), 1.35f, v -> {
                long now = System.currentTimeMillis();
                if (now - lastShiftTap < 350) shiftState = (shiftState == 2) ? 0 : 2;
                else shiftState = (shiftState == 0) ? 1 : 0;
                lastShiftTap = now;
                renderKeys();
            });
            if (shiftState > 0) rowShift.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
            r3.addView(rowShift);

            for (String k : new String[]{"z", "x", "c", "v", "b", "n", "m"}) {
                r3.addView(makeCharKey(k, getKeyWeight(k)));
            }

            TextView bksp = makeActionKey("⌫", 1.5f, null);
            bksp.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.sendBackspace();
                    if (!currentWord.isEmpty()) {
                        currentWord = currentWord.substring(0, currentWord.length() - 1);
                        refreshSuggestions();
                    }
                    handler.postDelayed(repeatBackspace, 380);
                    return true;
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    handler.removeCallbacks(repeatBackspace);
                    return true;
                }
                return false;
            });
            r3.addView(bksp);
            qwertyZone.addView(r3, rowParams());

            keysContainer.addView(qwertyZone);
        } else {
            addKeyRow(new String[]{".", ",", "?", "!", ":", ";", "'", "\"", "-", "_"}, 1f);
            addKeyRow(new String[]{"(", ")", "[", "]", "{", "}", "/", "\\", "@", "#"}, 1f);
            addKeyRow(new String[]{"+", "=", "*", "%", "&", "$", "^", "~", "|", "`"}, 1f);
            LinearLayout row4 = newRow();
            for (String k : new String[]{"<", ">", "₹", "…", "•", "°", "©"}) {
                row4.addView(makeCharKey(k, 1f));
            }
            TextView bksp = makeActionKey("⌫", 1.6f, null);
            bksp.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.sendBackspace();
                    if (!currentWord.isEmpty()) {
                        currentWord = currentWord.substring(0, currentWord.length() - 1);
                        refreshSuggestions();
                    }
                    handler.postDelayed(repeatBackspace, 380);
                    return true;
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    handler.removeCallbacks(repeatBackspace);
                    return true;
                }
                return false;
            });
            row4.addView(bksp);
            keysContainer.addView(row4, rowParams());
        }

        LinearLayout bottom = newRow();

        // C (Control)
        TextView ctrlBtn = makeActionKey(ctrlActive ? "C*" : "C", 1.1f, v -> {
            ctrlActive = !ctrlActive;
            renderKeys();
        });
        if (ctrlActive) ctrlBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(ctrlBtn);

        // S (Shift / Caps)
        TextView shiftBtn = makeActionKey(
                shiftState == 2 ? "S+" : (shiftState == 1 ? "S*" : "S"),
                1.1f,
                v -> {
                    long now = System.currentTimeMillis();
                    if (now - lastShiftTap < 350) shiftState = (shiftState == 2) ? 0 : 2;
                    else shiftState = (shiftState == 0) ? 1 : 0;
                    lastShiftTap = now;
                    renderKeys();
                });
        if (shiftState > 0) shiftBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(shiftBtn);

        // . (tap) / A = ALT (press & hold 350ms)
        final TextView altDotBtn = makeActionKey(altActive ? "A*" : ".", 1.0f, null);
        if (altActive) altDotBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        final boolean[] altLongTriggered = {false};
        final Runnable altHoldTask = () -> {
            altLongTriggered[0] = true;
            altActive = !altActive;
            renderKeys();
        };
        altDotBtn.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    altLongTriggered[0] = false;
                    handler.postDelayed(altHoldTask, 350);
                    return true;
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(altHoldTask);
                    if (!altLongTriggered[0]) {
                        pulseGradient();
                        handleSingleCharTap(".", ".");
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(altHoldTask);
                    return true;
            }
            return false;
        });
        bottom.addView(altDotBtn);

        // SPACE
        TextView spaceBtn = makeActionKey("SPACE", 2.8f, null);
        spaceBtn.setOnTouchListener(new View.OnTouchListener() {
            float lastX;
            boolean swiped = false;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime == null) return false;
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        lastX = e.getRawX();
                        swiped = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - lastX;
                        if (Math.abs(dx) > dp(14)) {
                            swiped = true;
                            ime.moveTextCursor(dx > 0 ? 1 : -1);
                            lastX = e.getRawX();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!swiped) {
                            if (!currentWord.isEmpty()) {
                                WordPredictor.recordWord(StickPadOverlayService.this, currentWord);
                                currentWord = "";
                                refreshSuggestions();
                            }
                            long now = System.currentTimeMillis();
                            if (now - lastSpaceTap < 400 && ime.replaceLastSpaceWithPeriod()) {
                                lastSpaceTap = 0;
                            } else {
                                ime.commitText(" ");
                                lastSpaceTap = now;
                            }
                        }
                        return true;
                }
                return false;
            }
        });
        bottom.addView(spaceBtn);

        // , (tap) / D = DEL (press & hold 350ms)
        final TextView delCommaBtn = makeActionKey(",", 1.0f, null);
        final boolean[] delLongTriggered = {false};
        final Runnable delHoldTask = () -> {
            delLongTriggered[0] = true;
            delCommaBtn.setText("D");
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendDelete();
            handler.postDelayed(repeatDelete, 65);
        };
        delCommaBtn.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    delLongTriggered[0] = false;
                    handler.postDelayed(delHoldTask, 350);
                    return true;
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(delHoldTask);
                    handler.removeCallbacks(repeatDelete);
                    delCommaBtn.setText(",");
                    if (!delLongTriggered[0]) {
                        pulseGradient();
                        handleSingleCharTap(",", ",");
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(delHoldTask);
                    handler.removeCallbacks(repeatDelete);
                    delCommaBtn.setText(",");
                    return true;
            }
            return false;
        });
        bottom.addView(delCommaBtn);

        // Enter
        bottom.addView(makeActionKey("↵", 1.2f, v -> {
            if (!currentWord.isEmpty()) {
                WordPredictor.recordWord(this, currentWord);
                currentWord = "";
                refreshSuggestions();
            }
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) {
                String nextPrefix = getNextListPrefix(ime.getTextBefore(200));
                if (nextPrefix != null) {
                    ime.commitText("\n" + nextPrefix);
                } else {
                    ime.sendEnter();
                }
            }
        }));
        keysContainer.addView(bottom, rowParams());
    }

    private void handleSingleCharTap(String raw, String label) {
        StickPadIME ime = StickPadIME.getInstance();
        if (ime == null) return;

        if (ctrlActive || altActive) {
            int meta = 0;
            if (ctrlActive) meta |= KeyEvent.META_CTRL_ON;
            if (altActive) meta |= KeyEvent.META_ALT_ON;
            if (shiftState > 0) meta |= KeyEvent.META_SHIFT_ON;

            int kc = toKeyCode(raw);
            if (kc != KeyEvent.KEYCODE_UNKNOWN) {
                if (meta == KeyEvent.META_CTRL_ON && (
                        kc == KeyEvent.KEYCODE_A || kc == KeyEvent.KEYCODE_C
                        || kc == KeyEvent.KEYCODE_X || kc == KeyEvent.KEYCODE_V
                        || kc == KeyEvent.KEYCODE_Z || kc == KeyEvent.KEYCODE_Y)) {
                    ime.performCtrlAction(kc);
                } else {
                    ime.sendKeyWithMeta(kc, meta);
                }
            }
            ctrlActive = false;
            altActive = false;
            if (shiftState == 1) shiftState = 0;
            currentWord = "";
            renderKeys();
            return;
        }

        ime.commitText(label);
        if (label.length() == 1 && Character.isLetterOrDigit(label.charAt(0))) {
            currentWord += label.toLowerCase();
        } else {
            currentWord = "";
        }
        refreshSuggestions();

        if (shiftState == 1) {
            shiftState = 0;
            renderKeys();
        }
    }

    private void renderToolbar() {
        rightToolbar.removeAllViews();

        if (showTrackpad) {
            StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();

            TextView exitBtn = makeToolBtn("→", v -> {
                showTrackpad = false;
                if (acc != null) acc.hideCursor();
                buildUI();
            });
            exitBtn.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));

            TextView rightBtn = makeToolBtn("R", v -> {
                if (acc != null) acc.performLongPress();
            });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
            rLp.setMargins(0, dp(4), 0, dp(4));
            rightBtn.setLayoutParams(rLp);

            TextView leftBtn = makeToolBtn("L", v -> {
                if (acc != null) acc.performTap();
            });
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
            lLp.setMargins(0, dp(2), 0, dp(4));
            leftBtn.setLayoutParams(lLp);

            TextView scrollArea = new TextView(this);
            scrollArea.setText("⇅");
            scrollArea.setGravity(Gravity.CENTER);
            scrollArea.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            scrollArea.setTextColor(isDark ? Color.parseColor("#BBFFFFFF") : Color.parseColor("#BB1C1C1E"));
            scrollArea.setBackground(roundBg(
                    isDark ? Color.parseColor("#FF2B2B3A") : Color.parseColor("#FFD9DCEE"),
                    10,
                    isDark ? Color.parseColor("#554A6CF7") : Color.parseColor("#554A6CF7"),
                    1));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(120));
            sLp.setMargins(0, dp(2), 0, dp(2));
            scrollArea.setLayoutParams(sLp);
            scrollArea.setOnTouchListener(new View.OnTouchListener() {
                float lastY;
                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    if (acc == null) return false;
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            lastY = e.getRawY();
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            float dy = e.getRawY() - lastY;
                            if (Math.abs(dy) > dp(6)) {
                                float scaledDy = dy * scrollSensitivity;
                                float maxStep = dp(180);
                                scaledDy = Math.max(-maxStep, Math.min(maxStep, scaledDy));
                                acc.performSwipeFromCursor(0, scaledDy, 110);
                                lastY = e.getRawY();
                            }
                            return true;
                    }
                    return false;
                }
            });

            rightToolbar.addView(exitBtn);
            rightToolbar.addView(rightBtn);
            rightToolbar.addView(leftBtn);
            rightToolbar.addView(scrollArea);
            return;
        }

        rightToolbar.addView(makeToolBtn(isDockedBottom ? "⤒" : "⤓", v -> toggleDockBottom()));
        rightToolbar.addView(makeToolBtn("🖱", v -> {
            showTrackpad = true;
            showShortcuts = false;
            showClipboard = false;
            showNumpad = false;
            showSysControls = false;
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(isTransparent ? "●" : "◐", v -> {
            isTransparent = !isTransparent;
            root.setAlpha(isTransparent ? 0.58f : 1.0f);
            renderToolbar();
        }));
        rightToolbar.addView(makeToolBtn(showShortcuts ? "↩" : "⌥", v -> {
            showShortcuts = !showShortcuts;
            if (showShortcuts) {
                showTrackpad = false;
                showClipboard = false;
                showNumpad = false;
                showSysControls = false;
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(showClipboard ? "↩" : "📋", v -> {
            showClipboard = !showClipboard;
            if (showClipboard) {
                showTrackpad = false;
                showShortcuts = false;
                showNumpad = false;
                showSysControls = false;
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(showNumpad ? "↩" : "123", v -> {
            showNumpad = !showNumpad;
            if (showNumpad) {
                showTrackpad = false;
                showShortcuts = false;
                showClipboard = false;
                showSysControls = false;
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn((showShortcuts || showClipboard || showNumpad || showSysControls) ? "ABC" : (isQwerty ? "#+=" : "ABC"), v -> {
            if (showShortcuts || showClipboard || showNumpad || showSysControls) {
                showShortcuts = false;
                showClipboard = false;
                showNumpad = false;
                showSysControls = false;
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            } else {
                isQwerty = !isQwerty;
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(showSysControls ? "↩" : "▶", v -> {
            showSysControls = !showSysControls;
            if (showSysControls) {
                showTrackpad = false;
                showShortcuts = false;
                showClipboard = false;
                showNumpad = false;
                StickPadAccessibilityService acc = StickPadAccessibilityService.getInstance();
                if (acc != null) acc.hideCursor();
            }
            buildUI();
        }));
        micBtn = makeToolBtn(isListening ? "□" : "⏯", v -> {
            if (isListening) stopVoiceListening();
            else startVoiceListening();
        });
        rightToolbar.addView(micBtn);
        rightToolbar.addView(makeToolBtn("←", v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.performUndo();
        }));
        rightToolbar.addView(makeToolBtn("→", v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.performRedo();
        }));
        rightToolbar.addView(makeToolBtn(isDark ? "☀" : "☾", v -> {
            isDark = !isDark;
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(isLocked ? "🔒" : "🔓", v -> {
            isLocked = !isLocked;
            renderToolbar();
        }));
        rightToolbar.addView(makeToolBtn("🌐", v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        }));
    }

    private void dispatchMediaKey(int keyCode) {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
        KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0);
        am.dispatchMediaKeyEvent(down);
        am.dispatchMediaKeyEvent(up);
    }

     private void performSeek(boolean forward) {
     final int arrowCode = forward ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
     final int mediaCode = forward ? KeyEvent.KEYCODE_MEDIA_FAST_FORWARD : KeyEvent.KEYCODE_MEDIA_REWIND;
     final int steps = Math.max(1, Math.round(seekSeconds / 10f));

     StickPadIME ime = StickPadIME.getInstance();
     for (int i = 0; i < steps; i++) {
         if (ime != null) {
             ime.sendArrowKey(arrowCode);
         } else {
             dispatchMediaKey(mediaCode);
         }
     }
 }


    private void renderSysControlsView() {
        keysContainer.removeAllViews();

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // 1. FAR LEFT: SEEK AMOUNT COLUMN (+40, +30, +20, +10)
        LinearLayout seekCol = new LinearLayout(this);
        seekCol.setOrientation(LinearLayout.VERTICAL);
        seekCol.setGravity(Gravity.CENTER);

        int[] seekOptions = {40, 30, 20, 10};
        final TextView[] seekBtns = new TextView[seekOptions.length];
        final Runnable refreshSeekSelection = () -> {
            for (int i = 0; i < seekOptions.length; i++) {
                boolean selected = (seekSeconds == seekOptions[i]);
                seekBtns[i].setBackground(roundBg(
                        selected ? Color.parseColor("#FF4A6CF7")
                                 : (isDark ? Color.parseColor("#FF2C2C2E") : Color.WHITE),
                        12,
                        selected ? Color.WHITE : (isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000")),
                        1));
                seekBtns[i].setTextColor(selected ? Color.WHITE : (isDark ? Color.WHITE : Color.parseColor("#FF1C1C1E")));
            }
        };

        for (int i = 0; i < seekOptions.length; i++) {
            final int sec = seekOptions[i];
            TextView btn = makeActionKey("+" + sec, 1f, v -> {
                seekSeconds = sec;
                refreshSeekSelection.run();
            });
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
            lp.setMargins(0, dp(3), 0, dp(3));
            btn.setLayoutParams(lp);
            seekBtns[i] = btn;
            seekCol.addView(btn);
        }
        refreshSeekSelection.run();

        LinearLayout.LayoutParams seekColLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        seekColLp.setMargins(dp(2), dp(2), dp(8), dp(2));
        row.addView(seekCol, seekColLp);

        // 2. PLAYER CONTROLS COLUMN (Prev, -Seek, Play/Pause, +Seek, Next)
        LinearLayout playerCol = new LinearLayout(this);
        playerCol.setOrientation(LinearLayout.VERTICAL);
        playerCol.setGravity(Gravity.CENTER);

        TextView prevBtn = makeActionKey("⏮", 1f, v -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS));
        TextView rewBtn  = makeActionKey("⏪", 1f, v -> performSeek(false));
        TextView playBtn = makeActionKey("⏯", 1f, v -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        TextView fwdBtn  = makeActionKey("⏩", 1f, v -> performSeek(true));
        TextView nextBtn = makeActionKey("⏭", 1f, v -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT));

        TextView[] mediaBtns = {prevBtn, rewBtn, playBtn, fwdBtn, nextBtn};
        for (TextView b : mediaBtns) {
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            b.setBackground(roundBg(
                    isDark ? Color.parseColor("#FF2C2C2E") : Color.WHITE,
                    12,
                    isDark ? Color.parseColor("#2AFFFFFF") : Color.parseColor("#1A000000"),
                    1));
            b.setTextColor(isDark ? Color.WHITE : Color.parseColor("#FF1C1C1E"));
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
            mLp.setMargins(0, dp(2), 0, dp(2));
            b.setLayoutParams(mLp);
            playerCol.addView(b);
        }

        LinearLayout.LayoutParams playerColLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        playerColLp.setMargins(dp(4), dp(2), dp(8), dp(2));
        row.addView(playerCol, playerColLp);

        // 3. BRIGHTNESS VERTICAL PILL
        boolean canWrite = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(this);
        if (!canWrite) {
            LinearLayout permWrap = new LinearLayout(this);
            permWrap.setOrientation(LinearLayout.VERTICAL);
            permWrap.setGravity(Gravity.CENTER);
            TextView permBtn = makeActionKey("ALLOW\nBRI", 0f, v -> {
                Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            });
            permBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(68), dp(84)));
            permBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 22, Color.WHITE, 1));
            permBtn.setTextColor(Color.WHITE);
            permWrap.addView(permBtn);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
            pLp.setMargins(dp(4), dp(2), dp(8), dp(2));
            row.addView(permWrap, pLp);
        } else {
            int curBri = 128;
            try {
                curBri = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS);
            } catch (Exception ignored) {}

            View briSlider = makeVerticalPillSlider(
                    "☀",
                    255,
                    curBri,
                    false,
                    val -> {
                        try {
                            Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, val);
                        } catch (Exception ignored) {}
                    }
            );
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
            bLp.setMargins(dp(4), dp(2), dp(10), dp(2));
            row.addView(briSlider, bLp);
        }

        // 4. RIGHT: CIRCULAR (+) / 🔊 / (−) VOLUME COLUMN
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        LinearLayout volCol = new LinearLayout(this);
        volCol.setOrientation(LinearLayout.VERTICAL);
        volCol.setGravity(Gravity.CENTER);

        TextView volUpBtn = makeActionKey("+", 0f, v -> {
            if (am != null) {
                try {
                    am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_RAISE,
                            AudioManager.FLAG_SHOW_UI);
                } catch (SecurityException se) {
                    Toast.makeText(StickPadOverlayService.this, "Volume blocked by Do Not Disturb", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(StickPadOverlayService.this, "Vol error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });
        volUpBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        volUpBtn.setBackground(roundBg(
                isDark ? Color.parseColor("#FF3A3A3C") : Color.WHITE,
                32,
                isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"),
                1));
        volUpBtn.setTextColor(isDark ? Color.WHITE : Color.parseColor("#FF1C1C1E"));
        volUpBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(58), dp(58)));
        volCol.addView(volUpBtn);

        TextView volIcon = new TextView(this);
        volIcon.setText("🔊");
        volIcon.setGravity(Gravity.CENTER);
        volIcon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        volIcon.setPadding(0, dp(14), 0, dp(14));
        volCol.addView(volIcon);

        TextView volDownBtn = makeActionKey("−", 0f, v -> {
            if (am != null) {
                try {
                    am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_LOWER,
                            AudioManager.FLAG_SHOW_UI);
                } catch (SecurityException se) {
                    Toast.makeText(StickPadOverlayService.this, "Volume blocked by Do Not Disturb", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(StickPadOverlayService.this, "Vol error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });
        volDownBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        volDownBtn.setBackground(roundBg(
                isDark ? Color.parseColor("#FF3A3A3C") : Color.WHITE,
                32,
                isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"),
                1));
        volDownBtn.setTextColor(isDark ? Color.WHITE : Color.parseColor("#FF1C1C1E"));
        volDownBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(58), dp(58)));
        volCol.addView(volDownBtn);

        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
        vLp.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(volCol, vLp);

        keysContainer.addView(row);
    }

    private interface OnPillValueChanged {
        void onChanged(int value);
    }

    private View makeVerticalPillSlider(String icon, int max, int initial, boolean ignoreCancel, OnPillValueChanged listener) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);

        final android.widget.FrameLayout pill = new android.widget.FrameLayout(this);
        pill.setBackground(roundBg(
                isDark ? Color.parseColor("#663A3A3C") : Color.parseColor("#441C1C1E"),
                28,
                isDark ? Color.parseColor("#2AFFFFFF") : Color.parseColor("#1A000000"),
                1));
        pill.setClipToOutline(true);

        final View fill = new View(this);
        fill.setBackground(roundBg(
                isDark ? Color.parseColor("#FFF2F2F7") : Color.WHITE,
                28,
                Color.TRANSPARENT,
                0));
        android.widget.FrameLayout.LayoutParams fillLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                0,
                Gravity.BOTTOM);
        fill.setLayoutParams(fillLp);
        pill.addView(fill);

        final TextView iconView = new TextView(this);
        iconView.setText(icon);
        iconView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        iconView.setGravity(Gravity.CENTER);
        android.widget.FrameLayout.LayoutParams icLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        icLp.bottomMargin = dp(14);
        iconView.setLayoutParams(icLp);
        pill.addView(iconView);

        final int[] lastVal = {initial};
        final Runnable updateVisual = () -> {
            int h = pill.getHeight();
            if (h <= 0) return;
            float frac = Math.max(0f, Math.min(1f, lastVal[0] / (float) Math.max(1, max)));
            fillLp.height = Math.round(h * frac);
            fill.setLayoutParams(fillLp);
            iconView.setTextColor(frac > 0.22f ? Color.parseColor("#FF1C1C1E") : Color.WHITE);
        };
        pill.post(updateVisual);
        pill.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if ((bottom - top) != (oldBottom - oldTop)) {
                updateVisual.run();
            }
        });

        pill.setOnTouchListener((v, e) -> {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                int h = pill.getHeight();
                if (h > 0) {
                    float frac = 1f - Math.max(0f, Math.min(1f, e.getY() / (float) h));
                    int val = Math.round(frac * max);
                    if (val != lastVal[0]) {
                        lastVal[0] = val;
                        updateVisual.run();
                    }
                }
                return true;
            } else if (action == MotionEvent.ACTION_UP) {
                if (listener != null) listener.onChanged(lastVal[0]);
                return true;
            } else if (action == MotionEvent.ACTION_CANCEL) {
                if (!ignoreCancel && listener != null) listener.onChanged(lastVal[0]);
                return true;
            }
            return false;
        });

        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                dp(68), 0, 1f);
        col.addView(pill, pillLp);
        return col;
    }

    private void commitIncrementalWords(String fullText, boolean isFinal) {
        StickPadIME ime = StickPadIME.getInstance();
        if (ime == null || fullText == null) return;

        String current = fullText.trim();
        if (current.isEmpty()) return;

        String prev = lastPartialText.trim();
        if (prev.isEmpty()) {
            if (isFinal) {
                ime.commitText(current + " ");
                lastPartialText = current;
            } else {
                int lastSpace = current.lastIndexOf(' ');
                if (lastSpace > 0) {
                    String ready = current.substring(0, lastSpace);
                    ime.commitText(ready + " ");
                    lastPartialText = ready;
                }
            }
            return;
        }

        if (current.startsWith(prev) && current.length() > prev.length()) {
            String delta = current.substring(prev.length()).trim();
            if (delta.isEmpty()) return;

            if (isFinal) {
                ime.commitText(delta + " ");
                lastPartialText = current;
            } else {
                int lastSpace = delta.lastIndexOf(' ');
                if (lastSpace > 0) {
                    String ready = delta.substring(0, lastSpace);
                    ime.commitText(ready + " ");
                    lastPartialText = prev + " " + ready;
                }
            }
        }
    }

    private void startVoiceListening() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Enable Microphone in StickPad Setup", Toast.LENGTH_LONG).show();
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech service unavailable", Toast.LENGTH_LONG).show();
            return;
        }
        isListening = true;
        resetMicSilenceTimer();
        updateHeaderAndMicState();

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() { resetMicSilenceTimer(); }
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onError(int error) {
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        Toast.makeText(StickPadOverlayService.this, "Mic permission denied", Toast.LENGTH_LONG).show();
                        stopVoiceListening();
                        return;
                    }
                    if (isListening) {
                        handler.postDelayed(() -> {
                            if (isListening && speechRecognizer != null) launchRecognizerIntent();
                        }, 350);
                    }
                }

                @Override
                public void onPartialResults(Bundle partialResults) {
                    resetMicSilenceTimer();
                    ArrayList<String> matches = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) {
                        commitIncrementalWords(matches.get(0), false);
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    resetMicSilenceTimer();
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) {
                        commitIncrementalWords(matches.get(0), true);
                    }
                    lastPartialText = "";
                    if (isListening) {
                        handler.postDelayed(() -> {
                            if (isListening && speechRecognizer != null) launchRecognizerIntent();
                        }, 150);
                    }
                }
            });
        }
        launchRecognizerIntent();
    }

    private void launchRecognizerIntent() {
        lastPartialText = "";
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        try {
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Mic start error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            stopVoiceListening();
        }
    }

    private void stopVoiceListening() {
        handler.removeCallbacks(micSilenceTimeout);
        isListening = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.stopListening();
                speechRecognizer.destroy();
            } catch (Exception ignored) {}
            speechRecognizer = null;
        }
        updateHeaderAndMicState();
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.setMargins(0, dp(2), 0, dp(2));
        return lp;
    }

    private void addKeyRow(String[] keys, float weight) {
        LinearLayout row = newRow();
        for (String k : keys) {
            row.addView(makeCharKey(k, weight));
        }
        keysContainer.addView(row, rowParams());
    }

    private float getKeyWeight(String k) {
        if (k == null || k.length() != 1) return 1.0f;
        switch (Character.toLowerCase(k.charAt(0))) {
            case 'e': return 1.30f;
            case 't': return 1.24f;
            case 'a': return 1.22f;
            case 'o': return 1.20f;
            case 'i': return 1.16f;
            case 'n': return 1.15f;
            case 's': return 1.14f;
            case 'h': return 1.12f;
            case 'r': return 1.12f;
            case 'd': return 1.06f;
            case 'l': return 1.05f;
            case 'u': return 1.00f;
            case 'c': return 1.00f;
            case 'm': return 0.98f;
            case 'w': return 0.98f;
            case 'f': return 0.96f;
            case 'y': return 0.96f;
            case 'g': return 0.95f;
            case 'p': return 0.94f;
            case 'b': return 0.90f;
            case 'v': return 0.86f;
            case 'k': return 0.84f;
            case 'x': return 0.80f;
            case 'q': return 0.78f;
            case 'j': return 0.78f;
            case 'z': return 0.78f;
            default:  return 1.0f;
        }
    }

    private TextView makeCharKey(String raw, float weight) {
        final String label = (shiftState > 0 && raw.length() == 1) ? raw.toUpperCase() : raw;
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setTextColor(isDark ? Color.WHITE : Color.parseColor("#FF1C1C1E"));
        tv.setMinWidth(dp(26));
        tv.setMinHeight(dp(34));
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF3A3A3C") : Color.WHITE, 9,
                isDark ? Color.parseColor("#22FFFFFF") : Color.parseColor("#18000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2.5f), dp(1.5f), dp(2.5f), dp(1.5f));
        tv.setLayoutParams(lp);
        attachPressAnimation(tv);
        tv.setOnClickListener(v -> {
            pulseGradient();
            handleSingleCharTap(raw, label);
        });
        return tv;
    }

    private TextView makeActionKey(String label, float weight, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(isDark ? Color.parseColor("#FFE5E5EA") : Color.parseColor("#FF1C1C1E"));
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF2C2C2E") : Color.parseColor("#FFD1D5DB"), 9,
                isDark ? Color.parseColor("#2AFFFFFF") : Color.parseColor("#18000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2.5f), dp(1.5f), dp(2.5f), dp(1.5f));
        tv.setLayoutParams(lp);
        if (listener != null) {
            attachPressAnimation(tv);
            tv.setOnClickListener(v -> {
                pulseGradient();
                listener.onClick(v);
            });
        }
        return tv;
    }

    private TextView makeToolBtn(String label, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(isDark ? Color.parseColor("#FFF2F2F7") : Color.parseColor("#FF1C1C1E"));
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF3A3A3C") : Color.WHITE, 9,
                isDark ? Color.parseColor("#2AFFFFFF") : Color.parseColor("#18000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        lp.setMargins(0, dp(2), 0, dp(2));
        tv.setLayoutParams(lp);
        attachPressAnimation(tv);
        tv.setOnClickListener(v -> {
            pulseGradient();
            if (listener != null) listener.onClick(v);
        });
        return tv;
    }

    private void attachDragListener(View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            int initX, initY;
            float touchX, touchY;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (isLocked || isDockedBottom) return false;
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = params.x;
                        initY = params.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.x = initX + Math.round(e.getRawX() - touchX);
                        params.y = initY + Math.round(e.getRawY() - touchY);
                        try {
                            windowManager.updateViewLayout(root, params);
                        } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveWindowState();
                        return true;
                }
                return false;
            }
        });
    }

    private void attachResizeListener(View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            int initW, initH;
            float touchX, touchY;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (isLocked || isDockedBottom) return false;
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initW = params.width;
                        initH = params.height;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.width = Math.max(dp(300), initW + Math.round(e.getRawX() - touchX));
                        params.height = Math.max(dp(220), initH + Math.round(e.getRawY() - touchY));
                        try {
                            windowManager.updateViewLayout(root, params);
                        } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveWindowState();
                        return true;
                }
                return false;
            }
        });
    }
}
