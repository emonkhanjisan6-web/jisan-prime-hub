package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Smart VPN config storage. Profiles (including outbound JSON with
 * private keys / passwords) and settings are stored as one JSON blob
 * encrypted with AES-GCM; the key lives in the Android Keystore and
 * never leaves the device. Secrets are never logged. */

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public class ConfigStore {

    private static final String PREFS = "jisan_vpn";
    private static final String KEY_BLOB = "blob";
    private static final String KEY_ALIAS = "jisan_vpn_key";

    private static ConfigStore instance;

    private final SharedPreferences prefs;
    private final List<Profile> profiles = new ArrayList<Profile>();
    private final Settings settings = new Settings();
    private boolean loaded = false;

    public static synchronized ConfigStore get(Context context) {
        if (instance == null) {
            instance = new ConfigStore(context.getApplicationContext());
        }
        instance.ensureLoaded();
        return instance;
    }

    private ConfigStore(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /* ---------------- model ---------------- */

    public static class Profile {
        public String id = UUID.randomUUID().toString();
        public String providerId = "manual";
        public String name = "";
        public String country = "";
        public String protocol = "";
        public String server = "";
        public int port = 0;
        /** sing-box outbound (or wireguard endpoint) JSON, tag "proxy". Secret. */
        public String outboundJson = "";
        public boolean enabled = true;
        public long expiresAt = 0L;
        public long lastOk = 0L;
        public long lastLatency = -1L;
        public int failCount = 0;
        public long createdAt = System.currentTimeMillis();

        public boolean isExpired() {
            return expiresAt > 0 && expiresAt < System.currentTimeMillis();
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("providerId", providerId);
            o.put("name", name);
            o.put("country", country);
            o.put("protocol", protocol);
            o.put("server", server);
            o.put("port", port);
            o.put("outboundJson", outboundJson);
            o.put("enabled", enabled);
            o.put("expiresAt", expiresAt);
            o.put("lastOk", lastOk);
            o.put("lastLatency", lastLatency);
            o.put("failCount", failCount);
            o.put("createdAt", createdAt);
            return o;
        }

        static Profile fromJson(JSONObject o) {
            Profile p = new Profile();
            p.id = o.optString("id", p.id);
            p.providerId = o.optString("providerId", "manual");
            p.name = o.optString("name", "");
            p.country = o.optString("country", "");
            p.protocol = o.optString("protocol", "");
            p.server = o.optString("server", "");
            p.port = o.optInt("port", 0);
            p.outboundJson = o.optString("outboundJson", "");
            p.enabled = o.optBoolean("enabled", true);
            p.expiresAt = o.optLong("expiresAt", 0L);
            p.lastOk = o.optLong("lastOk", 0L);
            p.lastLatency = o.optLong("lastLatency", -1L);
            p.failCount = o.optInt("failCount", 0);
            p.createdAt = o.optLong("createdAt", System.currentTimeMillis());
            return p;
        }

        /** Metadata only — safe to send to the WebView. No secrets. */
        public JSONObject toPublicJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("providerId", providerId);
                o.put("providerName", providerName(providerId));
                o.put("name", name);
                o.put("country", country);
                o.put("protocol", protocol);
                o.put("server", server);
                o.put("port", port);
                o.put("enabled", enabled);
                o.put("expiresAt", expiresAt);
                o.put("expired", isExpired());
                o.put("lastOk", lastOk);
                if (lastLatency > 0) o.put("lastLatency", lastLatency);
                else o.put("lastLatency", JSONObject.NULL);
                o.put("failCount", failCount);
                o.put("createdAt", createdAt);
            } catch (JSONException ignored) {
            }
            return o;
        }
    }

    public static class Settings {
        public boolean auto = true;
        public boolean persistent = true;
        public boolean reconnect = true;
        public boolean failover = true;
        public boolean sgOnly = true;
        public boolean killSwitch = true;
        public boolean freeNodesEnabled = false;
        public boolean wasOn = false;
        public String selectedProfileId = "";

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("auto", auto);
            o.put("persistent", persistent);
            o.put("reconnect", reconnect);
            o.put("failover", failover);
            o.put("sgOnly", sgOnly);
            o.put("killSwitch", killSwitch);
            o.put("freeNodesEnabled", freeNodesEnabled);
            o.put("wasOn", wasOn);
            o.put("selectedProfileId", selectedProfileId);
            return o;
        }

        void applyJson(JSONObject o, boolean includeInternal) {
            if (o == null) return;
            if (o.has("auto")) auto = o.optBoolean("auto", auto);
            if (o.has("persistent")) persistent = o.optBoolean("persistent", persistent);
            if (o.has("reconnect")) reconnect = o.optBoolean("reconnect", reconnect);
            if (o.has("failover")) failover = o.optBoolean("failover", failover);
            if (o.has("sgOnly")) sgOnly = o.optBoolean("sgOnly", sgOnly);
            if (o.has("killSwitch")) killSwitch = o.optBoolean("killSwitch", killSwitch);
            if (o.has("freeNodesEnabled")) {
                freeNodesEnabled = o.optBoolean("freeNodesEnabled", freeNodesEnabled);
            }
            if (o.has("selectedProfileId")) {
                selectedProfileId = o.optString("selectedProfileId", "");
            }
            if (includeInternal && o.has("wasOn")) {
                wasOn = o.optBoolean("wasOn", wasOn);
            }
        }
    }

    public static String providerName(String providerId) {
        if ("proton".equals(providerId)) return "Proton VPN";
        if ("jantit".equals(providerId)) return "VPN Jantit";
        if ("subscription".equals(providerId)) return "Subscription";
        if ("freenodes".equals(providerId)) return "Free Nodes";
        if ("popvpn".equals(providerId)) return "PopVPN";
        if ("bbvpn".equals(providerId)) return "BBVPN";
        return "Manual";
    }

    /**
     * Closed providers with no config export / SDK / API (official
     * FAQ verified): info-only cards, never part of Auto failover,
     * config import is rejected. No fake connect.
     */
    public static boolean isInfoOnlyProvider(String providerId) {
        return "popvpn".equals(providerId) || "bbvpn".equals(providerId);
    }

    public static int providerPriority(String providerId) {
        if ("proton".equals(providerId)) return 0;
        if ("jantit".equals(providerId)) return 1;
        if ("subscription".equals(providerId)) return 2;
        if ("manual".equals(providerId)) return 3;
        if ("freenodes".equals(providerId)) return 4;
        if (isInfoOnlyProvider(providerId)) return 99;
        return 3;
    }

    /* ---------------- access ---------------- */

    public synchronized List<Profile> profiles() {
        ensureLoaded();
        return new ArrayList<Profile>(profiles);
    }

    public synchronized Profile profileById(String id) {
        ensureLoaded();
        if (id == null) return null;
        for (Profile p : profiles) {
            if (id.equals(p.id)) return p;
        }
        return null;
    }

    public synchronized Settings settings() {
        ensureLoaded();
        return settings;
    }

    /** Add or replace (same provider+protocol+server+port+name) profiles. */
    public synchronized int upsertProfiles(List<Profile> incoming) {
        ensureLoaded();
        int count = 0;
        for (Profile np : incoming) {
            Profile existing = null;
            for (Profile p : profiles) {
                if (p.providerId.equals(np.providerId)
                        && p.protocol.equals(np.protocol)
                        && p.server.equalsIgnoreCase(np.server)
                        && p.port == np.port
                        && p.name.equals(np.name)) {
                    existing = p;
                    break;
                }
            }
            if (existing != null) {
                existing.outboundJson = np.outboundJson;
                existing.country = np.country;
                existing.expiresAt = np.expiresAt;
                existing.enabled = true;
                existing.failCount = 0;
            } else {
                profiles.add(np);
            }
            count++;
        }
        save();
        return count;
    }

    public synchronized boolean deleteProfile(String id) {
        ensureLoaded();
        for (int i = 0; i < profiles.size(); i++) {
            if (profiles.get(i).id.equals(id)) {
                profiles.remove(i);
                if (id.equals(settings.selectedProfileId)) {
                    settings.selectedProfileId = "";
                }
                save();
                return true;
            }
        }
        return false;
    }

    public synchronized void save() {
        try {
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            for (Profile p : profiles) arr.put(p.toJson());
            root.put("profiles", arr);
            root.put("settings", settings.toJson());
            String plain = root.toString();
            String encrypted = encrypt(plain);
            if (encrypted != null) {
                prefs.edit().putString(KEY_BLOB, encrypted).apply();
            }
        } catch (Exception ignored) {
            // Never log: the blob contains secrets.
        }
    }

    /* ---------------- crypto ---------------- */

    private synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        String blob = prefs.getString(KEY_BLOB, null);
        if (blob == null || blob.isEmpty()) return;
        try {
            String plain = decrypt(blob);
            if (plain == null) return;
            JSONObject root = new JSONObject(plain);
            JSONArray arr = root.optJSONArray("profiles");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) profiles.add(Profile.fromJson(o));
                }
            }
            settings.applyJson(root.optJSONObject("settings"), true);
        } catch (Exception ignored) {
            // Corrupt blob or lost key: start empty rather than crash.
            profiles.clear();
        }
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
        }
        KeyGenerator gen = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
        gen.init(spec);
        return gen.generateKey();
    }

    private String encrypt(String plain) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(iv, Base64.NO_WRAP)
                    + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    private String decrypt(String blob) {
        try {
            int sep = blob.indexOf(':');
            if (sep <= 0) return null;
            byte[] iv = Base64.decode(blob.substring(0, sep), Base64.NO_WRAP);
            byte[] ct = Base64.decode(blob.substring(sep + 1), Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(),
                    new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
