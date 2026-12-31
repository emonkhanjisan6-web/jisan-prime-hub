// JisAn Prime Hub — Developed by Jisan Khan
// Injects the native Android isolated-login plugin into the
// Capacitor-generated android/ project (CI only). Fails loudly
// if any anchor is missing so a broken APK is never shipped silently.
import { copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const root = process.cwd();
const pkgDir = join(root, "android/app/src/main/java/com/jisankhan/jisanprimehub");
const srcDir = join(root, "native/android");

function fail(msg) {
  console.error("inject-android-plugin: " + msg);
  process.exit(1);
}
function read(path) {
  if (!existsSync(path)) fail("missing file: " + path);
  return readFileSync(path, "utf8");
}

/* 1) Copy plugin Java sources */
mkdirSync(pkgDir, { recursive: true });
for (const file of ["JisAnWebViewPlugin.java", "JisAnWebViewActivity.java"]) {
  const from = join(srcDir, file);
  if (!existsSync(from)) fail("missing plugin source: " + from);
  copyFileSync(from, join(pkgDir, file));
  console.log("copied " + file);
}

/* 2) Register plugin in MainActivity */
const mainActivityPath = join(pkgDir, "MainActivity.java");
let main = read(mainActivityPath);
if (!main.includes("JisAnWebViewPlugin")) {
  if (!main.includes("import android.os.Bundle;")) {
    main = main.replace(
      /(package\s+[\w.]+;)/,
      "$1\n\nimport android.os.Bundle;"
    );
  }
  if (/void\s+onCreate\s*\(/.test(main)) {
    if (!/registerPlugin\s*\(\s*JisAnWebViewPlugin\.class\s*\)/.test(main)) {
      if (main.includes("super.onCreate")) {
        main = main.replace(
          /super\.onCreate/,
          "registerPlugin(JisAnWebViewPlugin.class);\n        super.onCreate"
        );
      } else {
        fail("MainActivity onCreate has no super.onCreate anchor");
      }
    }
  } else {
    const classAnchor = main.match(
      /public\s+class\s+MainActivity\s+extends\s+BridgeActivity\s*\{/
    );
    if (!classAnchor) fail("MainActivity class anchor not found");
    main = main.replace(
      classAnchor[0],
      classAnchor[0] +
        "\n    @Override\n" +
        "    public void onCreate(Bundle savedInstanceState) {\n" +
        "        registerPlugin(JisAnWebViewPlugin.class);\n" +
        "        super.onCreate(savedInstanceState);\n" +
        "    }\n"
    );
  }
  writeFileSync(mainActivityPath, main);
  console.log("MainActivity: JisAnWebViewPlugin registered");
} else {
  console.log("MainActivity: plugin already registered");
}

/* 3) AndroidX WebKit dependency */
const gradlePath = join(root, "android/app/build.gradle");
let gradle = read(gradlePath);
const webkitDep = 'implementation "androidx.webkit:webkit:1.12.1"';
if (!gradle.includes("androidx.webkit:webkit")) {
  if (!/dependencies\s*\{/.test(gradle)) fail("build.gradle dependencies anchor not found");
  gradle = gradle.replace(/dependencies\s*\{/, "dependencies {\n    " + webkitDep);
  writeFileSync(gradlePath, gradle);
  console.log("build.gradle: androidx.webkit dependency added");
} else {
  console.log("build.gradle: androidx.webkit already present");
}

/* 4) Declare the workspace Activity in AndroidManifest */
const manifestPath = join(root, "android/app/src/main/AndroidManifest.xml");
let manifest = read(manifestPath);
if (!manifest.includes("JisAnWebViewActivity")) {
  if (!manifest.includes("</application>")) {
    fail("AndroidManifest </application> anchor not found");
  }
  const activity =
    '        <activity\n' +
    '            android:name=".JisAnWebViewActivity"\n' +
    '            android:exported="false"\n' +
    '            android:configChanges="orientation|screenSize|keyboardHidden|smallestScreenSize|screenLayout|uiMode"\n' +
    '            android:windowSoftInputMode="adjustResize" />\n';
  manifest = manifest.replace("</application>", activity + "    </application>");
  writeFileSync(manifestPath, manifest);
  console.log("AndroidManifest: JisAnWebViewActivity declared");
} else {
  console.log("AndroidManifest: activity already declared");
}

/* 5) In-app update: install permission + FileProvider for the APK */
manifest = read(manifestPath);
let manifestChanged = false;
if (!manifest.includes("REQUEST_INSTALL_PACKAGES")) {
  if (!manifest.includes("<application")) {
    fail("AndroidManifest <application anchor not found");
  }
  manifest = manifest.replace(
    /<application/,
    '<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />\n    <application'
  );
  manifestChanged = true;
  console.log("AndroidManifest: REQUEST_INSTALL_PACKAGES added");
} else {
  console.log("AndroidManifest: install permission already present");
}
if (!manifest.includes(".fileprovider")) {
  if (!manifest.includes("</application>")) {
    fail("AndroidManifest </application> anchor not found");
  }
  const provider =
    '        <provider\n' +
    '            android:name="androidx.core.content.FileProvider"\n' +
    '            android:authorities="${applicationId}.fileprovider"\n' +
    '            android:exported="false"\n' +
    '            android:grantUriPermissions="true">\n' +
    '            <meta-data\n' +
    '                android:name="android.support.FILE_PROVIDER_PATHS"\n' +
    '                android:resource="@xml/file_paths" />\n' +
    '        </provider>\n';
  manifest = manifest.replace("</application>", provider + "    </application>");
  manifestChanged = true;
  console.log("AndroidManifest: FileProvider declared");
} else {
  console.log("AndroidManifest: FileProvider already declared");
}
if (manifestChanged) writeFileSync(manifestPath, manifest);

const xmlDir = join(root, "android/app/src/main/res/xml");
mkdirSync(xmlDir, { recursive: true });
const filePathsPath = join(xmlDir, "file_paths.xml");
const filePaths =
  '<?xml version="1.0" encoding="utf-8"?>\n' +
  "<paths>\n" +
  '    <cache-path name="updates" path="updates/" />\n' +
  '    <files-path name="updates_files" path="updates/" />\n' +
  "</paths>\n";
if (!existsSync(filePathsPath) || readFileSync(filePathsPath, "utf8") !== filePaths) {
  writeFileSync(filePathsPath, filePaths);
  console.log("res/xml/file_paths.xml written");
} else {
  console.log("res/xml/file_paths.xml already present");
}

/* 6) versionCode/versionName from package.json version.
   versionCode = major*10000 + minor*100 + patch (1.0.3 -> 10003),
   so it increases every release and Android accepts in-app updates. */
const pkg = JSON.parse(read(join(root, "package.json")));
const version = String(pkg.version || "");
const parts = version.split(".").map((n) => parseInt(n, 10));
if (parts.length !== 3 || parts.some((n) => Number.isNaN(n))) {
  fail("package.json version is not x.y.z: " + version);
}
const versionCode = parts[0] * 10000 + parts[1] * 100 + parts[2];
gradle = read(gradlePath);
if (!/versionCode\s+\d+/.test(gradle)) fail("build.gradle versionCode anchor not found");
if (!/versionName\s+"[^"]*"/.test(gradle)) fail("build.gradle versionName anchor not found");
const gradleVersioned = gradle
  .replace(/versionCode\s+\d+/, "versionCode " + versionCode)
  .replace(/versionName\s+"[^"]*"/, 'versionName "' + version + '"');
if (gradleVersioned !== gradle) {
  writeFileSync(gradlePath, gradleVersioned);
  console.log("build.gradle: versionCode " + versionCode + ", versionName " + version);
} else {
  console.log("build.gradle: versionCode/versionName already " + versionCode + "/" + version);
}

/* 7) Smart VPN (sing-box libbox): copy vpn sources, register plugin,
   gradle deps (libbox.aar built in CI + WorkManager), manifest
   service/receiver/permissions. Fails loudly if libbox.aar missing
   so an APK without a tunnel core is never shipped silently. */
const vpnSrcDir = join(srcDir, "vpn");
const vpnPkgDir = join(pkgDir, "vpn");
const vpnFiles = [
  "ConfigStore.java",
  "Parsers.java",
  "SingBoxConfig.java",
  "HealthChecker.java",
  "VpnManager.java",
  "JisAnVpnService.java",
  "JisAnVpnPlugin.java",
  "BootReceiver.java",
  "VpnRetryWorker.java",
];
mkdirSync(vpnPkgDir, { recursive: true });
for (const file of vpnFiles) {
  const from = join(vpnSrcDir, file);
  if (!existsSync(from)) fail("missing VPN source: " + from);
  copyFileSync(from, join(vpnPkgDir, file));
  console.log("copied vpn/" + file);
}

main = read(mainActivityPath);
if (!main.includes("JisAnVpnPlugin")) {
  if (!main.includes("import com.jisankhan.jisanprimehub.vpn.JisAnVpnPlugin;")) {
    main = main.replace(
      /(package\s+[\w.]+;)/,
      "$1\n\nimport com.jisankhan.jisanprimehub.vpn.JisAnVpnPlugin;"
    );
  }
  if (!main.includes("super.onCreate")) {
    fail("MainActivity super.onCreate anchor not found for JisAnVpnPlugin");
  }
  main = main.replace(
    /super\.onCreate/,
    "registerPlugin(JisAnVpnPlugin.class);\n        super.onCreate"
  );
  writeFileSync(mainActivityPath, main);
  console.log("MainActivity: JisAnVpnPlugin registered");
} else {
  console.log("MainActivity: JisAnVpnPlugin already registered");
}

const libboxAar = join(root, "android/app/libs/libbox.aar");
if (!existsSync(libboxAar)) {
  fail("android/app/libs/libbox.aar missing — build sing-box libbox in CI first");
}
gradle = read(gradlePath);
let gradleChanged = false;
if (!gradle.includes("libbox.aar")) {
  if (!/dependencies\s*\{/.test(gradle)) fail("build.gradle dependencies anchor not found");
  gradle = gradle.replace(
    /dependencies\s*\{/,
    "dependencies {\n    implementation files('libs/libbox.aar')"
  );
  gradleChanged = true;
  console.log("build.gradle: libbox.aar dependency added");
}
if (!gradle.includes("androidx.work:work-runtime")) {
  gradle = gradle.replace(
    /dependencies\s*\{/,
    'dependencies {\n    implementation "androidx.work:work-runtime:2.10.0"'
  );
  gradleChanged = true;
  console.log("build.gradle: work-runtime dependency added");
}
if (!gradle.includes("abiFilters")) {
  if (!/defaultConfig\s*\{/.test(gradle)) fail("build.gradle defaultConfig anchor not found");
  gradle = gradle.replace(
    /defaultConfig\s*\{/,
    'defaultConfig {\n        ndk {\n            abiFilters "arm64-v8a", "armeabi-v7a", "x86_64"\n        }'
  );
  gradleChanged = true;
  console.log("build.gradle: abiFilters added (arm64-v8a, armeabi-v7a, x86_64)");
}
if (gradleChanged) writeFileSync(gradlePath, gradle);

manifest = read(manifestPath);
manifestChanged = false;
const vpnPermissions = [
  "android.permission.INTERNET",
  "android.permission.ACCESS_NETWORK_STATE",
  "android.permission.CHANGE_NETWORK_STATE",
  "android.permission.FOREGROUND_SERVICE",
  "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
  "android.permission.POST_NOTIFICATIONS",
  "android.permission.RECEIVE_BOOT_COMPLETED",
  "android.permission.WAKE_LOCK",
];
for (const permission of vpnPermissions) {
  if (!manifest.includes(permission)) {
    if (!manifest.includes("<application")) {
      fail("AndroidManifest <application anchor not found");
    }
    manifest = manifest.replace(
      /<application/,
      '<uses-permission android:name="' + permission + '" />\n    <application'
    );
    manifestChanged = true;
    console.log("AndroidManifest: " + permission + " added");
  }
}
if (!manifest.includes("JisAnVpnService")) {
  if (!manifest.includes("</application>")) {
    fail("AndroidManifest </application> anchor not found");
  }
  const vpnService =
    '        <service\n' +
    '            android:name=".vpn.JisAnVpnService"\n' +
    '            android:exported="true"\n' +
    '            android:permission="android.permission.BIND_VPN_SERVICE"\n' +
    '            android:foregroundServiceType="specialUse">\n' +
    '            <intent-filter>\n' +
    '                <action android:name="android.net.VpnService" />\n' +
    '            </intent-filter>\n' +
    '            <property\n' +
    '                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"\n' +
    '                android:value="vpn" />\n' +
    '        </service>\n' +
    '        <receiver\n' +
    '            android:name=".vpn.BootReceiver"\n' +
    '            android:exported="true">\n' +
    '            <intent-filter>\n' +
    '                <action android:name="android.intent.action.BOOT_COMPLETED" />\n' +
    '                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />\n' +
    '            </intent-filter>\n' +
    '        </receiver>\n';
  manifest = manifest.replace("</application>", vpnService + "    </application>");
  manifestChanged = true;
  console.log("AndroidManifest: JisAnVpnService + BootReceiver declared");
} else {
  console.log("AndroidManifest: VPN service already declared");
}
if (manifestChanged) writeFileSync(manifestPath, manifest);

/* 8) Status-bar / edge-to-edge fix (Android 15, targetSdk 35).
   Root cause: Capacitor 7 defaults adjustMarginsForEdgeToEdge to
   "disable", so the WebView drew under the status bar. The config now
   sets "force" (WebView sits inside system bars/cutout; CSS env()
   reports 0 on Android, so web safe-area padding never doubles).
   Here we only paint the bars/window in the app background colour
   (#050914) with light icons, so no white strip shows behind them.
   No manual inset padding in MainActivity — that would double-apply
   on top of Capacitor's margin adjustment. */
main = read(mainActivityPath);
if (!main.includes("jisanApplySystemBars")) {
  const imports =
    "import android.graphics.Color;\n" +
    "import android.graphics.drawable.ColorDrawable;\n" +
    "import android.view.Window;\n" +
    "import androidx.core.view.WindowCompat;\n" +
    "import androidx.core.view.WindowInsetsControllerCompat;\n";
  if (!/(package\s+[\w.]+;)/.test(main)) {
    fail("MainActivity package anchor not found for system bars");
  }
  main = main.replace(/(package\s+[\w.]+;)/, "$1\n\n" + imports);
  if (!main.includes("super.onCreate(savedInstanceState);")) {
    fail("MainActivity super.onCreate(savedInstanceState); anchor not found");
  }
  main = main.replace(
    "super.onCreate(savedInstanceState);",
    "super.onCreate(savedInstanceState);\n        jisanApplySystemBars();"
  );
  const method =
    "\n    // JisAn Prime Hub: status/navigation bars match the app\n" +
    "    // background with light icons. Insets themselves are handled\n" +
    "    // by Capacitor adjustMarginsForEdgeToEdge=\"force\" (config),\n" +
    "    // so the header never sits under the status bar.\n" +
    "    private void jisanApplySystemBars() {\n" +
    "        Window window = getWindow();\n" +
    "        int bg = Color.parseColor(\"#050914\");\n" +
    "        window.setBackgroundDrawable(new ColorDrawable(bg));\n" +
    "        window.setStatusBarColor(bg);\n" +
    "        window.setNavigationBarColor(bg);\n" +
    "        WindowInsetsControllerCompat bars =\n" +
    "                WindowCompat.getInsetsController(window, window.getDecorView());\n" +
    "        bars.setAppearanceLightStatusBars(false);\n" +
    "        bars.setAppearanceLightNavigationBars(false);\n" +
    "    }\n";
  const lastBrace = main.lastIndexOf("}");
  if (lastBrace < 0) fail("MainActivity closing brace not found");
  main = main.slice(0, lastBrace) + method + main.slice(lastBrace);
  writeFileSync(mainActivityPath, main);
  console.log("MainActivity: system bars painted #050914, light icons");
} else {
  console.log("MainActivity: system bars already applied");
}

/* Window background in the theme too, so the area behind the bars is
   app-coloured from the first frame (before MainActivity runs). */
const stylesPath = join(root, "android/app/src/main/res/values/styles.xml");
if (existsSync(stylesPath)) {
  let styles = readFileSync(stylesPath, "utf8");
  if (!styles.includes("jisanWindowBackground")) {
    const appTheme = styles.match(
      /(<style\s+name="AppTheme"(?:\s+parent="[^"]*")?\s*>)([\s\S]*?)(<\/style>)/
    );
    if (!appTheme) fail("styles.xml AppTheme anchor not found");
    const items =
      "\n        <!-- jisanWindowBackground: edge-to-edge bar area -->" +
      '\n        <item name="android:windowBackground">#050914</item>' +
      '\n        <item name="android:statusBarColor">#050914</item>' +
      '\n        <item name="android:navigationBarColor">#050914</item>' +
      '\n        <item name="android:windowLightStatusBar">false</item>' +
      '\n        <item name="android:windowLightNavigationBar">false</item>';
    styles = styles.replace(
      appTheme[0],
      appTheme[1] + appTheme[2] + items + "\n    " + appTheme[3]
    );
    writeFileSync(stylesPath, styles);
    console.log("styles.xml: AppTheme window/status/nav background #050914");
  } else {
    console.log("styles.xml: window background already set");
  }
} else {
  console.log("styles.xml: not present, skipped (MainActivity paints bars)");
}

console.log("inject-android-plugin: done");
