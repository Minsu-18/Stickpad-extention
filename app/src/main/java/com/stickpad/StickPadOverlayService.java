package com.stickpad;

import android.Manifest;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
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
    private int dockMode = 0; // 0 = bottom center, 1 = left edge, 2 = right edge, 3 = full stretch

    private int shiftState = 0; // 0 = off, 1 = shift, 2 = caps lock
    private boolean ctrlActive = false;
    private boolean altActive = false;
    private long lastShiftTap = 0;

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

            int initW = Math.min(dp(580), realMetrics.widthPixels - dp(24));
            int initH = dp(330);

            params = new WindowManager.LayoutParams(
                    initW, initH, overlayType, flags, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = Math.max(0, (realMetrics.widthPixels - initW) / 2);
            params.y = Math.max(0, realMetrics.heightPixels - initH - dp(24));

            buildUI();
            windowManager.addView(root, params);
        } catch (Exception e) {
            Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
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

    private void renderShortcutsView() {
        keysContainer.removeAllViews();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(2), dp(4), dp(6));

        TextView label = new TextView(this);
        label.setText("Shortcuts  (Long-press to delete)");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        label.setTextColor(isDark ? Color.parseColor("#BBFFFFFF") : Color.parseColor("#BB000000"));
        header.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView addBtn = makeActionKey("+ CLIP AS SHORTCUT", 0f, v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                if (cs != null && cs.length() > 0) {
                    String val = cs.toString();
                    String shortLabel = val.length() > 14 ? val.substring(0, 14) + "…" : val;
                    ShortcutManager.add(this, shortLabel, val);
                    renderShortcutsView();
                    return;
                }
            }
            Toast.makeText(this, "Copy text first, then tap + CLIP AS SHORTCUT", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
        addBtn.setPadding(dp(10), 0, dp(10), 0);
        addBtn.setLayoutParams(addLp);
        header.addView(addBtn);
        keysContainer.addView(header);

        ScrollView scroll = new ScrollView(this);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);

        List<ShortcutManager.Shortcut> list = ShortcutManager.loadAll(this);
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No shortcuts yet.\nCopy any text/email/snippet and tap '+ CLIP AS SHORTCUT'.");
            empty.setGravity(Gravity.CENTER);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            empty.setPadding(dp(12), dp(28), dp(12), dp(28));
            empty.setTextColor(isDark ? Color.parseColor("#88FFFFFF") : Color.parseColor("#88000000"));
            grid.addView(empty);
        } else {
            // 2-column grid
            for (int i = 0; i < list.size(); i += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, dp(2), 0, dp(2));

                for (int j = 0; j < 2; j++) {
                    int idx = i + j;
                    if (idx < list.size()) {
                        ShortcutManager.Shortcut s = list.get(idx);
                        TextView chip = new TextView(this);
                        chip.setText(s.label);
                        chip.setGravity(Gravity.CENTER);
                        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                        chip.setTextColor(isDark ? Color.WHITE : Color.parseColor("#111111"));
                        chip.setBackground(roundBg(
                                isDark ? Color.parseColor("#FF24242B") : Color.WHITE, 8,
                                isDark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#22000000"), 1));
                        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(42), 1f);
                        clp.setMargins(dp(3), 0, dp(3), 0);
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
                        row.addView(chip);
                    } else {
                        View spacer = new View(this);
                        row.addView(spacer, new LinearLayout.LayoutParams(0, dp(42), 1f));
                    }
                }
                grid.addView(row);
            }
        }
        scroll.addView(grid);
        keysContainer.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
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

    private void cycleDockMode() {
        DisplayMetrics realMetrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(realMetrics);
        int sw = realMetrics.widthPixels;
        int sh = realMetrics.heightPixels;
        dockMode = (dockMode + 1) % 4;

        switch (dockMode) {
            case 0: // Bottom Center
                params.width = Math.min(dp(580), sw - dp(24));
                params.height = dp(330);
                params.x = Math.max(0, (sw - params.width) / 2);
                params.y = Math.max(0, sh - params.height - dp(24));
                break;
            case 1: // Left Edge Dock
                params.width = Math.min(dp(420), sw / 2);
                params.height = dp(310);
                params.x = 0;
                params.y = Math.max(0, sh - params.height - dp(20));
                break;
            case 2: // Right Edge Dock
                params.width = Math.min(dp(420), sw / 2);
                params.height = dp(310);
                params.x = Math.max(0, sw - params.width);
                params.y = Math.max(0, sh - params.height - dp(20));
                break;
            case 3: // Full Width Stretch
                params.width = sw;
                params.height = dp(310);
                params.x = 0;
                params.y = Math.max(0, sh - params.height);
                break;
        }
        try {
            windowManager.updateViewLayout(root, params);
        } catch (Exception ignored) {}
    }

    private void startVoiceListening() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Enable Microphone permission for StickPad in App Settings", Toast.LENGTH_LONG).show();
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Voice typing not available on this device", Toast.LENGTH_SHORT).show();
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
                    if (isListening) {
                        handler.postDelayed(() -> {
                            if (isListening && speechRecognizer != null) launchRecognizerIntent();
                        }, 300);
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
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
        try {
            speechRecognizer.startListening(intent);
        } catch (Exception ignored) {}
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
                }
                return false;
            }
        });
    }
}
