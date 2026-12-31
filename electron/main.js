/* JisAn Prime Hub v1.1.0 — Developed by Jisan Khan.
   Windows PC app: prime-style multi-account client.
   Every account gets its OWN embedded WebContentsView with its OWN persistent
   session partition (persist:jisan-<accountId>), so unlimited accounts of the
   same provider stay logged in separately inside the app. Login always happens
   on the provider's official page inside that view; this app never sees or
   stores account passwords. Per-account proxy is really applied via
   session.setProxy. Renderer has no Node access: nodeIntegration off,
   contextIsolation on, sandbox on, preload bridge only. */
"use strict";
const { app, BrowserWindow, WebContentsView, session, shell, ipcMain } = require("electron");
const path = require("path");
const fs = require("fs");
const https = require("https");

let mainWindow = null;
const views = new Map(); // accountId -> { view, url, proxy, creds }
let visibleId = "";

function sanitizeId(id) {
  return String(id || "").replace(/[^a-zA-Z0-9_-]/g, "").slice(0, 80);
}
function partitionFor(id) {
  return "persist:jisan-" + sanitizeId(id);
}
function isHttp(url) {
  return /^https?:\/\//i.test(String(url || ""));
}

/* Parse "socks5://user:pass@host:port" / "http://host:port" / "host:port". */
function parseProxy(raw) {
  const text = String(raw || "").trim();
  if (!text) return null;
  let scheme = "http";
  let rest = text;
  const schemeMatch = text.match(/^(https?|socks5):\/\/(.+)$/i);
  if (schemeMatch) {
    scheme = schemeMatch[1].toLowerCase();
    rest = schemeMatch[2];
  }
  let username = "";
  let password = "";
  const at = rest.lastIndexOf("@");
  if (at > -1) {
    const auth = rest.slice(0, at);
    rest = rest.slice(at + 1);
    const colon = auth.indexOf(":");
    if (colon > -1) {
      username = decodeURIComponent(auth.slice(0, colon));
      password = decodeURIComponent(auth.slice(colon + 1));
    } else {
      username = decodeURIComponent(auth);
    }
  }
  if (!/^[^/\s:]+:\d+$/.test(rest)) return null;
  return { rules: scheme + "://" + rest, username, password };
}

async function applyProxy(sess, proxyRaw) {
  const parsed = parseProxy(proxyRaw);
  if (!parsed) {
    await sess.setProxy({ mode: "direct" });
    return null;
  }
  await sess.setProxy({ proxyRules: parsed.rules, proxyBypassRules: "<local>" });
  return parsed;
}

function sendEvent(id) {
  const entry = views.get(id);
  if (!entry || !mainWindow || mainWindow.isDestroyed()) return;
  const wc = entry.view.webContents;
  mainWindow.webContents.send("ws:event", {
    id,
    url: wc.getURL(),
    title: wc.getTitle(),
    loading: wc.isLoading(),
    canGoBack: wc.canGoBack(),
    canGoForward: wc.canGoForward()
  });
}

function wireViewEvents(id, entry) {
  const wc = entry.view.webContents;
  const push = () => sendEvent(id);
  wc.on("did-start-loading", push);
  wc.on("did-stop-loading", push);
  wc.on("did-navigate", push);
  wc.on("did-navigate-in-page", push);
  wc.on("page-title-updated", push);
  wc.on("did-fail-load", (_e, code, description, _url, isMainFrame) => {
    if (!isMainFrame || code === -3) return; // -3 = aborted (normal on redirects)
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send("ws:event", {
        id, url: wc.getURL(), title: wc.getTitle(), loading: false,
        canGoBack: wc.canGoBack(), canGoForward: wc.canGoForward(),
        error: description + " (" + code + ")"
      });
    }
  });
  /* OAuth / Google sign-in popups load INSIDE the same account view,
     so the login lands in that account's own session. */
  wc.setWindowOpenHandler(({ url }) => {
    if (isHttp(url)) wc.loadURL(url);
    else if (/^(mailto|tel):/i.test(url)) shell.openExternal(url);
    return { action: "deny" };
  });
  wc.on("will-navigate", (event, url) => {
    if (isHttp(url) || url === "about:blank") return;
    event.preventDefault();
    if (/^(mailto|tel):/i.test(url)) shell.openExternal(url);
  });
}

