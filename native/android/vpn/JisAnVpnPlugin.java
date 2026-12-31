package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Capacitor bridge for Smart VPN. All logic lives in VpnManager /
 * ConfigStore / Parsers; this class only validates calls, handles
 * the VPN consent flow, config import (paste or subscription URL)
 * and system-settings deep links. Secrets never reach the WebView:
 * status/listProfiles return profile metadata only. */

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.provider.Settings;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

@CapacitorPlugin(name = "JisAnVpn")
public class JisAnVpnPlugin extends Plugin {

    private static final long JANTIT_EXPIRY_MS = 7L * 24L * 60L * 60L * 1000L;

    /* JSObject.fromJSONObject throws JSONException in Capacitor 7;
     * status JSON is built by us, so fall back to an empty object. */
    private static JSObject js(JSONObject json) {
        try {
            return JSObject.fromJSONObject(json);
        } catch (JSONException e) {
            return new JSObject();
        }
    }

    private final VpnManager.Listener statusListener = new VpnManager.Listener() {
        @Override
        public void onStatusChanged(JSONObject status) {
            notifyListeners("statusChanged", js(status));
        }
    };

    @Override
    public void load() {
        VpnManager.get().attach(getContext());
        VpnManager.get().addListener(statusListener);
        if (ConfigStore.get(getContext()).settings().persistent) {
            VpnRetryWorker.schedule(getContext());
        }
    }

    @Override
    protected void handleOnDestroy() {
        VpnManager.get().removeListener(statusListener);
        super.handleOnDestroy();
    }

    @PluginMethod
    public void isSupported(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("supported", true);
        ret.put("platform", "android");
        ret.put("core", "sing-box");
        ret.put("coreVersion", "1.13.13");
        ret.put("permissionGranted", VpnService.prepare(getContext()) == null);
        call.resolve(ret);
    }

    @PluginMethod
    public void prepare(PluginCall call) {
        requestNotificationPermission();
        Intent consent = VpnService.prepare(getContext());
        if (consent == null) {
            JSObject ret = new JSObject();
            ret.put("granted", true);
            call.resolve(ret);
            return;
        }
        startActivityForResult(call, consent, "vpnPrepareResult");
    }

    @ActivityCallback
    private void vpnPrepareResult(PluginCall call,
                                  androidx.activity.result.ActivityResult result) {
        if (call == null) return;
        boolean granted = result.getResultCode() == Activity.RESULT_OK
                || VpnService.prepare(getContext()) == null;
        JSObject ret = new JSObject();
        ret.put("granted", granted);
        call.resolve(ret);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        Activity activity = getActivity();
        if (activity == null) return;
        if (ContextCompat.checkSelfPermission(activity,
                Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4202);
        }
    }

    @PluginMethod
    public void start(PluginCall call) {
        String profileId = call.getString("profileId", "");
        if (VpnService.prepare(getContext()) != null) {
            JSObject ret = js(VpnManager.get().statusJson());
            ret.put("granted", false);
            ret.put("needsPermission", true);
            call.resolve(ret);
            return;
        }
        requestNotificationPermission();
        VpnManager.get().requestStart(getContext(),
                profileId != null && !profileId.isEmpty() ? profileId : null);
        JSObject ret = js(VpnManager.get().statusJson());
        ret.put("granted", true);
        ret.put("needsPermission", false);
        call.resolve(ret);
    }

    @PluginMethod
    public void stop(PluginCall call) {
        VpnManager.get().requestStop(getContext());
        call.resolve(js(VpnManager.get().statusJson()));
    }

    @PluginMethod
    public void status(PluginCall call) {
        VpnManager.get().attach(getContext());
        call.resolve(js(VpnManager.get().statusJson()));
    }

    @PluginMethod
    public void listProfiles(PluginCall call) {
        ConfigStore store = ConfigStore.get(getContext());
        JSONArray profiles = new JSONArray();
        for (ConfigStore.Profile p : store.profiles()) {
            profiles.put(p.toPublicJson());
        }
        JSObject ret = new JSObject();
        ret.put("profiles", profiles);
        call.resolve(ret);
    }

