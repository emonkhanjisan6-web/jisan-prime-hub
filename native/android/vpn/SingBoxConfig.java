package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Builds the sing-box 1.13 config JSON for one profile (or a
 * kill-switch blackhole). TUN captures IPv4+IPv6, DNS is hijacked
 * into the tunnel and resolved remotely through the proxy, so there
 * is no DNS/IPv6 leak path while the TUN is up. */

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class SingBoxConfig {

    public static final String TUN_ADDRESS_V4 = "172.19.0.1/30";
    public static final String TUN_ADDRESS_V6 = "fdfe:dcba:9876::1/126";
    public static final String TUN_DNS = "172.19.0.2";
    public static final int TUN_MTU = 9000;

    /** Full config routing everything through the profile outbound. */
    public static String build(ConfigStore.Profile profile) throws JSONException {
        JSONObject outbound = new JSONObject(profile.outboundJson);
        boolean isWireGuard = "wireguard".equals(outbound.optString("type"));
        outbound.put("tag", "proxy");
        return buildInternal(outbound, isWireGuard, false);
    }

    /** Kill-switch blackhole: TUN stays up, all traffic rejected. */
    public static String buildBlackhole() throws JSONException {
        return buildInternal(null, false, true);
    }

    private static String buildInternal(JSONObject proxyOutbound, boolean isEndpoint,
                                        boolean blackhole) throws JSONException {
        JSONObject root = new JSONObject();

        JSONObject log = new JSONObject();
        log.put("level", "warn");
        log.put("timestamp", true);
        root.put("log", log);

        /* DNS: remote DoT through the proxy; direct resolver only for
         * resolving the proxy server's own hostname (outbound:any). */
        JSONObject dns = new JSONObject();
        JSONArray dnsServers = new JSONArray();
        JSONObject dnsRemote = new JSONObject();
        dnsRemote.put("type", "tls");
        dnsRemote.put("tag", "dns-remote");
        dnsRemote.put("server", "1.1.1.1");
        if (!blackhole) dnsRemote.put("detour", "proxy");
        dnsServers.put(dnsRemote);
        JSONObject dnsDirect = new JSONObject();
        dnsDirect.put("type", "local");
        dnsDirect.put("tag", "dns-direct");
        dnsServers.put(dnsDirect);
        dns.put("servers", dnsServers);
        JSONArray dnsRules = new JSONArray();
        JSONObject outboundRule = new JSONObject();
        outboundRule.put("outbound", "any");
        outboundRule.put("server", "dns-direct");
        dnsRules.put(outboundRule);
        dns.put("rules", dnsRules);
        dns.put("final", blackhole ? "dns-direct" : "dns-remote");
        dns.put("strategy", "prefer_ipv4");
        root.put("dns", dns);

        /* TUN inbound */
        JSONArray inbounds = new JSONArray();
        JSONObject tun = new JSONObject();
        tun.put("type", "tun");
        tun.put("tag", "tun-in");
        JSONArray tunAddresses = new JSONArray();
        tunAddresses.put(TUN_ADDRESS_V4);
        tunAddresses.put(TUN_ADDRESS_V6);
        tun.put("address", tunAddresses);
        tun.put("mtu", TUN_MTU);
        tun.put("auto_route", true);
        tun.put("strict_route", true);
        tun.put("stack", "system");
        inbounds.put(tun);
        root.put("inbounds", inbounds);

        /* Outbounds / endpoints. Note: sing-box 1.13 removed the legacy
         * "block" outbound, so the blackhole uses a reject route rule. */
        JSONArray outbounds = new JSONArray();
        if (proxyOutbound != null && !isEndpoint) {
            outbounds.put(proxyOutbound);
        }
        JSONObject direct = new JSONObject();
        direct.put("type", "direct");
        direct.put("tag", "direct");
        outbounds.put(direct);
        root.put("outbounds", outbounds);
        if (proxyOutbound != null && isEndpoint) {
            JSONArray endpoints = new JSONArray();
            endpoints.put(proxyOutbound);
            root.put("endpoints", endpoints);
        }

        /* Route */
        JSONObject route = new JSONObject();
        JSONArray rules = new JSONArray();
        JSONObject sniff = new JSONObject();
        sniff.put("action", "sniff");
        rules.put(sniff);
        JSONObject hijackDns = new JSONObject();
        hijackDns.put("protocol", "dns");
        hijackDns.put("action", "hijack-dns");
        rules.put(hijackDns);
        JSONObject hijackDnsPort = new JSONObject();
        hijackDnsPort.put("port", 53);
        hijackDnsPort.put("action", "hijack-dns");
        rules.put(hijackDnsPort);
        if (blackhole) {
            JSONObject reject = new JSONObject();
            JSONArray networks = new JSONArray();
            networks.put("tcp");
            networks.put("udp");
            reject.put("network", networks);
            reject.put("action", "reject");
            rules.put(reject);
            route.put("final", "direct");
        } else {
            route.put("final", "proxy");
        }
        route.put("rules", rules);
        route.put("auto_detect_interface", true);
        route.put("default_domain_resolver", "dns-direct");
        root.put("route", route);

        JSONObject experimental = new JSONObject();
        JSONObject cacheFile = new JSONObject();
        cacheFile.put("enabled", true);
        cacheFile.put("path", "cache.db");
        experimental.put("cache_file", cacheFile);
        root.put("experimental", experimental);

        return root.toString();
    }
}
