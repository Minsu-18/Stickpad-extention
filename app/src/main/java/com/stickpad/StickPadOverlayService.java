    @Override
    public void onCreate() {
        super.onCreate();
        Toast.makeText(this, "Overlay Service Started", Toast.LENGTH_SHORT).show();

        try {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);

            int overlayType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

            float density = getResources().getDisplayMetrics().density;
            int initW = Math.round(560 * density);
            int initH = Math.round(410 * density);

            params = new WindowManager.LayoutParams(
                    initW,
                    initH,
                    overlayType,
                    flags,
                    PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = Math.max(0, (getResources().getDisplayMetrics().widthPixels - initW) / 2);
            params.y = Math.max(0, getResources().getDisplayMetrics().heightPixels - initH);

            webView = new WebView(this);
            // Temporary light red tint so we can see the overlay window even if HTML is blank
            webView.setBackgroundColor(Color.parseColor("#33FF0000"));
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
            Toast.makeText(this, "Overlay Added OK", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Overlay Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
