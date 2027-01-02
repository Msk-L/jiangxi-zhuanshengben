"use strict";
// Stage: content rules, size budgets, feature markers (incl. 1.10.1 list 4-13).
const zlib = require("zlib");
module.exports = function (ctx) {
  const { ok, index, read, exists } = ctx;
  ok(!/\balert\s*\(/.test(index), "无原生 alert");
  ok(!/\bconfirm\s*\(/.test(index.replace(/appConfirm/g, "")), "无原生 confirm");
  ok(!/\bprompt\s*\(/.test(index.replace(/appPasswordPrompt/g, "")), "无原生 prompt");
  ok(!/<select[\s>]/.test(index), "无原生 select");
  ok(!/type="date"/.test(index), "无原生 date 输入");
  ok(!/[A-Za-z0-9._%+-]+@(qq|gmail|163|126|outlook)\.com/.test(index), "index.html 无个人邮箱残留");
  ok(!/KEYSTORE|release\.keystore/.test(index), "index.html 无签名密钥引用");

  const size = Buffer.byteLength(index, "utf8");
  const gz = zlib.gzipSync(Buffer.from(index, "utf8"), { level: 9 }).length;
  console.log("INFO index.html 大小 " + size + " 字节，gzip " + gz + " 字节");
  // 预算 1.10.52 上调：移植空间版 OANC 语料搭配（约 128KB 紧凑编码，
  // 词组搭配覆盖 3357 -> 4312 词）是用户可见数据修复，旧预算容不下；
  // 仍设上限防无界膨胀，后续新增大块数据须先做紧凑编码再谈预算。
  ok(size < 3.3 * 1024 * 1024, "index.html 体积在预算内 (<3.3MB)");
  ok(gz < 1.2 * 1024 * 1024, "index.html gzip 体积在预算内 (<1.2MB，离线单文件)");

  const iconMain = read("android/res/drawable/ic_launcher.xml");
  ok(iconMain.length < 2000 && iconMain.includes("ic_launcher_background"), "主图标为引用式 layer-list（无重复大图）");
  ok(!exists("android/res/mipmap-anydpi-v26/ic_launcher.xml"), "无重复的 mipmap 自适应图标定义");
  console.log("INFO 图标 background 大小 " +
    require("fs").statSync(require("path").join(ctx.root, "android/res/drawable/ic_launcher_background.xml")).size + " 字节");

  ok(exists("LICENSE"), "LICENSE 存在");
  ok(exists("NOTICE.md"), "NOTICE.md 版权说明存在");
  const notice = exists("NOTICE.md") ? read("NOTICE.md") : "";
  ok(notice.includes("不在") && notice.includes("MIT"), "NOTICE.md 明确内容不属于 MIT 范围");
  ok(ctx.readme.includes("NOTICE.md"), "README 链接 NOTICE.md");

  ["pbkdf2-sha256", "zsb-backup-encrypted", "quarantineRaw", "storageWarn",
   "undoLastImport", "backupDue", "signerSha256", "QUESTION_SOURCE", "questionSourceHtml", "renderExtras", "renderHomeCard", "自设备份口令（至少 10 位）",
   "新密码至少 10 位"].forEach((marker) => {
    ok(index.includes(marker), "包含安全/数据保护逻辑: " + marker);
  });

  // 1.10.1 清单 4-13 标记检查
  const features = [
    ["4 掌握度估算", ["effectiveSample", "confidenceLabel", "估算掌握度", "误差带约", "近期加权正确率"]],
    ["5 会话脏检查", ["sessionCanonical", "_sessionSkips", "脏检查"]],
    ["6 懒加载/缓存", ["_builtinBookCache", "_allPointsCache", "懒构建"]],
    ["7 render 收拢", ["registerViewRenderer", "registerAfterRender", "registerBeforeRender", "_renderQueued"]],
    ["8 来源数据层", ["SOURCE_CATALOG", "SOURCE_RULES", "resolveEntry"]],
    ["9 esc 单引号", ["&#39;"]],
    ["11 加密凭证", ["zsb-credential", "exportEncryptedCredential", "importEncryptedCredentialFile", "导出加密凭证", "导入加密凭证登录"]],
    ["12 首次朗读告知", ["ensureFreeTtsNotice", "首次朗读告知", "fanyi.baidu.com", "dict.youdao.com", "zsb-free-tts-notice-v1"]],
    ["13 系统TTS入口", ["tts-open-settings", "打开手机文字转语音设置", "openPhoneTtsSettings"]],
  ];
  features.forEach(([label, markers]) => {
    markers.forEach((m) => ok(index.includes(m), label + " 标记: " + m));
  });
  ok(!/var _render\d*\s*=\s*render/.test(index), "7 无 render 层层包装残留");
  ok(!/render\s*=\s*function/.test(index), "7 render 只有统一入口定义");
  ok(!/function inject[A-Z]/.test(index), "无 inject 注入函数残留（已并入主渲染）");
  ok(index.includes("未取得授权确认，仅供个人学习，不得抽取再分发"), "词书标注未授权");
  ok(index.includes("BUILTIN_EX_REF") && index.includes("BUILTIN_UL_RUNS"), "词表/例句紧凑编码");
  ok(index.includes("Object.assign({},QUESTION_SOURCE,{subject:k,topic:q.topic"), "每题自带来源字段（含科目/知识点）");
  ok(index.includes("key-node-bell")&&index.includes("key-node-badge")&&index.includes("openKeyNodesModal"), "关键节点铃铛角标加弹窗（首页不展开长卡）");
  ok(index.includes("keyNodePopupDate")&&index.includes("maybeKeyNodeUrgentPopup"), "关键节点临近7/1/当天弹窗每天一次");
  ok(index.includes("answer-grid")&&index.includes("instant-toggle")&&index.includes("next-node-card")&&index.includes("point-extra"),"大UI答题卡即时判分下一节点必背");ok(!index.includes("device-check-card")&&!index.includes("真机验证清单"), "已去除真机验证清单");
  ok(index.includes("star-banner")&&index.includes("去 GitHub 点个 Star")&&index.includes("觉得好用？"), "我的页Star小横幅（大UI正式版）");
};
