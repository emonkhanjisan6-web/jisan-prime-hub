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

console.log("inject-android-plugin: done");
