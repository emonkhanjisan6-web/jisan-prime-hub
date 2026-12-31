package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Smart VPN state machine: picks the best enabled server
 * (provider priority, then latency/failure score), verifies the
 * real exit IP/country through the tunnel, fails over to the next
 * server, reconnects on network change, and keeps a kill-switch
 * blackhole TUN up between attempts so traffic never leaks. */

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.VpnService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VpnManager {

    public enum State {
        OFF, CONNECTING, CONNECTED, RECONNECTING, FAILOVER, ERROR, UNAVAILABLE
    }

    public interface Listener {
        void onStatusChanged(JSONObject status);
    }

    private static final VpnManager INSTANCE = new VpnManager();

    public static VpnManager get() {
        return INSTANCE;
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new CopyOnWriteArrayList<Listener>();

    private Context appContext;
    private volatile State state = State.OFF;
    private volatile String message = "";
    private volatile String currentProfileId = "";
    private volatile String exitIp = "";
    private volatile String exitCountry = "";
    private volatile String exitCountryCode = "";
    private volatile long latencyMs = -1L;
    private volatile long sinceEpoch = 0L;
    private volatile boolean operationRunning = false;
    private volatile String lastError = "";
    private volatile long lastReconnectCheck = 0L;
    private ConnectivityManager.NetworkCallback reconnectCallback;

    private VpnManager() {
    }

    public synchronized void attach(Context context) {
        if (appContext == null && context != null) {
            appContext = context.getApplicationContext();
        }
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public State state() {
        return state;
    }

    /* ---------------- public requests ---------------- */

    /** Start via the foreground VpnService (creates it if needed). */
    public void requestStart(Context context, String profileId) {
        attach(context);
        JisAnVpnService.startService(context, JisAnVpnService.ACTION_START, profileId);
    }

    public void requestStop(Context context) {
        attach(context);
        if (JisAnVpnService.getInstance() != null) {
            JisAnVpnService.startService(context, JisAnVpnService.ACTION_STOP, null);
        } else {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    stopInternal(false);
                }
            });
        }
    }

    /** Called by the service when it receives START/RESTART/always-on. */
    public void beginStart(final String manualProfileId) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                startInternal(manualProfileId, false);
            }
        });
    }

    public void stopFromUser() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                stopInternal(true);
            }
        });
    }

    public void stopFromCore() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                stopInternal(true);
            }
        });
    }

    public void handleRevoke() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                ConfigStore store = store();
                if (store != null && !store.settings().persistent) {
                    store.settings().wasOn = false;
                    store.save();
                }
                currentProfileId = "";
                exitIp = "";
                exitCountry = "";
                exitCountryCode = "";
                latencyMs = -1L;
                sinceEpoch = 0L;
                setState(State.ERROR,
                        "VPN বন্ধ হয়ে গেছে (অন্য VPN app বা system বন্ধ করেছে)");
                unregisterReconnectMonitor();
            }
        });
    }

    public void setOffState() {
        setState(State.OFF, "");
    }

    /* ---------------- core flow (executor thread) ---------------- */

    private void startInternal(String manualProfileId, boolean isReconnect) {
        if (operationRunning) return;
        operationRunning = true;
        try {
            Context context = appContext;
            JisAnVpnService service = JisAnVpnService.getInstance();
            if (context == null || service == null) {
                setState(State.ERROR, "VPN service চালু হয়নি");
                return;
            }
            if (VpnService.prepare(context) != null) {
                setState(State.ERROR, "VPN permission দেওয়া হয়নি");
                stopServiceQuietly(service);
                return;
            }
            ConfigStore store = ConfigStore.get(context);
            ConfigStore.Settings settings = store.settings();

            List<ConfigStore.Profile> candidates =
                    buildCandidates(store, manualProfileId);
            boolean skippedExpiredJantit = false;
            if (manualProfileId == null || manualProfileId.isEmpty()) {
                List<ConfigStore.Profile> filtered =
                        new ArrayList<ConfigStore.Profile>();
                for (ConfigStore.Profile p : candidates) {
                    if ("jantit".equals(p.providerId) && p.isExpired()) {
                        skippedExpiredJantit = true;
                        continue;
                    }
                    filtered.add(p);
                }
                candidates = filtered;
            }

            if (candidates.isEmpty()) {
                // No config at all is NOT "unavailable": guide the user
                // to import first (v1.1.0 showed bare UNAVAILABLE/-1ms).
                if (store.profiles().isEmpty()) {
                    lastError = "";
                    setState(State.OFF,
                            "Config add koro — age Proton ba Jantit config import korun, tarpor CONNECT chapu n.");
                    service.stopEngine();
                    stopServiceQuietly(service);
                    return;
                }
                String msg = skippedExpiredJantit
                        ? "VPN Jantit account expire হয়ে গেছে — নতুন account তৈরি করে config আবার import করুন"
                        : "Kono enabled Singapore profile nai — profile ON korun ba notun config import korun";
                lastError = msg;
                if (settings.sgOnly) {
                    setState(State.UNAVAILABLE,
                            "Singapore Server বর্তমানে Unavailable");
                } else {
                    setState(State.ERROR, msg);
                }
                if (settings.killSwitch && settings.wasOn) {
                    applyBlackhole(service);
                } else {
                    service.stopEngine();
                    stopServiceQuietly(service);
                }
                return;
            }

            boolean wasConnected = state == State.CONNECTED;
            setState(isReconnect ? State.RECONNECTING
                            : (wasConnected ? State.FAILOVER : State.CONNECTING),
                    "সার্ভার connect হচ্ছে…");

            int attempt = 0;
            for (ConfigStore.Profile profile : candidates) {
                attempt++;
                if (attempt > 1) {
                    setState(State.FAILOVER,
                            "অন্য সার্ভার try হচ্ছে: " + profile.name);
                }
                boolean ok = tryProfile(service, store, settings, profile);
                if (ok) {
                    return;
                }
                // Between attempts, blackhole traffic if kill switch on.
                if (settings.killSwitch && attempt < candidates.size()) {
                    applyBlackhole(service);
                }
                if (!settings.failover && manualProfileId == null) {
                    break;
                }
            }

            // All candidates failed.
            currentProfileId = "";
            exitIp = "";
            exitCountry = "";
            exitCountryCode = "";
            latencyMs = -1L;
            sinceEpoch = 0L;
            String failMessage = settings.sgOnly
                    ? "Singapore Server বর্তমানে Unavailable"
                    : "সব সার্ভার fail করেছে — config/network check করুন";
            if (!lastError.isEmpty()) failMessage += " (" + lastError + ")";
            if (skippedExpiredJantit) {
                failMessage += " (Jantit account expire — নতুন করে তৈরি করুন)";
            }
            if (settings.killSwitch) {
                // Keep TUN up blackholed; wasOn stays so retry/boot
                // can recover. Internet is blocked, not leaked.
                settings.wasOn = true;
                store.save();
                applyBlackhole(service);
                setState(settings.sgOnly ? State.UNAVAILABLE : State.ERROR,
                        failMessage + " — Kill switch: internet বন্ধ রাখা হয়েছে");
                service.refreshNotification();
            } else {
                service.stopEngine();
                setState(settings.sgOnly ? State.UNAVAILABLE : State.ERROR,
                        failMessage);
                stopServiceQuietly(service);
            }
        } catch (Exception e) {
            setState(State.ERROR, "VPN start fail: " + safeMessage(e));
        } finally {
            operationRunning = false;
        }
    }

    private boolean tryProfile(JisAnVpnService service, ConfigStore store,
                               ConfigStore.Settings settings,
                               ConfigStore.Profile profile) {
        try {
            String config = SingBoxConfig.build(profile);
            service.startEngine(config);
        } catch (Exception e) {
            profile.failCount++;
            profile.lastLatency = -1L;
            lastError = profile.name + ": " + safeMessage(e);
            store.save();
            return false;
        }
        sleepQuietly(1500L);
        JSONObject exit = null;
        long exitDuration = -1L;
        for (int i = 0; i < 5; i++) {
            long start = System.currentTimeMillis();
            exit = HealthChecker.exitIp();
            exitDuration = System.currentTimeMillis() - start;
            if (exit != null && !exit.optString("ip", "").isEmpty()) break;
            exit = null;
            sleepQuietly(1000L);
        }
        if (exit == null) {
            profile.failCount++;
            profile.lastLatency = -1L;
            lastError = profile.name + ": tunnel exit IP verify holo na (server response nai)";
            store.save();
            return false;
        }
        String countryCode = exit.optString("countryCode", "");
        if (settings.sgOnly && !"SG".equalsIgnoreCase(countryCode)) {
            // Wrong country: never silently accept in SG-only mode.
            lastError = profile.name + ": exit country " + countryCode + " (Singapore na)";
            profile.failCount++;
            if (!countryCode.isEmpty()) profile.country = countryCode;
            store.save();
            return false;
        }
        long tcp = HealthChecker.tcpLatency(profile.server, profile.port, 3000);
        long latency = tcp > 0 ? tcp : exitDuration;
        profile.lastOk = System.currentTimeMillis();
        profile.lastLatency = latency;
        profile.failCount = 0;
        if (!countryCode.isEmpty()) profile.country = countryCode;
        settings.wasOn = true;
        settings.selectedProfileId = profile.id;
        store.save();

        currentProfileId = profile.id;
        exitIp = exit.optString("ip", "");
        exitCountry = exit.optString("country", "");
        exitCountryCode = countryCode;
        latencyMs = latency;
        sinceEpoch = System.currentTimeMillis();
        setState(State.CONNECTED, "Connected — " + profile.name);
        service.refreshNotification();
        registerReconnectMonitor();
        return true;
    }

    private List<ConfigStore.Profile> buildCandidates(ConfigStore store,
                                                      String manualProfileId) {
        List<ConfigStore.Profile> result = new ArrayList<ConfigStore.Profile>();
        ConfigStore.Settings settings = store.settings();
        if (manualProfileId != null && !manualProfileId.isEmpty()) {
            ConfigStore.Profile manual = store.profileById(manualProfileId);
            if (manual != null && !ConfigStore.isInfoOnlyProvider(manual.providerId)) {
                result.add(manual);
            }
            return result;
        }
        if (!settings.auto && settings.selectedProfileId != null
                && !settings.selectedProfileId.isEmpty()) {
            ConfigStore.Profile selected =
                    store.profileById(settings.selectedProfileId);
            if (selected != null && selected.enabled) {
                result.add(selected);
                return result;
            }
        }
        for (ConfigStore.Profile p : store.profiles()) {
            if (!p.enabled) continue;
            if (ConfigStore.isInfoOnlyProvider(p.providerId)) continue;
            if ("freenodes".equals(p.providerId) && !settings.freeNodesEnabled) {
                continue;
            }
            if (settings.sgOnly && p.country != null && !p.country.isEmpty()
                    && !"SG".equalsIgnoreCase(p.country)) {
                continue;
            }
            result.add(p);
        }
        Collections.sort(result, new Comparator<ConfigStore.Profile>() {
            @Override
            public int compare(ConfigStore.Profile a, ConfigStore.Profile b) {
                int priority = ConfigStore.providerPriority(a.providerId)
                        - ConfigStore.providerPriority(b.providerId);
                if (priority != 0) return priority;
                return Long.compare(score(a), score(b));
            }
        });
        return result;
    }

    /** Lower is better: latency plus failure penalty. */
    private long score(ConfigStore.Profile p) {
        long base = p.lastLatency > 0 ? p.lastLatency : 800L;
        return base + (long) p.failCount * 500L;
    }

    private void applyBlackhole(JisAnVpnService service) {
        try {
            service.startEngine(SingBoxConfig.buildBlackhole());
        } catch (Exception ignored) {
        }
    }

    private void stopInternal(boolean stopService) {
        ConfigStore store = store();
        if (store != null) {
            store.settings().wasOn = false;
            store.save();
        }
        currentProfileId = "";
        exitIp = "";
        exitCountry = "";
        exitCountryCode = "";
        latencyMs = -1L;
        sinceEpoch = 0L;
        unregisterReconnectMonitor();
        JisAnVpnService service = JisAnVpnService.getInstance();
        if (service != null) {
            service.stopEngine();
            if (stopService) stopServiceQuietly(service);
        }
        setState(State.OFF, "");
    }

    private void stopServiceQuietly(JisAnVpnService service) {
        try {
            service.stopForegroundCompat();
            service.stopSelf();
        } catch (Exception ignored) {
        }
    }

    /* ---------------- reconnect monitor ---------------- */

    private void registerReconnectMonitor() {
        Context context = appContext;
        if (context == null || reconnectCallback != null) return;
        ConnectivityManager cm = (ConnectivityManager)
                context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        reconnectCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                onNetworkChanged();
            }
        };
        try {
            cm.registerDefaultNetworkCallback(reconnectCallback);
        } catch (Exception e) {
            reconnectCallback = null;
        }
    }

    private void unregisterReconnectMonitor() {
        Context context = appContext;
        if (context == null || reconnectCallback == null) return;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(reconnectCallback);
        } catch (Exception ignored) {
        }
        reconnectCallback = null;
    }

    private void onNetworkChanged() {
        if (state != State.CONNECTED) return;
        ConfigStore store = store();
        if (store == null || !store.settings().reconnect) return;
        long now = System.currentTimeMillis();
        if (now - lastReconnectCheck < 10000L) return;
        lastReconnectCheck = now;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                if (state != State.CONNECTED || operationRunning) return;
                sleepQuietly(2000L);
                JSONObject exit = HealthChecker.exitIp();
                ConfigStore store2 = store();
                boolean sgOnly = store2 != null && store2.settings().sgOnly;
                boolean ok = exit != null
                        && !exit.optString("ip", "").isEmpty()
                        && (!sgOnly
                        || "SG".equalsIgnoreCase(exit.optString("countryCode", "")));
                if (ok) {
                    exitIp = exit.optString("ip", exitIp);
                    exitCountry = exit.optString("country", exitCountry);
                    exitCountryCode = exit.optString("countryCode", exitCountryCode);
                    notifyListeners();
                } else {
                    startInternal(null, true);
                }
            }
        });
    }

    /* ---------------- status ---------------- */

    private ConfigStore store() {
        Context context = appContext;
        return context != null ? ConfigStore.get(context) : null;
    }

    private void setState(State newState, String newMessage) {
        state = newState;
        message = newMessage != null ? newMessage : "";
        JisAnVpnService service = JisAnVpnService.getInstance();
        if (service != null) service.refreshNotification();
        notifyListeners();
    }

    private void notifyListeners() {
        JSONObject status = statusJson();
        for (Listener listener : listeners) {
            try {
                listener.onStatusChanged(status);
            } catch (Exception ignored) {
            }
        }
    }

    public String notificationText() {
        switch (state) {
            case CONNECTED:
                return (exitCountry.isEmpty() ? "Connected" : exitCountry)
                        + (exitIp.isEmpty() ? "" : " · " + exitIp);
            case CONNECTING:
                return "Connect হচ্ছে…";
            case RECONNECTING:
                return "Reconnect হচ্ছে…";
            case FAILOVER:
                return "অন্য সার্ভার try হচ্ছে…";
            case UNAVAILABLE:
                return "Singapore Server বর্তমানে Unavailable";
            case ERROR:
                return message.isEmpty() ? "VPN error" : message;
            default:
                return "VPN বন্ধ";
        }
    }

    public JSONObject statusJson() {
        JSONObject status = new JSONObject();
        try {
            ConfigStore store = store();
            ConfigStore.Profile current = store != null
                    ? store.profileById(currentProfileId) : null;
            // JS contract is lowercase (off/connecting/connected/...).
            // v1.1.0 sent UPPERCASE, so UI never matched a state and
            // showed bare UNAVAILABLE with -1 ms. Never regress this.
            status.put("state", state.name().toLowerCase(java.util.Locale.US));
            status.put("connected", state == State.CONNECTED);
            status.put("providerId", current != null ? current.providerId : "");
            status.put("providerName", current != null
                    ? ConfigStore.providerName(current.providerId) : "");
            status.put("profileId", currentProfileId);
            status.put("profileName", current != null ? current.name : "");
            status.put("ip", exitIp);
            status.put("country", exitCountry);
            status.put("countryCode", exitCountryCode);
            if (latencyMs > 0) status.put("latencyMs", latencyMs);
            else status.put("latencyMs", JSONObject.NULL);
            status.put("lastError", lastError);
            status.put("hasConfig", store != null && !store.profiles().isEmpty());
            status.put("sinceEpoch", sinceEpoch);
            status.put("message", message);
            if (store != null) {
                status.put("settings", store.settings().toJson());
                JSONArray profiles = new JSONArray();
                for (ConfigStore.Profile p : store.profiles()) {
                    profiles.put(p.toPublicJson());
                }
                status.put("profiles", profiles);
            }
        } catch (Exception ignored) {
        }
        return status;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String safeMessage(Exception e) {
        String msg = e.getMessage();
        return msg != null ? msg : e.getClass().getSimpleName();
    }
}
