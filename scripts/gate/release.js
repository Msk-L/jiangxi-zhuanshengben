"use strict";
// Stage (release mode only): version.json + root APK + signing assessment.
// Signing assessment: signature must be present and well-formed, the
// canonical field set must match scripts/sign-version.py, the private key
// must not live in the repo, and the workflow must stay compatible with
// the split gate (same entry command, scripts/** trigger paths).
const fs = require("fs");
const path = require("path");
const crypto = require("crypto");
module.exports = function (ctx) {
  const { ok, read, exists, root } = ctx;
  const v = JSON.parse(read("version.json"));
  ok(String(v.versionCode) === String(ctx.versionCode), "version.json versionCode 与 index 一致");
  ok(v.versionName === ctx.versionName, "version.json versionName 与 index 一致");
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
  // --- signing assessment ---
  let sigOk = false;
  try {
    const sig = Buffer.from(String(v.signature || ""), "base64");
    sigOk = sig.length >= 64 && sig.length <= 80 && sig[0] === 0x30; // ECDSA DER
  } catch (e) { sigOk = false; }
  ok(sigOk, "version.json signature 为 ECDSA DER base64（签名评估）");
  const signPy = exists("scripts/sign-version.py") ? read("scripts/sign-version.py") : "";
  ["versionCode", "versionName", "apkUrl", "mirrors", "size", "sha256",
   "notes", "signerSha256"].forEach((f) => {
    ok(signPy.includes('"' + f + '"'), "sign-version.py canonical 字段含 " + f);
    ok(Object.prototype.hasOwnProperty.call(v, f), "version.json 含签名字段 " + f);
  });
  ok(!exists("version-signing-key.pem") && !exists("scripts/version-signing-key.pem"),
    "version 签名私钥不在仓库内");
  const wf = exists(".github/workflows/release.yml") ? read(".github/workflows/release.yml") : "";
  ok(wf.includes("node scripts/quality-gate.js"), "workflow 质量门入口命令不变（拆分兼容）");
  ok(wf.includes('"scripts/**"'), "workflow 触发路径覆盖 scripts/**（拆分兼容）");
};
