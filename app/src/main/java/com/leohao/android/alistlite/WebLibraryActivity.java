package com.leohao.android.alistlite;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.DownloadListener;
import android.webkit.MimeTypeMap;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.leohao.android.alistlite.interfaces.DownloadBlobFileJsInterface;
import com.leohao.android.alistlite.interfaces.GuideJsInterface;
import com.leohao.android.alistlite.model.Alist;
import com.leohao.android.alistlite.service.AlistService;
import com.leohao.android.alistlite.util.AppLog;
import com.leohao.android.alistlite.util.ClipBoardHelper;
import com.leohao.android.alistlite.util.Constants;
import com.leohao.android.alistlite.util.MyHttpUtil;
import com.leohao.android.alistlite.util.SharedDataHelper;
import com.leohao.android.alistlite.util.ThemeHelper;
import com.leohao.android.alistlite.util.UpdateChecker;
import com.leohao.android.alistlite.window.DialogHelper;
import com.leohao.android.alistlite.window.OnMenuActionListener;
import com.leohao.android.alistlite.window.PopupMenuWindow;

import java.io.IOException;

import cn.hutool.http.HttpUtil;
import cn.hutool.http.Method;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;

/**
 * « Mode Web » : l'ancien écran principal (WebView OpenList) déplacé tel quel.
 * <p>
 * La nouvelle interface TeraBook ({@link MainActivity}) couvre la lecture des
 * livres Terabox, mais la gestion fine du serveur (monter Terabox avec le cookie,
 * réglages avancés, dépannage…) reste dans l'UI Web OpenList hébergée ici.
 */
public class WebLibraryActivity extends AppCompatActivity implements OnMenuActionListener {

    /** Ouvre directement le guide WebDAV (utilisé par SettingsActivity). */
    public static final String EXTRA_OPEN_WEBDAV_GUIDE = "open_webdav_guide";
    public static final String EXTRA_SHORTCUT = "shortcut";
    public static final String EXTRA_OPEN_URL = "open_url";

    private static final String TAG = "WebLibraryActivity";
    private static final int FILE_CHOOSER_REQUEST_CODE = 100;

    private Alist alistServer;
    private WebView webView;
    private TextView titleView;
    private ProgressBar loadingBar;
    private PopupMenuWindow popupMenuWindow;
    private String currentAppVersion;
    private BroadcastReceiver statusReceiver;

