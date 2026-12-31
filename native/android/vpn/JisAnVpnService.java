package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Android VpnService hosting the sing-box (libbox) tunnel core.
 * Implements libbox PlatformInterface + CommandServerHandler:
 * openTun builds the TUN via VpnService.Builder, outbound sockets
 * are protected so they bypass the TUN, and the default-interface
 * monitor reports Wi-Fi/mobile switches to the core.
 * Own app traffic is NOT excluded from the TUN, so the exit-IP
 * check really goes through the tunnel. */

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.CommandServerHandler;
import io.nekohasekai.libbox.ConnectionOwner;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.LocalDNSTransport;
import io.nekohasekai.libbox.NetworkInterfaceIterator;
import io.nekohasekai.libbox.Notification;
import io.nekohasekai.libbox.OverrideOptions;
import io.nekohasekai.libbox.PlatformInterface;
import io.nekohasekai.libbox.SetupOptions;
import io.nekohasekai.libbox.StringIterator;
import io.nekohasekai.libbox.SystemProxyStatus;
import io.nekohasekai.libbox.TunOptions;
import io.nekohasekai.libbox.WIFIState;

import java.io.File;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

public class JisAnVpnService extends VpnService
        implements PlatformInterface, CommandServerHandler {

    public static final String ACTION_START =
            "com.jisankhan.jisanprimehub.vpn.START";
    public static final String ACTION_STOP =
            "com.jisankhan.jisanprimehub.vpn.STOP";
    public static final String ACTION_RESTART =
            "com.jisankhan.jisanprimehub.vpn.RESTART";
    public static final String EXTRA_PROFILE_ID = "profileId";

    private static final String CHANNEL_ID = "jisan_vpn";
    private static final int NOTIFICATION_ID = 4201;

    private static volatile JisAnVpnService instance;
    private static volatile boolean libboxReady = false;

    private CommandServer commandServer;
    private ParcelFileDescriptor tunFd;
    private InterfaceUpdateListener interfaceListener;
    private ConnectivityManager.NetworkCallback networkCallback;
    private String myInterfaceName = "";

    public static JisAnVpnService getInstance() {
        return instance;
    }

    /** Protect a socket so it bypasses our TUN (direct path). */
    public static boolean protectSocket(Socket socket) {
        JisAnVpnService service = instance;
        if (service == null || socket == null) return false;
        try {
            return service.protect(socket);
        } catch (Exception e) {
            return false;
        }
    }

    public static void startService(Context context, String action, String profileId) {
        Intent intent = new Intent(context, JisAnVpnService.class);
        intent.setAction(action);
        if (profileId != null) intent.putExtra(EXTRA_PROFILE_ID, profileId);
        ContextCompat.startForegroundService(context, intent);
    }

    /* ---------------- lifecycle ---------------- */

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        createNotificationChannel();
        VpnManager.get().attach(getApplicationContext());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        String action = intent != null ? intent.getAction() : null;
        // Foreground immediately: FGS start deadline + user visibility.
        startForegroundWithNotification();

        if (ACTION_STOP.equals(action)) {
            VpnManager.get().stopFromUser();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action) || ACTION_RESTART.equals(action)) {
            String profileId = intent.getStringExtra(EXTRA_PROFILE_ID);
            VpnManager.get().beginStart(profileId);
            return START_STICKY;
        }
        // Started by the system: Always-on VPN (intent null or
        // android.net.VpnService) or sticky restart after process death.
        ConfigStore.Settings settings = ConfigStore.get(this).settings();
        if (settings.wasOn || settings.persistent) {
            VpnManager.get().beginStart(null);
        } else {
            VpnManager.get().setOffState();
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        // Another VPN took over, or the user revoked permission.
        VpnManager.get().handleRevoke();
        stopEngine();
        stopForegroundCompat();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopEngine();
        unregisterInterfaceMonitor();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /* ---------------- engine ---------------- */

    private synchronized void ensureLibbox() throws Exception {
        if (libboxReady) return;
        File baseDir = getFilesDir();
        File workingDir = new File(baseDir, "sing-box");
        if (!workingDir.exists()) workingDir.mkdirs();
        File tempDir = getCacheDir();
        SetupOptions options = new SetupOptions();
        options.setBasePath(baseDir.getAbsolutePath());
        options.setWorkingPath(workingDir.getAbsolutePath());
        options.setTempPath(tempDir.getAbsolutePath());
        options.setFixAndroidStack(true);
        options.setLogMaxLines(3000L);
        options.setDebug(false);
        Libbox.setup(options);
        Libbox.setMemoryLimit(true);
        libboxReady = true;
    }

    /** Start or reload the sing-box service with a new config JSON. */
    public synchronized void startEngine(String configJson) throws Exception {
        ensureLibbox();
        if (commandServer == null) {
            commandServer = new CommandServer(this, this);
            commandServer.start();
        }
        commandServer.startOrReloadService(configJson, new OverrideOptions());
    }

    public synchronized void stopEngine() {
        if (commandServer != null) {
            try {
                commandServer.closeService();
            } catch (Exception ignored) {
            }
            try {
                commandServer.close();
            } catch (Exception ignored) {
            }
            commandServer = null;
        }
        closeTun();
    }

    public synchronized boolean isEngineRunning() {
        return commandServer != null;
    }

    private synchronized void closeTun() {
        if (tunFd != null) {
            try {
                tunFd.close();
            } catch (Exception ignored) {
            }
            tunFd = null;
        }
    }

    /* ---------------- notification ---------------- */

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "JisAn Prime Hub VPN",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Smart VPN status");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    public void startForegroundWithNotification() {
        android.app.Notification notification = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            try {
                startForeground(NOTIFICATION_ID, notification);
            } catch (Exception ignored) {
            }
        }
    }

    public void refreshNotification() {
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            try {
                manager.notify(NOTIFICATION_ID, buildNotification());
            } catch (Exception ignored) {
            }
        }
    }

    private android.app.Notification buildNotification() {
        Intent launch = getPackageManager()
                .getLaunchIntentForPackage(getPackageName());
        PendingIntent contentIntent = null;
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            contentIntent = PendingIntent.getActivity(this, 0, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
        }
        Intent stopIntent = new Intent(this, JisAnVpnService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder =
                new NotificationCompat.Builder(this, CHANNEL_ID)
                        .setSmallIcon(android.R.drawable.ic_lock_lock)
                        .setContentTitle("JisAn Prime Hub VPN")
                        .setContentText(VpnManager.get().notificationText())
                        .setOngoing(true)
                        .setOnlyAlertOnce(true)
                        .setPriority(NotificationCompat.PRIORITY_LOW)
                        .setCategory(NotificationCompat.CATEGORY_SERVICE)
                        .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                                "Stop", stopPending);
        if (contentIntent != null) builder.setContentIntent(contentIntent);
        return builder.build();
    }

    public void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {
        }
    }

    /* ---------------- CommandServerHandler ---------------- */

    public void serviceStop() {
        VpnManager.get().stopFromCore();
    }

    public void serviceReload() {
        ConfigStore.Settings settings = ConfigStore.get(this).settings();
        if (settings.wasOn) VpnManager.get().beginStart(null);
    }

    public SystemProxyStatus getSystemProxyStatus() {
        SystemProxyStatus status = new SystemProxyStatus();
        try {
            status.setAvailable(false);
            status.setEnabled(false);
        } catch (Exception ignored) {
        }
        return status;
    }

    public void setSystemProxyEnabled(boolean enabled) {
        // Android has no system-proxy toggle for VPN apps; no-op.
    }

    public void writeDebugMessage(String message) {
        // Intentionally not logged: may contain server details.
    }

    public void sendNotification(Notification notification) {
        postCoreNotification(notification);
    }

    private void postCoreNotification(Notification notification) {
        try {
            String title = notification.getTitle();
            String body = notification.getBody();
            String subtitle = notification.getSubtitle();
            String text = body != null && !body.isEmpty() ? body : subtitle;
            NotificationCompat.Builder builder =
                    new NotificationCompat.Builder(this, CHANNEL_ID)
                            .setSmallIcon(android.R.drawable.ic_lock_lock)
                            .setContentTitle(title != null && !title.isEmpty()
                                    ? title : "JisAn Prime Hub VPN")
                            .setContentText(text != null ? text : "")
                            .setAutoCancel(true)
                            .setPriority(NotificationCompat.PRIORITY_DEFAULT);
            String openUrl = notification.getOpenURL();
            if (openUrl != null && !openUrl.isEmpty()) {
                Intent view = new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse(openUrl));
                view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                builder.setContentIntent(PendingIntent.getActivity(this, 2, view,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE));
            }
            NotificationManager manager = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                String identifier = notification.getIdentifier();
                int id = identifier != null ? 5000 + Math.abs(identifier.hashCode() % 1000)
                        : 5000;
                manager.notify(id, builder.build());
            }
        } catch (Exception ignored) {
        }
    }

    /* ---------------- PlatformInterface ---------------- */

    public LocalDNSTransport localDNSTransport() {
        return null;
    }

    public boolean usePlatformAutoDetectInterfaceControl() {
        return true;
    }

    public void autoDetectInterfaceControl(int fd) throws Exception {
        if (!protect(fd)) {
            throw new Exception("protect() failed for outbound socket");
        }
    }

    public int openTun(TunOptions options) throws Exception {
        Builder builder = new Builder();
        builder.setSession("JisAn Prime Hub VPN");

        int mtu = intGetter(options, SingBoxConfig.TUN_MTU, "getMTU", "getMtu");
        if (mtu <= 0) mtu = SingBoxConfig.TUN_MTU;
        builder.setMtu(mtu);

        boolean addedAddress = false;
        addedAddress |= addAddresses(builder, options,
                "getInet4Address", "getInet4Addresses");
        addedAddress |= addAddresses(builder, options,
                "getInet6Address", "getInet6Addresses");
        if (!addedAddress) {
            builder.addAddress("172.19.0.1", 30);
            builder.addAddress("fdfe:dcba:9876::1", 126);
        }

        boolean autoRoute = booleanGetter(options, true, "getAutoRoute", "isAutoRoute");
        if (autoRoute) {
            boolean addedRoute = false;
            addedRoute |= addRoutes(builder, options,
                    "getInet4RouteAddress", "getInet4RouteAddresses");
            addedRoute |= addRoutes(builder, options,
                    "getInet6RouteAddress", "getInet6RouteAddresses");
            if (!addedRoute) {
                builder.addRoute("0.0.0.0", 0);
                builder.addRoute("::", 0);
            }
        }

        boolean addedDns = addDnsServers(builder, options);
        if (!addedDns) builder.addDnsServer(SingBoxConfig.TUN_DNS);

        if (Build.VERSION.SDK_INT >= 29) {
            builder.setMetered(false);
        }
        // NOTE: own package is deliberately not disallowed, so the
        // exit-IP check and WebViews go through the tunnel. sing-box
        // protects its own outbound sockets via protect() above.

        ParcelFileDescriptor established = builder.establish();
        if (established == null) {
            throw new Exception("VPN establish failed (permission not granted?)");
        }
        ParcelFileDescriptor previous = tunFd;
        tunFd = established;
        if (previous != null) {
            try {
                previous.close();
            } catch (Exception ignored) {
            }
        }
        return established.getFd();
    }

    public boolean useProcFS() {
        return false;
    }

    public ConnectionOwner findConnectionOwner(int ipProtocol, String sourceAddress,
                                               int sourcePort, String destinationAddress,
                                               int destinationPort) throws Exception {
        ConnectionOwner owner = new ConnectionOwner();
        int uid = -1;
        if (Build.VERSION.SDK_INT >= 29) {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                uid = cm.getConnectionOwnerUid(ipProtocol,
                        new InetSocketAddress(sourceAddress, sourcePort),
                        new InetSocketAddress(destinationAddress, destinationPort));
            }
        }
        if (uid < 0) throw new Exception("connection owner not found");
        invokeSetter(owner, "setUserId", int.class, uid);
        String pkg = packageNameByUid(uid);
        if (pkg != null && !pkg.isEmpty()) {
            invokeSetter(owner, "setAndroidPackageName", String.class, pkg);
        }
        return owner;
    }

    public String packageNameByUid(int uid) {
        try {
            String[] packages = getPackageManager().getPackagesForUid(uid);
            if (packages != null && packages.length > 0) return packages[0];
        } catch (Exception ignored) {
        }
        return "";
    }

    public int uidByPackageName(String packageName) {
        try {
            return getPackageManager().getPackageUid(packageName, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return -1;
        } catch (Exception e) {
            return -1;
        }
    }

    public void startDefaultInterfaceMonitor(InterfaceUpdateListener listener)
            throws Exception {
        interfaceListener = listener;
        ConnectivityManager cm = (ConnectivityManager)
                getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        unregisterInterfaceMonitor();
        interfaceListener = listener;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                reportDefaultInterface(network);
            }

            @Override
            public void onCapabilitiesChanged(Network network,
                                              NetworkCapabilities capabilities) {
                reportDefaultInterface(network);
            }

            @Override
            public void onLinkPropertiesChanged(Network network,
                                                LinkProperties linkProperties) {
                reportDefaultInterface(network);
            }

            @Override
            public void onLost(Network network) {
                notifyInterfaceListener("", -1, false, false);
            }
        };
        cm.registerDefaultNetworkCallback(networkCallback);
        Network active = cm.getActiveNetwork();
        if (active != null) reportDefaultInterface(active);
    }

    public void closeDefaultInterfaceMonitor(InterfaceUpdateListener listener)
            throws Exception {
        unregisterInterfaceMonitor();
        interfaceListener = null;
    }

    private void unregisterInterfaceMonitor() {
        if (networkCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager)
                        getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
            networkCallback = null;
        }
    }

    private void reportDefaultInterface(Network network) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            LinkProperties linkProperties = cm.getLinkProperties(network);
            NetworkCapabilities capabilities = cm.getNetworkCapabilities(network);
            String name = linkProperties != null
                    ? linkProperties.getInterfaceName() : null;
            if (name == null || name.isEmpty()) return;
            int index = -1;
            try {
                NetworkInterface ni = NetworkInterface.getByName(name);
                if (ni != null) index = ni.getIndex();
            } catch (Exception ignored) {
            }
            boolean expensive = capabilities != null
                    && !capabilities.hasCapability(
                            NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            notifyInterfaceListener(name, index, expensive, false);
        } catch (Exception ignored) {
        }
    }

    private void notifyInterfaceListener(String name, int index,
                                         boolean expensive, boolean constrained) {
        InterfaceUpdateListener listener = interfaceListener;
        if (listener == null) return;
        // Reflection: signature has drifted across libbox versions.
        try {
            Method method = listener.getClass().getMethod("updateDefaultInterface",
                    String.class, int.class, boolean.class, boolean.class);
            method.invoke(listener, name, index, expensive, constrained);
            return;
        } catch (Exception ignored) {
        }
        try {
            Method method = listener.getClass().getMethod("updateDefaultInterface",
                    String.class, int.class, boolean.class);
            method.invoke(listener, name, index, expensive);
            return;
        } catch (Exception ignored) {
        }
        try {
            Method method = listener.getClass().getMethod("updateDefaultInterface",
                    String.class, int.class);
            method.invoke(listener, name, index);
        } catch (Exception ignored) {
        }
    }

    public NetworkInterfaceIterator getInterfaces() throws Exception {
        final List<io.nekohasekai.libbox.NetworkInterface> result =
                new ArrayList<io.nekohasekai.libbox.NetworkInterface>();
        Enumeration<NetworkInterface> enumeration =
                NetworkInterface.getNetworkInterfaces();
        if (enumeration != null) {
            for (NetworkInterface ni : Collections.list(enumeration)) {
                io.nekohasekai.libbox.NetworkInterface item =
                        new io.nekohasekai.libbox.NetworkInterface();
                invokeSetter(item, "setName", String.class, ni.getName());
                invokeSetter(item, "setIndex", int.class, ni.getIndex());
                try {
                    invokeSetter(item, "setMTU", int.class, ni.getMTU());
                } catch (Exception ignored) {
                }
                int flags = 0;
                try {
                    if (ni.isUp()) flags |= 1;              // IFF_UP
                    if (ni.isLoopback()) flags |= 8;        // IFF_LOOPBACK
                    if (ni.isPointToPoint()) flags |= 16;   // IFF_POINTOPOINT
                    if (ni.supportsMulticast()) flags |= 4096; // IFF_MULTICAST
                } catch (Exception ignored) {
                }
                invokeSetter(item, "setFlags", int.class, flags);
                final List<String> addresses = new ArrayList<String>();
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress address = ia.getAddress();
                    if (address != null) {
                        addresses.add(address.getHostAddress()
                                + "/" + ia.getNetworkPrefixLength());
                    }
                }
                invokeSetter(item, "setAddresses", StringIterator.class,
                        stringIterator(addresses));
                result.add(item);
            }
        }
        return new NetworkInterfaceIterator() {
            private int position = 0;

            public int len() {
                return result.size();
            }

            public boolean hasNext() {
                return position < result.size();
            }

            public io.nekohasekai.libbox.NetworkInterface next() {
                return result.get(position++);
            }
        };
    }

    public boolean underNetworkExtension() {
        return false;
    }

    public boolean includeAllNetworks() {
        return false;
    }

    public void clearDNSCache() {
        // No public Android API; DNS is handled inside sing-box.
    }

    public WIFIState readWIFIState() {
        return null;
    }

    public StringIterator systemCertificates() {
        return stringIterator(new ArrayList<String>());
    }

    // libbox v1.13 PlatformInterface has no neighbor monitor
    // (NeighborUpdateListener was removed); nothing to implement.

    public void registerMyInterface(String name) {
        myInterfaceName = name != null ? name : "";
    }

    public boolean usePlatformDefaultInterfaceMonitor() {
        return true;
    }

    public boolean usePlatformInterfaceGetter() {
        return true;
    }

    /* ---------------- reflection helpers for TunOptions ---------------- */

    private static StringIterator stringIterator(final List<String> values) {
        return new StringIterator() {
            private int position = 0;

            // libbox v1.13 StringIterator: len() + hasNext() + next()
            public int len() {
                return values.size();
            }

            public boolean hasNext() {
                return position < values.size();
            }

            public String next() {
                return values.get(position++);
            }
        };
    }

    private static Object callGetter(Object target, String... names) {
        for (String name : names) {
            try {
                Method method = target.getClass().getMethod(name);
                return method.invoke(target);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static int intGetter(Object target, int fallback, String... names) {
        Object value = callGetter(target, names);
        if (value instanceof Number) return ((Number) value).intValue();
        return fallback;
    }

    private static boolean booleanGetter(Object target, boolean fallback,
                                         String... names) {
        Object value = callGetter(target, names);
        if (value instanceof Boolean) return (Boolean) value;
        return fallback;
    }

    private static void invokeSetter(Object target, String name,
                                     Class<?> type, Object value) {
        try {
            Method method = target.getClass().getMethod(name, type);
            method.invoke(target, value);
        } catch (Exception ignored) {
            // Try long variant for numeric setters.
            if (type == int.class && value instanceof Integer) {
                try {
                    Method method = target.getClass().getMethod(name, long.class);
                    method.invoke(target, ((Integer) value).longValue());
                } catch (Exception ignoredAgain) {
                }
            }
        }
    }

    /** Iterate a libbox iterator object (hasNext/next) via reflection. */
    private static List<Object> drainIterator(Object iterator) {
        List<Object> items = new ArrayList<Object>();
        if (iterator == null) return items;
        try {
            Method hasNext = iterator.getClass().getMethod("hasNext");
            Method next = iterator.getClass().getMethod("next");
            while (Boolean.TRUE.equals(hasNext.invoke(iterator))) {
                items.add(next.invoke(iterator));
            }
        } catch (Exception ignored) {
        }
        return items;
    }

    private boolean addAddresses(Builder builder, TunOptions options, String... getters) {
        Object iterator = callGetter(options, getters);
        boolean added = false;
        for (Object item : drainIterator(iterator)) {
            String address = stringGetter(item, "getAddress");
            int prefix = intGetter(item, -1, "getPrefix", "getPrefixLength");
            if (address != null && prefix >= 0) {
                try {
                    builder.addAddress(address, prefix);
                    added = true;
                } catch (Exception ignored) {
                }
            }
        }
        return added;
    }

    private boolean addRoutes(Builder builder, TunOptions options, String... getters) {
        Object iterator = callGetter(options, getters);
        boolean added = false;
        for (Object item : drainIterator(iterator)) {
            String address = stringGetter(item, "getAddress");
            int prefix = intGetter(item, -1, "getPrefix", "getPrefixLength");
            if (address != null && prefix >= 0) {
                try {
                    builder.addRoute(address, prefix);
                    added = true;
                } catch (Exception ignored) {
                }
            }
        }
        return added;
    }

    private boolean addDnsServers(Builder builder, TunOptions options) {
        Object value = callGetter(options,
                "getDNSServerAddress", "getDnsServerAddress",
                "getDNSServerAddresses", "getDnsServerAddresses");
        boolean added = false;
        if (value instanceof String) {
            String dns = (String) value;
            if (!dns.isEmpty()) {
                try {
                    builder.addDnsServer(dns);
                    added = true;
                } catch (Exception ignored) {
                }
            }
        } else if (value != null) {
            for (Object item : drainIterator(value)) {
                String dns = item instanceof String
                        ? (String) item : stringGetter(item, "getAddress");
                if (dns != null && !dns.isEmpty()) {
                    try {
                        builder.addDnsServer(dns);
                        added = true;
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return added;
    }

    private static String stringGetter(Object target, String... names) {
        Object value = callGetter(target, names);
        return value instanceof String ? (String) value : null;
    }
}
