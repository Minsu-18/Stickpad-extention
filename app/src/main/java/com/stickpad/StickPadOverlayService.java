package com.stickpad;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

public class StickPadOverlayService extends Service {

    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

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

            float density = getResources().getDisplayMetrics().density;
            int initW = Math.round(560 * density);
            int initH = Math.round(410 * density);

            // Use real display bounds so split screen doesn't skew initial placement
            android.util.DisplayMetrics realMetrics = new android.util.DisplayMetrics();
            windowManager.getDefaultDisplay().getRealMetrics(realMetrics);

            params = new WindowManager.LayoutParams(
                    initW,
                    initH,
                    overlayType,
                    flags,
                    PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = Math.max(0, (realMetrics.widthPixels - initW) / 2);
            params.y = Math.max(0, realMetrics.heightPixels - initH);

            webView = new WebView(this);
            webView.setBackgroundColor(Color.TRANSPARENT);
            webView.setWebViewClient(new WebViewClient());
            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(ConsoleMessage msg) {
                    if (msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        Toast.makeText(
                            StickPadOverlayService.this,
                            "JS Error: " + msg.message(),
                            Toast.LENGTH_LONG
                        ).show();
                    }
                    return true;
                }
            });

            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(true);
            settings.setAllowContentAccess(true);

            webView.addJavascriptInterface(new OverlayBridge(), "AndroidBridge");
            webView.loadUrl("file:///android_asset/stickpad.html");

            windowManager.addView(webView, params);
        } catch (Exception e) {
            Toast.makeText(this, "Overlay Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }


    @Override
    public void onDestroy() {
        super.onDestroy();
        if (webView != null && windowManager != null) {
            try {
                windowManager.removeView(webView);
            } catch (Exception ignored) {}
            webView.destroy();
            webView = null;
        }
    }

    public class OverlayBridge {

        @JavascriptInterface
        public void updateTouchableRegion(int left, int top, int right, int bottom) {
            if (right <= left || bottom <= top) return;
            mainHandler.post(() -> {
                if (webView == null || windowManager == null) return;
                params.x = left;
                params.y = top;
                params.width = right - left;
                params.height = bottom - top;
                try {
                    windowManager.updateViewLayout(webView, params);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void commitText(String text) {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.commitText(text);
        }

        @JavascriptInterface
        public void sendBackspace() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendBackspace();
        }

        @JavascriptInterface
        public void sendDelete() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendDelete();
        }

        @JavascriptInterface
        public void sendEnter() {
            StickPadIME ime = StickPadIME.getInstance();
            if (ime != null) ime.sendEnter();
        }

        @JavascriptInterface
        public void hideKeyboard() {
            mainHandler.post(() -> {
                StickPadIME ime = StickPadIME.getInstance();
                if (ime != null) ime.requestHideSelf(0);
                stopSelf();
            });
        }

        @JavascriptInterface
        public void showKeyboardPicker() {
            mainHandler.post(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showInputMethodPicker();
            });
        }
    }
}
