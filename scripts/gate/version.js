"use strict";
// Stage: version consistency across index / manifest / sw / README.
module.exports = function (ctx) {
  const { ok, index, manifest, sw, readme } = ctx;
  const codeMatch = index.match(/APP_VERSION_CODE = (\d+)/);
  const nameMatch = index.match(/APP_VERSION_NAME="([0-9.]+)"/);
  ok(!!codeMatch && !!nameMatch, "index.html 版本号可解析");
  ctx.versionCode = codeMatch && codeMatch[1];
  ctx.versionName = nameMatch && nameMatch[1];
  ok(manifest.includes('android:versionCode="' + ctx.versionCode + '"'),
    "AndroidManifest versionCode 与 index 一致 (" + ctx.versionCode + ")");
  ok(manifest.includes('android:versionName="' + ctx.versionName + '"'),
    "AndroidManifest versionName 与 index 一致 (" + ctx.versionName + ")");
  ok(sw.includes("zsb-pwa-v" + ctx.versionName), "sw.js 缓存版本与 index 一致");
  ok(readme.includes("version-" + ctx.versionName + "-"), "README 版本徽章与 index 一致");
  ok(readme.includes("版本 " + ctx.versionName), "README 下载说明版本与 index 一致");
};
