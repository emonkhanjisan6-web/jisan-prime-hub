package com.jisankhan.jisanprimehub;

/* JisAn Prime Hub — Developed by Jisan Khan.
 * Capacitor plugin: real isolated in-app login on Android (each
 * account its own AndroidX WebKit profile), robust in-app APK
 * update (resume + size/package/version/signature verify before
 * install), and a real proxy connection tester (HTTP CONNECT /
 * SOCKS4 / SOCKS4a / SOCKS5 handshake with auth). */

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;
import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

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

    /* ---------------- in-app update ----------------
     * v1.1.0 root causes fixed here: 181 MB APK downloaded to
     * cacheDir with a 60 s read timeout, no resume, no size /
     * package / version / signature verification — a slow network
     * produced a truncated APK and Android showed the generic
     * "package conflicts" error. Now: filesDir (not cache),
     * .part file with Range resume + retries, exact size check,
     * PackageManager archive verification (package name, newer
     * versionCode, same signing certificate) BEFORE the installer
     * opens, and an exact Bangla reason for every failure. */

    @PluginMethod
    public void updateApp(final PluginCall call) {
        final String url = call.getString("url", "");
        final long expectedSize = call.getLong("expectedSize", 0L) == null
                ? 0L : call.getLong("expectedSize", 0L);
        if (url == null || !url.startsWith("https://")) {
            call.reject("Update link thik nai (https lagbe)", "BAD_URL");
            return;
        }
        final Context ctx = getContext();
        if (Build.VERSION.SDK_INT >= 26
                && !ctx.getPackageManager().canRequestPackageInstalls()) {
            Intent settings = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + ctx.getPackageName()));
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(settings);
            JSObject ret = new JSObject();
            ret.put("status", "needs-permission");
            ret.put("message", "Settings-e 'Allow install / Install unknown apps' ON kore app-e fire eshe abar Update Now chapu n");
            call.resolve(ret);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(ctx.getFilesDir(), "updates");
                    if (!dir.exists()) dir.mkdirs();
                    File part = new File(dir, "JisAn-Prime-Hub-update.apk.part");
                    File apk = new File(dir, "JisAn-Prime-Hub-update.apk");
                    // A finished file from an earlier attempt that
                    // already verifies can be reused.
                    if (!(apk.exists() && expectedSize > 0
                            && apk.length() == expectedSize
                            && verifyApk(ctx, apk) == null)) {
                        downloadWithResume(url, part, expectedSize);
                        if (expectedSize > 0 && part.length() != expectedSize) {
                            throw new UpdateException("SIZE_MISMATCH",
                                    "Download pura hoy nai: " + part.length()
                                    + " / " + expectedSize
                                    + " byte. Abar Update Now chapu n — baki tuku resume hobe");
                        }
                        if (apk.exists()) apk.delete();
                        if (!part.renameTo(apk)) {
                            throw new UpdateException("IO",
                                    "Download file save holo na — phone storage check korun");
                        }
                    }
                    String verifyError = verifyApk(ctx, apk);
                    if (verifyError != null) {
                        apk.delete();
                        throw new UpdateException("VERIFY", verifyError);
                    }
                    Uri uri = FileProvider.getUriForFile(ctx,
                            ctx.getPackageName() + ".fileprovider", apk);
                    Intent install = new Intent(Intent.ACTION_VIEW);
                    install.setDataAndType(uri,
                            "application/vnd.android.package-archive");
                    install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(install);
                    JSObject ret = new JSObject();
                    ret.put("status", "installing");
                    ret.put("bytes", apk.length());
                    ret.put("message", "Download + verify shesh — install screen khulse. Install chapu n");
                    call.resolve(ret);
                } catch (UpdateException e) {
                    call.reject(e.getMessage(), e.code);
                } catch (Exception e) {
                    call.reject("Update holo na: " + e.getMessage()
                            + " — internet/Wi-Fi check kore abar try korun", "DOWNLOAD");
                }
            }
        }).start();
    }

    private static class UpdateException extends Exception {
        final String code;
        UpdateException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private void downloadWithResume(String url, File part, long expectedSize)
            throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 4; attempt++) {
            HttpURLConnection conn = null;
            try {
                long have = part.exists() ? part.length() : 0L;
                if (expectedSize > 0 && have > expectedSize) {
                    part.delete();
                    have = 0L;
                }
                if (expectedSize > 0 && have == expectedSize) return;
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(120000);
                conn.setRequestProperty("User-Agent", "JisAnPrimeHub-Updater");
                if (have > 0) {
                    conn.setRequestProperty("Range", "bytes=" + have + "-");
                }
                int code = conn.getResponseCode();
                boolean append;
                if (code == 206) {
                    append = have > 0;
                } else if (code >= 200 && code < 300) {
                    append = false; // server ignored Range: restart clean
                    have = 0L;
                } else {
                    throw new UpdateException("HTTP",
                            "Download server error: HTTP " + code
                            + " — ektu pore abar try korun");
                }
                long total = expectedSize > 0 ? expectedSize
                        : (conn.getContentLengthLong() > 0
                           ? have + conn.getContentLengthLong() : 0L);
                long done = have;
                int lastPercent = -1;
                InputStream in = conn.getInputStream();
                FileOutputStream out = new FileOutputStream(part, append);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > -1) {
                    out.write(buf, 0, n);
                    done += n;
                    if (total > 0) {
                        int percent = (int) Math.min(100, done * 100 / total);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            JSObject p = new JSObject();
                            p.put("percent", percent);
                            p.put("bytes", done);
                            p.put("total", total);
                            notifyListeners("updateProgress", p);
                        }
                    }
                }
                out.flush();
                out.close();
                in.close();
                if (total > 0 && done != total) {
                    throw new UpdateException("INCOMPLETE",
                            "Download majhkhane kete geche (" + done + "/"
                            + total + " byte) — resume hocche");
                }
                return;
            } catch (Exception e) {
                last = e;
                if (attempt < 4) {
                    try { Thread.sleep(1500L * attempt); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (last instanceof UpdateException) throw last;
        throw new UpdateException("NETWORK",
                "Download holo na: " + (last == null ? "network error"
                        : last.getMessage())
                + " — Wi-Fi/internet check kore abar Update Now chapu n, download resume hobe");
    }

    /** Returns null when the APK is safe to install, else exact reason. */
    private String verifyApk(Context ctx, File apk) {
        try {
            PackageManager pm = ctx.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo archive = pm.getPackageArchiveInfo(
                    apk.getAbsolutePath(), flags);
            if (archive == null) {
                return "APK file noshto / incomplete — abar download korun (Update Now)";
            }
            if (!ctx.getPackageName().equals(archive.packageName)) {
                return "Ei APK JisAn Prime Hub-er na (" + archive.packageName
                        + ") — install kora hobe na";
            }
            PackageInfo installed = pm.getPackageInfo(ctx.getPackageName(), flags);
            long newCode = Build.VERSION.SDK_INT >= 28
                    ? archive.getLongVersionCode() : archive.versionCode;
            long oldCode = Build.VERSION.SDK_INT >= 28
                    ? installed.getLongVersionCode() : installed.versionCode;
            if (newCode < oldCode) {
                return "Download kora version purano (v" + archive.versionName
                        + ") — downgrade install hobe na";
            }
            String newSig = signatureDigest(archive);
            String oldSig = signatureDigest(installed);
            if (newSig == null || oldSig == null || !newSig.equals(oldSig)) {
                return "APK signature mile nai — ei karonei 'package conflicts' ashe. "
                        + "More → Backup theke backup export kore, purano app uninstall kore "
                        + "notun APK install korun, backup import korun. Erpor theke in-app update cholbe";
            }
            return null;
        } catch (Exception e) {
            return "APK verify holo na: " + e.getMessage();
        }
    }

    private String signatureDigest(PackageInfo info) {
        try {
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
                sigs = info.signingInfo.hasMultipleSigners()
                        ? info.signingInfo.getApkContentsSigners()
                        : info.signingInfo.getSigningCertificateHistory();
            } else {
                sigs = info.signatures;
            }
            if (sigs == null || sigs.length == 0) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (Signature s : sigs) {
                byte[] d = md.digest(s.toByteArray());
                for (byte b : d) sb.append(String.format("%02x", b));
                sb.append(";");
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /* ---------------- real proxy tester ----------------
     * TCP connect + protocol handshake + auth, then an HTTP
     * request through the proxy to read the real exit IP.
     * Statuses: working / auth-failed / timeout / unreachable /
     * invalid / unknown. Never "working" without a handshake. */

    @PluginMethod
    public void testProxy(final PluginCall call) {
        final String type = lower(call.getString("type", "http"));
        final String host = call.getString("host", "");
        final int port = call.getInt("port", 0) == null ? 0 : call.getInt("port", 0);
        final String username = call.getString("username", "");
        final String password = call.getString("password", "");
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSObject ret = new JSObject();
                long start = System.currentTimeMillis();
                Socket socket = null;
                try {
                    if (host == null || host.trim().isEmpty()
                            || port < 1 || port > 65535) {
                        ret.put("status", "invalid");
                        ret.put("message", "Host/port thik nai — IP/hostname ar 1-65535 port din");
                        call.resolve(ret);
                        return;
                    }
                    socket = new Socket();
                    socket.connect(new InetSocketAddress(host.trim(), port), 8000);
                    socket.setSoTimeout(8000);
                    if ("https".equals(type)) {
                        SSLSocketFactory factory =
                                (SSLSocketFactory) SSLSocketFactory.getDefault();
                        SSLSocket ssl = (SSLSocket) factory.createSocket(
                                socket, host.trim(), port, true);
                        ssl.startHandshake();
                        socket = ssl;
                    }
                    String exitIp = "";
                    if ("socks5".equals(type)) {
                        socks5Handshake(socket, username, password);
                        exitIp = httpExitIpViaSocks(socket);
                    } else if ("socks4".equals(type) || "socks4a".equals(type)) {
                        socks4Handshake(socket, type, username);
                        exitIp = httpExitIpViaSocks(socket);
                    } else if ("http".equals(type) || "https".equals(type)) {
                        exitIp = httpConnectAndExitIp(socket, username, password);
                    } else {
                        ret.put("status", "invalid");
                        ret.put("message", "Proxy type bujha gelo na: " + type);
                        call.resolve(ret);
                        return;
                    }
                    long latency = Math.max(1L, System.currentTimeMillis() - start);
                    ret.put("status", "working");
                    ret.put("latencyMs", latency);
                    ret.put("exitIp", exitIp == null ? "" : exitIp);
                    ret.put("message", "Proxy kaj korche ✅"
                            + (exitIp != null && !exitIp.isEmpty()
                               ? " Exit IP: " + exitIp : ""));
                    call.resolve(ret);
                } catch (AuthException e) {
                    ret.put("status", "auth-failed");
                    ret.put("message", "Username/password vul — proxy auth fail");
                    call.resolve(ret);
                } catch (SocketTimeoutException e) {
                    ret.put("status", "timeout");
                    ret.put("message", "Connection timeout — proxy server response dicche na");
                    call.resolve(ret);
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? "" : e.getMessage();
                    ret.put("status", msg.toLowerCase().contains("refused")
                            || msg.toLowerCase().contains("unreachable")
                            || msg.toLowerCase().contains("unknown host")
                            ? "unreachable" : "unknown");
                    ret.put("message", "Proxy test fail: " + msg);
                    call.resolve(ret);
                } finally {
                    if (socket != null) {
                        try { socket.close(); } catch (Exception ignored) { }
                    }
                }
            }
        }).start();
    }

    private static class AuthException extends Exception { }

    private void socks5Handshake(Socket socket, String username, String password)
            throws Exception {
        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();
        boolean auth = username != null && !username.isEmpty();
        if (auth) {
            out.write(new byte[]{5, 2, 0, 2});
        } else {
            out.write(new byte[]{5, 1, 0});
        }
        out.flush();
        int ver = in.read();
        int method = in.read();
        if (ver != 5 || method == 0xFF) throw new AuthException();
        if (method == 2) {
            byte[] u = username.getBytes(StandardCharsets.UTF_8);
            byte[] p = (password == null ? "" : password)
                    .getBytes(StandardCharsets.UTF_8);
            out.write(1);
            out.write(u.length);
            out.write(u);
            out.write(p.length);
            out.write(p);
            out.flush();
            int av = in.read();
            int status = in.read();
            if (av != 1 || status != 0) throw new AuthException();
        }
        // CONNECT ip-api.com:80 (domain form)
        byte[] domain = "ip-api.com".getBytes(StandardCharsets.UTF_8);
        out.write(new byte[]{5, 1, 0, 3, (byte) domain.length});
        out.write(domain);
        out.write(new byte[]{0, 80});
        out.flush();
        byte[] head = readFully(in, 4);
        if (head[0] != 5 || head[1] != 0) {
            throw new Exception("SOCKS5 connect rejected (code " + head[1] + ")");
        }
        int atyp = head[3] & 0xFF;
        if (atyp == 1) readFully(in, 4 + 2);
        else if (atyp == 3) {
            int len = in.read();
            readFully(in, len + 2);
        } else if (atyp == 4) readFully(in, 16 + 2);
    }

    private void socks4Handshake(Socket socket, String type, String username)
            throws Exception {
        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();
        byte[] user = (username == null ? "" : username)
                .getBytes(StandardCharsets.UTF_8);
        out.write(4);
        out.write(1); // CONNECT
        out.write(new byte[]{0, 80});
        if ("socks4a".equals(type)) {
            out.write(new byte[]{0, 0, 0, 1});
            out.write(user);
            out.write(0);
            out.write("ip-api.com".getBytes(StandardCharsets.UTF_8));
            out.write(0);
        } else {
            InetAddress addr = InetAddress.getByName("ip-api.com");
            out.write(addr.getAddress());
            out.write(user);
            out.write(0);
        }
        out.flush();
        byte[] reply = readFully(in, 8);
        if ((reply[1] & 0xFF) != 90) {
            throw new Exception("SOCKS4 connect rejected (code "
                    + (reply[1] & 0xFF) + ")");
        }
    }

    private String httpConnectAndExitIp(Socket socket, String username,
                                        String password) throws Exception {
        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();
        StringBuilder req = new StringBuilder();
        req.append("CONNECT ip-api.com:80 HTTP/1.1\r\n");
        req.append("Host: ip-api.com:80\r\n");
        if (username != null && !username.isEmpty()) {
            String cred = username + ":" + (password == null ? "" : password);
            String b64 = android.util.Base64.encodeToString(
                    cred.getBytes(StandardCharsets.UTF_8),
                    android.util.Base64.NO_WRAP);
            req.append("Proxy-Authorization: Basic ").append(b64).append("\r\n");
        }
        req.append("Proxy-Connection: keep-alive\r\n\r\n");
        out.write(req.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
        String statusLine = readLine(in);
        if (statusLine == null) throw new Exception("Proxy response nai");
        if (statusLine.contains(" 407")) throw new AuthException();
        if (!statusLine.contains(" 200")) {
            throw new Exception("Proxy CONNECT fail: " + statusLine.trim());
        }
        // Drain headers.
        String line;
        while ((line = readLine(in)) != null && !line.trim().isEmpty()) { }
        return httpGetExitIp(socket);
    }

    private String httpExitIpViaSocks(Socket socket) {
        try {
            return httpGetExitIp(socket);
        } catch (Exception e) {
            return "";
        }
    }

    private String httpGetExitIp(Socket socket) throws Exception {
        OutputStream out = socket.getOutputStream();
        out.write(("GET /json/?fields=query HTTP/1.1\r\n"
                + "Host: ip-api.com\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.flush();
        BufferedReader reader = new BufferedReader(new InputStreamReader(
                socket.getInputStream(), StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) sb.append(line);
        String body = sb.toString();
        int brace = body.indexOf('{');
        if (brace >= 0) {
            JSONObject json = new JSONObject(body.substring(brace));
            return json.optString("query", "");
        }
        return "";
    }

    private static byte[] readFully(InputStream in, int count) throws Exception {
        byte[] buf = new byte[count];
        int done = 0;
        while (done < count) {
            int n = in.read(buf, done, count - done);
            if (n < 0) throw new Exception("Proxy connection kete geche");
            done += n;
        }
        return buf;
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) > -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 8192) break;
        }
        return sb.length() == 0 && c < 0 ? null : sb.toString();
    }

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(java.util.Locale.US);
    }
}