    @PluginMethod
    public void importConfig(final PluginCall call) {
        final String providerId = call.getString("providerId", "manual");
        final String text = call.getString("text", "");
        final String name = call.getString("name", "");
        if (ConfigStore.isInfoOnlyProvider(providerId)) {
            // Closed provider (no config/SDK/API): info-only card.
            if ("popvpn".equals(providerId)) {
                call.reject("PopVPN config dey na — official app lagbe");
            } else {
                call.reject("BBVPN config dey na — official app lagbe");
            }
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            call.reject("Config khali — .conf lekha / node link paste korun ba file select korun");
            return;
        }
        String trimmed = text.trim();
        if ("proton".equals(providerId)
                && !trimmed.contains("[Interface]")
                && !trimmed.startsWith("http")) {
            call.reject("Eta Proton WireGuard .conf mone hocche na — file-e [Interface] ar PrivateKey thakte hobe. Proton Downloads page theke Singapore WireGuard config download kore sei file/lekha din");
            return;
        }
        if ("manual".equals(providerId)
                && !trimmed.contains("[Interface]")
                && !trimmed.matches("(?s)^(vless|vmess|trojan|ss|hysteria2|tuic|socks5?)://.*")) {
            call.reject("Node link bujha gelo na — vless:// / vmess:// / trojan:// / ss:// link ba WireGuard .conf din");
            return;
        }
        final Context context = getContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String body = text.trim();
                    if ((body.startsWith("https://") || body.startsWith("http://"))
                            && !body.contains("\n") && !body.contains(" ")) {
                        body = downloadSubscription(body);
                        if (body == null || body.trim().isEmpty()) {
                            call.reject("Subscription download fail — URL/network check করুন");
                            return;
                        }
                    }
                    if (body.contains("client") && body.contains("remote ")
                            && body.contains("dev tun")) {
                        call.reject("OpenVPN .ovpn supported না — VLESS বা WireGuard config দিন");
                        return;
                    }
                    List<ConfigStore.Profile> parsed =
                            Parsers.parseAny(body, providerId);
                    if (parsed.isEmpty()) {
                        call.reject("Config parse হয়নি — " + providerId
                                + " er jonno sothik format din (Proton: WireGuard .conf; Jantit: VLESS link/.conf; Subscription: https link; Manual: node share link). Lekha copy korar somoy line bad porse kina check korun");
                        return;
                    }
                    long now = System.currentTimeMillis();
                    for (ConfigStore.Profile p : parsed) {
                        if ("jantit".equals(providerId)) {
                            p.expiresAt = now + JANTIT_EXPIRY_MS;
                        }
                        if (parsed.size() == 1 && name != null && !name.isEmpty()) {
                            p.name = name;
                            if (p.country == null || p.country.isEmpty()) {
                                p.country = Parsers.guessCountry(name + " " + p.server);
                            }
                        }
                    }
                    ConfigStore store = ConfigStore.get(context);
                    int added = store.upsertProfiles(parsed);
                    JSObject ret = js(
                            VpnManager.get().statusJson());
                    ret.put("added", added);
                    call.resolve(ret);
                } catch (Exception e) {
                    call.reject("importConfig failed: " + e.getMessage());
                }
            }
        }).start();
    }

    private String downloadSubscription(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            // Many panels return Clash YAML only to clash-like agents.
            conn.setRequestProperty("User-Agent", "JisAnPrimeHub/1.1 (clash-compatible)");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            InputStream in = conn.getInputStream();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buffer = new char[8192];
            int n;
            int total = 0;
            while ((n = reader.read(buffer)) > -1) {
                sb.append(buffer, 0, n);
                total += n;
                if (total > 4 * 1024 * 1024) break;
            }
            reader.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @PluginMethod
    public void deleteProfile(PluginCall call) {
        String id = call.getString("id", "");
        boolean deleted = ConfigStore.get(getContext()).deleteProfile(id);
        JSObject ret = js(VpnManager.get().statusJson());
        ret.put("deleted", deleted);
        call.resolve(ret);
    }

    @PluginMethod
    public void setProfileEnabled(PluginCall call) {
        String id = call.getString("id", "");
        Boolean enabled = call.getBoolean("enabled", true);
        ConfigStore store = ConfigStore.get(getContext());
        ConfigStore.Profile profile = store.profileById(id);
        if (profile != null) {
            profile.enabled = enabled != null && enabled;
            store.save();
        }
        call.resolve(js(VpnManager.get().statusJson()));
    }

    @PluginMethod
    public void setSettings(PluginCall call) {
        ConfigStore store = ConfigStore.get(getContext());
        JSONObject data = call.getData();
        store.settings().applyJson(data, false);
        store.save();
        if (store.settings().persistent) {
            VpnRetryWorker.schedule(getContext());
        } else {
            VpnRetryWorker.cancel(getContext());
        }
        call.resolve(js(VpnManager.get().statusJson()));
    }

    @PluginMethod
    public void testProfile(final PluginCall call) {
        final String id = call.getString("id", "");
        final Context context = getContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                ConfigStore store = ConfigStore.get(context);
                ConfigStore.Profile profile = store.profileById(id);
                if (profile == null) {
                    call.reject("profile not found");
                    return;
                }
                long latency = HealthChecker.tcpLatency(
                        profile.server, profile.port, 5000);
                profile.lastLatency = latency;
                store.save();
                JSObject ret = new JSObject();
                ret.put("id", id);
                if (latency > 0) ret.put("latencyMs", latency);
                else ret.put("latencyMs", JSONObject.NULL);
                ret.put("reachable", latency > 0);
                ret.put("message", latency > 0
                        ? "Server reachable"
                        : "Server unreachable — config expire / network / server bondho hote pare");
                call.resolve(ret);
            }
        }).start();
    }

    @PluginMethod
    public void openVpnSettings(PluginCall call) {
        openSettings(call, new Intent(Settings.ACTION_VPN_SETTINGS));
    }

    @PluginMethod
    public void openBatterySettings(PluginCall call) {
        openSettings(call,
                new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
    }

    @PluginMethod
    public void openAppSettings(PluginCall call) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse("package:" + getContext().getPackageName()));
        openSettings(call, intent);
    }

    private void openSettings(PluginCall call, Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            JSObject ret = new JSObject();
            ret.put("opened", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("Settings open fail: " + e.getMessage());
        }
    }
}
