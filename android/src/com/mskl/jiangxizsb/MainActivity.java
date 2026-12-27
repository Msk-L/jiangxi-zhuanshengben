package com.mskl.jiangxizsb;
import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.provider.Settings;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.os.ParcelFileDescriptor;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Color;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.SslErrorHandler;
import android.net.http.SslError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Locale;

public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    // 原生 TTS：WebView 里 speechSynthesis 多数不可用，朗读走系统 TextToSpeech。
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private volatile boolean ttsFailed = false;
    private String pendingText;
    private String pendingLang;
    private float pendingRate = 1.0f;
    private static final int REQ_FILE = 1001;
    private static final int REQ_STORAGE = 1002;
    private static final int REQ_NOTIFY = 1003;
    // 更新下载状态：单任务、防重复点击；.part 断点续传。
    private volatile boolean updateRunning = false;
    private volatile boolean updateCancelled = false;

    public class Bridge {
        @JavascriptInterface
        public String saveImage(String base64, String filename) {
            try {
                byte[] data = Base64.decode(base64, Base64.DEFAULT);
                String name = safeName(filename, "专升本账号.png");
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                    v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/专升本");
                    v.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) return "error:无法创建相册文件";
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) return "error:无法写入相册";
                        out.write(data);
                    }
                    v.clear();
                    v.put(MediaStore.Images.Media.IS_PENDING, 0);
                    getContentResolver().update(uri, v, null, null);
                } else {
                    if (!ensureStoragePermission()) return "error:需要存储权限，请授权后重新点保存";
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "专升本");
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, name);
                    try (FileOutputStream out = new FileOutputStream(f)) { out.write(data); }
                    MediaScannerConnection.scanFile(MainActivity.this, new String[]{f.getAbsolutePath()}, new String[]{"image/png"}, null);
                }
                toast("账号图片已保存到相册");
                return "ok";
            } catch (Exception e) {
                Log.e("ZSB", "saveImage failed", e);
                return "error:保存失败，请长按图片保存到相册";
            }
        }

        @JavascriptInterface
        public String saveFile(String base64, String filename, String mime) {
            try {
                byte[] data = Base64.decode(base64, Base64.DEFAULT);
                String name = safeName(filename, "专升本备份.json");
                String type = (mime == null || mime.isEmpty()) ? "application/json" : mime;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    v.put(MediaStore.Downloads.MIME_TYPE, type);
                    v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/专升本");
                    v.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) return "error:无法创建备份文件";
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) return "error:无法写入备份文件";
                        out.write(data);
                    }
                    v.clear();
                    v.put(MediaStore.Downloads.IS_PENDING, 0);
                    getContentResolver().update(uri, v, null, null);
                } else {
                    if (!ensureStoragePermission()) return "error:需要存储权限，请授权后重新导出";
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "专升本");
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, name);
                    try (FileOutputStream out = new FileOutputStream(f)) { out.write(data); }
                    MediaScannerConnection.scanFile(MainActivity.this, new String[]{f.getAbsolutePath()}, new String[]{type}, null);
                }
                toast("备份已保存到 Download/专升本");
                return "ok";
            } catch (Exception e) {
                Log.e("ZSB", "saveFile failed", e);
                return "error:备份保存失败";
            }
        }

        /** version.json 签名校验：ECDSA P-256+SHA256，公钥内置，私钥只在发布者本地。 */
        @JavascriptInterface
        public String verifyVersionJson(String canonical, String signatureB64) {
            try {
                byte[] pub = Base64.decode(VERSION_PUBKEY_B64, Base64.DEFAULT);
                PublicKey key = KeyFactory.getInstance("EC")
                        .generatePublic(new X509EncodedKeySpec(pub));
                java.security.Signature sig = java.security.Signature.getInstance("SHA256withECDSA");
                sig.initVerify(key);
                sig.update(canonical.getBytes("UTF-8"));
                boolean ok = sig.verify(Base64.decode(signatureB64, Base64.DEFAULT));
                return ok ? "ok" : "bad";
            } catch (Exception e) {
                Log.e("ZSB", "verifyVersionJson failed", e);
                return "bad";
            }
        }
        @JavascriptInterface
        public String openUrl(String url) {
            if (!isAllowedOpenUrl(url)) {
                Log.e("ZSB", "openUrl blocked by whitelist");
                return "error";
            }
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return "ok";
            } catch (Exception e) {
                Log.e("ZSB", "openUrl failed", e);
                toast("打开浏览器失败，请手动访问 GitHub 仓库");
                return "error";
            }
        }
        /**
         * 原生朗读桥接：拼写听发音、例句朗读、必背朗读都走这里，
         * 不依赖 WebView 的 speechSynthesis。
         * 返回 "ok"（已开始）/ "queued"（引擎初始化中，稍后自动播）/
         * "error:..."（JS 侧据此给页内提示，如缺语音包）。
         */
        @JavascriptInterface
        public String speak(String text, String lang, double rate) {
            return speakNative(text, lang, (float) rate);
        }

        @JavascriptInterface
        public String stopSpeak() {
            try {
                pendingText = null;
                if (tts != null) tts.stop();
                return "ok";
            } catch (Exception e) {
                return "error:停止朗读失败";
            }
        }

        @JavascriptInterface
        public boolean ttsReady() {
            return ttsReady;
        }

        @JavascriptInterface
        public String openTtsSettings() {
            try {
                Intent i = new Intent("com.android.settings.TTS_SETTINGS");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return "ok";
            } catch (Exception e) {
                try {
                    Intent i = new Intent(Settings.ACTION_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    return "ok";
                } catch (Exception e2) {
                    return "error";
                }
            }
        }

        @JavascriptInterface
        public String downloadAndInstall(final String url) {
            JSONObject o = new JSONObject();
            try {
                JSONArray a = new JSONArray();
                a.put(url);
                if (url != null && isAllowedUpdateUrl(url)) {
                    a.put("https://gh-proxy.com/" + url);
                    a.put("https://ghproxy.net/" + url);
                }
                o.put("urls", a);
            } catch (Exception ignored) {}
            return downloadUpdate(o.toString());
        }

        /**
         * 应用内更新下载：多源轮换（直连→镜像）、断点续传、慢速/停滞自动换源重试、
         * 进度回调 JS（window.__updateProgress）、SHA256 校验、完成自动拉起安装。
         * 入参 JSON: {urls:[...], sha256:"", size:0, versionName:""}
         */
        @JavascriptInterface
        public String downloadUpdate(final String json) {
            if (updateRunning) return "ok"; // 已在下载，重复点击不重复下
            final List<String> urls = new ArrayList<>();
            String sha = "";
            String signerSha = "";
            String versionName = "";
            long size = 0;
            long versionCode = 0;
            try {
                JSONObject o = new JSONObject(json == null ? "{}" : json);
                JSONArray a = o.optJSONArray("urls");
                if (a != null) for (int i = 0; i < a.length(); i++) {
                    String u = a.optString(i, "");
                    if (isAllowedUpdateUrl(u)) urls.add(u);
                }
                sha = o.optString("sha256", "").trim().toLowerCase(Locale.US);
                signerSha = o.optString("signerSha256", "").trim().toLowerCase(Locale.US);
                versionName = o.optString("versionName", "").trim();
                versionCode = o.optLong("versionCode", 0);
                size = o.optLong("size", 0);
            } catch (Exception ignored) {}
            // 强制校验：没有合法 SHA256 和大小一律不下载、不安装。
            if (urls.isEmpty() || size <= 0 || versionCode <= 0 || versionName.isEmpty()
                    || !sha.matches("[0-9a-f]{64}") || !signerSha.matches("[0-9a-f]{64}")) {
                updateProgress("error", -1, 0, size,
                        "更新信息缺少校验值（SHA256/大小/版本/签名），为安全起见已停止下载。请稍后再检查更新。");
                return "error";
            }
            final String expectSha = sha;
            final String expectSignerSha = signerSha;
            final String expectVersionName = versionName;
            final long expectVersionCode = versionCode;
            final long expectSize = size;
            updateRunning = true;
            updateCancelled = false;
            new Thread(new Runnable() {
                @Override public void run() { runUpdateDownload(urls, expectSha, expectSize, expectVersionCode, expectVersionName, expectSignerSha); }
            }, "zsb-update").start();
            return "ok";
        }

        @JavascriptInterface
        public String cancelUpdate() {
            updateCancelled = true;
            return "ok";
        }

        @JavascriptInterface
        public String installDownloaded() {
            File apk = new File(getFilesDir(), "update.apk");
            if (!apk.exists() || apk.length() == 0) {
                toast("安装包还没下载好，请先点更新下载");
                return "error";
            }
            // 安装前按下载时保存的校验值复核，防文件被替换；无校验记录不安装。
            String meta = readUpdateMeta();
            String[] parts = meta.split(":");
            boolean okMeta = parts.length == 5 && parts[0].matches("[0-9a-f]{64}")
                    && apk.length() == parseLongSafe(parts[1])
                    && parts[0].equalsIgnoreCase(sha256(apk))
                    && verifyApkIdentity(apk, parseLongSafe(parts[2]), parts[3], parts[4]) == null;
            if (!okMeta) {
                toast("安装包校验记录缺失或包名/版本/签名不符，已拒绝安装，请重新点更新下载");
                return "error";
            }
            launchInstall(apk);
            return "ok";
        }

        /** 系统通知：关键节点提醒调度。入参 JSON 数组 [{id,title,body,at}]，at 为毫秒时间戳。 */
        @JavascriptInterface
        public String scheduleReminders(String json) {
            try {
                JSONArray a = new JSONArray(json == null ? "[]" : json);
                JSONArray keep = new JSONArray();
                for (int i = 0; i < a.length() && keep.length() < 40; i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o == null) continue;
                    long at = o.optLong("at", 0);
                    if (at <= System.currentTimeMillis()) continue;
                    JSONObject k = new JSONObject();
                    k.put("id", o.optInt("id", 1000 + i));
                    k.put("title", o.optString("title", "专升本关键节点提醒").substring(0,
                            Math.min(80, o.optString("title", "专升本关键节点提醒").length())));
                    String body = o.optString("body", "");
                    k.put("body", body.substring(0, Math.min(200, body.length())));
                    k.put("at", at);
                    keep.put(k);
                }
                getSharedPreferences("zsb-reminders", MODE_PRIVATE).edit()
                        .putString("list", keep.toString()).apply();
                armReminders(MainActivity.this);
                return "ok:" + keep.length();
            } catch (Exception e) {
                Log.e("ZSB", "scheduleReminders failed", e);
                return "error";
            }
        }

        @JavascriptInterface
        public String cancelReminders() {
            try {
                SharedPreferences sp = getSharedPreferences("zsb-reminders", MODE_PRIVATE);
                JSONArray old = new JSONArray(sp.getString("list", "[]"));
                AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
                for (int i = 0; i < old.length(); i++) {
                    int id = old.optJSONObject(i) == null ? 0 : old.optJSONObject(i).optInt("id", 0);
                    if (id != 0 && am != null) am.cancel(reminderPendingIntent(MainActivity.this, id, "", ""));
                }
                sp.edit().remove("list").apply();
                return "ok";
            } catch (Exception e) {
                return "error";
            }
        }

        @JavascriptInterface
        public String notificationStatus() {
            if (Build.VERSION.SDK_INT < 33) return "granted";
            return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED ? "granted" : "denied";
        }

        @JavascriptInterface
        public String requestNotificationPermission() {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
                return "requested";
            }
            return "granted";
        }
    }

    static final String VERSION_PUBKEY_B64 =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEHspWMOanWjIihpghKCK4MHWIA11ajUi9UrFrZnUk2D5BMCmTanFu/f9E/+ZEV5wfd7A2sAmi/dc9H+zY1qAreg==";

    /** openUrl 白名单：只放行本仓库、两个语音引擎的应用商店页。 */
    static boolean isAllowedOpenUrl(String url) {
        if (url == null) return false;
        if (url.equals("https://github.com/Msk-L/jiangxi-zhuanshengben")
                || url.startsWith("https://github.com/Msk-L/jiangxi-zhuanshengben/")) return true;
        if (url.equals("https://home.jxeea.cn/") || url.startsWith("https://home.jxeea.cn/")
                || url.equals("https://www.jxeea.cn/") || url.startsWith("https://www.jxeea.cn/")
                || url.equals("https://jyt.jiangxi.gov.cn/")
                || url.startsWith("https://jyt.jiangxi.gov.cn/")
                || url.equals("https://zjc.jxit.edu.cn/info/1230/29117.htm")) return true;
        String[] pkgs = {"com.iflytek.vflynote", "com.google.android.tts"};
        for (String pkg : pkgs) {
            if (url.equals("market://details?id=" + pkg)) return true;
            if (url.equals("https://play.google.com/store/apps/details?id=" + pkg)) return true;
        }
        return false;
    }

    /** 更新下载源白名单：本仓库 Release 直链及两个已知镜像包装同一地址。 */
    static boolean isAllowedUpdateUrl(String url) {
        if (url == null) return false;
        String base = "https://github.com/Msk-L/jiangxi-zhuanshengben/releases/";
        if (url.startsWith(base) && url.endsWith("/jiangxi-zhuanshengben.apk")) return true;
        if (url.startsWith("https://gh-proxy.com/" + base)
                && url.endsWith("/jiangxi-zhuanshengben.apk")) return true;
        if (url.startsWith("https://ghproxy.net/" + base)
                && url.endsWith("/jiangxi-zhuanshengben.apk")) return true;
        return false;
    }

    /** 重定向只允许 https 且落在已知下载域名内。 */
    static boolean isAllowedRedirect(String url) {
        try {
            URL u = new URL(url);
            if (!"https".equalsIgnoreCase(u.getProtocol())) return false;
            String h = u.getHost().toLowerCase(Locale.US);
            return h.equals("github.com") || h.equals("objects.githubusercontent.com")
                    || h.equals("release-assets.githubusercontent.com")
                    || h.equals("gh-proxy.com") || h.equals("ghproxy.net");
        } catch (Exception e) {
            return false;
        }
    }

    private static long parseLongSafe(String v) {
        try { return Long.parseLong(v); } catch (Exception e) { return -1; }
    }

    private String readUpdateMeta() {
        try {
            File f = new File(getFilesDir(), "update.meta");
            if (!f.exists()) return "";
            byte[] buf = new byte[(int) Math.min(512, f.length())];
            try (FileInputStream in = new FileInputStream(f)) {
                int n = in.read(buf);
                return n > 0 ? new String(buf, 0, n, "UTF-8").trim() : "";
            }
        } catch (Exception e) {
            return "";
        }
    }

    private void writeUpdateMeta(String sha, long size, long versionCode, String versionName, String signerSha) {
        try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "update.meta"))) {
            out.write((sha + ":" + size + ":" + versionCode + ":" + versionName + ":" + signerSha).getBytes("UTF-8"));
        } catch (Exception ignored) {}
    }

    /** 安装前核对包名、版本（须高于当前版且与 version.json 一致）、签名证书指纹（须与当前应用及 version.json 一致）。返回 null 表示通过，否则为拒绝原因。 */
    private String verifyApkIdentity(File apk, long expectVersionCode, String expectVersionName, String expectSignerSha) {
        try {
            PackageManager pm = getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            PackageInfo info = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (info == null) return "无法解析安装包";
            if (!getPackageName().equals(info.packageName)) return "包名不符";
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            if (code != expectVersionCode) return "版本号不符";
            if (expectVersionName == null || !expectVersionName.equals(info.versionName)) return "版本名不符";
            PackageInfo cur = pm.getPackageInfo(getPackageName(), flags);
            long curCode = Build.VERSION.SDK_INT >= 28 ? cur.getLongVersionCode() : cur.versionCode;
            if (code <= curCode) return "不是更新版本";
            java.util.Set<String> archiveCerts = certSha256Set(info);
            java.util.Set<String> currentCerts = certSha256Set(cur);
            if (archiveCerts.isEmpty() || !archiveCerts.equals(currentCerts)) return "签名与当前应用不一致";
            if (expectSignerSha == null || !archiveCerts.contains(expectSignerSha.toLowerCase(Locale.US)))
                return "签名指纹与 version.json 不一致";
            return null;
        } catch (Exception e) {
            return "校验异常";
        }
    }

    private java.util.Set<String> certSha256Set(PackageInfo info) throws Exception {
        java.util.Set<String> out = new java.util.HashSet<>();
        Signature[] sigs;
        if (Build.VERSION.SDK_INT >= 28) {
            if (info.signingInfo == null) return out;
            sigs = info.signingInfo.hasMultipleSigners()
                    ? info.signingInfo.getApkContentsSigners()
                    : info.signingInfo.getSigningCertificateHistory();
        } else {
            sigs = info.signatures;
        }
        if (sigs == null) return out;
        for (Signature sig : sigs) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(sig.toByteArray())) sb.append(String.format("%02x", b));
            out.add(sb.toString());
        }
        return out;
    }

    static PendingIntent reminderPendingIntent(Context ctx, int id, String title, String body) {
        Intent i = new Intent(ctx, ReminderReceiver.class);
        i.putExtra("id", id);
        i.putExtra("title", title);
        i.putExtra("body", body);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, id, i, flags);
    }

    /** 按保存的提醒清单重新布防闹钟（开机、调度更新后调用）。 */
    static void armReminders(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("zsb-reminders", MODE_PRIVATE);
            JSONArray a = new JSONArray(sp.getString("list", "[]"));
            AlarmManager am = (AlarmManager) ctx.getSystemService(ALARM_SERVICE);
            if (am == null) return;
            long now = System.currentTimeMillis();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                long at = o.optLong("at", 0);
                if (at <= now) continue;
                PendingIntent pi = reminderPendingIntent(ctx, o.optInt("id", 1000 + i),
                        o.optString("title", "专升本关键节点提醒"), o.optString("body", ""));
                // 非精确闹钟：免精确闹钟权限，系统可能延迟几分钟，节点提醒可接受。
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                } else {
                    am.set(AlarmManager.RTC_WAKEUP, at, pi);
                }
            }
        } catch (Exception e) {
            Log.e("ZSB", "armReminders failed", e);
        }
    }

    public static class ReminderReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            try {
                int id = intent.getIntExtra("id", 1000);
                String title = intent.getStringExtra("title");
                String body = intent.getStringExtra("body");
                NotificationManager nm = (NotificationManager)
                        ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm == null) return;
                if (Build.VERSION.SDK_INT >= 26) {
                    NotificationChannel ch = new NotificationChannel("key-nodes",
                            "关键节点提醒", NotificationManager.IMPORTANCE_DEFAULT);
                    ch.setDescription("报名、缴费、准考证、考试等关键节点提醒");
                    nm.createNotificationChannel(ch);
                }
                Intent open = new Intent(ctx, MainActivity.class);
                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
                PendingIntent pi = PendingIntent.getActivity(ctx, id, open, flags);
                Notification.Builder b = Build.VERSION.SDK_INT >= 26
                        ? new Notification.Builder(ctx, "key-nodes")
                        : new Notification.Builder(ctx);
                b.setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle(title == null ? "专升本关键节点提醒" : title)
                        .setContentText(body == null ? "" : body)
                        .setStyle(new Notification.BigTextStyle().bigText(body == null ? "" : body))
                        .setContentIntent(pi)
                        .setAutoCancel(true);
                nm.notify(id, b.build());
            } catch (Exception e) {
                Log.e("ZSB", "reminder notify failed", e);
            }
        }
    }

    public static class BootReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) armReminders(ctx);
        }
    }

    private void updateProgress(final String state, final int pct, final long got,
                                final long total, final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                try {
                    if (web == null) return;
                    String js = "window.__updateProgress&&window.__updateProgress("
                            + JSONObject.quote(state) + "," + pct + "," + got + "," + total + ","
                            + JSONObject.quote(msg) + ")";
                    web.evaluateJavascript(js, null);
                } catch (Exception ignored) {}
            }
        });
    }

    private String sourceName(String url) {
        if (url.contains("gh-proxy.com")) return "镜像加速 1";
        if (url.contains("ghproxy.net")) return "镜像加速 2";
        return "GitHub 直连";
    }

    private void runUpdateDownload(List<String> urls, String expectSha, long expectSize, long expectVersionCode, String expectVersionName, String expectSignerSha) {
        File part = new File(getFilesDir(), "update.apk.part");
        File apk = new File(getFilesDir(), "update.apk");
        try {
            // 已下载完整且校验通过：直接安装，不重复下载。
            if (apk.exists() && apk.length() == expectSize
                    && expectSha.equalsIgnoreCase(sha256(apk))
                    && verifyApkIdentity(apk, expectVersionCode, expectVersionName, expectSignerSha) == null) {
                writeUpdateMeta(expectSha, expectSize, expectVersionCode, expectVersionName, expectSignerSha);
                updateProgress("done", 100, apk.length(), apk.length(), "安装包已下载好，正在打开安装…");
                launchInstall(apk);
                return;
            }
            if (expectSize > 0 && part.exists() && part.length() > expectSize) part.delete();
            String lastErr = "";
            // 两轮：第一轮带慢速切换，第二轮只看停滞，尽量下完。
            for (int round = 0; round < 2; round++) {
                for (int ui = 0; ui < urls.size(); ui++) {
                    if (updateCancelled) {
                        updateProgress("error", -1, part.exists() ? part.length() : 0, expectSize,
                                "已取消下载，已下载部分保留，下次点更新会接着下。");
                        return;
                    }
                    if (expectSize > 0 && part.exists() && part.length() == expectSize) break;
                    String url = urls.get(ui);
                    try {
                        downloadFrom(url, part, expectSize, round == 0);
                    } catch (Exception e) {
                        lastErr = e.getMessage() == null ? "网络中断" : e.getMessage();
                        Log.e("ZSB", "update source failed " + sourceName(url) + ": " + lastErr);
                        long got = part.exists() ? part.length() : 0;
                        int pct = expectSize > 0 ? (int) (got * 100 / expectSize) : -1;
                        boolean more = round == 0 || ui + 1 < urls.size();
                        updateProgress("retry", pct, got, expectSize,
                                sourceName(url) + "不给力（" + lastErr + "），"
                                        + (more ? "自动换源接着下，已下 " + mb(got) + " 不用重来…" : "正在重试…"));
                    }
                }
                if (expectSize > 0 && part.exists() && part.length() == expectSize) break;
                if (part.exists() && part.length() == expectSize
                        && expectSha.equalsIgnoreCase(sha256(part))) break;
            }
            if (!part.exists() || part.length() == 0
                    || (expectSize > 0 && part.length() != expectSize)) {
                updateProgress("error", -1, part.exists() ? part.length() : 0, expectSize,
                        "下载没完成（" + lastErr + "）。已下载部分保留，换个网络再点「重新下载」会接着下，不用从头来。");
                return;
            }
            if (!expectSha.equalsIgnoreCase(sha256(part))) {
                part.delete();
                updateProgress("error", -1, 0, expectSize,
                        "安装包校验没通过，已丢弃损坏文件。点「重新下载」再下一次。");
                return;
            }
            String idErr = verifyApkIdentity(part, expectVersionCode, expectVersionName, expectSignerSha);
            if (idErr != null) {
                part.delete();
                updateProgress("error", -1, 0, expectSize,
                        "安装包包名/版本/签名校验没通过（" + idErr + "），已拒绝安装并丢弃该文件。");
                return;
            }
            if (apk.exists()) apk.delete();
            if (!part.renameTo(apk)) throw new Exception("保存安装包失败");
            writeUpdateMeta(expectSha, expectSize, expectVersionCode, expectVersionName, expectSignerSha);
            updateProgress("done", 100, apk.length(), apk.length(), "下载完成，正在打开安装…");
            launchInstall(apk);
        } catch (Exception e) {
            Log.e("ZSB", "update download failed", e);
            updateProgress("error", -1, part.exists() ? part.length() : 0, expectSize,
                    "下载失败：" + (e.getMessage() == null ? "未知错误" : e.getMessage())
                            + "。点「重新下载」会接着下。");
        } finally {
            updateRunning = false;
        }
    }

    private String mb(long n) {
        return String.format(Locale.US, "%.2f MB", n / 1048576.0);
    }

    /** 单源下载：Range 续传、跟随重定向、停滞 20 秒放弃、第一轮慢于 20KB/s 换源。 */
    private void downloadFrom(String urlStr, File part, long expectSize, boolean speedGate) throws Exception {
        long have = part.exists() ? part.length() : 0;
        String current = urlStr;
        HttpURLConnection conn = null;
        for (int hop = 0; hop < 8; hop++) {
            conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) JiangxiZSB-Updater");
            conn.setRequestProperty("Accept", "application/vnd.android.package-archive,*/*");
            if (have > 0) conn.setRequestProperty("Range", "bytes=" + have + "-");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null) throw new Exception("重定向无地址");
                String next = new URL(new URL(current), loc).toString();
                if (!isAllowedRedirect(next)) throw new Exception("重定向地址不在白名单内");
                current = next;
                continue;
            }
            if (code == 416) { conn.disconnect(); return; } // 已下完
            if (code != 200 && code != 206) {
                conn.disconnect();
                throw new Exception("HTTP " + code);
            }
            boolean append = code == 206 && have > 0;
            if (code == 206 && have == 0) append = false;
            if (!append) have = 0;
            if (append) {
                // 续传必须从已下字节处接着给，Content-Range 起点对不上就换源重下该段。
                String cr0 = conn.getHeaderField("Content-Range");
                long start = -1;
                if (cr0 != null) {
                    try {
                        String range = cr0.substring(cr0.indexOf(' ') + 1, cr0.indexOf('/'));
                        start = Long.parseLong(range.split("-")[0].trim());
                    } catch (Exception ignored) {}
                }
                if (start != have) {
                    conn.disconnect();
                    throw new Exception("续传位置对不上");
                }
            }
            long total = expectSize;
            String cr = conn.getHeaderField("Content-Range");
            if (cr != null && cr.contains("/")) {
                try { total = Long.parseLong(cr.substring(cr.indexOf('/') + 1).trim()); }
                catch (Exception ignored) {}
            } else if (conn.getContentLengthLong() > 0) {
                total = have + conn.getContentLengthLong();
            }
            updateProgress("downloading", total > 0 ? (int) (have * 100 / total) : -1,
                    have, total, "正在下载（" + sourceName(urlStr) + "）…");
            long startAt = System.currentTimeMillis();
            long startHave = have;
            long lastReport = 0;
            try (InputStream in = conn.getInputStream();
                 RandomAccessFile out = new RandomAccessFile(part, "rw")) {
                out.seek(have);
                if (!append) out.setLength(0);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (updateCancelled) throw new Exception("已取消");
                    if (expectSize > 0 && have + n > expectSize) {
                        throw new Exception("下载内容超过预期大小");
                    }
                    out.write(buf, 0, n);
                    have += n;
                    long now = System.currentTimeMillis();
                    if (now - lastReport > 400) {
                        lastReport = now;
                        int pct = total > 0 ? (int) Math.min(100, have * 100 / total) : -1;
                        double rate = (have - startHave) / Math.max(1, now - startAt) * 1000.0;
                        updateProgress("downloading", pct, have, total,
                                "正在下载（" + sourceName(urlStr) + "）"
                                        + (pct >= 0 ? pct + "% · " : "")
                                        + mb(have) + (total > 0 ? " / " + mb(total) : "")
                                        + " · " + String.format(Locale.US, "%.0f KB/s", rate / 1024));
                    }
                    // 慢速被扼杀：第一轮下满 10 秒还不到 20KB/s 就换镜像续传。
                    if (speedGate && now - startAt > 10000 && total > have) {
                        double rate = (have - startHave) / (double) (now - startAt) * 1000.0;
                        if (rate < 20 * 1024) throw new Exception("速度太慢");
                    }
                }
            } finally {
                conn.disconnect();
            }
            if (total > 0 && have < total) throw new Exception("连接中断");
            return;
        }
        throw new Exception("重定向次数过多");
    }

    private String sha256(File f) {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void launchInstall(final File apk) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                        updateProgress("need-permission", 100, apk.length(), apk.length(),
                                "下载完成。请在系统设置里允许本应用安装未知应用，回来点「已允许，立即安装」，不用重新下载。");
                        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                        return;
                    }
                    Uri uri = Uri.parse("content://com.mskl.jiangxizsb.updateprovider/update.apk");
                    Intent install = new Intent(Intent.ACTION_VIEW);
                    install.setDataAndType(uri, "application/vnd.android.package-archive");
                    install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(install);
                    updateProgress("installing", 100, apk.length(), apk.length(),
                            "已打开系统安装，点「更新/安装」即可，账号和进度保留。没弹出就点「立即安装」。");
                } catch (Exception e) {
                    Log.e("ZSB", "launchInstall failed", e);
                    updateProgress("error", 100, apk.length(), apk.length(),
                            "安装界面没打开，点「立即安装」再试一次，安装包已下载好不用重下。");
                }
            }
        });
    }

    private synchronized String speakNative(String text, String lang, float rate) {
        if (text == null || text.trim().isEmpty()) return "error:没有可朗读的内容";
        String clean = text.trim();
        float r = rate;
        if (r < 0.5f) r = 0.5f;
        if (r > 2.0f) r = 2.0f;
        if (ttsFailed) return "error:手机语音引擎不可用，请在系统设置里检查文字转语音（TTS）引擎";
        if (tts == null) initTts();
        if (!ttsReady) {
            pendingText = clean;
            pendingLang = lang;
            pendingRate = r;
            return "queued";
        }
        return speakNow(clean, lang, r);
    }

    private String speakNow(String text, String lang, float rate) {
        try {
            Locale locale = (lang != null && lang.toLowerCase(Locale.US).startsWith("en"))
                    ? Locale.US : Locale.CHINA;
            int avail = tts.isLanguageAvailable(locale);
            int res = tts.setLanguage(locale);
            if (avail == TextToSpeech.LANG_MISSING_DATA || avail == TextToSpeech.LANG_NOT_SUPPORTED
                    || res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                String name = locale == Locale.US ? "英文" : "中文";
                return "error:手机缺少" + name + "语音包，请在系统设置→文字转语音（TTS）里下载"
                        + name + "语音数据后再试";
            }
            tts.setSpeechRate(rate);
            tts.stop();
            // 长文本分段排队，避免超过引擎单次长度上限被截断。
            int chunk = 900;
            int mode = TextToSpeech.QUEUE_FLUSH;
            for (int i = 0; i < text.length(); i += chunk) {
                String part = text.substring(i, Math.min(text.length(), i + chunk));
                int code = tts.speak(part, mode, null, "zsb-" + i);
                if (code == TextToSpeech.ERROR) return "error:朗读启动失败，请再试一次";
                mode = TextToSpeech.QUEUE_ADD;
            }
            return "ok";
        } catch (Exception e) {
            Log.e("ZSB", "speak failed", e);
            return "error:朗读启动失败，请再试一次";
        }
    }

    private void initTts() {
        try {
            tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
                @Override public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS) {
                        ttsReady = true;
                        try {
                            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                                @Override public void onStart(String id) { ttsCallback("window.__ttsStarted&&window.__ttsStarted()"); }
                                @Override public void onDone(String id) {}
                                @Override public void onError(String id) {
                                    Log.e("ZSB", "tts utterance error " + id);
                                    ttsCallback("window.__ttsError&&window.__ttsError('系统语音引擎朗读失败')");
                                }
                            });
                        } catch (Exception ignored) {}
                        String t = pendingText;
                        String l = pendingLang;
                        float r = pendingRate;
                        pendingText = null;
                        if (t != null) {
                            String r2 = speakNow(t, l, r);
                            if (r2.startsWith("error:")) ttsCallback("window.__ttsError&&window.__ttsError(" + JSONObject.quote(r2.substring(6)) + ")");
                        }
                    } else {
                        ttsFailed = true;
                        Log.e("ZSB", "tts init failed " + status);
                        if (pendingText != null) {
                            pendingText = null;
                            ttsCallback("window.__ttsError&&window.__ttsError('手机语音引擎不可用')");
                        }
                    }
                }
            });
        } catch (Exception e) {
            ttsFailed = true;
            Log.e("ZSB", "tts init exception", e);
        }
    }

    private void ttsCallback(final String js) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                try { if (web != null) web.evaluateJavascript(js, null); } catch (Exception ignored) {}
            }
        });
    }

    private String safeName(String name, String fallback) {
        if (name == null || name.trim().isEmpty()) return fallback;
        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private boolean ensureStoragePermission() {
        if (Build.VERSION.SDK_INT >= 29) return true;
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) return true;
        requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        return false;
    }

    private void toast(final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() { Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show(); }
        });
    }

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(10, 14, 23));
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        // 只加载包内 assets 页面：禁文件/内容直达与跨源文件访问，防页面被带偏后读本地文件。
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        ws.setGeolocationEnabled(false);
        ws.setSavePassword(false);
        ws.setSaveFormData(false);
        ws.setMediaPlaybackRequiresUserGesture(true);
        if (Build.VERSION.SDK_INT >= 26) ws.setSafeBrowsingEnabled(true);
        ws.setSupportZoom(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage m) {
                Log.d("ZSB", m.message() + " @" + m.sourceId() + ":" + m.lineNumber());
                return true;
            }
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "image/*", "*/*"});
                try {
                    startActivityForResult(Intent.createChooser(intent, "选择文件"), REQ_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String url = req.getUrl() == null ? "" : req.getUrl().toString();
                if (url.startsWith("file:///android_asset/")) return false;
                // 主框架导航离开包内页面一律拦截；白名单外链交给系统浏览器/商店。
                if (isAllowedOpenUrl(url)) {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    } catch (Exception ignored) {}
                } else {
                    Log.e("ZSB", "navigation blocked: " + url);
                }
                return true;
            }
            @Override public void onReceivedSslError(WebView v, SslErrorHandler handler, SslError err) {
                handler.cancel();
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                Log.e("ZSB", "load error " + err.getErrorCode() + " " + err.getDescription());
                if (req.isForMainFrame()) v.loadUrl("file:///android_asset/index.html");
            }
        });
        armReminders(this);
        initTts();
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
            if (fileCallback != null) {
                fileCallback.onReceiveValue(result);
                fileCallback = null;
            }
        }
    }

    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else super.onBackPressed(); }


    /** Serves the downloaded update APK (internal storage) to the system installer. */
    public static class UpdateFileProvider extends ContentProvider {
        @Override public boolean onCreate() { return true; }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
                throws java.io.FileNotFoundException {
            File f = new File(getContext().getFilesDir(), "update.apk");
            if (!f.exists()) throw new java.io.FileNotFoundException("update.apk missing");
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public String getType(Uri uri) {
            return "application/vnd.android.package-archive";
        }
        @Override public Cursor query(Uri uri, String[] p, String sel, String[] a, String o) { return null; }
        @Override public Uri insert(Uri uri, ContentValues v) { return null; }
        @Override public int delete(Uri uri, String sel, String[] a) { return 0; }
        @Override public int update(Uri uri, ContentValues v, String sel, String[] a) { return 0; }
    }

    @Override protected void onDestroy() {
        try {
            if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        } catch (Exception ignored) {}
        super.onDestroy();
    }
}