async function ensureView(account) {
  const id = sanitizeId(account.id);
  const url = String(account.url || "");
  const proxy = String(account.proxy || "");
  let entry = views.get(id);
  if (!entry) {
    const view = new WebContentsView({
      webPreferences: {
        partition: partitionFor(id),
        nodeIntegration: false,
        contextIsolation: true,
        sandbox: true
      }
    });
    view.setBackgroundColor("#0a1826");
    entry = { view, url: "", proxy: null, creds: null };
    views.set(id, entry);
    wireViewEvents(id, entry);
  }
  const sess = entry.view.webContents.session;
  const proxyChanged = entry.proxy !== proxy;
  if (proxyChanged) {
    entry.creds = await applyProxy(sess, proxy);
    entry.proxy = proxy;
  }
  const current = entry.view.webContents.getURL();
  const needsLoad = !current || current === "about:blank" || entry.url !== url;
  entry.url = url;
  if (needsLoad && isHttp(url)) {
    entry.view.webContents.loadURL(url);
  } else if (proxyChanged && current && current !== "about:blank") {
    entry.view.webContents.reload();
  }
  return entry;
}

function showOnly(id) {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  for (const [vid, entry] of views) {
    if (vid !== id) {
      try { mainWindow.contentView.removeChildView(entry.view); } catch (e) { /* not attached */ }
    }
  }
  const entry = views.get(id);
  if (entry) {
    try { mainWindow.contentView.addChildView(entry.view); } catch (e) { /* already attached */ }
  }
  visibleId = id;
}
function hideAll() {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  for (const entry of views.values()) {
    try { mainWindow.contentView.removeChildView(entry.view); } catch (e) { /* not attached */ }
  }
  visibleId = "";
}

async function clearSessionFor(id) {
  const clean = sanitizeId(id);
  const sess = session.fromPartition(partitionFor(clean));
  await sess.clearStorageData();
  await sess.clearCache();
  const entry = views.get(clean);
  if (entry && entry.url && isHttp(entry.url)) {
    entry.view.webContents.loadURL(entry.url);
  }
}


/* In-app update: download the Setup EXE to Downloads, then open installer. */
function downloadFile(url, dest, onProgress, redirects) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { "User-Agent": "JisAnPrimeHub-Updater" } }, (res) => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location) {
        res.resume();
        if ((redirects || 0) >= 5) return reject(new Error("Too many redirects"));
        return resolve(downloadFile(res.headers.location, dest, onProgress, (redirects || 0) + 1));
      }
      if (res.statusCode < 200 || res.statusCode >= 300) {
        res.resume();
        return reject(new Error("Download failed: HTTP " + res.statusCode));
      }
      const total = parseInt(res.headers["content-length"] || "0", 10);
      let done = 0;
      const out = fs.createWriteStream(dest);
      res.on("data", (chunk) => {
        done += chunk.length;
        if (onProgress && total > 0) {
          onProgress({ percent: Math.round(done * 100 / total), received: done, total });
        }
      });
      res.pipe(out);
      out.on("finish", () => out.close(() => resolve(dest)));
      out.on("error", reject);
      res.on("error", reject);
    }).on("error", reject);
  });
}

