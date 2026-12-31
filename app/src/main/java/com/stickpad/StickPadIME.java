package com.stickpad;

import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;

public class StickPadIME extends InputMethodService {

    private WebView webView;

    @Override
    public View onCreateInputView() {
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#1e1e1e"));

        int heightDp = 380;
        int heightPx = (int) (heightDp * getResources().getDisplayMetrics().density);
        webView.setMinimumHeight(heightPx);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                heightPx
        ));

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);

        webView.addJavascriptInterface(new KeyboardBridge(), "AndroidBridge");
        webView.loadUrl("file:///android_asset/stickpad.html");
        return webView;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false; // Keeps the app visible behind the keyboard
    }

    public class KeyboardBridge {

        @JavascriptInterface
        public void commitText(String text) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.commitText(text, 1);
            }
        }

        @JavascriptInterface
        public void sendBackspace() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.deleteSurroundingText(1, 0);
            }
        }

        @JavascriptInterface
        public void sendEnter() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
            }
        }

        @JavascriptInterface
        public void hideKeyboard() {
            new Handler(Looper.getMainLooper()).post(() -> requestHideSelf(0));
        }
    }
}
