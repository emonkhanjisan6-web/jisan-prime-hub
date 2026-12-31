package com.jisankhan.jisanprimehub;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Capacitor plugin: real isolated in-app login on Android.
 * Each account gets its own AndroidX WebKit profile
 * (own cookies / storage), so unlimited accounts of the same
 * provider stay logged in separately inside the app. */

import android.content.Intent;

import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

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
}
