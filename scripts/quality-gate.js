"use strict";
const fs = require("fs");
const path = require("path");
const vm = require("vm");
const crypto = require("crypto");

const root = path.join(__dirname, "..");
const releaseMode = process.argv.includes("--release");
let failures = 0;
let checks = 0;
function ok(cond, label) {
  checks++;
  if (cond) console.log("PASS " + label);
  else { failures++; console.log("FAIL " + label); }
}
function read(rel) { return fs.readFileSync(path.join(root, rel), "utf8"); }
function exists(rel) { return fs.existsSync(path.join(root, rel)); }

const index = read("index.html");
const manifest = read("android/AndroidManifest.xml");
const sw = read("sw.js");
const readme = read("README.md");

const codeMatch = index.match(/APP_VERSION_CODE = (\d+)/);
const nameMatch = index.match(/APP_VERSION_NAME="([0-9.]+)"/);
ok(!!codeMatch && !!nameMatch, "index.html 版本号可解析");
const versionCode = codeMatch && codeMatch[1];
const versionName = nameMatch && nameMatch[1];
ok(manifest.includes('android:versionCode="' + versionCode + '"'), "AndroidManifest versionCode 与 index 一致 (" + versionCode + ")");
ok(manifest.includes('android:versionName="' + versionName + '"'), "AndroidManifest versionName 与 index 一致 (" + versionName + ")");
ok(sw.includes("zsb-pwa-v" + versionName), "sw.js 缓存版本与 index 一致");
ok(readme.includes("version-" + versionName + "-"), "README 版本徽章与 index 一致");
ok(readme.includes("版本 " + versionName), "README 下载说明版本与 index 一致");

if (releaseMode) {
  const v = JSON.parse(read("version.json"));
  ok(String(v.versionCode) === String(versionCode), "version.json versionCode 与 index 一致");
  ok(v.versionName === versionName, "version.json versionName 与 index 一致");
  ok(/^[0-9a-f]{64}$/.test(v.sha256 || ""), "version.json sha256 为合法 64 位");
  ok(/^[0-9a-f]{64}$/.test(v.signerSha256 || ""), "version.json signerSha256 为合法 64 位");
  ok(Number(v.size) > 0, "version.json size 大于 0");
  const apkPath = path.join(root, "jiangxi-zhuanshengben.apk");
  if (fs.existsSync(apkPath)) {
    const buf = fs.readFileSync(apkPath);
    const sha = crypto.createHash("sha256").update(buf).digest("hex");
    ok(buf.length === Number(v.size), "根目录 APK 大小与 version.json 一致");
    ok(sha === v.sha256, "根目录 APK SHA256 与 version.json 一致");
  } else {
    ok(false, "根目录 APK 存在（--release 模式）");
  }
}

const scripts = [...index.matchAll(/<script[^>]*>([\s\S]*?)<\/script>/g)].map((m) => m[1]);
ok(scripts.length >= 3, "内嵌脚本数量正常 (" + scripts.length + ")");
scripts.forEach((src, i) => {
  let good = true;
  try { new vm.Script(src); } catch (e) { good = false; console.log("  script " + i + ": " + e.message); }
  ok(good, "内嵌脚本 " + i + " 语法正确");
});
let swGood = true;
try { new vm.Script(sw); } catch (e) { swGood = false; }
ok(swGood, "sw.js 语法正确");

ok(!/\balert\s*\(/.test(index), "无原生 alert");
ok(!/\bconfirm\s*\(/.test(index.replace(/appConfirm/g, "")), "无原生 confirm");
ok(!/\bprompt\s*\(/.test(index.replace(/appPasswordPrompt/g, "")), "无原生 prompt");
ok(!/<select[\s>]/.test(index), "无原生 select");
ok(!/type="date"/.test(index), "无原生 date 输入");
ok(!/[A-Za-z0-9._%+-]+@(qq|gmail|163|126|outlook)\.com/.test(index), "index.html 无个人邮箱残留");
ok(!/KEYSTORE|release\.keystore/.test(index), "index.html 无签名密钥引用");

const size = Buffer.byteLength(index, "utf8");
console.log("INFO index.html 大小 " + size + " 字节");
ok(size < 3.6 * 1024 * 1024, "index.html 体积在预算内 (<3.6MB)");

const iconMain = read("android/res/drawable/ic_launcher.xml");
ok(iconMain.length < 2000 && iconMain.includes("ic_launcher_background"), "主图标为引用式 layer-list（无重复大图）");
ok(!exists("android/res/mipmap-anydpi-v26/ic_launcher.xml"), "无重复的 mipmap 自适应图标定义");
const bgSize = fs.statSync(path.join(root, "android/res/drawable/ic_launcher_background.xml")).size;
console.log("INFO 图标 background 大小 " + bgSize + " 字节");

ok(exists("LICENSE"), "LICENSE 存在");
ok(exists("NOTICE.md"), "NOTICE.md 版权说明存在");
const notice = exists("NOTICE.md") ? read("NOTICE.md") : "";
ok(notice.includes("不在") && notice.includes("MIT"), "NOTICE.md 明确内容不属于 MIT 范围");
ok(readme.includes("NOTICE.md"), "README 链接 NOTICE.md");

["pbkdf2-sha256", "zsb-backup-encrypted", "quarantineRaw", "storageWarn", "undoLastImport", "backupDue", "signerSha256", "自设备份口令（至少 10 位）", "新密码至少 10 位"].forEach((marker) => {
  ok(index.includes(marker), "包含安全/数据保护逻辑: " + marker);
});
const mainJava = read("android/src/com/mskl/jiangxizsb/MainActivity.java");
["verifyApkIdentity", "getPackageArchiveInfo", "certSha256Set", "包名不符", "签名与当前应用不一致"].forEach((marker) => {
  ok(mainJava.includes(marker), "安装前身份校验逻辑: " + marker);
});
ok(notice.includes("限制分发"), "NOTICE.md 词书限制分发说明");
ok(manifest.includes('android:allowBackup="false"'), "allowBackup 已关闭");
ok(manifest.includes('android:usesCleartextTraffic="false"'), "明文流量已关闭");

console.log("\n质量门: " + (checks - failures) + "/" + checks + " 通过" + (releaseMode ? "（release 模式）" : ""));
process.exit(failures ? 1 : 0);
