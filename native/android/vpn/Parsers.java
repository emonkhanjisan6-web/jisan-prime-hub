package com.jisankhan.jisanprimehub.vpn;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Config parsers: WireGuard .conf, share links
 * (vless/vmess/trojan/ss/hysteria2/tuic/socks/http), base64/plain
 * subscriptions and a Clash YAML subset. Output is sing-box 1.13
 * outbound JSON (WireGuard = endpoint JSON), tag always "proxy".
 * No external dependencies; secrets are never logged. */

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class Parsers {

    /* ================= entry point ================= */

    /** Detect format and parse. Returns possibly-empty list. */
    public static List<ConfigStore.Profile> parseAny(String text, String providerId) {
        List<ConfigStore.Profile> out = new ArrayList<ConfigStore.Profile>();
        if (text == null) return out;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return out;
        if (trimmed.contains("[Interface]") && trimmed.contains("[Peer]")) {
            ConfigStore.Profile p = parseWireGuardConf(trimmed, providerId);
            if (p != null) out.add(p);
            return out;
        }
        if (trimmed.contains("proxies:") || trimmed.contains("- name:")) {
            out.addAll(parseClashYaml(trimmed, providerId));
            if (!out.isEmpty()) return out;
        }
        out.addAll(parseSubscription(trimmed, providerId));
        return out;
    }

    /* ================= WireGuard .conf ================= */

    public static ConfigStore.Profile parseWireGuardConf(String text, String providerId) {
        try {
            Map<String, String> iface = new HashMap<String, String>();
            List<Map<String, String>> peers = new ArrayList<Map<String, String>>();
            Map<String, String> current = null;
            String section = "";
            for (String rawLine : text.split("\n")) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
                if (line.startsWith("[") && line.endsWith("]")) {
                    section = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.US);
                    if ("peer".equals(section)) {
                        current = new HashMap<String, String>();
                        peers.add(current);
                    } else {
                        current = iface;
                    }
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0 || current == null) continue;
                String key = line.substring(0, eq).trim().toLowerCase(Locale.US);
                String value = line.substring(eq + 1).trim();
                current.put(key, value);
            }
            String privateKey = iface.get("privatekey");
            if (privateKey == null || peers.isEmpty()) return null;

            JSONObject endpoint = new JSONObject();
            endpoint.put("type", "wireguard");
            endpoint.put("tag", "proxy");
            int mtu = parseInt(iface.get("mtu"), 1280);
            endpoint.put("mtu", mtu);
            JSONArray addresses = new JSONArray();
            String addr = iface.get("address");
            if (addr != null) {
                for (String a : addr.split(",")) {
                    String v = a.trim();
                    if (!v.isEmpty()) addresses.put(v);
                }
            }
            if (addresses.length() == 0) addresses.put("10.2.0.2/32");
            endpoint.put("address", addresses);
            endpoint.put("private_key", privateKey);

            JSONArray peerArr = new JSONArray();
            String server = "";
            int port = 51820;
            for (Map<String, String> peer : peers) {
                JSONObject po = new JSONObject();
                String endpointStr = peer.get("endpoint");
                if (endpointStr != null) {
                    HostPort hp = splitHostPort(endpointStr, 51820);
                    server = hp.host;
                    port = hp.port;
                    po.put("address", hp.host);
                    po.put("port", hp.port);
                }
                if (peer.get("publickey") != null) po.put("public_key", peer.get("publickey"));
                if (peer.get("presharedkey") != null) {
                    po.put("pre_shared_key", peer.get("presharedkey"));
                }
                JSONArray allowed = new JSONArray();
                String allowedIps = peer.get("allowedips");
                if (allowedIps != null) {
                    for (String a : allowedIps.split(",")) {
                        String v = a.trim();
                        if (!v.isEmpty()) allowed.put(v);
                    }
                }
                if (allowed.length() == 0) {
                    allowed.put("0.0.0.0/0");
                    allowed.put("::/0");
                }
                po.put("allowed_ips", allowed);
                int keepalive = parseInt(peer.get("persistentkeepalive"), 25);
                po.put("persistent_keepalive_interval", keepalive);
                peerArr.put(po);
            }
            endpoint.put("peers", peerArr);

            ConfigStore.Profile p = newProfile(providerId, "wireguard", server, port,
                    endpoint.toString());
            p.name = defaultName(providerId, "WireGuard", server);
            p.country = guessCountry(p.name + " " + server);
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    /* ================= subscription / share links ================= */

    public static List<ConfigStore.Profile> parseSubscription(String text, String providerId) {
        List<ConfigStore.Profile> out = new ArrayList<ConfigStore.Profile>();
        String body = text.trim();
        if (!body.contains("://")) {
            String decoded = tryBase64Decode(body.replaceAll("\\s", ""));
            if (decoded != null && decoded.contains("://")) body = decoded;
        }
        for (String rawLine : body.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || !line.contains("://")) continue;
            ConfigStore.Profile p = parseShareLink(line, providerId);
            if (p != null) out.add(p);
        }
        return out;
    }

    public static ConfigStore.Profile parseShareLink(String link, String providerId) {
        try {
            String s = link.trim();
            int schemeEnd = s.indexOf("://");
            if (schemeEnd <= 0) return null;
            String scheme = s.substring(0, schemeEnd).toLowerCase(Locale.US);
            if ("vmess".equals(scheme)) return parseVmess(s, providerId);
            if ("ss".equals(scheme)) return parseShadowsocks(s, providerId);
            if ("vless".equals(scheme) || "trojan".equals(scheme)
                    || "hysteria2".equals(scheme) || "hy2".equals(scheme)
                    || "tuic".equals(scheme) || "socks".equals(scheme)
                    || "socks5".equals(scheme) || "http".equals(scheme)
                    || "https".equals(scheme)) {
                return parseGenericLink(s, scheme, providerId);
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static ConfigStore.Profile parseGenericLink(String link, String scheme,
                                                        String providerId) throws Exception {
        Parts parts = splitLink(link);
        if (parts.host.isEmpty()) return null;
        Map<String, String> q = parts.query;
        JSONObject ob = new JSONObject();
        String protocol;
        int defaultPort = 443;

        if ("vless".equals(scheme)) {
            protocol = "vless";
            ob.put("type", "vless");
            ob.put("uuid", percentDecode(parts.userInfo));
            String flow = q.get("flow");
            if (flow != null && !flow.isEmpty()) ob.put("flow", flow);
            ob.put("packet_encoding", "xudp");
            addTlsAndTransport(ob, q, true);
        } else if ("trojan".equals(scheme)) {
            protocol = "trojan";
            ob.put("type", "trojan");
            ob.put("password", percentDecode(parts.userInfo));
            addTlsAndTransport(ob, q, true);
        } else if ("hysteria2".equals(scheme) || "hy2".equals(scheme)) {
            protocol = "hysteria2";
            ob.put("type", "hysteria2");
            ob.put("password", percentDecode(parts.userInfo));
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            String sni = firstNonEmpty(q.get("sni"), q.get("peer"));
            if (sni != null) tls.put("server_name", sni);
            if (isTruthy(q.get("insecure")) || isTruthy(q.get("allowInsecure"))) {
                tls.put("insecure", true);
            }
            JSONArray alpn = new JSONArray();
            alpn.put("h3");
            tls.put("alpn", alpn);
            ob.put("tls", tls);
            String obfs = q.get("obfs");
            String obfsPassword = firstNonEmpty(q.get("obfs-password"), q.get("obfs_password"));
            if (obfs != null && obfsPassword != null) {
                JSONObject obfsObj = new JSONObject();
                obfsObj.put("type", obfs);
                obfsObj.put("password", obfsPassword);
                ob.put("obfs", obfsObj);
            }
            int up = parseInt(firstNonEmpty(q.get("upmbps"), q.get("up")), 0);
            int down = parseInt(firstNonEmpty(q.get("downmbps"), q.get("down")), 0);
            if (up > 0) ob.put("up_mbps", up);
            if (down > 0) ob.put("down_mbps", down);
        } else if ("tuic".equals(scheme)) {
            protocol = "tuic";
            ob.put("type", "tuic");
            String userInfo = percentDecode(parts.userInfo);
            int colon = userInfo.indexOf(':');
            if (colon > 0) {
                ob.put("uuid", userInfo.substring(0, colon));
                ob.put("password", userInfo.substring(colon + 1));
            } else {
                ob.put("uuid", userInfo);
                ob.put("password", "");
            }
            String cc = q.get("congestion_control");
            if (cc != null && !cc.isEmpty()) ob.put("congestion_control", cc);
            String urm = q.get("udp_relay_mode");
            if (urm != null && !urm.isEmpty()) ob.put("udp_relay_mode", urm);
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            String sni = q.get("sni");
            if (sni != null && !sni.isEmpty()) tls.put("server_name", sni);
            if (isTruthy(q.get("allow_insecure")) || isTruthy(q.get("insecure"))) {
                tls.put("insecure", true);
            }
            JSONArray alpn = new JSONArray();
            String alpnParam = q.get("alpn");
            if (alpnParam != null && !alpnParam.isEmpty()) {
                for (String a : alpnParam.split(",")) alpn.put(a.trim());
            } else {
                alpn.put("h3");
            }
            tls.put("alpn", alpn);
            ob.put("tls", tls);
        } else if ("socks".equals(scheme) || "socks5".equals(scheme)) {
            protocol = "socks";
            defaultPort = 1080;
            ob.put("type", "socks");
            ob.put("version", "5");
            addUserPass(ob, parts.userInfo);
        } else { // http / https proxy
            protocol = "http";
            defaultPort = "https".equals(scheme) ? 443 : 8080;
            ob.put("type", "http");
            addUserPass(ob, parts.userInfo);
            if ("https".equals(scheme)) {
                JSONObject tls = new JSONObject();
                tls.put("enabled", true);
                ob.put("tls", tls);
            }
        }

        int port = parts.port > 0 ? parts.port : defaultPort;
        ob.put("tag", "proxy");
        ob.put("server", parts.host);
        ob.put("server_port", port);

        ConfigStore.Profile p = newProfile(providerId, protocol, parts.host, port,
                ob.toString());
        p.name = parts.name.isEmpty()
                ? defaultName(providerId, protocol, parts.host) : parts.name;
        p.country = guessCountry(p.name + " " + parts.host);
        return p;
    }

    private static void addUserPass(JSONObject ob, String userInfo) throws JSONException {
        if (userInfo == null || userInfo.isEmpty()) return;
        String decoded = percentDecode(userInfo);
        int colon = decoded.indexOf(':');
        if (colon > 0) {
            ob.put("username", decoded.substring(0, colon));
            ob.put("password", decoded.substring(colon + 1));
        } else {
            ob.put("username", decoded);
        }
    }

    /** TLS (incl. REALITY/uTLS) + ws/grpc/httpupgrade transport from link query. */
    private static void addTlsAndTransport(JSONObject ob, Map<String, String> q,
                                           boolean tlsDefault) throws JSONException {
        String security = lower(q.get("security"));
        boolean useTls = "tls".equals(security) || "reality".equals(security)
                || (security.isEmpty() && tlsDefault && "trojan".equals(ob.optString("type")));
        if (useTls) {
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            String sni = firstNonEmpty(q.get("sni"), q.get("peer"));
            if (sni != null) tls.put("server_name", sni);
            if (isTruthy(q.get("allowInsecure")) || isTruthy(q.get("insecure"))
                    || isTruthy(q.get("allow_insecure"))) {
                tls.put("insecure", true);
            }
            String fp = q.get("fp");
            if (fp != null && !fp.isEmpty()) {
                JSONObject utls = new JSONObject();
                utls.put("enabled", true);
                utls.put("fingerprint", fp);
                tls.put("utls", utls);
            }
            if ("reality".equals(security)) {
                JSONObject reality = new JSONObject();
                reality.put("enabled", true);
                String pbk = q.get("pbk");
                if (pbk != null) reality.put("public_key", pbk);
                String sid = q.get("sid");
                if (sid != null) reality.put("short_id", sid);
                tls.put("reality", reality);
            }
            String alpn = q.get("alpn");
            if (alpn != null && !alpn.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (String a : alpn.split(",")) arr.put(a.trim());
                tls.put("alpn", arr);
            }
            ob.put("tls", tls);
        }
        String type = lower(firstNonEmpty(q.get("type"), q.get("network")));
        if ("ws".equals(type) || "websocket".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "ws");
            String path = q.get("path");
            transport.put("path", path == null || path.isEmpty() ? "/" : path);
            String host = q.get("host");
            if (host != null && !host.isEmpty()) {
                JSONObject headers = new JSONObject();
                headers.put("Host", host);
                transport.put("headers", headers);
            }
            ob.put("transport", transport);
        } else if ("grpc".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "grpc");
            String serviceName = firstNonEmpty(q.get("serviceName"), q.get("service_name"));
            if (serviceName != null) transport.put("service_name", serviceName);
            ob.put("transport", transport);
        } else if ("httpupgrade".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "httpupgrade");
            String host = q.get("host");
            if (host != null && !host.isEmpty()) transport.put("host", host);
            String path = q.get("path");
            transport.put("path", path == null || path.isEmpty() ? "/" : path);
            ob.put("transport", transport);
        } else if ("http".equals(type) || "h2".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "http");
            String host = q.get("host");
            if (host != null && !host.isEmpty()) {
                JSONArray hosts = new JSONArray();
                for (String h : host.split(",")) hosts.put(h.trim());
                transport.put("host", hosts);
            }
            String path = q.get("path");
            transport.put("path", path == null || path.isEmpty() ? "/" : path);
            ob.put("transport", transport);
        }
    }

    private static ConfigStore.Profile parseVmess(String link, String providerId)
            throws Exception {
        String body = link.substring("vmess://".length());
        int hash = body.indexOf('#');
        String fragment = "";
        if (hash >= 0) {
            fragment = percentDecode(body.substring(hash + 1));
            body = body.substring(0, hash);
        }
        String decoded = tryBase64Decode(body.trim());
        if (decoded == null) return null;
        JSONObject cfg = new JSONObject(decoded);
        String server = cfg.optString("add", "");
        int port = parseInt(cfg.optString("port", "443"), 443);
        if (server.isEmpty()) return null;

        JSONObject ob = new JSONObject();
        ob.put("type", "vmess");
        ob.put("tag", "proxy");
        ob.put("server", server);
        ob.put("server_port", port);
        ob.put("uuid", cfg.optString("id", ""));
        ob.put("alter_id", parseInt(cfg.optString("aid", "0"), 0));
        String security = cfg.optString("scy", "auto");
        ob.put("security", security.isEmpty() ? "auto" : security);

        Map<String, String> q = new HashMap<String, String>();
        String tlsFlag = lower(cfg.optString("tls", ""));
        if ("tls".equals(tlsFlag)) q.put("security", "tls");
        q.put("sni", cfg.optString("sni", ""));
        q.put("fp", cfg.optString("fp", ""));
        q.put("alpn", cfg.optString("alpn", ""));
        q.put("type", cfg.optString("net", "tcp"));
        q.put("path", cfg.optString("path", "/"));
        q.put("host", cfg.optString("host", ""));
        addTlsAndTransport(ob, q, false);

        ConfigStore.Profile p = newProfile(providerId, "vmess", server, port, ob.toString());
        String name = cfg.optString("ps", "");
        if (name.isEmpty()) name = fragment;
        p.name = name.isEmpty() ? defaultName(providerId, "vmess", server) : name;
        p.country = guessCountry(p.name + " " + server);
        return p;
    }

    private static ConfigStore.Profile parseShadowsocks(String link, String providerId)
            throws Exception {
        String body = link.substring("ss://".length());
        String name = "";
        int hash = body.indexOf('#');
        if (hash >= 0) {
            name = percentDecode(body.substring(hash + 1));
            body = body.substring(0, hash);
        }
        String query = "";
        int qm = body.indexOf('?');
        if (qm >= 0) {
            query = body.substring(qm + 1);
            body = body.substring(0, qm);
        }
        String method;
        String password;
        String host;
        int port;
        int at = body.lastIndexOf('@');
        if (at >= 0) {
            String userInfo = body.substring(0, at);
            String hostPort = body.substring(at + 1);
            String decodedUser = tryBase64Decode(userInfo);
            String creds = decodedUser != null && decodedUser.contains(":")
                    ? decodedUser : percentDecode(userInfo);
            int colon = creds.indexOf(':');
            if (colon <= 0) return null;
            method = creds.substring(0, colon);
            password = creds.substring(colon + 1);
            HostPort hp = splitHostPort(hostPort, 8388);
            host = hp.host;
            port = hp.port;
        } else {
            String decoded = tryBase64Decode(body);
            if (decoded == null) return null;
            int at2 = decoded.lastIndexOf('@');
            if (at2 <= 0) return null;
            String creds = decoded.substring(0, at2);
            int colon = creds.indexOf(':');
            if (colon <= 0) return null;
            method = creds.substring(0, colon);
            password = creds.substring(colon + 1);
            HostPort hp = splitHostPort(decoded.substring(at2 + 1), 8388);
            host = hp.host;
            port = hp.port;
        }
        if (host.isEmpty()) return null;

        JSONObject ob = new JSONObject();
        ob.put("type", "shadowsocks");
        ob.put("tag", "proxy");
        ob.put("server", host);
        ob.put("server_port", port);
        ob.put("method", method);
        ob.put("password", password);
        Map<String, String> q = parseQuery(query);
        String plugin = q.get("plugin");
        if (plugin != null && !plugin.isEmpty()) {
            int semi = plugin.indexOf(';');
            if (semi > 0) {
                ob.put("plugin", plugin.substring(0, semi));
                ob.put("plugin_opts", plugin.substring(semi + 1));
            } else {
                ob.put("plugin", plugin);
            }
        }
        ConfigStore.Profile p = newProfile(providerId, "shadowsocks", host, port,
                ob.toString());
        p.name = name.isEmpty() ? defaultName(providerId, "shadowsocks", host) : name;
        p.country = guessCountry(p.name + " " + host);
        return p;
    }

    /* ================= Clash YAML subset ================= */

    public static List<ConfigStore.Profile> parseClashYaml(String text, String providerId) {
        List<ConfigStore.Profile> out = new ArrayList<ConfigStore.Profile>();
        try {
            List<Map<String, Object>> proxies = extractProxies(text);
            for (Map<String, Object> proxy : proxies) {
                ConfigStore.Profile p = clashProxyToProfile(proxy, providerId);
                if (p != null) out.add(p);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Mini YAML reader for the top-level "proxies:" list only. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractProxies(String text) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        String[] lines = text.split("\n");
        boolean inProxies = false;
        int proxiesIndent = 0;
        Map<String, Object> current = null;
        // Stack of (indent, map) for nested keys like ws-opts/headers.
        List<Object[]> stack = new ArrayList<Object[]>();

        for (String raw : lines) {
            String line = raw.replace("\t", "  ");
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') indent++;

            if (!inProxies) {
                if (trimmed.startsWith("proxies:")) {
                    inProxies = true;
                    proxiesIndent = indent;
                    String rest = trimmed.substring("proxies:".length()).trim();
                    if (rest.startsWith("[")) {
                        // Inline flow list on one line: [{...}, {...}]
                        for (String item : splitFlowItems(rest)) {
                            Map<String, Object> m = parseFlowMap(item);
                            if (m != null) result.add(m);
                        }
                        inProxies = false;
                    }
                }
                continue;
            }
            // A new top-level key ends the proxies section.
            if (indent <= proxiesIndent && !trimmed.startsWith("-")
                    && trimmed.contains(":")) {
                break;
            }
            if (trimmed.startsWith("- ") || trimmed.equals("-")) {
                String rest = trimmed.length() > 1 ? trimmed.substring(2).trim() : "";
                if (indent <= proxiesIndent + 2) {
                    current = new LinkedHashMap<String, Object>();
                    result.add(current);
                    stack.clear();
                    stack.add(new Object[]{indent + 2, current});
                    if (rest.startsWith("{")) {
                        Map<String, Object> flow = parseFlowMap(rest);
                        if (flow != null) current.putAll(flow);
                        continue;
                    }
                    if (!rest.isEmpty()) {
                        putYamlPair(current, rest);
                    }
                    continue;
                }
                // Nested list item (e.g. alpn): attach to last key if possible.
                if (current != null) {
                    appendListValue(stack, indent, unquote(rest));
                }
                continue;
            }
            if (current == null) continue;
            // Pop stack to the map that owns this indent.
            while (stack.size() > 1
                    && indent < ((Integer) stack.get(stack.size() - 1)[0]).intValue()) {
                stack.remove(stack.size() - 1);
            }
            Map<String, Object> target =
                    (Map<String, Object>) stack.get(stack.size() - 1)[1];
            int colon = findKeyColon(trimmed);
            if (colon <= 0) continue;
            String key = unquote(trimmed.substring(0, colon).trim());
            String value = trimmed.substring(colon + 1).trim();
            if (value.isEmpty()) {
                Map<String, Object> child = new LinkedHashMap<String, Object>();
                target.put(key, child);
                stack.add(new Object[]{indent + 2, child});
            } else if (value.startsWith("{")) {
                Map<String, Object> flow = parseFlowMap(value);
                target.put(key, flow != null ? flow : value);
            } else if (value.startsWith("[")) {
                target.put(key, parseFlowList(value));
            } else {
                target.put(key, unquote(stripComment(value)));
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void appendListValue(List<Object[]> stack, int indent, String value) {
        // Find the most recent map and append under a synthetic list key.
        // Only used for alpn-style lists; stored as comma-joined string.
        for (int i = stack.size() - 1; i >= 0; i--) {
            Map<String, Object> map = (Map<String, Object>) stack.get(i)[1];
            Object existing = map.get("alpn");
            if (existing instanceof Map) {
                map.put("alpn", value);
                return;
            }
            if (existing instanceof String) {
                map.put("alpn", existing + "," + value);
                return;
            }
        }
    }

    private static void putYamlPair(Map<String, Object> map, String pair) {
        int colon = findKeyColon(pair);
        if (colon <= 0) return;
        String key = unquote(pair.substring(0, colon).trim());
        String value = pair.substring(colon + 1).trim();
        if (value.startsWith("{")) {
            Map<String, Object> flow = parseFlowMap(value);
            map.put(key, flow != null ? flow : value);
        } else if (value.startsWith("[")) {
            map.put(key, parseFlowList(value));
        } else if (!value.isEmpty()) {
            map.put(key, unquote(stripComment(value)));
        }
    }

    private static int findKeyColon(String s) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == ':' && !inSingle && !inDouble) {
                if (i + 1 >= s.length() || s.charAt(i + 1) == ' ') return i;
            }
        }
        return -1;
    }

    private static String stripComment(String value) {
        if (value.startsWith("\"") || value.startsWith("'")) return value;
        int hash = value.indexOf(" #");
        return hash > 0 ? value.substring(0, hash).trim() : value;
    }

    private static String unquote(String value) {
        String v = value.trim();
        if (v.length() >= 2
                && ((v.startsWith("\"") && v.endsWith("\""))
                || (v.startsWith("'") && v.endsWith("'")))) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    /** Split "[{...}, {...}]" into top-level "{...}" items. */
    private static List<String> splitFlowItems(String s) {
        List<String> items = new ArrayList<String>();
        int depth = 0;
        int start = -1;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (!inSingle && !inDouble) {
                if (c == '{') {
                    if (depth == 0) start = i;
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0 && start >= 0) {
                        items.add(s.substring(start, i + 1));
                        start = -1;
                    }
                }
            }
        }
        return items;
    }

    private static Map<String, Object> parseFlowMap(String s) {
        String body = s.trim();
        if (!body.startsWith("{") || !body.endsWith("}")) return null;
        body = body.substring(1, body.length() - 1);
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (String pair : splitTopLevel(body, ',')) {
            String p = pair.trim();
            if (p.isEmpty()) continue;
            int colon = findKeyColonLoose(p);
            if (colon <= 0) continue;
            String key = unquote(p.substring(0, colon).trim());
            String value = p.substring(colon + 1).trim();
            if (value.startsWith("{")) {
                Map<String, Object> flow = parseFlowMap(value);
                map.put(key, flow != null ? flow : value);
            } else if (value.startsWith("[")) {
                map.put(key, parseFlowList(value));
            } else {
                map.put(key, unquote(value));
            }
        }
        return map;
    }

    private static int findKeyColonLoose(String s) {
        boolean inSingle = false;
        boolean inDouble = false;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (!inSingle && !inDouble) {
                if (c == '{' || c == '[') depth++;
                else if (c == '}' || c == ']') depth--;
                else if (c == ':' && depth == 0) return i;
            }
        }
        return -1;
    }

    private static List<String> splitTopLevel(String s, char delimiter) {
        List<String> parts = new ArrayList<String>();
        int depth = 0;
        int start = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (!inSingle && !inDouble) {
                if (c == '{' || c == '[') depth++;
                else if (c == '}' || c == ']') depth--;
                else if (c == delimiter && depth == 0) {
                    parts.add(s.substring(start, i));
                    start = i + 1;
                }
            }
        }
        parts.add(s.substring(start));
        return parts;
    }

    private static String parseFlowList(String s) {
        String body = s.trim();
        if (body.startsWith("[")) body = body.substring(1);
        if (body.endsWith("]")) body = body.substring(0, body.length() - 1);
        StringBuilder sb = new StringBuilder();
        for (String item : splitTopLevel(body, ',')) {
            String v = unquote(item.trim());
            if (v.isEmpty()) continue;
            if (sb.length() > 0) sb.append(",");
            sb.append(v);
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static String str(Map<String, Object> map, String... keys) {
        if (map == null) return null;
        for (String key : keys) {
            Object v = map.get(key);
            if (v instanceof String && !((String) v).isEmpty()) return (String) v;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> subMap(Map<String, Object> map, String key) {
        if (map == null) return null;
        Object v = map.get(key);
        return v instanceof Map ? (Map<String, Object>) v : null;
    }

    private static ConfigStore.Profile clashProxyToProfile(Map<String, Object> proxy,
                                                           String providerId) {
        try {
            String type = lower(str(proxy, "type"));
            String server = str(proxy, "server");
            int port = parseInt(str(proxy, "port"), 0);
            String name = str(proxy, "name");
            if (type.isEmpty() || server == null || port <= 0) return null;

            JSONObject ob = new JSONObject();
            String protocol;
            Map<String, String> q = new HashMap<String, String>();
            boolean tlsFlag = isTruthy(str(proxy, "tls"));
            String network = lower(str(proxy, "network"));
            q.put("type", network.isEmpty() ? "tcp" : network);
            String sni = firstNonEmpty(str(proxy, "servername"), str(proxy, "sni"));
            if (sni != null) q.put("sni", sni);
            if (isTruthy(str(proxy, "skip-cert-verify"))) q.put("allowInsecure", "1");
            String fingerprint = str(proxy, "client-fingerprint");
            if (fingerprint != null) q.put("fp", fingerprint);
            String alpn = str(proxy, "alpn");
            if (alpn != null) q.put("alpn", alpn);
            Map<String, Object> wsOpts = subMap(proxy, "ws-opts");
            if (wsOpts != null) {
                q.put("type", "ws");
                String path = str(wsOpts, "path");
                if (path != null) q.put("path", path);
                Map<String, Object> headers = subMap(wsOpts, "headers");
                String host = headers != null
                        ? firstNonEmpty(str(headers, "Host"), str(headers, "host")) : null;
                if (host != null) q.put("host", host);
            }
            Map<String, Object> grpcOpts = subMap(proxy, "grpc-opts");
            if (grpcOpts != null) {
                q.put("type", "grpc");
                String serviceName = str(grpcOpts, "grpc-service-name");
                if (serviceName != null) q.put("serviceName", serviceName);
            }
            Map<String, Object> realityOpts = subMap(proxy, "reality-opts");
            if (realityOpts != null) {
                q.put("security", "reality");
                String publicKey = str(realityOpts, "public-key");
                if (publicKey != null) q.put("pbk", publicKey);
                String shortId = str(realityOpts, "short-id");
                if (shortId != null) q.put("sid", shortId);
            } else if (tlsFlag) {
                q.put("security", "tls");
            }

            if ("ss".equals(type) || "shadowsocks".equals(type)) {
                protocol = "shadowsocks";
                ob.put("type", "shadowsocks");
                ob.put("method", str(proxy, "cipher"));
                ob.put("password", str(proxy, "password"));
                String plugin = str(proxy, "plugin");
                if (plugin != null) {
                    ob.put("plugin", plugin);
                    Map<String, Object> pluginOpts = subMap(proxy, "plugin-opts");
                    if (pluginOpts != null) {
                        StringBuilder opts = new StringBuilder();
                        for (Map.Entry<String, Object> e : pluginOpts.entrySet()) {
                            if (e.getValue() instanceof String) {
                                if (opts.length() > 0) opts.append(";");
                                opts.append(e.getKey()).append("=").append(e.getValue());
                            }
                        }
                        if (opts.length() > 0) ob.put("plugin_opts", opts.toString());
                    }
                }
            } else if ("vless".equals(type)) {
                protocol = "vless";
                ob.put("type", "vless");
                ob.put("uuid", str(proxy, "uuid"));
                String flow = str(proxy, "flow");
                if (flow != null) ob.put("flow", flow);
                ob.put("packet_encoding", "xudp");
                addTlsAndTransport(ob, q, false);
            } else if ("vmess".equals(type)) {
                protocol = "vmess";
                ob.put("type", "vmess");
                ob.put("uuid", str(proxy, "uuid"));
                ob.put("alter_id", parseInt(str(proxy, "alterId", "alter-id"), 0));
                String cipher = str(proxy, "cipher");
                ob.put("security", cipher != null ? cipher : "auto");
                addTlsAndTransport(ob, q, false);
            } else if ("trojan".equals(type)) {
                protocol = "trojan";
                ob.put("type", "trojan");
                ob.put("password", str(proxy, "password"));
                if (!q.containsKey("security")) q.put("security", "tls");
                addTlsAndTransport(ob, q, true);
            } else if ("hysteria2".equals(type) || "hy2".equals(type)) {
                protocol = "hysteria2";
                ob.put("type", "hysteria2");
                ob.put("password", str(proxy, "password"));
                JSONObject tls = new JSONObject();
                tls.put("enabled", true);
                if (sni != null) tls.put("server_name", sni);
                if (isTruthy(str(proxy, "skip-cert-verify"))) tls.put("insecure", true);
                JSONArray alpnArr = new JSONArray();
                alpnArr.put("h3");
                tls.put("alpn", alpnArr);
                ob.put("tls", tls);
                String obfs = str(proxy, "obfs");
                String obfsPassword = str(proxy, "obfs-password");
                if (obfs != null && obfsPassword != null) {
                    JSONObject obfsObj = new JSONObject();
                    obfsObj.put("type", obfs);
                    obfsObj.put("password", obfsPassword);
                    ob.put("obfs", obfsObj);
                }
                int up = parseInt(str(proxy, "up"), 0);
                int down = parseInt(str(proxy, "down"), 0);
                if (up > 0) ob.put("up_mbps", up);
                if (down > 0) ob.put("down_mbps", down);
            } else if ("tuic".equals(type)) {
                protocol = "tuic";
                ob.put("type", "tuic");
                ob.put("uuid", str(proxy, "uuid"));
                ob.put("password", str(proxy, "password"));
                String cc = str(proxy, "congestion-controller");
                if (cc != null) ob.put("congestion_control", cc);
                JSONObject tls = new JSONObject();
                tls.put("enabled", true);
                if (sni != null) tls.put("server_name", sni);
                if (isTruthy(str(proxy, "skip-cert-verify"))) tls.put("insecure", true);
                JSONArray alpnArr = new JSONArray();
                if (alpn != null) {
                    for (String a : alpn.split(",")) alpnArr.put(a.trim());
                } else {
                    alpnArr.put("h3");
                }
                tls.put("alpn", alpnArr);
                ob.put("tls", tls);
            } else if ("socks5".equals(type) || "socks".equals(type)) {
                protocol = "socks";
                ob.put("type", "socks");
                ob.put("version", "5");
                String username = str(proxy, "username");
                String password = str(proxy, "password");
                if (username != null) ob.put("username", username);
                if (password != null) ob.put("password", password);
            } else if ("http".equals(type) || "https".equals(type)) {
                protocol = "http";
                ob.put("type", "http");
                String username = str(proxy, "username");
                String password = str(proxy, "password");
                if (username != null) ob.put("username", username);
                if (password != null) ob.put("password", password);
                if (tlsFlag || "https".equals(type)) {
                    JSONObject tls = new JSONObject();
                    tls.put("enabled", true);
                    if (sni != null) tls.put("server_name", sni);
                    ob.put("tls", tls);
                }
            } else if ("wireguard".equals(type)) {
                protocol = "wireguard";
                ob.put("type", "wireguard");
                ob.put("tag", "proxy");
                ob.put("mtu", parseInt(str(proxy, "mtu"), 1280));
                JSONArray addresses = new JSONArray();
                String ip = str(proxy, "ip");
                if (ip != null) addresses.put(ip.contains("/") ? ip : ip + "/32");
                String ipv6 = str(proxy, "ipv6");
                if (ipv6 != null) addresses.put(ipv6.contains("/") ? ipv6 : ipv6 + "/128");
                if (addresses.length() == 0) addresses.put("10.2.0.2/32");
                ob.put("address", addresses);
                ob.put("private_key", str(proxy, "private-key"));
                JSONObject peer = new JSONObject();
                peer.put("address", server);
                peer.put("port", port);
                peer.put("public_key", str(proxy, "public-key"));
                String psk = str(proxy, "pre-shared-key");
                if (psk != null) peer.put("pre_shared_key", psk);
                JSONArray allowed = new JSONArray();
                allowed.put("0.0.0.0/0");
                allowed.put("::/0");
                peer.put("allowed_ips", allowed);
                peer.put("persistent_keepalive_interval", 25);
                JSONArray peers = new JSONArray();
                peers.put(peer);
                ob.put("peers", peers);
                ConfigStore.Profile p = newProfile(providerId, protocol, server, port,
                        ob.toString());
                p.name = name != null ? name : defaultName(providerId, protocol, server);
                p.country = guessCountry(p.name + " " + server);
                return p;
            } else {
                return null;
            }

            ob.put("tag", "proxy");
            ob.put("server", server);
            ob.put("server_port", port);
            ConfigStore.Profile p = newProfile(providerId, protocol, server, port,
                    ob.toString());
            p.name = name != null ? name : defaultName(providerId, protocol, server);
            p.country = guessCountry(p.name + " " + server);
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    /* ================= country guess ================= */

    private static final String[][] COUNTRIES = {
            {"SG", "singapore"}, {"BD", "bangladesh"}, {"IN", "india"},
            {"US", "united states"}, {"US", "usa"}, {"GB", "united kingdom"},
            {"GB", "london"}, {"DE", "germany"}, {"NL", "netherlands"},
            {"JP", "japan"}, {"HK", "hong kong"}, {"TW", "taiwan"},
            {"KR", "korea"}, {"AU", "australia"}, {"CA", "canada"},
            {"FR", "france"}, {"CH", "switzerland"}, {"SE", "sweden"},
            {"NO", "norway"}, {"FI", "finland"}, {"PL", "poland"},
            {"TR", "turkey"}, {"AE", "uae"}, {"AE", "dubai"},
            {"SA", "saudi"}, {"QA", "qatar"}, {"KW", "kuwait"},
            {"MY", "malaysia"}, {"ID", "indonesia"}, {"TH", "thailand"},
            {"VN", "vietnam"}, {"PH", "philippines"}, {"PK", "pakistan"},
            {"NP", "nepal"}, {"LK", "sri lanka"}, {"MM", "myanmar"},
            {"KH", "cambodia"}, {"BN", "brunei"}, {"NZ", "new zealand"},
            {"IT", "italy"}, {"ES", "spain"}, {"BR", "brazil"},
            {"RU", "russia"}, {"UA", "ukraine"}, {"CZ", "czech"},
            {"AT", "austria"}, {"BE", "belgium"}, {"DK", "denmark"},
            {"IE", "ireland"}, {"PT", "portugal"}, {"GR", "greece"},
            {"HU", "hungary"}, {"RO", "romania"}, {"BG", "bulgaria"},
            {"HR", "croatia"}, {"RS", "serbia"}, {"ZA", "south africa"},
            {"EG", "egypt"}, {"NG", "nigeria"}, {"KE", "kenya"},
            {"AR", "argentina"}, {"MX", "mexico"}, {"CL", "chile"},
            {"CO", "colombia"}, {"PE", "peru"}, {"IL", "israel"},
            {"IR", "iran"}, {"IQ", "iraq"}, {"UZ", "uzbekistan"},
            {"KZ", "kazakhstan"}, {"LA", "laos"},
    };

    /** Returns ISO country code or "" when unknown. */
    public static String guessCountry(String text) {
        if (text == null || text.isEmpty()) return "";
        // Flag emoji: regional indicator pair -> ISO code.
        for (int i = 0; i + 1 < text.length(); i++) {
            int a = text.codePointAt(i);
            if (a >= 0x1F1E6 && a <= 0x1F1FF) {
                int b = text.codePointAt(i + Character.charCount(a));
                if (b >= 0x1F1E6 && b <= 0x1F1FF) {
                    char c1 = (char) ('A' + (a - 0x1F1E6));
                    char c2 = (char) ('A' + (b - 0x1F1E6));
                    return "" + c1 + c2;
                }
            }
        }
        String lowerText = text.toLowerCase(Locale.US);
        for (String[] entry : COUNTRIES) {
            if (lowerText.contains(entry[1])) return entry[0];
        }
        // Standalone code tokens: "SG", "-sg-", "sg2", "sg." in hostname.
        String padded = " " + lowerText.replaceAll("[^a-z0-9]+", " ") + " ";
        for (String[] entry : COUNTRIES) {
            String code = entry[0].toLowerCase(Locale.US);
            if (padded.contains(" " + code + " ")) return entry[0];
        }
        for (String[] entry : COUNTRIES) {
            String code = entry[0].toLowerCase(Locale.US);
            if (padded.matches(".* " + code + "[0-9]+ .*")) return entry[0];
        }
        return "";
    }

    /* ================= helpers ================= */

    private static ConfigStore.Profile newProfile(String providerId, String protocol,
                                                  String server, int port,
                                                  String outboundJson) {
        ConfigStore.Profile p = new ConfigStore.Profile();
        p.providerId = providerId != null ? providerId : "manual";
        p.protocol = protocol;
        p.server = server != null ? server : "";
        p.port = port;
        p.outboundJson = outboundJson;
        p.enabled = true;
        return p;
    }

    private static String defaultName(String providerId, String protocol, String server) {
        return ConfigStore.providerName(providerId) + " " + protocol + " " + server;
    }

    private static class HostPort {
        String host = "";
        int port = 0;
    }

    private static HostPort splitHostPort(String value, int defaultPort) {
        HostPort hp = new HostPort();
        hp.port = defaultPort;
        String v = value.trim();
        if (v.startsWith("[")) {
            int close = v.indexOf(']');
            if (close > 0) {
                hp.host = v.substring(1, close);
                String rest = v.substring(close + 1);
                if (rest.startsWith(":")) {
                    hp.port = parseInt(rest.substring(1), defaultPort);
                }
                return hp;
            }
        }
        int colon = v.lastIndexOf(':');
        if (colon > 0 && v.indexOf(':') == colon) {
            hp.host = v.substring(0, colon);
            hp.port = parseInt(v.substring(colon + 1), defaultPort);
        } else {
            hp.host = v;
        }
        return hp;
    }

    private static class Parts {
        String userInfo = "";
        String host = "";
        int port = 0;
        String name = "";
        Map<String, String> query = new HashMap<String, String>();
    }

    private static Parts splitLink(String link) {
        Parts parts = new Parts();
        String s = link;
        int hash = s.indexOf('#');
        if (hash >= 0) {
            parts.name = percentDecode(s.substring(hash + 1));
            s = s.substring(0, hash);
        }
        int qm = s.indexOf('?');
        if (qm >= 0) {
            parts.query = parseQuery(s.substring(qm + 1));
            s = s.substring(0, qm);
        }
        int schemeEnd = s.indexOf("://");
        String authority = schemeEnd >= 0 ? s.substring(schemeEnd + 3) : s;
        int slash = authority.indexOf('/');
        if (slash >= 0) authority = authority.substring(0, slash);
        int at = authority.lastIndexOf('@');
        String hostPort = authority;
        if (at >= 0) {
            parts.userInfo = authority.substring(0, at);
            hostPort = authority.substring(at + 1);
        }
        HostPort hp = splitHostPort(hostPort, 0);
        parts.host = percentDecode(hp.host);
        parts.port = hp.port;
        return parts;
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<String, String>();
        if (query == null || query.isEmpty()) return map;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                map.put(pair.substring(0, eq), percentDecode(pair.substring(eq + 1)));
            } else if (!pair.isEmpty()) {
                map.put(pair, "");
            }
        }
        return map;
    }

    /** Percent-decode only; '+' stays literal (paths/passwords). */
    public static String percentDecode(String value) {
        if (value == null) return "";
        if (!value.contains("%")) return value;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' && i + 2 < value.length()) {
                int hi = Character.digit(value.charAt(i + 1), 16);
                int lo = Character.digit(value.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi << 4) + lo);
                    i += 2;
                    continue;
                }
            }
            byte[] encoded = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            bytes.write(encoded, 0, encoded.length);
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    public static String tryBase64Decode(String value) {
        if (value == null) return null;
        String v = value.trim().replaceAll("\\s", "");
        if (v.isEmpty()) return null;
        int[] flags = {Base64.DEFAULT, Base64.URL_SAFE, Base64.NO_PADDING,
                Base64.URL_SAFE | Base64.NO_PADDING};
        for (int flag : flags) {
            try {
                byte[] decoded = Base64.decode(v, flag);
                if (decoded.length == 0) continue;
                String text = new String(decoded, StandardCharsets.UTF_8);
                // Reject binary garbage.
                boolean printable = true;
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c < 0x09 || (c > 0x0D && c < 0x20)) {
                        printable = false;
                        break;
                    }
                }
                if (printable) return text;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static int parseInt(String value, int fallback) {
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            try {
                return (int) Double.parseDouble(value.trim());
            } catch (Exception e2) {
                return fallback;
            }
        }
    }

    private static boolean isTruthy(String value) {
        if (value == null) return false;
        String v = value.trim().toLowerCase(Locale.US);
        return "1".equals(v) || "true".equals(v) || "yes".equals(v);
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.US);
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.isEmpty()) return a;
        if (b != null && !b.isEmpty()) return b;
        return null;
    }
}