    private ValueCallback<Uri[]> mFilePathCallback;
    private ValueCallback<Uri> mUploadMessage;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web);
        alistServer = Alist.getInstance();
        currentAppVersion = getCurrentAppVersion();

        webView = findViewById(R.id.webview_alist);
        titleView = findViewById(R.id.tv_web_title);
        loadingBar = findViewById(R.id.pb_web_loading);
        popupMenuWindow = new PopupMenuWindow(this, this);
        popupMenuWindow.setOnDismissListener(() -> backgroundAlpha(1.0f));

        findViewById(R.id.btn_web_back).setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
            } else {
                finish();
            }
        });
        findViewById(R.id.btn_web_refresh).setOnClickListener(v -> webView.reload());
        ImageButton moreButton = findViewById(R.id.btn_showPopupMenu);
        moreButton.setOnClickListener(v -> showPopupMenu());

        initWebView();
        initStatusReceiver();

        Intent intent = getIntent();
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_WEBDAV_GUIDE, false)) {
            webView.loadUrl(Constants.URL_LOCAL_WEBDAV_GUIDE);
        } else if (intent != null && !TextUtils.isEmpty(intent.getStringExtra(EXTRA_OPEN_URL))) {
            webView.loadUrl(intent.getStringExtra(EXTRA_OPEN_URL));
        } else if (alistServer != null && alistServer.hasRunning()) {
            loadServerHome();
        }
        if (intent != null && "remote_access".equals(intent.getStringExtra(EXTRA_SHORTCUT))) {
            titleView.postDelayed(() -> showQrCode(titleView), 600);
        }
    }

    private void loadServerHome() {
        try {
            webView.loadUrl(alistServer.getServerAddress());
        } catch (IOException e) {
            showToast("Impossible d'obtenir l'adresse du service");
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void initWebView() {
        webView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(true);
        webView.getSettings().setAllowContentAccess(true);
        webView.removeJavascriptInterface("searchBoxJavaBredge_");
        webView.addJavascriptInterface(new DownloadBlobFileJsInterface(this), "Android");
        webView.addJavascriptInterface(new GuideJsInterface(this), "AListLite");

        webView.setWebChromeClient(new WebChromeClient() {
            private View mCustomView;
            private CustomViewCallback mCustomViewCallback;
            final FrameLayout videoContainer = findViewById(R.id.video_container);

            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                if (!TextUtils.isEmpty(title) && titleView != null) {
                    titleView.setText(title);
                }
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                super.onProgressChanged(view, newProgress);
                if (loadingBar != null) {
                    if (newProgress < 100) {
                        loadingBar.setVisibility(View.VISIBLE);
                        loadingBar.setProgress(newProgress);
                    } else {
                        loadingBar.setVisibility(View.GONE);
                    }
                }
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (mFilePathCallback != null) {
                    mFilePathCallback.onReceiveValue(null);
                }
                mFilePathCallback = filePathCallback;
                try {
                    startActivityForResult(fileChooserParams.createIntent(), FILE_CHOOSER_REQUEST_CODE);
                } catch (Exception e) {
                    mFilePathCallback = null;
                    showToast("Sélecteur de fichiers indisponible");
                    return false;
                }
                return true;
            }

            @SuppressWarnings("unused")
            public void openFileChooser(ValueCallback<Uri> uploadMsg) {
                mUploadMessage = uploadMsg;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.setType("*/*");
                startActivityForResult(Intent.createChooser(intent, "Choisir un fichier"),
                        FILE_CHOOSER_REQUEST_CODE);
            }

            @SuppressWarnings("unused")
            public void openFileChooser(ValueCallback<Uri> uploadMsg, String acceptType) {
                mUploadMessage = uploadMsg;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.setType(acceptType);
                startActivityForResult(Intent.createChooser(intent, "Choisir un fichier"),
                        FILE_CHOOSER_REQUEST_CODE);
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                super.onShowCustomView(view, callback);
                if (mCustomView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                mCustomView = view;
                videoContainer.addView(mCustomView);
                mCustomViewCallback = callback;
                webView.setVisibility(View.GONE);
                findViewById(R.id.web_toolbar).setVisibility(View.GONE);
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            }

            @Override
            public void onHideCustomView() {
                webView.setVisibility(View.VISIBLE);
                if (mCustomView == null) {
                    return;
                }
                mCustomView.setVisibility(View.GONE);
                videoContainer.removeView(mCustomView);
                if (mCustomViewCallback != null) {
                    mCustomViewCallback.onCustomViewHidden();
                }
                mCustomView = null;
                findViewById(R.id.web_toolbar).setVisibility(View.VISIBLE);
                getWindow().getDecorView().setSystemUiVisibility(0);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                super.onHideCustomView();
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                view.evaluateJavascript(
                        "(function(){"
                                + "  var origClick=HTMLAnchorElement.prototype.click;"
                                + "  HTMLAnchorElement.prototype.click=function(){"
                                + "    var u=this.href;"
                                + "    if(u&&u.startsWith('blob:')){"
                                + "      fetch(u).then(function(r){return r.blob()}).then(function(b){"
                                + "        var r=new FileReader();"
                                + "        r.onloadend=function(){Android.getBase64FromBlobData(r.result);};"
                                + "        r.readAsDataURL(b);"
                                + "      }).catch(function(e){});"
                                + "      return;"
                                + "    }"
                                + "    origClick.call(this);"
                                + "  };"
                                + "})();", null);
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                super.onPageCommitVisible(view, url);
                if (isLocalPage(url)) {
                    String versionInfo = String.format(Constants.VERSION_INFO,
                            currentAppVersion, Constants.OPENLIST_VERSION);
                    String jsCode = "document.getElementById('text_version').innerHTML='" + versionInfo + "';";
                    webView.evaluateJavascript("javascript:(function(){" + jsCode + "})();", null);
                }
                if (Constants.URL_LOCAL_WEBDAV_GUIDE.equals(url)) {
                    injectWebdavInfo();
                }
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith("blob")) {
                    return false;
                }
                if (!url.startsWith("http") && !url.startsWith("file")) {
                    try {
                        startActivity(Intent.parseUri(url, Intent.URI_INTENT_SCHEME));
                    } catch (Exception ignored) {
                    }
                    return true;
                }
                return super.shouldOverrideUrlLoading(view, url);
            }

            @TargetApi(Build.VERSION_CODES.N)
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return shouldOverrideUrlLoading(view, request.getUrl().toString());
            }

            @Override
            public void onReceivedSslError(WebView webView, SslErrorHandler sslErrorHandler,
                                           SslError sslError) {
                sslErrorHandler.proceed();
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                if (url.startsWith("blob")) {
                    webView.evaluateJavascript("__blobDownload('" + url + "')", null);
                    return;
                }
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                request.setMimeType(mimetype);
                String fileName = MyHttpUtil.guessFileName(contentDisposition);
                String extensionFromName = MimeTypeMap.getFileExtensionFromUrl(fileName);
                if (!TextUtils.isEmpty(extensionFromName)) {
                    fileName = fileName.replace("." + extensionFromName, "") + "." + extensionFromName;
                } else {
                    fileName += MyHttpUtil.getFileExtension(mimetype);
                }
                request.setTitle(fileName);
                request.setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (dm != null) {
                    dm.enqueue(request);
                }
                Toast.makeText(getApplicationContext(), "Téléchargement : " + fileName,
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void initStatusReceiver() {
        statusReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String status = intent.getStringExtra("status");
                if (Alist.STATUS_STARTED.equals(status)) {
                    String current = webView.getUrl();
                    if (current == null || current.startsWith("about:") || isLocalPage(current)) {
                        String address = intent.getStringExtra("address");
                        if (address != null && !isLocalPage(current)) {
                            webView.loadUrl(address);
                        }
                    }
                }
            }
        };
        LocalBroadcastManager.getInstance(this)
                .registerReceiver(statusReceiver, new IntentFilter(Alist.ACTION_STATUS_CHANGED));
    }

    private boolean isLocalPage(String url) {
        return url != null && url.startsWith("file:///android_asset/html/");
    }

    private void injectWebdavInfo() {
        if (!isLocalPage(webView.getUrl())) {
            return;
        }
        String host = "127.0.0.1";
        int port = 5244;
        String user = "admin";
        String scheme = "http";
        try {
            if (alistServer != null) {
                host = alistServer.getPrimaryIP();
                port = alistServer.getServerPort();
                user = alistServer.getAdminUser();
                scheme = alistServer.isHttpsEnabled() ? "https" : "http";
            }
        } catch (Exception e) {
            AppLog.w("WebdavGuide", "lecture infos service échouée : " + e.getLocalizedMessage());
        }
        String js = String.format("window.__setAlistInfo('%s',%d,'%s','%s');", host, port, user, scheme);
        webView.evaluateJavascript("javascript:(function(){" + js + "})();", null);
    }

    private void showPopupMenu() {
        View anchor = findViewById(R.id.btn_showPopupMenu);
        if (anchor != null && !isFinishing() && !isDestroyed()) {
            popupMenuWindow.showAsDropDown(anchor, 0, 50);
            backgroundAlpha(0.6f);
        }
    }

    private void backgroundAlpha(float bgAlpha) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.alpha = bgAlpha;
        getWindow().setAttributes(lp);
        if (bgAlpha >= 1.0f) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
    }

    private void restartService() {
        showToast("Redémarrage du service…");
        Intent intent = new Intent(this, AlistService.class).setAction(AlistService.ACTION_SHUTDOWN);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            Intent start = new Intent(this, AlistService.class).setAction(AlistService.ACTION_STARTUP);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(start);
                } else {
                    startService(start);
                }
            } catch (RuntimeException e) {
                showToast("Échec du redémarrage : " + e.getMessage());
            }
        }, 1500);
    }

    // ==================== OnMenuActionListener ====================

    @Override
    public void showQrCode(View view) {
        DialogHelper.showQrCode(this, alistServer, url -> webView.loadUrl(url));
    }

    @Override
    public void openInBrowser(View view) {
        if (!alistServer.hasRunning()) {
            showToast("Le service OpenList n'est pas démarré");
            return;
        }
        try {
            startActivity(Intent.parseUri(alistServer.getServerAddress(), Intent.URI_INTENT_SCHEME));
        } catch (Exception e) {
            showToast("Impossible d'obtenir l'adresse du service");
        }
    }

    @Override
    public void oneClickLogin(View view) {
        if (!alistServer.hasRunning()) {
            showToast("Le service OpenList n'est pas démarré");
            return;
        }
        new AlertDialog.Builder(this, R.style.IOSAlertDialog)
                .setTitle("Connexion en un clic")
                .setMessage("La connexion en un clic ne fonctionne que si le mot de passe "
                        + "administrateur a été défini depuis l'application. Continuer ?")
                .setPositiveButton("Continuer", (dialog, which) -> performOneClickLogin())
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void performOneClickLogin() {
        try {
            String serverAddress = alistServer.getServerAddress();
            String username = alistServer.getAdminUser();
            if (TextUtils.isEmpty(username)) {
                showToast("Nom d'utilisateur administrateur introuvable");
                return;
            }
            String password = SharedDataHelper.getInstance()
                    .getStringShareData(Constants.ANDROID_SHARED_DATA_KEY_ADMIN_PASSWORD);
            if (TextUtils.isEmpty(password)) {
                password = Constants.ALIST_DEFAULT_PASSWORD;
            }
            final String apiUrl = serverAddress + "/api/auth/login";
            final String finalPassword = password;
            showToast("Connexion en cours…");
            new Thread(() -> {
                try {
                    JSONObject requestBody = JSONUtil.createObj()
                            .set("username", username)
                            .set("password", finalPassword);
                    String response = HttpUtil.createRequest(Method.POST, apiUrl)
                            .body(requestBody.toString())
                            .execute()
                            .body();
                    JSONObject json = JSONUtil.parseObj(response);
                    if (json.getInt("code") != 200) {
                        runOnUiThread(() -> showToast("Échec : "
                                + json.getStr("message", "erreur inconnue")));
                        return;
                    }
                    String tokenValue = json.getJSONObject("data").getStr("token");
                    if (TextUtils.isEmpty(tokenValue)) {
                        runOnUiThread(() -> showToast("Échec : jeton manquant"));
                        return;
                    }
                    final String escapedToken = tokenValue.replace("\\", "\\\\").replace("'", "\\'");
                    runOnUiThread(() -> {
                        webView.evaluateJavascript(
                                "localStorage.setItem('token','" + escapedToken + "');", null);
                        loadServerHome();
                        showToast("Connecté");
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> showToast("Échec : " + e.getMessage()));
                    AppLog.e(TAG, "oneClickLogin: ", e);
                }
            }).start();
        } catch (Exception e) {
            showToast("Échec : " + e.getMessage());
            AppLog.e(TAG, "oneClickLogin: ", e);
        }
    }

    @Override
    public void setAdminPassword(View view) {
        DialogHelper.showSetPassword(this, alistServer);
    }

    @Override
    public void toggleHttps(View view) {
        DialogHelper.showToggleHttps(this, alistServer, this::restartService);
    }

    @Override
    public void manageConfigData(View view) {
        DialogHelper.showConfigEditor(this);
    }

    @Override
    public void showServiceLogs(View view) {
        DialogHelper.showLogViewer(this);
    }

    @Override
    public void showSystemInfo(View view) {
        webView.loadUrl(Constants.URL_LOCAL_ABOUT_ALIST_LITE);
    }

    @Override
    public void showAliTvTokenGetPage(View v) {
        webView.loadUrl("http://127.0.0.1:4015");
    }

    @Override
    public void checkUpdates(View view) {
        UpdateChecker.check(this, currentAppVersion, url -> webView.loadUrl(url));
    }

    @Override
    public void startPermissionCheckActivity(View v) {
        startActivity(new Intent(this, PermissionActivity.class));
    }

    @Override
    public void showSettings(View view) {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    // ==================== Divers ====================

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST_CODE) {
            if (mFilePathCallback != null) {
                Uri[] results = null;
                if (resultCode == Activity.RESULT_OK && data != null) {
                    String dataString = data.getDataString();
                    if (dataString != null) {
                        results = new Uri[]{Uri.parse(dataString)};
                    }
                }
                mFilePathCallback.onReceiveValue(results);
                mFilePathCallback = null;
            }
            if (mUploadMessage != null) {
                Uri result = (resultCode == Activity.RESULT_OK && data != null) ? data.getData() : null;
                mUploadMessage.onReceiveValue(result);
                mUploadMessage = null;
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && (event.getKeyCode() == KeyEvent.KEYCODE_MENU
                || event.getKeyCode() == KeyEvent.KEYCODE_SETTINGS)) {
            showPopupMenu();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (statusReceiver != null) {
            LocalBroadcastManager.getInstance(this).unregisterReceiver(statusReceiver);
        }
        if (popupMenuWindow != null) {
            popupMenuWindow.dismiss();
        }
        if (webView != null) {
            webView.destroy();
        }
    }

    private String getCurrentAppVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            AppLog.e(TAG, "getCurrentAppVersion: ", e);
        }
        return "unknown";
    }

    void showToast(String msg) {
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }

    /** Compatibilité : l'ancien MainActivity copiait l'adresse via ce handler. */
    public void copyAddressToClipboard(View view) {
        if (alistServer != null && alistServer.hasRunning()) {
            ClipBoardHelper.getInstance().copyText(alistServer.getCachedServerAddress());
            showToast("Adresse du service copiée");
        }
    }
}
