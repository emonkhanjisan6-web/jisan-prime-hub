# Third-Party Notices — JisAn Prime Hub v1.1.0

JisAn Prime Hub is developed by **Jisan Khan** and licensed under
**GPL-3.0-or-later** (see [LICENSE](LICENSE)). It uses the third-party
components below. Each component remains under its own license; this file
is a notice summary, not a replacement for those licenses.

## sing-box / libbox — GPL-3.0-or-later

- **What:** The VPN tunnel core used by the Android app's Smart Singapore
  Auto VPN (WireGuard, VLESS, VMess, Trojan, Shadowsocks, DNS/routing,
  urltest auto-select/failover), via the `libbox` Android library.
- **By:** SagerNet (sing-box project) — https://github.com/SagerNet/sing-box
- **License:** GNU General Public License version 3 or later
  (GPL-3.0-or-later), including sing-box's additional naming term.
  Full text: https://www.gnu.org/licenses/gpl-3.0.txt
- **Why the whole app is GPL:** Because the Android APK bundles libbox,
  the combined app is distributed under GPL-3.0-or-later and the complete
  corresponding source code is published in this repository:
  https://github.com/emonkhanjisan6-web/jisan-prime-hub

## gomobile (SagerNet fork)

- **What:** Build tool used in CI to compile sing-box/libbox for Android
  (Go → Android AAR). Build-time tool; not a separate runtime component
  shipped as its own library.
- **By:** The Go project / SagerNet fork used by sing-box.
- **License:** BSD-style license of the Go project (see the gomobile
  repository for the exact text).

## Capacitor — MIT

- **What:** Native runtime/bridge for the Android app
  (`@capacitor/core`, `@capacitor/android`, `@capacitor/cli`).
- **By:** Ionic — https://capacitorjs.com
- **License:** MIT License.

## AndroidX — Apache-2.0

- **What:** AndroidX libraries used by the Android app (including
  AndroidX WebKit for per-account WebView profiles).
- **By:** Google / Android Open Source Project.
- **License:** Apache License 2.0 —
  https://www.apache.org/licenses/LICENSE-2.0

## WorkManager (AndroidX) — Apache-2.0

- **What:** AndroidX WorkManager, used for VPN reconnect/persistence
  background work on Android.
- **By:** Google / Android Open Source Project.
- **License:** Apache License 2.0 —
  https://www.apache.org/licenses/LICENSE-2.0

---

Provider names (Proton VPN, VPN Jantit, BBVPN) belong to their respective
owners. JisAn Prime Hub is not affiliated with them; it only imports
configuration files/links that the user creates with their own account.
No provider credentials, servers or nodes are bundled with this app.
