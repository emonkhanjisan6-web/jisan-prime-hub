package com.jisankhan.jisanprimehub;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Fullscreen in-app account workspace. The WebView is bound to a
 * per-account AndroidX WebKit profile BEFORE first load, so each
 * account keeps its own isolated login session (cookies/storage). */

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

public class JisAnWebViewActivity extends Activity {

    public static final String EXTRA_ID = "jisan_account_id";
    public static final String EXTRA_URL = "jisan_account_url";
    public static final String EXTRA_NAME = "jisan_account_name";
    public static final String EXTRA_PROXY = "jisan_account_proxy";

    private static final int FILE_CHOOSER_REQUEST = 4711;

    private WebView webView;
    private TextView titleView;
    private ValueCallback<Uri[]> filePathCallback;
    private boolean proxyApplied;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String accountId = getIntent().getStringExtra(EXTRA_ID);
        String url = getIntent().getStringExtra(EXTRA_URL);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        String proxy = getIntent().getStringExtra(EXTRA_PROXY);
        if (name == null || name.isEmpty()) name = "Account";
        if (url == null || url.isEmpty()) url = "about:blank";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#050914"));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(16, 14, 16, 14);
        bar.setBackgroundColor(Color.parseColor("#0B1626"));

        Button backBtn = barButton("←");
        Button reloadBtn = barButton("↻");
        Button closeBtn = barButton("✕");
        titleView = new TextView(this);
        titleView.setText("🔐 " + name + " · Isolated session");
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(16);
        titleView.setSingleLine(true);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMargins(14, 0, 14, 0);

        backBtn.setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) webView.goBack();
            else finish();
        });
        reloadBtn.setOnClickListener(v -> {
            if (webView != null) webView.reload();
        });
        closeBtn.setOnClickListener(v -> finish());

        bar.addView(backBtn);
        bar.addView(titleView, titleParams);
        bar.addView(reloadBtn);
        bar.addView(closeBtn);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        webView = new WebView(this);

        // Bind the isolated per-account profile BEFORE any load.
        boolean multiProfile =
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);
        Profile profile = null;
        if (multiProfile) {
            String profileName = JisAnWebViewPlugin.profileName(accountId);
            WebViewCompat.setProfile(webView, profileName);
            profile = ProfileStore.getInstance().getOrCreateProfile(profileName);
        }

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        CookieManager cookies = profile != null
                ? profile.getCookieManager()
                : CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);

        applyProxy(proxy);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                                                    WebResourceRequest request) {
                String target = request.getUrl().toString();
                if (target.startsWith("http://") || target.startsWith("https://")) {
                    return false; // stay inside the isolated session
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
                } catch (Exception ignored) {
                    // No app for this scheme; stay in the workspace.
                }
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.isEmpty()) {
                    titleView.setText("🔐 " + title);
                }
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog,
                                          boolean isUserGesture,
                                          android.os.Message resultMsg) {
                // OAuth popups (Google etc.) load inside the same
                // isolated session instead of escaping to the browser.
                WebView child = new WebView(JisAnWebViewActivity.this);
                child.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v,
                                                            WebResourceRequest req) {
                        webView.loadUrl(req.getUrl().toString());
                        return true;
                    }
                });
                WebView.WebViewTransport transport =
                        (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(child);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view,
                                             ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                Intent intent = params.createIntent();
                try {
                    startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                } catch (Exception e) {
                    filePathCallback = null;
                    Toast.makeText(JisAnWebViewActivity.this,
                            "File chooser khola gelo na", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });

        webView.setDownloadListener((downloadUrl, userAgent, contentDisposition,
                                     mimeType, contentLength) -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)));
            } catch (Exception ignored) {
                Toast.makeText(this, "Download khola gelo na",
                        Toast.LENGTH_SHORT).show();
            }
        });

        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        if (!multiProfile) {
            Toast.makeText(this,
                    "Purano WebView: isolated profile support nai, shared session hobe",
                    Toast.LENGTH_LONG).show();
        }
        webView.loadUrl(url);
    }

    private Button barButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(18);
        b.setBackgroundColor(Color.parseColor("#12233D"));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(110, 110);
        p.setMargins(4, 0, 4, 0);
        b.setLayoutParams(p);
        return b;
    }

    // AndroidX WebKit 1.12.1 has no per-Profile proxy API, so use the
    // global ProxyController override: apply this account's proxy while
    // the account workspace is open, clear it on close (onDestroy) so
    // the hub and other accounts are unaffected.
    private void applyProxy(String proxy) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return;
        try {
            if (proxy == null || proxy.trim().isEmpty()) {
                ProxyController.getInstance().clearProxyOverride(
                        ContextCompat.getMainExecutor(this), () -> { });
                return;
            }
            // AndroidX proxy rules cannot carry credentials; strip user:pass@.
            String rule = proxy.trim()
                    .replaceFirst("^(\\w+://)[^/@\\s]+@", "$1");
            if (!rule.contains("://")) rule = "socks5://" + rule;
            ProxyConfig config = new ProxyConfig.Builder()
                    .addProxyRule(rule)
                    .build();
            ProxyController.getInstance().setProxyOverride(config,
                    ContextCompat.getMainExecutor(this), () -> { });
            proxyApplied = true;
        } catch (Exception ignored) {
            // Proxy is best-effort on Android; the account still opens.
        }
    }

    private void clearProxy() {
        if (!proxyApplied) return;
        proxyApplied = false;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return;
        try {
            ProxyController.getInstance().clearProxyOverride(
                    ContextCompat.getMainExecutor(this), () -> { });
        } catch (Exception ignored) {
            // Best-effort; nothing else to do on close.
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST && filePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams
                    .parseResult(resultCode, data);
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        clearProxy();
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) parent.removeView(webView);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
