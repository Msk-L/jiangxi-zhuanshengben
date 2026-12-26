"use strict";
// Stage: embedded script + service worker syntax.
const vm = require("vm");
module.exports = function (ctx) {
  const { ok, index, sw } = ctx;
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
};
