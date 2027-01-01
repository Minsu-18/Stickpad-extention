package com.stickpad;

import android.Manifest;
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
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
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
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

public class StickPadOverlayService extends Service {

    private static final String PREFS_POS = "stickpad_window_state";
    private static final String KEY_X = "win_x";
    private static final String KEY_Y = "win_y";
    private static final String KEY_W = "win_w";
    private static final String KEY_H = "win_h";
    private static final String KEY_DOCK = "dock_mode";

    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private LinearLayout root;
    private LinearLayout keysContainer;
    private LinearLayout rightToolbar;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean isDark = true;
    private boolean isQwerty = true;
    private boolean isLocked = false;
    private boolean isTransparent = false;
    private boolean showShortcuts = false;
    private boolean isListening = false;
    private int dockMode = 0; // 0 = bottom left, 1 = bottom right, 2 = bottom whole

    private int shiftState = 0; // 0 = off, 1 = shift, 2 = caps lock
    private boolean ctrlActive = false;
    private boolean altActive = false;
    private long lastShiftTap = 0;

    // Draft state for 2-column Shortcut Maker (no focus stealing)
    private String draftLabel = "";
    private String draftValue = "";
    private int activeDraftField = 1; // 0 = label, 1 = value

    private SpeechRecognizer speechRecognizer;

