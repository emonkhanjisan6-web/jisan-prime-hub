package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Real health checks: direct TCP latency to a server (socket is
 * protected so it bypasses our own TUN) and public exit-IP lookup
 * through the tunnel (normal socket, own app is not excluded). */

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class HealthChecker {

    /** TCP connect latency in ms, or -1 when unreachable. */
    public static long tcpLatency(String host, int port, int timeoutMs) {
        if (host == null || host.isEmpty() || port <= 0) return -1L;
        Socket socket = new Socket();
        try {
            // Bypass our own TUN so this measures the direct path.
            JisAnVpnService.protectSocket(socket);
            long start = System.currentTimeMillis();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return Math.max(1L, System.currentTimeMillis() - start);
        } catch (Exception e) {
            return -1L;
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Public exit IP + country. When the VPN is on this goes through
     * the tunnel, so it verifies the real exit location.
     * Returns {ip, country, countryCode} or null.
     */
    public static JSONObject exitIp() {
        JSONObject result = fetchJson("https://ipapi.co/json/");
        if (result != null && !result.optString("ip", "").isEmpty()) {
            JSONObject out = new JSONObject();
            try {
                out.put("ip", result.optString("ip", ""));
                out.put("country", result.optString("country_name", ""));
                out.put("countryCode", result.optString("country_code", ""));
            } catch (Exception ignored) {
            }
            return out;
        }
        result = fetchJson(
                "http://ip-api.com/json/?fields=status,country,countryCode,query");
        if (result != null && "success".equals(result.optString("status", ""))) {
            JSONObject out = new JSONObject();
            try {
                out.put("ip", result.optString("query", ""));
                out.put("country", result.optString("country", ""));
                out.put("countryCode", result.optString("countryCode", ""));
            } catch (Exception ignored) {
            }
            return out;
        }
        return null;
    }

    private static JSONObject fetchJson(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "JisAnPrimeHub-VPN");
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            InputStream in = conn.getInputStream();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            reader.close();
            return new JSONObject(sb.toString());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