function registerIpc() {
  ipcMain.handle("ws:open", async (_e, account) => {
    if (!account || !sanitizeId(account.id) || !isHttp(account.url)) {
      throw new Error("Invalid account");
    }
    const entry = await ensureView(account);
    showOnly(sanitizeId(account.id));
    sendEvent(sanitizeId(account.id));
    return { ok: true, url: entry.view.webContents.getURL() };
  });
  ipcMain.on("ws:bounds", (_e, id, bounds) => {
    const clean = sanitizeId(id);
    const entry = views.get(clean);
    if (!entry || !bounds) return;
    if (visibleId !== clean) showOnly(clean);
    entry.view.setBounds({
      x: Math.max(0, Math.round(bounds.x || 0)),
      y: Math.max(0, Math.round(bounds.y || 0)),
      width: Math.max(50, Math.round(bounds.width || 50)),
      height: Math.max(50, Math.round(bounds.height || 50))
    });
  });
  ipcMain.on("ws:hide", () => hideAll());
  ipcMain.on("ws:nav", (_e, id, action, url) => {
    const entry = views.get(sanitizeId(id));
    if (!entry) return;
    const wc = entry.view.webContents;
    if (action === "back" && wc.canGoBack()) wc.goBack();
    else if (action === "forward" && wc.canGoForward()) wc.goForward();
    else if (action === "reload") wc.reload();
    else if (action === "home" && isHttp(url)) wc.loadURL(url);
    else if (action === "goto" && isHttp(url)) { entry.url = url; wc.loadURL(url); }
    else if (action === "stop") wc.stop();
  });
  ipcMain.handle("ws:clear-session", async (_e, id) => {
    await clearSessionFor(id);
    return { ok: true };
  });
  ipcMain.handle("ws:clear-all-sessions", async (_e, ids) => {
    const list = Array.isArray(ids) ? ids : [];
    for (const id of list) await clearSessionFor(id);
    return { ok: true, cleared: list.length };
  });
  ipcMain.on("ws:open-external", (_e, url) => {
    if (isHttp(url)) shell.openExternal(url);
  });
  ipcMain.handle("update:download", async (event, payload) => {
    const url = String((payload && payload.url) || "");
    if (!/^https:\/\/github\.com\//i.test(url) && !/^https:\/\/objects\.githubusercontent\.com\//i.test(url)) {
      throw new Error("Invalid update URL");
    }
    const name = path.basename(new URL(url).pathname) || "JisAn-Prime-Hub-Setup.exe";
    const dest = path.join(app.getPath("downloads"), name);
    await downloadFile(url, dest, (p) => {
      if (!event.sender.isDestroyed()) event.sender.send("update:progress", p);
    });
    const err = await shell.openPath(dest);
    if (err) throw new Error(err);
    return { ok: true, path: dest };
  });
}

/* Proxy authentication: answer with the account's proxy credentials. */
app.on("login", (event, webContents, _request, authInfo, callback) => {
  if (!authInfo || !authInfo.isProxy) return;
  for (const entry of views.values()) {
    if (entry.view.webContents.id === webContents.id && entry.creds &&
        (entry.creds.username || entry.creds.password)) {
      event.preventDefault();
      callback(entry.creds.username, entry.creds.password);
      return;
    }
  }
});

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1320,
    height: 860,
    minWidth: 420,
    minHeight: 600,
    title: "JisAn Prime Hub",
    backgroundColor: "#071018",
    icon: path.join(__dirname, "..", "build", "icon.png"),
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true
    }
  });

  mainWindow.loadFile(path.join(__dirname, "..", "index.html"));

  /* Renderer links (Facebook/GitHub/website) open in the system browser;
     the app shell itself never navigates away from index.html. */
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (isHttp(url)) shell.openExternal(url);
    return { action: "deny" };
  });
  mainWindow.webContents.on("will-navigate", (event, url) => {
    if (!url.startsWith("file://")) {
      event.preventDefault();
      if (isHttp(url)) shell.openExternal(url);
    }
  });
  mainWindow.on("closed", () => {
    mainWindow = null;
    views.clear();
    visibleId = "";
  });
}

app.whenReady().then(() => {
  registerIpc();
  createWindow();
  app.on("activate", () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on("window-all-closed", () => {
  if (process.platform !== "darwin") app.quit();
});
