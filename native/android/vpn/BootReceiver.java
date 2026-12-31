package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Restarts the Smart VPN after reboot / app update when the user
 * left Persistent ON and the VPN was on. Best effort: OEM battery
 * managers and Android FGS rules can still block a background
 * start, in which case the retry worker takes over. Always-on VPN
 * (system Settings) remains the strongest guarantee. */

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        try {
            ConfigStore.Settings settings = ConfigStore.get(context).settings();
            if (!settings.persistent || !settings.wasOn) return;
            if (VpnService.prepare(context) != null) return;
            VpnManager.get().attach(context);
            JisAnVpnService.startService(context, JisAnVpnService.ACTION_START, null);
        } catch (Exception e) {
            // Background FGS start not allowed on this device/version.
            try {
                VpnRetryWorker.scheduleOnce(context);
            } catch (Exception ignored) {
            }
        }
    }
}
