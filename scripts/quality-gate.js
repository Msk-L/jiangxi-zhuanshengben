"use strict";
/* Quality gate orchestrator (split into stages under scripts/gate/).
   Usage:
     node scripts/quality-gate.js              # all non-release stages
     node scripts/quality-gate.js --release    # + release/signing stage
     node scripts/quality-gate.js --stage=content,version
   The entry command is unchanged so .github/workflows/release.yml and
   local habits keep working; stages can also run independently. */
const fs = require("fs");
const path = require("path");

const root = path.join(__dirname, "..");
const releaseMode = process.argv.includes("--release");
const stageArg = process.argv.find((a) => a.startsWith("--stage="));
const ALL = ["version", "syntax", "content", "security"];
let stages = stageArg ? stageArg.slice("--stage=".length).split(",").filter(Boolean) : ALL.slice();
if (releaseMode && !stages.includes("release")) stages.push("release");
const known = ALL.concat(["release"]);
const unknown = stages.filter((s) => !known.includes(s));
if (unknown.length) {
  console.log("FAIL 未知质量门阶段: " + unknown.join(",") + "（可选 " + known.join("/") + "）");
  process.exit(1);
}
// version stage always runs first: later stages need versionCode/versionName.
stages.sort((a, b) => known.indexOf(a) - known.indexOf(b));
if (!stages.includes("version")) stages.unshift("version");

let failures = 0;
let checks = 0;
function ok(cond, label) {
  checks++;
  if (cond) console.log("PASS " + label);
  else { failures++; console.log("FAIL " + label); }
}
function read(rel) { return fs.readFileSync(path.join(root, rel), "utf8"); }
function exists(rel) { return fs.existsSync(path.join(root, rel)); }

const ctx = {
  root, ok, read, exists, releaseMode,
  index: read("index.html"),
  manifest: read("android/AndroidManifest.xml"),
  sw: read("sw.js"),
  readme: read("README.md"),
  versionCode: null, versionName: null,
};
for (const stage of stages) {
  console.log("== stage: " + stage + " ==");
  require(path.join(__dirname, "gate", stage + ".js"))(ctx);
}
console.log("\n质量门: " + (checks - failures) + "/" + checks + " 通过" +
  (releaseMode ? "（release 模式）" : "") + " 阶段[" + stages.join(",") + "]");
process.exit(failures ? 1 : 0);
