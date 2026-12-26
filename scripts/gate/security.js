"use strict";
// Stage: Android / install-time security posture.
module.exports = function (ctx) {
  const { ok, read, manifest } = ctx;
  const mainJava = read("android/src/com/mskl/jiangxizsb/MainActivity.java");
  ["verifyApkIdentity", "getPackageArchiveInfo", "certSha256Set", "包名不符",
   "签名与当前应用不一致", "openTtsSettings"].forEach((marker) => {
    ok(mainJava.includes(marker), "原生层逻辑: " + marker);
  });
  const notice = ctx.exists("NOTICE.md") ? read("NOTICE.md") : "";
  ok(notice.includes("限制分发"), "NOTICE.md 词书限制分发说明");
  ok(manifest.includes('android:allowBackup="false"'), "allowBackup 已关闭");
  ok(manifest.includes('android:usesCleartextTraffic="false"'), "明文流量已关闭");
};
