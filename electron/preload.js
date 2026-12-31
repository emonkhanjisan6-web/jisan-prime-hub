/* JisAn Prime Hub v1.1.0 — Developed by Jisan Khan. Preload bridge (only API the renderer gets). */
"use strict";
const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("jisanPrime", {
  isElectron: true,
  platform: process.platform,
  openAccount: (account) => ipcRenderer.invoke("ws:open", account),
  setBounds: (id, bounds) => ipcRenderer.send("ws:bounds", id, bounds),
  hideWorkspace: () => ipcRenderer.send("ws:hide"),
  nav: (id, action, url) => ipcRenderer.send("ws:nav", id, action, url),
  clearSession: (id) => ipcRenderer.invoke("ws:clear-session", id),
  clearAllSessions: (ids) => ipcRenderer.invoke("ws:clear-all-sessions", ids),
  openExternal: (url) => ipcRenderer.send("ws:open-external", url),
  downloadUpdate: (payload) => ipcRenderer.invoke("update:download", payload),
  onUpdateProgress: (cb) => {
    ipcRenderer.on("update:progress", (_event, data) => cb(data));
  },
  onWorkspaceEvent: (cb) => {
    ipcRenderer.on("ws:event", (_event, data) => cb(data));
  }
});
