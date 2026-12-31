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

console.log("inject-android-plugin: done");
