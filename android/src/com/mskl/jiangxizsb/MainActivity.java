package com.mskl.jiangxizsb;
import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.database.Cursor;
import android.provider.Settings;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.File;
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
        @JavascriptInterface
        public String openUrl(String url) {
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
        public String downloadAndInstall(final String url) {
            try {
                if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                    Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                    toast("请允许本应用安装未知应用，然后回到应用再点更新");
                    return "need-permission";
                }
                final DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.setTitle("专升本更新");
                req.setDescription("正在下载新版本，覆盖安装保留账号和进度");
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "jiangxi-zhuanshengben.apk");
                req.setMimeType("application/vnd.android.package-archive");
                final long id = dm.enqueue(req);
                toast("开始下载新版本…");
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context ctx, Intent intent) {
                        long done = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                        if (done != id) return;
                        try { unregisterReceiver(this); } catch (Exception ignored) {}
                        Uri uri = dm.getUriForDownloadedFile(id);
                        if (uri == null) { toast("下载完成，请到下载文件夹点 APK 安装"); return; }
                        Intent install = new Intent(Intent.ACTION_VIEW);
                        install.setDataAndType(uri, "application/vnd.android.package-archive");
                        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                        try { startActivity(install); }
                        catch (Exception e) { toast("下载完成，请到下载文件夹点 APK 安装"); }
                    }
                };
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(receiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED);
                } else {
                    registerReceiver(receiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
                }
                return "ok";
            } catch (Exception e) {
                Log.e("ZSB", "downloadAndInstall failed", e);
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
                return "error";
            }
        }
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
            int res = tts.setLanguage(locale);
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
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
                                @Override public void onStart(String id) {}
                                @Override public void onDone(String id) {}
                                @Override public void onError(String id) {
                                    Log.e("ZSB", "tts utterance error " + id);
                                }
                            });
                        } catch (Exception ignored) {}
                        String t = pendingText;
                        String l = pendingLang;
                        float r = pendingRate;
                        pendingText = null;
                        if (t != null) speakNow(t, l, r);
                    } else {
                        ttsFailed = true;
                        Log.e("ZSB", "tts init failed " + status);
                        if (pendingText != null) {
                            pendingText = null;
                            toast("手机语音引擎不可用，请在系统设置里检查文字转语音（TTS）");
                        }
                    }
                }
            });
        } catch (Exception e) {
            ttsFailed = true;
            Log.e("ZSB", "tts init exception", e);
        }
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
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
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
            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                Log.e("ZSB", "load error " + err.getErrorCode() + " " + err.getDescription());
                if (req.isForMainFrame()) v.loadUrl("file:///android_asset/index.html");
            }
        });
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

    @Override protected void onDestroy() {
        try {
            if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        } catch (Exception ignored) {}
        super.onDestroy();
    }
}
