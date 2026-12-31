package com.jisankhan.jisanprimehub;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Fullscreen in-app account workspace. The WebView is bound to a
 * per-account AndroidX WebKit profile BEFORE first load, so each
 * account keeps its own isolated login session (cookies/storage). */

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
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
    private EditText addressBar;
    private TextView lockView;
    private Button backBtn;
    private Button forwardBtn;
    private Button reloadBtn;
    private ProgressBar progressBar;
    private String homeUrl;
    private boolean loading;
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

        // Edge-to-edge (enforced on Android 15 / targetSdk 35): draw
        // behind the system bars, then keep toolbar + WebView inside
        // the real WindowInsets so nothing sits under the status bar,
        // display cutout or navigation bar on any phone. Bar colours
        // match the app background; icons stay light (white).
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.parseColor("#050914"));
        getWindow().setNavigationBarColor(Color.parseColor("#050914"));
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(
                getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#050914"));
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        homeUrl = url;

        // ---- Functional browser toolbar + Address Bar ----
        // Row: back, forward, [lock | editable full URL | copy],
        // reload/stop, home, close. Thin progress bar under it.
        // Sits inside the WindowInsets padding above, so it never
        // overlaps the status bar or navigation bar.
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(10, 10, 10, 10);
        bar.setBackgroundColor(Color.parseColor("#0B1626"));

        backBtn = barButton("←");
        forwardBtn = barButton("→");
        reloadBtn = barButton("↻");
        Button homeBtn = barButton("⌂");
        Button closeBtn = barButton("✕");

        LinearLayout addressBox = new LinearLayout(this);
        addressBox.setOrientation(LinearLayout.HORIZONTAL);
        addressBox.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable addressBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.parseColor("#0A1B33"), Color.parseColor("#171233")});
        addressBg.setCornerRadius(999f);
        addressBg.setStroke(2, Color.parseColor("#3B5BDB"));
        addressBox.setBackground(addressBg);
        addressBox.setPadding(18, 0, 6, 0);

        lockView = new TextView(this);
        lockView.setText("🔒");
        lockView.setTextSize(13);
        addressBox.addView(lockView);

        addressBar = new EditText(this);
        addressBar.setSingleLine(true);
        addressBar.setHorizontallyScrolling(true);
        addressBar.setSelectAllOnFocus(true);
        addressBar.setTextIsSelectable(true);
        addressBar.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        addressBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        addressBar.setHint("URL likhun…");
        addressBar.setHintTextColor(Color.parseColor("#7C8DB0"));
        addressBar.setTextColor(Color.WHITE);
        addressBar.setTextSize(14);
        addressBar.setBackgroundColor(Color.TRANSPARENT);
        addressBar.setPadding(10, 14, 6, 14);
        addressBar.setText(url);
        addressBox.addView(addressBar, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button copyBtn = barButton("📋");
        copyBtn.setTextSize(14);
        addressBox.addView(copyBtn);

        backBtn.setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) webView.goBack();
            else finish();
        });
        forwardBtn.setOnClickListener(v -> {
            if (webView != null && webView.canGoForward()) webView.goForward();
        });
        reloadBtn.setOnClickListener(v -> {
            if (webView == null) return;
            if (loading) webView.stopLoading();
            else webView.reload();
        });
        homeBtn.setOnClickListener(v -> {
            if (webView != null && homeUrl != null) webView.loadUrl(homeUrl);
        });
        closeBtn.setOnClickListener(v -> finish());
        copyBtn.setOnClickListener(v -> {
            String current = webView != null && webView.getUrl() != null
                    ? webView.getUrl() : addressBar.getText().toString();
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("URL", current));
                Toast.makeText(this, "URL copy hoyeche 📋",
                        Toast.LENGTH_SHORT).show();
            }
        });
        addressBar.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEARCH) {
                goToAddress();
                return true;
            }
            return false;
        });
        addressBar.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_ENTER
                    && event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                goToAddress();
                return true;
            }
            return false;
        });

        bar.addView(backBtn);
        bar.addView(forwardBtn);
        LinearLayout.LayoutParams addressParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        addressParams.setMargins(6, 0, 6, 0);
        bar.addView(addressBox, addressParams);
        bar.addView(reloadBtn);
        bar.addView(homeBtn);
        bar.addView(closeBtn);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setVisibility(View.GONE);
        progressBar.getProgressDrawable().setTint(Color.parseColor("#7C5CFF"));
        root.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 6));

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
            public void onPageStarted(WebView view, String pageUrl, Bitmap favicon) {
                loading = true;
                updateToolbar(pageUrl);
            }

            @Override
            public void onPageFinished(WebView view, String pageUrl) {
                loading = false;
                updateToolbar(pageUrl);
            }

            @Override
            public void onPageCommitVisible(WebView view, String pageUrl) {
                updateToolbar(pageUrl);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String pageUrl,
                                               boolean isReload) {
                updateToolbar(pageUrl);
            }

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
                if (title != null && !title.isEmpty()) setTitle(title);
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progressBar != null) {
                    progressBar.setProgress(newProgress);
                    progressBar.setVisibility(
                            newProgress >= 100 ? View.GONE : View.VISIBLE);
                }
                loading = newProgress < 100;
                updateNavButtons();
                if (!addressBar.hasFocus() && view.getUrl() != null) {
                    setAddressText(view.getUrl());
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


    // Address Bar: never overwrite while the user is editing.
    private void setAddressText(String pageUrl) {
        if (pageUrl == null || addressBar == null) return;
        if (!addressBar.getText().toString().equals(pageUrl)) {
            addressBar.setText(pageUrl);
            addressBar.setSelection(0);
        }
        lockView.setText(pageUrl.startsWith("https://") ? "🔒" : "⚠️");
    }

    private void updateToolbar(String pageUrl) {
        if (!addressBar.hasFocus()) setAddressText(pageUrl);
        updateNavButtons();
    }

    private void updateNavButtons() {
        if (webView == null) return;
        backBtn.setAlpha(webView.canGoBack() ? 1f : 0.45f);
        forwardBtn.setAlpha(webView.canGoForward() ? 1f : 0.45f);
        reloadBtn.setText(loading ? "✕" : "↻");
    }

    private void goToAddress() {
        String target = normalizeUrl(addressBar.getText().toString());
        if (target == null || webView == null) return;
        addressBar.clearFocus();
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(
                addressBar.getWindowToken(), 0);
        setAddressText(target);
        webView.loadUrl(target);
    }

    // Bare domain -> https://, plain words -> Google search.
    static String normalizeUrl(String raw) {
        if (raw == null) return null;
        String text = raw.trim();
        if (text.isEmpty()) return null;
        if (text.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) return text;
        if (text.contains(" ") || !text.contains(".")) {
            return "https://www.google.com/search?q=" + Uri.encode(text);
        }
        return "https://" + text;
    }

    private Button barButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(18);
        b.setBackgroundColor(Color.parseColor("#12233D"));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(96, 96);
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
            String raw = proxy.trim();
            if (!raw.matches("(?i)^(https?|socks5)://.*")
                    && !raw.matches("^[^\\s:@]+:\\d+$")) {
                // vmess/vless/trojan nodes are NOT WebView proxies.
                android.widget.Toast.makeText(this,
                        "Ei proxy type Android WebView-te cholbe na (shudhu HTTP/HTTPS/SOCKS5). Proxy charai khulche.",
                        android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            boolean hasAuth = raw.matches("(?i)^\\w+://[^/@\\s]+@.*");
            // AndroidX proxy rules cannot carry credentials; strip user:pass@.
            String rule = raw.replaceFirst("^(\\w+://)[^/@\\s]+@", "$1");
            if (!rule.contains("://")) rule = "socks5://" + rule;
            if (hasAuth) {
                android.widget.Toast.makeText(this,
                        "Android WebView proxy password support kore na — password chara try hocche, auth lagle proxy kaj korbe na. PC app-e password shoho cholbe.",
                        android.widget.Toast.LENGTH_LONG).show();
            }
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
