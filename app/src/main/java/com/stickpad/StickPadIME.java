package com.stickpad;

import android.inputmethodservice.InputMethodService;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.graphics.Color;

public class StickPadIME extends InputMethodService {

    private WebView webView;

       @Override
    public View onCreateInputView() {
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#1e1e1e")); // Dark background so you can see it load

        // Force a real height (320dp converted to pixels) so Android doesn't collapse it to 0
        int heightDp = 320;
        int heightPx = (int) (heightDp * getResources().getDisplayMetrics().density);
        webView.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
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
        return false; // Stops the white text box from covering the whole screen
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
            requestHideSelf(0);
        }
    }
}