    private final Runnable repeatBackspace = new Runnable() {
        @Override
        public void run() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendBackspace();
            handler.postDelayed(this, 65);
        }
    };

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

    private int toKeyCode(String s) {
        if (s == null || s.length() != 1) return KeyEvent.KEYCODE_UNKNOWN;
        char c = Character.toUpperCase(s.charAt(0));
        if (c >= 'A' && c <= 'Z') return KeyEvent.KEYCODE_A + (c - 'A');
        if (c >= '0' && c <= '9') return KeyEvent.KEYCODE_0 + (c - '0');
        return KeyEvent.KEYCODE_UNKNOWN;
    }

    private void saveWindowState() {
        if (params == null) return;
        getSharedPreferences(PREFS_POS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_X, params.x)
                .putInt(KEY_Y, params.y)
                .putInt(KEY_W, params.width)
                .putInt(KEY_H, params.height)
                .putInt(KEY_DOCK, dockMode)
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
            int savedW = sp.getInt(KEY_W, defaultW);
            int savedH = sp.getInt(KEY_H, defaultH);
            int savedX = sp.getInt(KEY_X, Math.max(0, (sw - savedW) / 2));
            int savedY = sp.getInt(KEY_Y, Math.max(0, sh - savedH - dp(24)));
            dockMode = sp.getInt(KEY_DOCK, 0);

            params = new WindowManager.LayoutParams(
                    savedW, savedH, overlayType, flags, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = savedX;
            params.y = savedY;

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
        handler.removeCallbacks(repeatBackspace);
        if (root != null && windowManager != null) {
            try {
                windowManager.removeView(root);
            } catch (Exception ignored) {}
            root = null;
        }
    }

    private void buildUI() {
        int bgColor = isDark ? Color.parseColor("#E6141418") : Color.parseColor("#E6F2F3F7");
        int borderColor = isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#33000000");

        if (root == null) {
            root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
        } else {
            root.removeAllViews();
        }
        root.setBackground(roundBg(bgColor, 14, borderColor, 1));
        root.setPadding(dp(6), dp(4), dp(6), dp(6));
        root.setAlpha(isTransparent ? 0.55f : 1.0f);

        // Top Drag Handle Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView title = new TextView(this);
        title.setText(isListening ? "● Listening..." : "StickPad  •  Drag to move");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        title.setTextColor(isListening
                ? Color.parseColor("#FFFF5555")
                : (isDark ? Color.parseColor("#99FFFFFF") : Color.parseColor("#99000000")));
        topBar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Corner Resize Handle
        TextView resizeHandle = new TextView(this);
        resizeHandle.setText("⤢");
        resizeHandle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        resizeHandle.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        resizeHandle.setPadding(dp(10), dp(2), dp(6), dp(2));
        attachResizeListener(resizeHandle);
        topBar.addView(resizeHandle);

        attachDragListener(topBar);
        root.addView(topBar);

        // Main Body: Keys/Shortcuts on left, scrollable Toolbar on right
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        keysContainer = new LinearLayout(this);
        keysContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(keysContainer, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        ScrollView toolScroll = new ScrollView(this);
        toolScroll.setVerticalScrollBarEnabled(false);
        rightToolbar = new LinearLayout(this);
        rightToolbar.setOrientation(LinearLayout.VERTICAL);
        rightToolbar.setPadding(dp(6), 0, 0, 0);
        toolScroll.addView(rightToolbar);
        body.addView(toolScroll, new LinearLayout.LayoutParams(
                dp(58), LinearLayout.LayoutParams.MATCH_PARENT));

        root.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        if (showShortcuts) {
            renderShortcutsView();
        } else {
            renderKeys();
        }
        renderToolbar();
    }

    // Two-column Shortcut Maker: Left = Create New, Right = Saved Shortcuts
    private void renderShortcutsView() {
        keysContainer.removeAllViews();

        LinearLayout twoCol = new LinearLayout(this);
        twoCol.setOrientation(LinearLayout.HORIZONTAL);
        twoCol.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // LEFT COLUMN: Create New Shortcut
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setPadding(dp(4), dp(2), dp(6), dp(2));
        leftCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView createTitle = new TextView(this);
        createTitle.setText("New Shortcut");
        createTitle.setTypeface(Typeface.DEFAULT_BOLD);
        createTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        createTitle.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        leftCol.addView(createTitle);

        TextView labelBox = new TextView(this);
        labelBox.setText(draftLabel.isEmpty() ? "Label (tap, then paste)" : "Label: " + draftLabel);
        labelBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        labelBox.setPadding(dp(8), dp(8), dp(8), dp(8));
        labelBox.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        labelBox.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 7,
                activeDraftField == 0 ? Color.parseColor("#FF4A6CF7") : Color.parseColor("#44FFFFFF"),
                activeDraftField == 0 ? 2 : 1));
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fLp.setMargins(0, dp(6), 0, dp(4));
        labelBox.setLayoutParams(fLp);
        labelBox.setOnClickListener(v -> {
            activeDraftField = 0;
            renderShortcutsView();
        });
        leftCol.addView(labelBox);

        TextView valueBox = new TextView(this);
        valueBox.setText(draftValue.isEmpty() ? "Text value (tap, then paste)" : "Value: " + draftValue);
        valueBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        valueBox.setPadding(dp(8), dp(8), dp(8), dp(8));
        valueBox.setMaxLines(2);
        valueBox.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        valueBox.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 7,
                activeDraftField == 1 ? Color.parseColor("#FF4A6CF7") : Color.parseColor("#44FFFFFF"),
                activeDraftField == 1 ? 2 : 1));
        valueBox.setLayoutParams(fLp);
        valueBox.setOnClickListener(v -> {
            activeDraftField = 1;
            renderShortcutsView();
        });
        leftCol.addView(valueBox);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(34));
        brLp.setMargins(0, dp(4), 0, 0);
        btnRow.setLayoutParams(brLp);

        TextView pasteDraftBtn = makeActionKey("PASTE CLIP", 1f, v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                if (cs != null && cs.length() > 0) {
                    if (activeDraftField == 0) draftLabel = cs.toString();
                    else draftValue = cs.toString();
                    renderShortcutsView();
                    return;
                }
            }
            Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(pasteDraftBtn);

        TextView clearBtn = makeActionKey("CLR", 0.6f, v -> {
            if (activeDraftField == 0) draftLabel = "";
            else draftValue = "";
            renderShortcutsView();
        });
        btnRow.addView(clearBtn);
        leftCol.addView(btnRow);

        TextView saveBtn = makeActionKey("SAVE SHORTCUT", 0f, v -> {
            String val = draftValue.trim();
            if (val.isEmpty()) {
                Toast.makeText(this, "Paste a text value first", Toast.LENGTH_SHORT).show();
                return;
            }
            String lbl = draftLabel.trim().isEmpty()
                    ? (val.length() > 14 ? val.substring(0, 14) + "…" : val)
                    : draftLabel.trim();
            ShortcutManager.add(this, lbl, val);
            draftLabel = "";
            draftValue = "";
            renderShortcutsView();
        });
        saveBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        saveBtn.setTextColor(Color.WHITE);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        sLp.setMargins(0, dp(6), 0, 0);
        saveBtn.setLayoutParams(sLp);
        leftCol.addView(saveBtn);

        // Divider
        View div = new View(this);
        div.setBackgroundColor(isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#33000000"));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                dp(1), LinearLayout.LayoutParams.MATCH_PARENT);
        dLp.setMargins(dp(4), dp(4), dp(4), dp(4));

        // RIGHT COLUMN: Created Shortcuts
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setPadding(dp(4), dp(2), dp(2), dp(2));
        rightCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView savedTitle = new TextView(this);
        savedTitle.setText("Saved (Long-press delete)");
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
            empty.setText("No saved shortcuts yet.");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setPadding(dp(4), dp(16), dp(4), dp(16));
            empty.setTextColor(isDark ? Color.parseColor("#88FFFFFF") : Color.parseColor("#88000000"));
            listLayout.addView(empty);
        } else {
            for (int i = 0; i < list.size(); i++) {
                final int idx = i;
                final ShortcutManager.Shortcut s = list.get(i);
                TextView chip = new TextView(this);
                chip.setText(s.label);
                chip.setGravity(Gravity.CENTER);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                chip.setTextColor(isDark ? Color.WHITE : Color.parseColor("#111111"));
                chip.setBackground(roundBg(
                        isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 8,
                        isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"), 1));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
                clp.setMargins(0, dp(3), 0, dp(3));
                chip.setLayoutParams(clp);
                chip.setOnClickListener(v -> {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.commitText(s.value);
                });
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

    private void renderKeys() {
        keysContainer.removeAllViews();
        if (isQwerty) {
            addKeyRow(new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"}, 1f);
            addKeyRow(new String[]{"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"}, 1f);
            addKeyRow(new String[]{"a", "s", "d", "f", "g", "h", "j", "k", "l"}, 1f);

            // Row 4: SHIFT + z-m + BACKSPACE
            LinearLayout row4 = newRow();
            TextView rowShift = makeActionKey(shiftState == 2 ? "CAPS" : (shiftState == 1 ? "⇧*" : "⇧"), 1.5f, v -> {
                long now = System.currentTimeMillis();
                if (now - lastShiftTap < 350) {
                    shiftState = (shiftState == 2) ? 0 : 2;
                } else {
                    shiftState = (shiftState == 0) ? 1 : 0;
                }
                lastShiftTap = now;
                renderKeys();
            });
            if (shiftState > 0) rowShift.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
            row4.addView(rowShift);

            for (String k : new String[]{"z", "x", "c", "v", "b", "n", "m"}) {
                row4.addView(makeCharKey(k, 1f));
            }
            TextView bksp = makeActionKey("⌫", 1.5f, null);
            bksp.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    StickPadIME ime = StickPadIME.getInstance();
                    if (ime != null) ime.sendBackspace();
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
        } else {
            // Punctuation-First Layout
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

        // Bottom Modifier + Space + Enter Row
        LinearLayout bottom = newRow();
        TextView ctrlBtn = makeActionKey(ctrlActive ? "CTRL*" : "CTRL", 1.25f, v -> {
            ctrlActive = !ctrlActive;
            renderKeys();
        });
        if (ctrlActive) ctrlBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(ctrlBtn);

        TextView shiftBtn = makeActionKey(
                shiftState == 2 ? "CAPS" : (shiftState == 1 ? "SHIFT*" : "SHIFT"),
                1.35f,
                v -> {
                    long now = System.currentTimeMillis();
                    if (now - lastShiftTap < 350) {
                        shiftState = (shiftState == 2) ? 0 : 2;
                    } else {
                        shiftState = (shiftState == 0) ? 1 : 0;
                    }
                    lastShiftTap = now;
                    renderKeys();
                });
        if (shiftState > 0) shiftBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(shiftBtn);

        TextView altBtn = makeActionKey(altActive ? "ALT*" : "ALT", 1.15f, v -> {
            altActive = !altActive;
            renderKeys();
        });
        if (altActive) altBtn.setBackground(roundBg(Color.parseColor("#FF4A6CF7"), 8, Color.WHITE, 1));
        bottom.addView(altBtn);

        bottom.addView(makeActionKey("SPACE", 3.0f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.commitText(" ");
        }));
        bottom.addView(makeActionKey("DEL", 1.1f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendDelete();
        }));
        bottom.addView(makeActionKey("↵", 1.3f, v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendEnter();
        }));
        keysContainer.addView(bottom, rowParams());
    }

    private void renderToolbar() {
        rightToolbar.removeAllViews();
        rightToolbar.addView(makeToolBtn(showShortcuts ? "KEYS" : (isQwerty ? "SYM" : "ABC"), v -> {
            if (showShortcuts) {
                showShortcuts = false;
            } else {
                isQwerty = !isQwerty;
            }
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(showShortcuts ? "BACK" : "SHORT", v -> {
            showShortcuts = !showShortcuts;
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(isListening ? "STOP" : "MIC", v -> {
            if (isListening) stopVoiceListening();
            else startVoiceListening();
        }));
        rightToolbar.addView(makeToolBtn("CLIP", v -> pasteClipboard()));
        rightToolbar.addView(makeToolBtn("DOCK", v -> cycleDockMode()));
        rightToolbar.addView(makeToolBtn(isTransparent ? "SOLID" : "TRANS", v -> {
            isTransparent = !isTransparent;
            root.setAlpha(isTransparent ? 0.55f : 1.0f);
            renderToolbar();
        }));
        rightToolbar.addView(makeToolBtn("UNDO", v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendCtrlKey(KeyEvent.KEYCODE_Z);
        }));
        rightToolbar.addView(makeToolBtn("REDO", v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendCtrlKey(KeyEvent.KEYCODE_Y);
        }));
        rightToolbar.addView(makeToolBtn(isDark ? "LIGHT" : "DARK", v -> {
            isDark = !isDark;
            buildUI();
        }));
        rightToolbar.addView(makeToolBtn(isLocked ? "LOCKD" : "LOCK", v -> {
            isLocked = !isLocked;
            renderToolbar();
        }));
        rightToolbar.addView(makeToolBtn("KB", v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        }));
        rightToolbar.addView(makeToolBtn("HIDE", v -> {
            saveWindowState();
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.requestHideSelf(0);
            stopSelf();
        }));
    }

    private void pasteClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip()) {
            ClipData cd = cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime != null) ime.commitText(cd.getItemAt(0).getText().toString());
                return;
            }
        }
        Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
    }

    // 3 positions strictly: Bottom Left -> Bottom Right -> Bottom Whole
    private void cycleDockMode() {
        DisplayMetrics realMetrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(realMetrics);
        int sw = realMetrics.widthPixels;
        int sh = realMetrics.heightPixels;
        dockMode = (dockMode + 1) % 3;

        switch (dockMode) {
            case 0: // Bottom Left
                params.width = Math.min(dp(440), sw / 2);
                params.height = dp(310);
                params.x = 0;
                params.y = Math.max(0, sh - params.height - dp(16));
                break;
            case 1: // Bottom Right
                params.width = Math.min(dp(440), sw / 2);
                params.height = dp(310);
                params.x = Math.max(0, sw - params.width);
                params.y = Math.max(0, sh - params.height - dp(16));
                break;
            case 2: // Bottom Whole
                params.width = sw;
                params.height = dp(310);
                params.x = 0;
                params.y = Math.max(0, sh - params.height);
                break;
        }
        try {
            windowManager.updateViewLayout(root, params);
        } catch (Exception ignored) {}
        saveWindowState();
    }

    private void startVoiceListening() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Enable Microphone permission for StickPad in App Settings", Toast.LENGTH_LONG).show();
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech service unavailable on this device", Toast.LENGTH_LONG).show();
            return;
        }
        isListening = true;
        buildUI();

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onError(int error) {
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        Toast.makeText(StickPadOverlayService.this, "Mic permission denied", Toast.LENGTH_SHORT).show();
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
                public void onResults(Bundle results) {
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) {
                        StickPadIME ime = StickPadIME.getInstance();
                        if (ime != null) ime.commitText(matches.get(0) + " ");
                    }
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
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
        try {
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Mic start error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            stopVoiceListening();
        }
    }

    private void stopVoiceListening() {
        isListening = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.stopListening();
                speechRecognizer.destroy();
            } catch (Exception ignored) {}
            speechRecognizer = null;
        }
        if (root != null) buildUI();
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

    private TextView makeCharKey(String raw, float weight) {
        final String label = (shiftState > 0 && raw.length() == 1) ? raw.toUpperCase() : raw;
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setTextColor(isDark ? Color.WHITE : Color.parseColor("#111111"));
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 8,
                isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime == null) return;

            if (ctrlActive || altActive) {
                int meta = 0;
                if (ctrlActive) meta |= KeyEvent.META_CTRL_ON;
                if (altActive) meta |= KeyEvent.META_ALT_ON;
                if (shiftState > 0) meta |= KeyEvent.META_SHIFT_ON;

                int kc = toKeyCode(raw);
                if (kc != KeyEvent.KEYCODE_UNKNOWN) {
                    ime.sendKeyWithMeta(kc, meta);
                } else {
                    ime.commitText(label);
                }
                ctrlActive = false;
                altActive = false;
                if (shiftState == 1) shiftState = 0;
                renderKeys();
                return;
            }

            ime.commitText(label);
            if (shiftState == 1) {
                shiftState = 0;
                renderKeys();
            }
        });
        return tv;
    }

    private TextView makeActionKey(String label, float weight, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(isDark ? Color.parseColor("#E0E0FF") : Color.parseColor("#1E1E2E"));
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF333340") : Color.parseColor("#FFDDE1EE"), 8,
                isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        tv.setLayoutParams(lp);
        if (listener != null) tv.setOnClickListener(listener);
        return tv;
    }

    private TextView makeToolBtn(String label, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(isDark ? Color.WHITE : Color.BLACK);
        tv.setBackground(roundBg(
                isDark ? Color.parseColor("#FF2D2D38") : Color.parseColor("#FFE1E4F0"), 7,
                isDark ? Color.parseColor("#33FFFFFF") : Color.parseColor("#22000000"), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        lp.setMargins(0, dp(2), 0, dp(2));
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private void attachDragListener(View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            int initX, initY;
            float touchX, touchY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (isLocked) return false;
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
                if (isLocked) return false;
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
