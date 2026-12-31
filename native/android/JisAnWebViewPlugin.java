package com.jisankhan.jisanprimehub;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Capacitor plugin: real isolated in-app login on Android.
 * Each account gets its own AndroidX WebKit profile
 * (own cookies / storage), so unlimited accounts of the same
 * provider stay logged in separately inside the app. */

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

@CapacitorPlugin(name = "JisAnWebView")
public class JisAnWebViewPlugin extends Plugin {

    static String profileName(String accountId) {
        String safe = accountId == null ? "default"
                : accountId.replaceAll("[^A-Za-z0-9_-]", "_");
        return "jisan-" + safe;
    }

    @PluginMethod
    public void isSupported(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("supported", true);
        ret.put("multiProfile",
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE));
        ret.put("proxyOverride",
                WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE));
        call.resolve(ret);
    }

    @PluginMethod
    public void openAccount(PluginCall call) {
        String id = call.getString("id", "");
        String url = call.getString("url", "");
        String name = call.getString("name", "Account");
        String proxy = call.getString("proxy", "");
        if (url == null || url.isEmpty()) {
            call.reject("url is required");
            return;
        }
        Intent intent = new Intent(getContext(), JisAnWebViewActivity.class);
        intent.putExtra(JisAnWebViewActivity.EXTRA_ID, id);
        intent.putExtra(JisAnWebViewActivity.EXTRA_URL, url);
        intent.putExtra(JisAnWebViewActivity.EXTRA_NAME, name);
        intent.putExtra(JisAnWebViewActivity.EXTRA_PROXY, proxy);
        getActivity().startActivity(intent);
        JSObject ret = new JSObject();
        ret.put("opened", true);
        ret.put("multiProfile",
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE));
        call.resolve(ret);
    }

    @PluginMethod
    public void clearSession(PluginCall call) {
        String id = call.getString("id", "");
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                Profile profile = ProfileStore.getInstance()
                        .getOrCreateProfile(profileName(id));
                profile.getCookieManager().removeAllCookies(null);
                profile.getCookieManager().flush();
                profile.getWebStorage().deleteAllData();
            } else {
                // Old WebView without multi-profile: shared store fallback.
                android.webkit.CookieManager.getInstance().removeAllCookies(null);
                android.webkit.CookieManager.getInstance().flush();
                android.webkit.WebStorage.getInstance().deleteAllData();
            }
            JSObject ret = new JSObject();
            ret.put("cleared", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("clearSession failed: " + e.getMessage());
        }
    }

    /* In-app update: download the new APK inside the app and open the
     * Android installer. First time, Android asks the user once to allow
     * installs from this app (Install unknown apps). */
    @PluginMethod
    public void updateApp(final PluginCall call) {
        final String url = call.getString("url", "");
        if (url == null || !url.startsWith("https://")) {
            call.reject("https url is required");
            return;
        }
        final Context ctx = getContext();
        if (Build.VERSION.SDK_INT >= 26
                && !ctx.getPackageManager().canRequestPackageInstalls()) {
            Intent settings = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + ctx.getPackageName()));
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(settings);
            JSObject ret = new JSObject();
            ret.put("status", "needs-permission");
            call.resolve(ret);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(ctx.getCacheDir(), "updates");
                    if (!dir.exists()) dir.mkdirs();
                    File apk = new File(dir, "JisAn-Prime-Hub-update.apk");
                    HttpURLConnection conn = (HttpURLConnection)
                            new URL(url).openConnection();
                    conn.setInstanceFollowRedirects(true);
                    conn.setConnectTimeout(30000);
                    conn.setReadTimeout(60000);
                    conn.setRequestProperty("User-Agent", "JisAnPrimeHub-Updater");
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        throw new Exception("Download failed: HTTP " + code);
                    }
                    long total = conn.getContentLengthLong();
                    long done = 0;
                    int lastPercent = -1;
                    InputStream in = conn.getInputStream();
                    FileOutputStream out = new FileOutputStream(apk);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > -1) {
                        out.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int percent = (int) (done * 100 / total);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                JSObject p = new JSObject();
                                p.put("percent", percent);
                                notifyListeners("updateProgress", p);
                            }
                        }
                    }
                    out.flush();
                    out.close();
                    in.close();
                    conn.disconnect();
                    Uri uri = FileProvider.getUriForFile(ctx,
                            ctx.getPackageName() + ".fileprovider", apk);
                    Intent install = new Intent(Intent.ACTION_VIEW);
                    install.setDataAndType(uri,
                            "application/vnd.android.package-archive");
                    install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(install);
                    JSObject ret = new JSObject();
                    ret.put("status", "installing");
                    ret.put("bytes", done);
                    call.resolve(ret);
                } catch (Exception e) {
                    call.reject("updateApp failed: " + e.getMessage());
                }
            }
        }).start();
    }
}
