package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * WorkManager retry: every 15 minutes (Android minimum), if
 * Persistent is ON, the VPN was on, and the tunnel is currently
 * OFF/ERROR/UNAVAILABLE, try to start it again. Also used as a
 * one-time fallback when a boot-time FGS start is blocked. */

import android.content.Context;
import android.net.VpnService;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.TimeUnit;

public class VpnRetryWorker extends Worker {

    private static final String PERIODIC_NAME = "jisan_vpn_retry";
    private static final String ONCE_NAME = "jisan_vpn_retry_once";

    public VpnRetryWorker(@NonNull Context context,
                          @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        try {
            ConfigStore.Settings settings = ConfigStore.get(context).settings();
            if (!settings.persistent || !settings.wasOn) {
                return Result.success();
            }
            VpnManager.State state = VpnManager.get().state();
            if (state == VpnManager.State.CONNECTED
                    || state == VpnManager.State.CONNECTING
                    || state == VpnManager.State.RECONNECTING
                    || state == VpnManager.State.FAILOVER) {
                return Result.success();
            }
            if (VpnService.prepare(context) != null) {
                return Result.success();
            }
            VpnManager.get().attach(context);
            JisAnVpnService.startService(context, JisAnVpnService.ACTION_START, null);
            return Result.success();
        } catch (Exception e) {
            // e.g. ForegroundServiceStartNotAllowedException on API 31+;
            // retry later (user opening the app also restores state).
            return Result.retry();
        }
    }

    public static void schedule(Context context) {
        try {
            Constraints constraints = new Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build();
            PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                    VpnRetryWorker.class, 15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build();
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, request);
        } catch (Exception ignored) {
        }
    }

    public static void scheduleOnce(Context context) {
        try {
            Constraints constraints = new Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build();
            OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(
                    VpnRetryWorker.class)
                    .setConstraints(constraints)
                    .setInitialDelay(1, TimeUnit.MINUTES)
                    .build();
            WorkManager.getInstance(context).enqueueUniqueWork(
                    ONCE_NAME, ExistingWorkPolicy.REPLACE, request);
        } catch (Exception ignored) {
        }
    }

    public static void cancel(Context context) {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_NAME);
            WorkManager.getInstance(context).cancelUniqueWork(ONCE_NAME);
        } catch (Exception ignored) {
        }
    }
}
