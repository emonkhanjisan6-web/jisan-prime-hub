# JisAn Prime Hub — Smart Singapore Multi-Provider Auto VPN: Research + Architecture Plan

Date: 2026-12-31 · Status: PLAN ONLY (no implementation yet) · Branding: Jisan Khan / @emonkhanjisan6

## 0. Honest headline (read first)

A real VPN needs **real servers + real credentials/configs**. No provider below offers an
official SDK/API that lets a third-party app embed their free service. Scraping their apps,
extracting their server credentials, or hardcoding free nodes = fake/unauthorized and will
break. The honest production design is a **config-import multi-provider system**:

- The app ships a real tunnel core (sing-box) + provider cards with guided setup.
- The user adds their own config/subscription once per provider (Proton WireGuard .conf,
  VPN Jantit VLESS/WireGuard/OpenVPN account, any Clash/v2ray subscription, manual node).
- Smart Auto then health-checks, picks the best **Singapore** server, fails over, reconnects,
  and persists — exactly as specified, with no fake IP/status.

One-tap "no config at all" Singapore VPN is only possible with (a) John's own VPS in
Singapore running WireGuard/sing-box (recommended long-term, ~$5/mo, full control), or
(b) a paid VPN SDK partnership. Free public nodes (e.g. vpnsingapore.github.io) can be an
optional, clearly-labelled "Free nodes (unreliable)" subscription source — never the default
promise, never for logins.

## 1. Provider research

| Provider | Official SDK/API for 3rd-party embedding? | User-downloadable config? | Free Singapore? | Account needed | Expiry / limits | Verdict |
|---|---|---|---|---|---|---|
| **Proton VPN** | No public embedding SDK/API. Account API is SRP+2FA+captcha, not automatable, must never collect password. | **Yes — official**: account.protonvpn.com → Downloads → WireGuard configuration → Create → Download `.conf`, explicitly "for third-party WireGuard clients". Also OpenVPN configs. | **Yes** — free plan includes Singapore among ~10 free countries, 1 device, no data cap (per Proton docs/community checks Dec 2026). | Yes, free Proton account. | Config static until user revokes key; 1 simultaneous device on free. | **PRIMARY provider.** Guided import of `.conf`; sing-box WireGuard outbound. Most reliable free SG option. |
| **VPN Jantit** | No SDK/API. Website account creation (captcha) only — do not automate/scrape. | **Yes**: free OpenVPN `.ovpn` download, WireGuard (QR/config), V2Ray VMess/VLESS/Trojan, Xray VLESS Reality, SSH, L2TP. Singapore: many servers (sg2/sg3/sg8/sg10/sg11…). | **Yes** — free SG servers, unlimited bandwidth. | Free account per server (choose username/password, captcha). Premium ~$1/30d, up to 360d. | Free account active **up to 7 days**, daily reset 22:00 GMT+7, max 2 logins. Must re-create weekly. | **BACKUP provider.** Import VLESS/WireGuard via sing-box (preferred) or `.ovpn` (needs OpenVPN core — see §2). Warn user about 7-day expiry; app detects auth failure and prompts re-create. |
| **BBVPN** | **No.** Closed free app (ads), no SDK/API, no config export, no subscription link ("no config file, no subscription link — just tap Connect"). Servers incl. Singapore, VLESS+Xray / AmneziaWG internally. | No. | In their own app only. | No signup in their app. | — | **CANNOT integrate.** Do not extract credentials/servers from their APK (unauthorized, breaks, unsafe). Offer only: "Open BBVPN app" deep-link card if installed, clearly separate. Not part of Auto failover. |
| **PopVPN** | **No.** Official FAQ (popvpn.app/support, checked 2026-12-31): connects exclusively through official native apps; no static WireGuard (.conf), OpenVPN (.ovpn) or AmneziaWG configs, no raw endpoints, no SDK/API. Manual config only 'under consideration', no date. | No. | Singapore VIP region exists (Premium); free Starter mobile-only, 1 device, ads, limited locations. Premium $4.99/mo or $29.99/yr, 5 devices. | Email account. | Free tier no expiry; promo Premium periods expire to free tier. | **CANNOT integrate** (same as BBVPN). Info-only card with link to popvpn.app/download, excluded from Auto. Do not extract servers/credentials from their APK (com.popvpn). |
| Free public subscriptions (vpnsingapore.github.io etc.) | N/A — public Clash YAML / v2ray links scraped from internet. | Yes, subscription URL import. | Mixed countries incl. sometimes SG; many nodes dead. | No. | Rotates, unreliable, unknown operators. | Optional "Free nodes" provider, off by default, strong warning, Singapore-only filter, health-check before use. Never embed node credentials in repo. |
| Own Singapore VPS (WireGuard/sing-box server) | Full control. | Generate configs ourselves. | N/A (paid VPS). | John's VPS. | As long as VPS paid. | **Best long-term**: true one-tap Smart Auto, stable SG IP. Phase 2 option. |
| Other free (Windscribe, Privado, Atlas free tiers etc.) | Generally no embedding SDK; some give WireGuard/OpenVPN configs on paid/free with caps, SG often paid-only. | Varies. | Rarely free SG. | Yes. | Data caps. | Covered automatically by generic WireGuard/OpenVPN/subscription import — no special code. |

Sources: Proton support "How to download WireGuard configuration files"
(https://protonvpn.com/support/wireguard-configurations); VPN Jantit free Singapore pages
(https://www.vpnjantit.com/free-vpn?server=Singapore,
https://www.vpnjantit.com/free-openvpn-singapore); BBVPN Play listing/site
(https://bbvpn.net/) stating no config/subscription.

## 2. Tunnel core comparison (Capacitor Android, GitHub Actions build)

| Core | Protocols | Subscription nodes (Clash/v2ray) | WireGuard .conf | OpenVPN .ovpn | License | CI integration | Size |
|---|---|---|---|---|---|---|---|
| **sing-box libbox** ⭐ | VLESS, VMess, Trojan, Shadowsocks, Hysteria2, TUIC, WireGuard endpoint, SOCKS/HTTP, DNS/routing rules, urltest auto-select | **Yes** (parse Clash YAML + share links → sing-box outbounds; built-in `urltest` = auto latency/failover) | Yes (convert to endpoint) | **No** | **GPL-3.0-or-later** (+ naming term). Shipping it ⇒ app distributed under GPL, publish complete corresponding source + notices. Repo is already public; LICENSE must change MIT→GPL-3.0 for Android build, keep notices. | No official Maven AAR. Build in CI: Go + SagerNet gomobile fork + NDK 28, `go run ./cmd/internal/build_libbox -target android` → `libbox.aar` (~85–93 MB all-ABI; arm64-only much smaller). Cache AAR in Actions cache keyed by sing-box version. Pin version + verify. Alternative: download prebuilt AAR from a pinned release with SHA-256 (supply-chain risk; building ourselves preferred). | Large — acceptable per John. Ship arm64-v8a + armeabi-v7a (+x86_64 for emulator testing). |
| WireGuard tunnel lib `com.wireguard.android:tunnel` | WireGuard only | No | **Yes, native parser** | No | Apache-2.0 (libwg-go MIT; bundled wg tools GPL-2 but GoBackend path fine; include notices) | **Easiest**: Maven Central dependency, manifest merges VpnService, `GoBackend.setState()`. Needs coreLibraryDesugaring. | Small (~few MB) |
| ics-openvpn (OpenVPN for Android) | OpenVPN only | No | No | **Yes** | **GPL-2.0**; including any part = derivative work; non-GPL needs author's license | No clean Maven library; fork/embed source + native build (CMake/NDK, OpenSSL). Heavy maintenance. AIDL remote-control of installed app is Apache-2.0 but requires user install OpenVPN for Android separately. | Medium |

**Recommendation:** **sing-box libbox as the single core** (covers Proton WireGuard, Jantit
VLESS/WireGuard, subscriptions, manual nodes, urltest failover, DNS control, per-app routing
via TUN options). Accept GPL-3.0 for the app (public repo already; update LICENSE + in-app
notices; do not claim MIT for combined APK). OpenVPN `.ovpn` support: Phase 2 optional —
either guide Jantit users to VLESS/WireGuard (same account system) or add ics-openvpn later
(GPL-2/3 compatibility + native build cost). Do NOT ship three cores in v1.

Kill switch / leaks with sing-box + Android:
- TUN inbound captures all traffic (0.0.0.0/0 + ::/0 routes) ⇒ DNS forced through tunnel
  (sing-box DNS module, fake-ip or remote DoH via outbound), IPv6 either tunnelled or
  blocked (route ::/0 into TUN and reject if outbound has no v6) — no v6 leak.
- App-level kill switch: keep TUN established with `block` outbound while reconnecting/
  failing over (traffic blackholed, not leaked). True OS lockdown = Android Always-on VPN +
  "Block connections without VPN" — user must enable in system Settings; app deep-links and
  explains (cannot enable programmatically). Same for Always-on (boot start by OS).
- Per-app: VpnService.Builder addAllowed/DisallowedApplication from settings (split tunnel);
  note lockdown mode breaks excluded apps (system behaviour, document it).

Persistence (PART 3), honestly:
- Foreground service (type systemExempted/specialUse as applicable) + notification with
  status + Stop; START_STICKY; `onRevoke` handling; NetworkCallback for Wi-Fi/mobile switch
  → rebind/reconnect; WorkManager/exact retry with backoff when core dies; boot receiver
  (RECEIVE_BOOT_COMPLETED) restarts if Persistent ON and consent already granted; guide user
  to Always-on + battery Unrestricted (OEM killers are the #1 cause of drops).
- Recent-apps swipe: FGS keeps running; some OEMs kill anyway — detect on reopen, restore.
- No 100% uptime promise; status always from real core state + real public-IP check
  (through tunnel, e.g. ipify/Cloudflare trace; country via IP lookup, cached, labelled).

## 3. Recommended architecture (modular providers)

```
index.html (existing UI, unchanged features)
 └─ Smart Singapore Auto VPN section (new, premium dark design, compact)
     ├─ Master ON/OFF, status, provider, public IP, country, latency, duration
     ├─ Toggles: Auto select, Persistent, Auto-reconnect, Failover, Singapore-only, Kill switch
     └─ Provider cards: Proton (WG import) · VPN Jantit (VLESS/WG import) ·
        Subscription (Clash/v2ray URL) · Manual node · Free nodes (optional, warned) ·
        BBVPN + PopVPN (info-only, not in Auto)
Capacitor plugin: JisAnVpnPlugin (Java)  — bridge only, no logic duplication
 └─ VpnManager (state machine: OFF/CONNECTING/CONNECTED/RECONNECTING/FAILOVER/ERROR)
     ├─ ProviderRegistry (modular: each provider = list of ServerProfile)
     ├─ HealthChecker (TCP/TLS latency + sing-box urltest; stability score = success
     │   history + latency, not speed only; Singapore-only filter)
     ├─ ConfigStore (EncryptedSharedPreferences / Android Keystore AES-GCM;
     │   configs & private keys never in localStorage, never logged, never in backup
     │   export unless encrypted with user password)
     └─ SingBoxEngine (generates sing-box JSON: TUN inbound, DNS, route, outbounds,
         urltest/selector; starts/stops libbox)
JisAnVpnService extends VpnService (own service; openTun fd → libbox, protect() sockets,
 foreground notification, boot/always-on entry, kill-switch blackhole mode)
```

ServerProfile model: `{id, providerId, name, country, protocol, outboundJson (encrypted),
lastOk, lastLatency, failCount, enabled, expiresAt?}`. Auto mode: filter enabled +
(Singapore-only ⇒ country=SG verified by exit-IP check after connect; if exit ≠ SG and
SG-only ON ⇒ disconnect, mark bad, try next; never silently switch country — if no SG
server works, show "Singapore Server বর্তমানে Unavailable" exactly as specified).

Conflict with per-account proxy (PART 9): device VPN ON ⇒ all app traffic incl. WebViews
already goes through tunnel; per-account proxy still applies inside account WebView on top
(proxy-over-VPN) — warn if both set; never break cookies/sessions (VPN is below WebView).
Existing features untouched: new native code is additive; index.html changes are a new
section + plugin calls with graceful "Android app only" state on web/PC.

## 4. Implementation steps in this repo

1. `native/android/vpn/` — JisAnVpnService.java, JisAnVpnPlugin.java, VpnManager.java,
   ConfigStore.java, HealthChecker.java, SingBoxConfigBuilder.java, BootReceiver.java,
   parsers (WireGuard .conf, share links vless/vmess/trojan/ss/hysteria2, Clash YAML subset).
2. `scripts/inject-android-plugin.mjs` — copy vpn sources, patch AndroidManifest
   (VpnService BIND_VPN_SERVICE + intent-filter, FGS + notification + boot permissions,
   foregroundServiceType), add `implementation files('libs/libbox.aar')`, desugaring if
   needed, abiFilters, versionCode (existing logic).
3. `.github/workflows/build-release.yml` — Android job: setup Go (pinned), NDK 28,
   clone sing-box pinned tag, gomobile (SagerNet fork) build libbox.aar (cache it),
   place in android/app/libs/, then existing cap sync + inject + assembleDebug
   (fixed signing keystore secret already in place). APK grows to ~40–90 MB — fine.
   Also produce release APK artifact in addition to debug if John wants both (PART 13);
   same fixed key so in-app update keeps working.
4. `index.html` — Smart Singapore Auto VPN UI section + provider management sheets
   (import file/paste/QR where feasible), guided setup text in easy Bangla for Proton
   (create free account → download SG .conf → import) and Jantit (create free SG account
   → copy VLESS link → paste; 7-day expiry warning), status polling from plugin,
   Always-on/lockdown/battery deep-links. No fake buttons: every control wired or hidden
   on unsupported platform.
5. License/notices: switch repo LICENSE to GPL-3.0-or-later (or dual-note: web/PC MIT,
   Android APK GPL due to libbox — get John's OK), THIRD_PARTY_NOTICES, in-app About.
6. Docs: README VPN section (setup, limitations), testing report file per release.

## 5. Risks / limitations (state to John plainly)

- BBVPN and PopVPN cannot be embedded (both closed, no config/SDK; PopVPN official FAQ confirms). Proton/Jantit need one-time manual config import (captcha/
  account) — no legal way around it; after import, Auto is one-tap.
- Jantit free accounts expire ≤7 days → failover to Proton covers it; app prompts renewal.
- Free nodes unreliable/unsafe for logins; off by default.
- GPL: APK + source must stay public under GPL-3.0 (repo already public).
- OEM battery killers + Android background limits can still drop VPN; Always-on +
  Unrestricted battery guidance mitigates, never guarantees.
- Only one VPN at a time on Android; another VPN app will revoke ours (handle + inform).
- Play Store (if ever): VPN declaration + FGS declaration required; sideload unaffected.
- sing-box CI build adds ~5–15 min + cache; pin versions to avoid breakage.

## 6. Testing plan (no physical device here)

- CI: libbox build, assembleDebug/Release compile, unit tests for parsers
  (.conf/share-link/Clash fixtures with fake credentials), config-builder golden JSON,
  state-machine tests with fake engine, lint.
- Emulator (CI x86_64 AAR): VpnService consent flow, TUN establish, kill-switch blackhole,
  boot receiver — limited value for real exit-IP; label as such.
- John device test (checklist in Bangla): import Proton SG .conf → connect → IP shows
  Singapore; Jantit VLESS import; Auto failover (disable primary); app close/reopen;
  screen off/on; Wi-Fi↔mobile; restart phone; DNS leak site; kill switch (stop server);
  existing account login/WebView/proxy still work; battery overnight.
- Never declare "working" until John's device test passes (PART 12/13).

## 7. Decisions needed from John before implementation

1. OK with GPL-3.0 license change for Android app (required by sing-box)?
2. Proton free account + Jantit free account: he creates, imports config (guided), or
   wants own Singapore VPS later for true zero-setup?
3. Free public nodes provider included (off by default, warned) or excluded?
4. OpenVPN .ovpn support in v1 (extra core, GPL, size) or VLESS/WireGuard only?
