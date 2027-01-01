package com.leohao.android.alistlite;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.hjq.permissions.OnPermissionCallback;
import com.hjq.permissions.Permission;
import com.hjq.permissions.XXPermissions;
import com.leohao.android.alistlite.book.BookCache;
import com.leohao.android.alistlite.book.BookFormats;
import com.leohao.android.alistlite.book.BookItem;
import com.leohao.android.alistlite.book.BookStore;
import com.leohao.android.alistlite.book.OpenListApi;
import com.leohao.android.alistlite.model.Alist;
import com.leohao.android.alistlite.service.AlistService;
import com.leohao.android.alistlite.service.AlistTileService;
import com.leohao.android.alistlite.util.AppLog;
import com.leohao.android.alistlite.util.Constants;
import com.leohao.android.alistlite.util.SharedDataHelper;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * TeraBook — NOUVELLE interface principale (remplace l'ancien écran WebView).
 * <p>
 * Bibliothèque de lecture pensée pour les livres stockés sur <b>Terabox</b> :
 * détection automatique du montage Terabox OpenList, navigation dans les
 * dossiers, recherche plein texte (accents ignorés), filtres par format,
 * favoris, téléchargements hors-ligne, grande carte « Reprendre la lecture »
 * et lecture : PDF dans la visionneuse d'origine OpenList (Mode Web),
 * EPUB/TXT dans le lecteur intégré ({@link ReaderActivity}).
 * <p>
 * Le service OpenList embarqué reste le moteur (Terabox est monté par son
 * driver) : démarrage automatique, pastille d'état en haut, tuile QS et
 * raccourcis conservés. L'ancienne UI WebView est accessible via le globe
 * (« Mode Web », {@link WebLibraryActivity}) pour la gestion/montage Terabox.
 */
public class MainActivity extends AppCompatActivity {

    public static final String EXTRA_OPEN_WEBDAV_GUIDE = "open_webdav_guide";

    private static final String TAG = "TeraBookMain";
    private static final String KEY_PERMISSION_PROMPTED = Constants.ANDROID_SHARED_DATA_KEY_PERMISSION_PROMPTED;

    private enum ViewMode {FOLDER, ALL, DOWNLOADS, FAVORITES, SEARCH}

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Alist alistServer;
    private BookStore store;
    private OpenListApi api;
    private boolean wantRunning = true;
    private boolean serviceRunning = false;

    // État bibliothèque (lus/écrits sur le thread UI, sauf scanCache écrit en bg puis publié via UI)
    private String mountPath;
    private String currentPath;
    /** Non-null quand on navigue à l'intérieur d'une archive (ZIP/RAR/7z). */
    private String archivePath;
    /** Dossier courant dans l'archive ("" = racine de l'archive). */
    private String archiveInnerPath = "";
    private ViewMode mode = ViewMode.FOLDER;
    private String extFilter = "";
    private String query = "";
    private List<BookItem> scanCache;
    private List<BookItem> lastRendered = new ArrayList<>();
    private int loadGeneration = 0;

    // Vues
    private TextView tvServiceDot;
    private TextView tvServiceState;
    private ProgressBar pbLoading;
    private SwipeRefreshLayout swipeRefresh;
    private LinearLayout heroCard;
    private TextView tvHeroKicker;
    private TextView tvHeroTitle;
    private TextView tvHeroSub;
    private TextView tvHeroAction;
    private ProgressBar pbHeroProgress;
    private EditText etSearch;
    private ImageButton btnSearchClear;
    private LinearLayout chipsRow;
    private TextView tvSectionTitle;
    private View breadcrumbScroll;
    private LinearLayout breadcrumbRow;
    private TextView tvCount;
    private GridLayout booksGrid;
    private LinearLayout emptyState;
    private TextView tvEmptyTitle;
    private TextView tvEmptyMsg;
    private TextView btnEmptyAction;

    private final List<View> chipViews = new ArrayList<>();
    private Runnable emptyAction;
    private boolean allFilesAccessPrompted = false;
    private ScheduledExecutorService tileScheduler;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private BroadcastReceiver statusReceiver;
    private final Runnable networkCheckRunnable = this::checkNetworkSelfHeal;
    private final Runnable searchDebounce = () -> {
        query = etSearch.getText().toString().trim();
        if (TextUtils.isEmpty(query)) {
            clearArchive();
            mode = ViewMode.FOLDER;
            updateChipsUI();
            updateNavUI();
        } else {
            mode = ViewMode.SEARCH;
        }
        loadAndRender(false);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        alistServer = Alist.getInstance();
        store = new BookStore(this);
        serviceRunning = alistServer != null && alistServer.hasRunning();

        bindViews();
        buildChips();
        wireControls();
        updatePill();
        updateHero();
        updateNavUI();

        booksGrid.post(() -> {
            float density = getResources().getDisplayMetrics().density;
            int widthDp = Math.round(getResources().getDisplayMetrics().widthPixels
                    / Math.max(1f, density));
            int cols = Math.max(2, Math.min(5, widthDp / 175));
            booksGrid.setColumnCount(cols);
        });

        checkPermissions();
        initTileScheduler();
        initNetworkMonitor();
        initStatusReceiver();
        updateAppShortcuts();

        // Démarrage automatique du service OpenList (comportement d'origine)
        wantRunning = true;
        if (!serviceRunning) {
            try {
                readyToStartService();
            } catch (RuntimeException e) {
                AppLog.e(TAG, "auto-start failed", e);
            }
        }
        loadAndRender(false);
        handleIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        serviceRunning = alistServer != null && alistServer.hasRunning();
        updatePill();
        updateHero();
        if (lastRendered != null && !lastRendered.isEmpty()) {
            renderItems(lastRendered);
        } else {
            loadAndRender(false);
        }
        checkAllFilesAccess();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(networkCheckRunnable);
        ui.removeCallbacks(searchDebounce);
        if (tileScheduler != null) {
            tileScheduler.shutdownNow();
        }
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
        }
        if (statusReceiver != null) {
            LocalBroadcastManager.getInstance(this).unregisterReceiver(statusReceiver);
        }
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_WEBDAV_GUIDE, false)) {
            openWeb(true, null);
        } else if ("remote_access".equals(intent.getStringExtra("shortcut"))) {
            openWeb(false, "remote_access");
        }
    }

    @Override
    public void finish() {
        try {
            readyToShutdownService();
        } catch (RuntimeException ignored) {
        }
        super.finish();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && (event.getKeyCode() == KeyEvent.KEYCODE_MENU
                || event.getKeyCode() == KeyEvent.KEYCODE_SETTINGS)) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (!TextUtils.isEmpty(etSearch.getText().toString())) {
                etSearch.setText("");
                return true;
            }
            if (mode != ViewMode.FOLDER) {
                mode = ViewMode.FOLDER;
                updateChipsUI();
                updateNavUI();
                loadAndRender(false);
                return true;
            }
            if (archivePath != null) {
                backInArchive();
                return true;
            }
            if (mountPath != null && currentPath != null && !currentPath.equals(mountPath)) {
                navigateTo(parentOf(currentPath));
                return true;
            }
            moveTaskToBack(true);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ==================== Vues / contrôles ====================

    private void bindViews() {
        tvServiceDot = findViewById(R.id.tv_service_dot);
        tvServiceState = findViewById(R.id.tv_service_state);
        pbLoading = findViewById(R.id.pb_loading);
        swipeRefresh = findViewById(R.id.swipe_refresh);
        heroCard = findViewById(R.id.hero_card);
        tvHeroKicker = findViewById(R.id.tv_hero_kicker);
        tvHeroTitle = findViewById(R.id.tv_hero_title);
        tvHeroSub = findViewById(R.id.tv_hero_sub);
        tvHeroAction = findViewById(R.id.tv_hero_action);
        pbHeroProgress = findViewById(R.id.pb_hero_progress);
        etSearch = findViewById(R.id.et_search);
        btnSearchClear = findViewById(R.id.btn_search_clear);
        chipsRow = findViewById(R.id.chips_row);
        tvSectionTitle = findViewById(R.id.tv_section_title);
        breadcrumbScroll = findViewById(R.id.breadcrumb_scroll);
        breadcrumbRow = findViewById(R.id.breadcrumb_row);
        tvCount = findViewById(R.id.tv_count);
        booksGrid = findViewById(R.id.books_grid);
        emptyState = findViewById(R.id.empty_state);
        tvEmptyTitle = findViewById(R.id.tv_empty_title);
        tvEmptyMsg = findViewById(R.id.tv_empty_msg);
        btnEmptyAction = findViewById(R.id.btn_empty_action);
    }

    private void wireControls() {
        findViewById(R.id.service_pill).setOnClickListener(v -> toggleService());
        findViewById(R.id.btn_open_web).setOnClickListener(v -> openWeb(false, null));
        heroCard.setOnClickListener(v -> onHeroClick());
        swipeRefresh.setOnRefreshListener(() -> loadAndRender(true));
        swipeRefresh.setColorSchemeColors(getResources().getColor(R.color.book_accent));

        btnSearchClear.setOnClickListener(v -> etSearch.setText(""));
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                btnSearchClear.setVisibility(TextUtils.isEmpty(s) ? View.GONE : View.VISIBLE);
            }

            @Override
            public void afterTextChanged(Editable s) {
                ui.removeCallbacks(searchDebounce);
                ui.postDelayed(searchDebounce, 450);
            }
        });

        findViewById(R.id.nav_library).setOnClickListener(v -> {
            clearArchive();
            mode = ViewMode.FOLDER;
            updateChipsUI();
            updateNavUI();
            loadAndRender(false);
        });
        findViewById(R.id.nav_allbooks).setOnClickListener(v -> {
            mode = ViewMode.ALL;
            extFilter = "";
            updateChipsUI();
            updateNavUI();
            loadAndRender(false);
        });
        findViewById(R.id.nav_downloads).setOnClickListener(v -> {
            mode = ViewMode.DOWNLOADS;
            updateChipsUI();
            updateNavUI();
            loadAndRender(false);
        });
        findViewById(R.id.nav_settings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
    }

    private void buildChips() {
        String[] labels = {"Tous les livres", "PDF", "EPUB", "TXT", "Favoris", "Hors-ligne"};
        for (int i = 0; i < labels.length; i++) {
            TextView chip = new TextView(this);
            chip.setText(labels[i]);
            chip.setTextSize(13);
            chip.setSingleLine(true);
            chip.setPadding(dp(16), dp(9), dp(16), dp(9));
            chip.setFocusable(true);
            chip.setClickable(true);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, 0, dp(8), 0);
            chip.setLayoutParams(params);
            final int index = i;
            chip.setOnClickListener(v -> onChipSelected(index));
            chipViews.add(chip);
            chipsRow.addView(chip);
        }
        updateChipsUI();
    }

    private void onChipSelected(int index) {
        clearArchive();
        switch (index) {
            case 0:
                mode = ViewMode.ALL;
                extFilter = "";
                break;
            case 1:
                mode = ViewMode.ALL;
                extFilter = "pdf";
                break;
            case 2:
                mode = ViewMode.ALL;
                extFilter = "epub";
                break;
            case 3:
                mode = ViewMode.ALL;
                extFilter = "txt";
                break;
            case 4:
                mode = ViewMode.FAVORITES;
                extFilter = "";
                break;
            case 5:
                mode = ViewMode.DOWNLOADS;
                extFilter = "";
                break;
            default:
                break;
        }
        updateChipsUI();
        updateNavUI();
        loadAndRender(false);
    }

    private boolean chipSelected(int index) {
        switch (index) {
            case 0:
                return mode == ViewMode.ALL && extFilter.isEmpty();
            case 1:
                return mode == ViewMode.ALL && "pdf".equals(extFilter);
            case 2:
                return mode == ViewMode.ALL && "epub".equals(extFilter);
            case 3:
                return mode == ViewMode.ALL && "txt".equals(extFilter);
            case 4:
                return mode == ViewMode.FAVORITES;
            case 5:
                return mode == ViewMode.DOWNLOADS;
            default:
                return false;
        }
    }

    private void updateChipsUI() {
        int accent = getResources().getColor(R.color.book_accent);
        int ink = getResources().getColor(R.color.book_ink);
        for (int i = 0; i < chipViews.size(); i++) {
            TextView chip = (TextView) chipViews.get(i);
            boolean selected = chipSelected(i);
            chip.setBackgroundResource(selected ? R.drawable.bg_chip_selected : R.drawable.bg_chip);
            chip.setTextColor(selected ? android.graphics.Color.WHITE : ink);
            chip.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            // accent variable kept for future tinting of unselected chips
            if (!selected) {
                chip.setTextColor(ink);
            }
        }
    }

    private void updateNavUI() {
        applyNavState(R.id.nav_library_icon, R.id.nav_library_label, mode == ViewMode.FOLDER);
        applyNavState(R.id.nav_allbooks_icon, R.id.nav_allbooks_label,
                mode == ViewMode.ALL || mode == ViewMode.SEARCH || mode == ViewMode.FAVORITES);
        applyNavState(R.id.nav_downloads_icon, R.id.nav_downloads_label, mode == ViewMode.DOWNLOADS);
        applyNavState(R.id.nav_settings_icon, R.id.nav_settings_label, false);
    }

    private void applyNavState(int iconId, int labelId, boolean selected) {
        ImageView icon = findViewById(iconId);
        TextView label = findViewById(labelId);
        int color = getResources().getColor(selected ? R.color.book_accent : R.color.book_ink_secondary);
        icon.setColorFilter(color);
        label.setTextColor(color);
        label.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    // ==================== Service OpenList ====================

    private void toggleService() {
        if (serviceRunning) {
            new AlertDialog.Builder(this)
                    .setTitle("Arrêter le service ?")
                    .setMessage("Votre bibliothèque Terabox ne sera plus accessible "
                            + "tant que le service OpenList est arrêté.")
                    .setPositiveButton("Arrêter", (d, w) -> {
                        wantRunning = false;
                        readyToShutdownService();
                        updatePill();
                    })
                    .setNegativeButton("Annuler", null)
                    .show();
        } else {
            wantRunning = true;
            try {
                readyToStartService();
            } catch (RuntimeException e) {
                showToast("Échec du démarrage : " + e.getMessage());
            }
        }
    }

    private void updatePill() {
        boolean running = alistServer != null && alistServer.hasRunning();
        serviceRunning = running;
        if (tvServiceDot != null) {
            tvServiceDot.setTextColor(getResources().getColor(
                    running ? R.color.book_gold : R.color.book_ink_secondary));
        }
        if (tvServiceState != null) {
            tvServiceState.setText(running ? "Terabox connecté" : "Service arrêté");
        }
    }

    private void readyToStartService() {
        Intent intent = new Intent(this, AlistService.class).setAction(AlistService.ACTION_STARTUP);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    private void readyToShutdownService() {
        Intent intent = new Intent(this, AlistService.class).setAction(AlistService.ACTION_SHUTDOWN);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    private void restartService() {
        showToast("Redémarrage du service…");
        if (alistServer != null && alistServer.hasRunning()) {
            readyToShutdownService();
        }
        ui.postDelayed(() -> {
            try {
                readyToStartService();
            } catch (RuntimeException e) {
                showToast("Échec du redémarrage : " + e.getMessage());
            }
        }, 1500);
    }

    private void initStatusReceiver() {
        statusReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String status = intent.getStringExtra("status");
                if (status == null) {
                    return;
                }
                switch (status) {
                    case Alist.STATUS_STARTED:
                        serviceRunning = true;
                        updatePill();
                        updateHero();
                        updateAppShortcuts();
                        loadAndRender(false);
                        break;
                    case Alist.STATUS_STOPPED:
                        serviceRunning = false;
                        updatePill();
                        updateHero();
                        updateAppShortcuts();
                        break;
                    case Alist.STATUS_STARTUP_ERROR:
                        serviceRunning = false;
                        updatePill();
                        updateHero();
                        updateAppShortcuts();
                        break;
                    default:
                        break;
                }
            }
        };
        LocalBroadcastManager.getInstance(this)
                .registerReceiver(statusReceiver, new IntentFilter(Alist.ACTION_STATUS_CHANGED));
    }

    private void initTileScheduler() {
        tileScheduler = Executors.newSingleThreadScheduledExecutor();
        tileScheduler.scheduleWithFixedDelay(() -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    TileService.requestListeningState(this,
                            new ComponentName(this, AlistTileService.class));
                    String action = (alistServer != null && alistServer.hasRunning())
                            ? AlistTileService.ACTION_TILE_ON : AlistTileService.ACTION_TILE_OFF;
                    LocalBroadcastManager.getInstance(this)
                            .sendBroadcast(new Intent(this, AlistTileService.class).setAction(action));
                } catch (Exception ignored) {
                }
            }
        }, 2, 3, TimeUnit.SECONDS);
    }

    private void initNetworkMonitor() {
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivityManager == null) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                scheduleNetworkCheck();
            }

            @Override
            public void onLost(@NonNull Network network) {
                scheduleNetworkCheck();
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                connectivityManager.registerDefaultNetworkCallback(networkCallback);
            } else {
                connectivityManager.registerNetworkCallback(new NetworkRequest.Builder().build(),
                        networkCallback);
            }
        } catch (Exception e) {
            AppLog.w(TAG, "network monitor failed: " + e.getMessage());
        }
    }

    private void scheduleNetworkCheck() {
        ui.removeCallbacks(networkCheckRunnable);
        ui.postDelayed(networkCheckRunnable, 1500);
    }

    private void checkNetworkSelfHeal() {
        if (wantRunning && alistServer != null && !alistServer.hasRunning()) {
            restartService();
        }
    }

    private void updateAppShortcuts() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
            return;
        }
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        if (sm == null) {
            return;
        }
        boolean running = alistServer != null && alistServer.hasRunning();
        List<ShortcutInfo> shortcuts = new ArrayList<>();
        if (running) {
            shortcuts.add(new ShortcutInfo.Builder(this, "stop_service")
                    .setShortLabel("Arrêter le service")
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_shortcut_stop))
                    .setIntent(new Intent(this, ShortcutActivity.class)
                            .setAction(Intent.ACTION_VIEW)
                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                            .putExtra("service_action", AlistService.ACTION_SHUTDOWN))
                    .build());
            shortcuts.add(new ShortcutInfo.Builder(this, "remote_access")
                    .setShortLabel("Accès distant")
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_menu_qrcode))
                    .setIntent(new Intent(this, WebLibraryActivity.class)
                            .setAction(Intent.ACTION_VIEW)
                            .putExtra(WebLibraryActivity.EXTRA_SHORTCUT, "remote_access"))
                    .build());
        } else {
            shortcuts.add(new ShortcutInfo.Builder(this, "start_service")
                    .setShortLabel("Démarrer le service")
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_shortcut_start))
                    .setIntent(new Intent(this, ShortcutActivity.class)
                            .setAction(Intent.ACTION_VIEW)
                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                            .putExtra("service_action", AlistService.ACTION_STARTUP))
                    .build());
        }
        try {
            sm.setDynamicShortcuts(shortcuts);
        } catch (Exception ignored) {
        }
    }

    // ==================== Chargement bibliothèque ====================

    /** Login admin + création du client API. Thread background uniquement. */
    private OpenListApi ensureApi() throws Exception {
        if (alistServer == null || !alistServer.hasRunning()) {
            throw new Exception("Le service OpenList (Terabox) n'est pas démarré");
        }
        String base = alistServer.getServerAddress();
        if (api == null || !base.equals(api.getBaseUrl())) {
            api = new OpenListApi(base);
        }
        if (!api.hasToken()) {
            String password = SharedDataHelper.getInstance()
                    .getStringShareData(Constants.ANDROID_SHARED_DATA_KEY_ADMIN_PASSWORD);
            if (TextUtils.isEmpty(password)) {
                password = Constants.ALIST_DEFAULT_PASSWORD;
            }
            String username = "admin";
            try {
                String adminUser = alistServer.getAdminUser();
                if (!TextUtils.isEmpty(adminUser)) {
                    username = adminUser;
                }
            } catch (Exception ignored) {
            }
            api.login(username, password);
        }
        return api;
    }

    private void loadAndRender(final boolean forceRefresh) {
        final int generation = ++loadGeneration;
        final ViewMode requestMode = mode;
        final String requestPath = currentPath;
        final String requestQuery = query;
        final String requestExt = extFilter;
        final String requestArchivePath = archivePath;
        final String requestArchiveInner = archiveInnerPath;
        setLoading(true);
        bg.execute(() -> {
            try {
                OpenListApi client = ensureApi();
                String mount = mountPath;
                if (mount == null) {
                    mount = client.findTeraboxMount();
                }
                final String foundMount = mount;
                if (foundMount == null) {
                    ui.post(() -> {
                        if (generation == loadGeneration) {
                            setLoading(false);
                            showNoMount();
                        }
                    });
                    return;
                }
                final List<BookItem> items;
                if (requestMode == ViewMode.FOLDER) {
                    if (forceRefresh) {
                        scanCache = null;
                    }
                    String path = requestPath;
                    List<BookItem> raw;
                    if (requestArchivePath != null) {
                        // Navigation à l'intérieur d'une archive (ZIP/RAR/7z).
                        raw = client.listArchive(requestArchivePath, requestArchiveInner, forceRefresh);
                    } else {
                        if (path == null || TextUtils.isEmpty(path)) {
                            path = foundMount;
                        }
                        raw = client.list(path, forceRefresh);
                    }
                    items = new ArrayList<>();
                    for (BookItem item : raw) {
                        if (item.isDir || item.isBook()) {
                            items.add(item);
                        }
                    }
                    final String effectivePath = path != null ? path : foundMount;
                    ui.post(() -> {
                        if (generation != loadGeneration) {
                            return;
                        }
                        mountPath = foundMount;
                        currentPath = effectivePath;
                        setLoading(false);
                        renderItems(items);
                        updateHero();
                    });
                } else {
                    List<BookItem> scan = scanCache;
                    if (scan == null || forceRefresh) {
                        scan = client.scanBooks(foundMount);
                        scanCache = scan;
                    }
                    items = filterScan(scan, requestMode, requestExt, requestQuery);
                    ui.post(() -> {
                        if (generation != loadGeneration) {
                            return;
                        }
                        mountPath = foundMount;
                        if (currentPath == null) {
                            currentPath = foundMount;
                        }
                        setLoading(false);
                        renderItems(items);
                        updateHero();
                    });
                }
            } catch (Exception e) {
                AppLog.e(TAG, "loadAndRender failed", e);
                ui.post(() -> {
                    if (generation != loadGeneration) {
                        return;
                    }
                    setLoading(false);
                    boolean running = alistServer != null && alistServer.hasRunning();
                    if (!running) {
                        showEmpty("Démarrage de Terabox…",
                                "Le service OpenList démarre. Votre bibliothèque Terabox "
                                        + "apparaîtra ici dans quelques instants.", null, null);
                    } else {
                        final String message = e.getMessage() == null ? "" : e.getMessage();
                        showEmpty("Lecture impossible",
                                message + "\n\nVérifiez que Terabox est bien monté dans le Mode Web "
                                        + "(globe en haut à droite), puis réessayez.",
                                "Réessayer", () -> loadAndRender(true));
                    }
                });
            }
        });
    }

    private List<BookItem> filterScan(List<BookItem> scan, ViewMode requestMode,
                                      String ext, String searchQuery) {
        List<BookItem> result = new ArrayList<>();
        String normalizedQuery = BookFormats.normalize(searchQuery == null ? "" : searchQuery);
        Set<String> favorites = store.favoritePaths();
        for (BookItem item : scan) {
            if (requestMode == ViewMode.ALL) {
                if (TextUtils.isEmpty(ext) || ext.equals(item.extension())) {
                    result.add(item);
                }
            } else if (requestMode == ViewMode.DOWNLOADS) {
                if (store.isDownloaded(item.path) || BookCache.hasLocalCopy(this, item.path)) {
                    result.add(item);
                }
            } else if (requestMode == ViewMode.FAVORITES) {
                if (favorites.contains(item.path)) {
                    result.add(item);
                }
            } else if (requestMode == ViewMode.SEARCH) {
                String haystack = BookFormats.normalize(item.path + " " + item.displayTitle());
                if (normalizedQuery.isEmpty() || haystack.contains(normalizedQuery)) {
                    result.add(item);
                }
            } else {
                result.add(item);
            }
        }
        return result;
    }

    private void navigateTo(String path) {
        clearArchive();
        currentPath = path;
        mode = ViewMode.FOLDER;
        updateChipsUI();
        updateNavUI();
        loadAndRender(false);
    }

    private void clearArchive() {
        archivePath = null;
        archiveInnerPath = "";
    }

    /** Entre dans une archive (ZIP/RAR/7z) : racine de l'archive, ou archive imbriquée. */
    private void enterArchive(BookItem item) {
        if (item.isInArchive()) {
            // Archive dans une archive : on liste l'entrée telle quelle (best effort serveur).
            archiveInnerPath = item.innerPath;
        } else {
            archivePath = item.storagePath();
            archiveInnerPath = "";
            currentPath = parentOf(item.path);
        }
        mode = ViewMode.FOLDER;
        updateChipsUI();
        updateNavUI();
        loadAndRender(false);
    }

    private void navigateArchiveInner(String innerPath) {
        archiveInnerPath = innerPath == null ? "" : innerPath;
        mode = ViewMode.FOLDER;
        updateChipsUI();
        updateNavUI();
        loadAndRender(false);
    }

    /** Retour arrière dans une archive : dossier parent, puis sortie de l'archive. */
    private void backInArchive() {
        String inner = archiveInnerPath == null ? "" : archiveInnerPath;
        if (!inner.isEmpty() && !"/".equals(inner)) {
            String parent = parentOf(inner);
            archiveInnerPath = "/".equals(parent) ? "" : parent;
            loadAndRender(false);
        } else {
            String zip = archivePath;
            clearArchive();
            navigateTo(parentOf(zip));
        }
    }

    private static String parentOf(String path) {
        if (path == null) {
            return "/";
        }
        int idx = path.lastIndexOf('/');
        return idx <= 0 ? "/" : path.substring(0, idx);
    }

    /** Libellé parent pour la carte héro, archives comprises (books_part_1.zip › Romans). */
    private static String heroParentLabel(String logicalPath) {
        if (logicalPath == null) {
            return "/";
        }
        int sep = logicalPath.indexOf("!/");
        if (sep >= 0) {
            String archive = logicalPath.substring(0, sep);
            String innerParent = parentOf(logicalPath.substring(sep + 1));
            String archiveName = archive.substring(archive.lastIndexOf('/') + 1);
            return "/".equals(innerParent) ? archiveName : archiveName + " › " + innerParent;
        }
        return parentOf(logicalPath);
    }

    private void setLoading(boolean loading) {
        pbLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        if (!loading && swipeRefresh != null) {
            swipeRefresh.setRefreshing(false);
        }
    }

    // ==================== Rendu ====================

    private void renderItems(List<BookItem> items) {
        lastRendered = items == null ? new ArrayList<BookItem>() : items;
        booksGrid.removeAllViews();
        emptyState.setVisibility(View.GONE);
        btnEmptyAction.setOnClickListener(null);

        updateSectionTitle();
        renderBreadcrumb();

        int folders = 0;
        int books = 0;
        for (BookItem item : lastRendered) {
            if (item.isDir) {
                folders++;
            } else {
                books++;
            }
        }
        tvCount.setText(countLabel(books, folders));

        if (lastRendered.isEmpty()) {
            showEmptyForMode();
            return;
        }

        int columns = Math.max(2, booksGrid.getColumnCount());
        LayoutInflater inflater = LayoutInflater.from(this);
        int row = -1;
        int col = 0;
        for (BookItem item : lastRendered) {
            if (col == 0) {
                row++;
            }
            View cell = createBookCell(inflater, item);
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(row, 1f), GridLayout.spec(col, 1f));
            params.width = 0;
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            params.setMargins(dp(2), dp(2), dp(2), dp(2));
            cell.setLayoutParams(params);
            booksGrid.addView(cell);
            col = (col + 1) % columns;
        }
    }

    private String countLabel(int books, int folders) {
        StringBuilder sb = new StringBuilder();
        sb.append(books).append(books > 1 ? " livres" : " livre");
        if (folders > 0) {
            sb.append(" · ").append(folders).append(folders > 1 ? " dossiers" : " dossier");
        }
        return sb.toString();
    }

    private void updateSectionTitle() {
        String title;
        switch (mode) {
            case ALL:
                title = extFilter.isEmpty() ? "Tous les livres"
                        : "Livres " + extFilter.toUpperCase(Locale.ROOT);
                break;
            case DOWNLOADS:
                title = "Hors-ligne";
                break;
            case FAVORITES:
                title = "Favoris";
                break;
            case SEARCH:
                title = "Recherche";
                break;
            case FOLDER:
            default:
                title = archivePath != null ? "Dans l'archive" : "Dans ce dossier";
                break;
        }
        tvSectionTitle.setText(title);
    }

    private void renderBreadcrumb() {
        breadcrumbRow.removeAllViews();
        boolean inArchive = archivePath != null;
        if (mode != ViewMode.FOLDER || mountPath == null || (currentPath == null && !inArchive)) {
            breadcrumbScroll.setVisibility(View.GONE);
            return;
        }
        breadcrumbScroll.setVisibility(View.VISIBLE);
        boolean atMount = !inArchive && mountPath.equals(currentPath);
        addBreadcrumbSegment(shortLabel(mountPath), atMount, () -> navigateTo(mountPath));
        String relative = currentPath != null && currentPath.startsWith(mountPath)
                ? currentPath.substring(mountPath.length()) : "";
        String accumulated = mountPath;
        for (String part : relative.split("/")) {
            if (TextUtils.isEmpty(part)) {
                continue;
            }
            accumulated = accumulated + "/" + part;
            final String target = accumulated;
            boolean isLast = !inArchive && accumulated.equals(currentPath);
            addBreadcrumbSegment(part, isLast, () -> navigateTo(target));
        }
        if (inArchive) {
            String archiveName = archivePath.substring(archivePath.lastIndexOf('/') + 1);
            String inner = archiveInnerPath == null ? "" : archiveInnerPath;
            boolean atArchiveRoot = inner.isEmpty() || "/".equals(inner);
            addBreadcrumbSegment(archiveName, atArchiveRoot, () -> navigateArchiveInner(""));
            String accumulatedInner = "";
            for (String part : inner.split("/")) {
                if (TextUtils.isEmpty(part)) {
                    continue;
                }
                accumulatedInner = accumulatedInner + "/" + part;
                final String targetInner = accumulatedInner;
                boolean isLast = accumulatedInner.equals(inner);
                addBreadcrumbSegment(part, isLast, () -> navigateArchiveInner(targetInner));
            }
        }
    }

    private void addBreadcrumbSegment(String label, boolean isLast, Runnable onClick) {
        if (breadcrumbRow.getChildCount() > 0) {
            TextView separator = new TextView(this);
            separator.setText("›");
            separator.setTextSize(15);
            separator.setTextColor(getResources().getColor(R.color.book_ink_secondary));
            separator.setPadding(dp(6), 0, dp(6), 0);
            breadcrumbRow.addView(separator);
        }
        TextView segment = new TextView(this);
        segment.setText(label);
        segment.setTextSize(13);
        segment.setSingleLine(true);
        segment.setPadding(dp(4), dp(6), dp(4), dp(6));
        segment.setTextColor(getResources().getColor(
                isLast ? R.color.book_accent : R.color.book_ink_secondary));
        segment.setTypeface(null, isLast ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        segment.setFocusable(true);
        segment.setClickable(true);
        if (!isLast && onClick != null) {
            segment.setOnClickListener(v -> onClick.run());
        }
        breadcrumbRow.addView(segment);
    }

    private String shortLabel(String path) {
        if (path == null || path.isEmpty()) {
            return "Terabox";
        }
        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        return trimmed.isEmpty() ? "Terabox" : trimmed;
    }

    private View createBookCell(LayoutInflater inflater, final BookItem item) {
        View cell = inflater.inflate(R.layout.item_book, booksGrid, false);
        View cover = cell.findViewById(R.id.cover_frame);
        TextView letters = cell.findViewById(R.id.tv_cover_letters);
        ImageView coverIcon = cell.findViewById(R.id.iv_cover_icon);
        TextView format = cell.findViewById(R.id.tv_cover_format);
        ImageView fav = cell.findViewById(R.id.iv_fav);
        ImageView downloaded = cell.findViewById(R.id.iv_downloaded);
        ProgressBar progress = cell.findViewById(R.id.pb_book_progress);
        TextView title = cell.findViewById(R.id.tv_book_title);
        TextView meta = cell.findViewById(R.id.tv_book_meta);

        GradientDrawable coverBg = new GradientDrawable();
        coverBg.setShape(GradientDrawable.RECTANGLE);
        coverBg.setCornerRadius(dp(16));
        if (item.isDir) {
            coverBg.setColor(getResources().getColor(R.color.book_accent_soft));
            letters.setVisibility(View.GONE);
            coverIcon.setVisibility(View.VISIBLE);
            coverIcon.setImageResource(R.drawable.ic_tb_folder);
            coverIcon.setColorFilter(getResources().getColor(R.color.book_accent));
            format.setText("DOSSIER");
        } else if (item.isArchiveFile()) {
            coverBg.setColor(getResources().getColor(R.color.book_accent_soft));
            letters.setVisibility(View.GONE);
            coverIcon.setVisibility(View.VISIBLE);
            coverIcon.setImageResource(R.drawable.ic_tb_archive);
            coverIcon.setColorFilter(getResources().getColor(R.color.book_accent));
            format.setText(BookFormats.formatLabel(item.name));
        } else {
            coverBg.setColor(BookFormats.coverColor(item.displayTitle()));
            letters.setVisibility(View.VISIBLE);
            letters.setText(BookFormats.initials(item.name));
            coverIcon.setVisibility(View.GONE);
            format.setText(BookFormats.formatLabel(item.name));
            if (store.isFavorite(item.path)) {
                fav.setVisibility(View.VISIBLE);
            }
            if (store.isDownloaded(item.path) && BookCache.hasLocalCopy(this, item.path)) {
                downloaded.setVisibility(View.VISIBLE);
            }
            int percent = store.getProgress(item.path).percent();
            if (percent > 0 && percent < 100) {
                progress.setVisibility(View.VISIBLE);
                progress.setProgress(percent);
            }
        }
        cover.setBackground(coverBg);

        title.setText(item.isDir || item.isArchiveFile() ? item.name : item.displayTitle());
        if (item.isDir) {
            meta.setText("Dossier Terabox");
        } else {
            StringBuilder sb = new StringBuilder();
            if (item.size > 0) {
                sb.append(BookFormats.humanSize(item.size));
            }
            if (item.modified > 0) {
                if (sb.length() > 0) {
                    sb.append(" · ");
                }
                sb.append(new SimpleDateFormat("dd MMM yyyy", Locale.FRANCE)
                        .format(new Date(item.modified)));
            }
            meta.setText(sb.toString());
        }

        cell.setOnClickListener(v -> {
            if (item.isDir) {
                if (item.isInArchive()) {
                    navigateArchiveInner(item.innerPath);
                } else {
                    navigateTo(item.path);
                }
            } else if (item.isArchiveFile()) {
                enterArchive(item);
            } else {
                openReader(item);
            }
        });
        cell.setOnLongClickListener(v -> {
            showItemActions(item);
            return true;
        });
        return cell;
    }

    private void showEmptyForMode() {
        if (archivePath != null && mode == ViewMode.FOLDER) {
            showEmpty("Archive vide ou illisible",
                    "Aucun livre lisible dans ce dossier de l'archive. "
                            + "Si l'archive est protégée par un mot de passe ou découpée en plusieurs "
                            + "volumes liés, ouvrez-la depuis le Mode Web (globe en haut à droite).",
                    "Réessayer", () -> loadAndRender(true));
            return;
        }
        switch (mode) {
            case DOWNLOADS:
                showEmpty("Rien de téléchargé pour le moment",
                        "Téléchargez un livre pour le lire hors-ligne : appui long sur un livre, "
                                + "puis « Télécharger hors-ligne ».",
                        "Parcourir les livres", () -> {
                            mode = ViewMode.ALL;
                            updateChipsUI();
                            updateNavUI();
                            loadAndRender(false);
                        });
                break;
            case FAVORITES:
                showEmpty("Aucun favori",
                        "Appui long sur un livre, puis « Ajouter aux favoris » "
                                + "pour le retrouver ici.",
                        null, null);
                break;
            case SEARCH:
                showEmpty("Aucun résultat",
                        "Aucun livre ne correspond à « " + query + " » dans votre Terabox.",
                        null, null);
                break;
            case ALL:
                showEmpty("Aucun livre trouvé",
                        "TeraBook n'a trouvé aucun livre (PDF, EPUB, TXT, MOBI…) ni archive ZIP "
                                + "Terabox. Vérifiez le dossier choisi dans Terabox.",
                        "Ouvrir le Mode Web", () -> openWeb(false, null));
                break;
            case FOLDER:
            default:
                showEmpty("Aucun livre dans ce dossier",
                        "Ce dossier Terabox ne contient aucun livre lisible visible. "
                                + "Explorez les sous-dossiers — TeraBook ignore les fichiers "
                                + "qui ne sont pas des livres (PDF, EPUB, TXT, MOBI…).",
                        null, null);
                break;
        }
    }

    private void showNoMount() {
        mountPath = null;
        currentPath = null;
        clearArchive();
        scanCache = null;
        booksGrid.removeAllViews();
        updateHero();
        breadcrumbScroll.setVisibility(View.GONE);
        tvCount.setText("");
        showEmpty("Terabox n'est pas encore monté",
                "Pour lire vos livres depuis l'application :\n\n"
                        + "1. Ouvrez le Mode Web (globe en haut à droite)\n"
                        + "2. Créez un montage de type « Terabox » et collez le cookie "
                        + "de votre compte terabox.com\n"
                        + "3. Revenez ici : TeraBook détectera votre bibliothèque automatiquement.",
                "Ouvrir le Mode Web pour monter Terabox",
                () -> openWeb(false, null));
    }

    private void showEmpty(String title, String message, String actionLabel, Runnable action) {
        tvEmptyTitle.setText(title);
        tvEmptyMsg.setText(message);
        emptyAction = action;
        if (actionLabel == null || action == null) {
            btnEmptyAction.setVisibility(View.GONE);
        } else {
            btnEmptyAction.setVisibility(View.VISIBLE);
            btnEmptyAction.setText(actionLabel);
            btnEmptyAction.setOnClickListener(v -> {
                if (emptyAction != null) {
                    emptyAction.run();
                }
            });
        }
        emptyState.setVisibility(View.VISIBLE);
    }

    // ==================== Héro ====================

    private void updateHero() {
        if (tvHeroTitle == null) {
            return;
        }
        boolean running = alistServer != null && alistServer.hasRunning();
        pbHeroProgress.setVisibility(View.GONE);

        if (!running) {
            tvHeroKicker.setText("TERABOX");
            tvHeroTitle.setText("Service arrêté");
            tvHeroSub.setText("Touchez la pastille en haut à droite pour démarrer "
                    + "le service et retrouver vos livres Terabox.");
            tvHeroAction.setText("Démarrer le service");
            return;
        }

        String latestPath = store.latestInProgressPath();
        if (latestPath != null) {
            BookStore.Progress progress = store.getProgress(latestPath);
            tvHeroKicker.setText("REPRENDRE LA LECTURE");
            tvHeroTitle.setText(TextUtils.isEmpty(progress.name)
                    ? shortLabel(latestPath) : BookFormats.cleanTitle(progress.name));
            tvHeroSub.setText(heroParentLabel(latestPath) + " · " + progress.percent() + " % lu");
            pbHeroProgress.setVisibility(View.VISIBLE);
            pbHeroProgress.setProgress(progress.percent());
            tvHeroAction.setText("Reprendre");
            return;
        }

        if (mountPath == null) {
            tvHeroKicker.setText("TERABOX");
            tvHeroTitle.setText("Bienvenue dans TeraBook");
            tvHeroSub.setText("Vos livres Terabox, votre bibliothèque, votre rythme de lecture. "
                    + "Montez Terabox via le Mode Web pour commencer.");
            tvHeroAction.setText("Monter Terabox (Mode Web)");
        } else {
            tvHeroKicker.setText("TERABOX · " + shortLabel(mountPath).toUpperCase(Locale.FRANCE));
            tvHeroTitle.setText("Votre bibliothèque est prête");
            tvHeroSub.setText(scanCache != null
                    ? scanCache.size() + (scanCache.size() > 1 ? " livres trouvés" : " livre trouvé")
                    : "Touchez ci-dessous pour analyser tous vos livres Terabox.");
            tvHeroAction.setText("Analyser ma bibliothèque");
        }
    }

    private void onHeroClick() {
        boolean running = alistServer != null && alistServer.hasRunning();
        if (!running) {
            wantRunning = true;
            try {
                readyToStartService();
            } catch (RuntimeException e) {
                showToast("Échec du démarrage : " + e.getMessage());
            }
            return;
        }
        String latestPath = store.latestInProgressPath();
        if (latestPath != null) {
            BookStore.Progress progress = store.getProgress(latestPath);
            String name = TextUtils.isEmpty(progress.name)
                    ? latestPath.substring(latestPath.lastIndexOf('/') + 1) : progress.name;
            openReader(BookItem.fromLogicalPath(latestPath, name));
            return;
        }
        if (mountPath == null) {
            openWeb(false, null);
        } else {
            mode = ViewMode.ALL;
            extFilter = "";
            updateChipsUI();
            updateNavUI();
            loadAndRender(true);
        }
    }

    // ==================== Actions livre ====================

    /**
     * Point d'entrée de lecture. Choix produit explicite (retour utilisateur) :
     * les <b>PDF</b> s'ouvrent dans le lecteur PDF d'origine d'OpenList
     * ({@link #openPdfBaseViewer}), exactement comme dans l'ancienne interface —
     * viewer pdfium embarqué au frontend : zoom/pinch, recherche dans le texte,
     * vignettes des pages, rotation, plein écran, etc. Notre PdfRenderer
     * page-par-page reste disponible en option « Lecteur rapide intégré »
     * (appui long), jamais par défaut.
     * EPUB/TXT passent par {@link ReaderActivity} ; MOBI/AZW3/CBZ y sont
     * téléchargés puis délégués à une liseuse externe. Les PDF <b>à l'intérieur
     * d'une archive</b> passent aussi par {@link ReaderActivity} : téléchargement
     * de l'entrée seule, puis visionneuse PDF système si disponible
     * (repli : PdfRenderer intégré).
     */
    private void openReader(BookItem item) {
        store.addRecent(item.path);
        if (BookFormats.PDF.contains(item.extension()) && !item.isInArchive()) {
            openPdfBaseViewer(item);
        } else {
            startReaderActivity(item);
        }
    }

    /** Lecteur rapide intégré (PdfRenderer), réservé à l'option explicite du menu long-presse. */
    private void openNativePdfReader(BookItem item) {
        store.addRecent(item.path);
        startReaderActivity(item);
    }

    private void startReaderActivity(BookItem item) {
        Intent intent = new Intent(this, ReaderActivity.class);
        intent.putExtra(ReaderActivity.EXTRA_PATH, item.path);
        intent.putExtra(ReaderActivity.EXTRA_TITLE, item.displayTitle());
        if (item.isInArchive()) {
            intent.putExtra(ReaderActivity.EXTRA_ARCHIVE_PATH, item.archivePath);
            intent.putExtra(ReaderActivity.EXTRA_INNER_PATH, item.innerPath);
        }
        startActivity(intent);
    }

    /**
     * Ouvre un PDF dans la visionneuse d'origine d'OpenList : même comportement
     * qu'en naviguant dans le Mode Web (route SPA du fichier → preview pdfium
     * sur {@code raw_url}), avec toutes ses fonctionnalités. Si le service est
     * indisponible, repli sur le lecteur rapide intégré.
     */
    private void openPdfBaseViewer(BookItem item) {
        if (alistServer == null || !alistServer.hasRunning()) {
            startReaderActivity(item);
            return;
        }
        try {
            String base = alistServer.getServerAddress();
            String url = base + Uri.encode(item.path, "/");
            BookStore.Progress progress = store.getProgress(item.path);
            if (progress != null && progress.index > 0) {
                // Pdfium/pdf.js honorent #page= quand le viewer le supporte ; sinon ignoré.
                url += "#page=" + (progress.index + 1);
            }
            Intent intent = new Intent(this, WebLibraryActivity.class);
            intent.putExtra(WebLibraryActivity.EXTRA_OPEN_URL, url);
            startActivity(intent);
        } catch (Exception e) {
            AppLog.w(TAG, "openPdfBaseViewer failed, fallback to native reader: " + e.getMessage());
            startReaderActivity(item);
        }
    }

    private void showItemActions(final BookItem item) {
        if (item.isDir) {
            new AlertDialog.Builder(this)
                    .setTitle(item.name)
                    .setItems(new String[]{"Ouvrir le dossier", "Copier le chemin Terabox"},
                            (dialog, which) -> {
                                if (which == 0) {
                                    if (item.isInArchive()) {
                                        navigateArchiveInner(item.innerPath);
                                    } else {
                                        navigateTo(item.path);
                                    }
                                } else {
                                    copyToClipboard(item.path);
                                }
                            })
                    .setNegativeButton("Annuler", null)
                    .show();
            return;
        }
        if (item.isArchiveFile()) {
            new AlertDialog.Builder(this)
                    .setTitle(item.name)
                    .setItems(new String[]{"Ouvrir l'archive", "Copier le chemin Terabox", "Détails"},
                            (dialog, which) -> {
                                if (which == 0) {
                                    enterArchive(item);
                                } else if (which == 1) {
                                    copyToClipboard(item.path);
                                } else {
                                    showDetails(item);
                                }
                            })
                    .setNegativeButton("Annuler", null)
                    .show();
            return;
        }
        boolean favorite = store.isFavorite(item.path);
        boolean downloaded = BookCache.hasLocalCopy(this, item.path);
        boolean isPdf = BookFormats.PDF.contains(item.extension()) && !item.isInArchive();
        final List<String> actions = new ArrayList<>();
        // PDF : lecture par défaut = visionneuse d'origine ; le lecteur rapide
        // intégré (PdfRenderer) n'est qu'une option secondaire explicite.
        actions.add(isPdf ? "Lire (visionneuse d'origine)" : "Lire");
        if (isPdf) {
            actions.add("Lecteur rapide intégré (page par page)");
        }
        actions.add(favorite ? "Retirer des favoris" : "Ajouter aux favoris");
        actions.add(downloaded ? "Déjà téléchargé" : "Télécharger hors-ligne");
        actions.add("Ouvrir avec une autre application");
        actions.add("Copier le chemin Terabox");
        actions.add("Détails");
        new AlertDialog.Builder(this)
                .setTitle(item.displayTitle())
                .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                    String action = actions.get(which);
                    if ("Lire (visionneuse d'origine)".equals(action) || "Lire".equals(action)) {
                        openReader(item);
                    } else if ("Lecteur rapide intégré (page par page)".equals(action)) {
                        openNativePdfReader(item);
                    } else if (action.startsWith("Retirer des favoris")
                            || action.startsWith("Ajouter aux favoris")) {
                        boolean added = store.toggleFavorite(item.path);
                        showToast(added ? "Ajouté aux favoris" : "Retiré des favoris");
                        renderItems(lastRendered);
                    } else if ("Télécharger hors-ligne".equals(action)) {
                        downloadOffline(item);
                    } else if ("Ouvrir avec une autre application".equals(action)) {
                        openExternal(item);
                    } else if ("Copier le chemin Terabox".equals(action)) {
                        copyToClipboard(item.path);
                    } else if ("Détails".equals(action)) {
                        showDetails(item);
                    }
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void downloadOffline(final BookItem item) {
        final File dest = BookCache.fileFor(this, item.path);
        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        final TextView percent = new TextView(this);
        percent.setGravity(Gravity.CENTER);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(24), dp(16), dp(24), dp(8));
        container.addView(percent);
        container.addView(bar);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(item.displayTitle())
                .setView(container)
                .setCancelable(false)
                .create();
        dialog.show();
        bg.execute(() -> {
            try {
                OpenListApi client = ensureApi();
                OpenListApi.ProgressCallback progressCallback = p -> ui.post(() -> {
                    if (p >= 0) {
                        bar.setProgress(p);
                        percent.setText(p + " %");
                    }
                });
                if (item.isInArchive()) {
                    // Un seul livre est extrait de l'archive, jamais l'archive entière.
                    client.downloadArchiveEntry(item.archivePath, item.innerPath, dest, progressCallback);
                } else {
                    client.download(item.path, dest, progressCallback);
                }
                store.registerDownloaded(item.path);
                ui.post(() -> {
                    dialog.dismiss();
                    showToast("Livre téléchargé — lecture hors-ligne disponible");
                    renderItems(lastRendered);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    dialog.dismiss();
                    showToast("Échec du téléchargement : " + e.getMessage());
                });
            }
        });
    }

    private void openExternal(BookItem item) {
        final File file = BookCache.fileFor(this, item.path);
        if (!BookCache.hasLocalCopy(this, item.path)) {
            showToast("Téléchargez d'abord le livre (appui long → Télécharger hors-ligne)");
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, ReaderActivity.mimeFor(item.extension()));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            showToast("Aucune application de lecture trouvée pour ce format");
        }
    }

    private void showDetails(BookItem item) {
        StringBuilder sb = new StringBuilder();
        sb.append(item.path).append("\n\n");
        if (item.isInArchive()) {
            sb.append("Archive : ").append(item.archivePath).append("\n");
        }
        sb.append("Format : ").append(BookFormats.formatLabel(item.name)).append("\n");
        if (item.size > 0) {
            sb.append("Taille : ").append(BookFormats.humanSize(item.size)).append("\n");
        }
        if (item.modified > 0) {
            sb.append("Modifié : ").append(new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE)
                    .format(new Date(item.modified))).append("\n");
        }
        sb.append(BookCache.hasLocalCopy(this, item.path)
                ? "Disponible hors-ligne" : "Non téléchargé (en ligne depuis Terabox)");
        new AlertDialog.Builder(this)
                .setTitle(item.displayTitle())
                .setMessage(sb.toString())
                .setPositiveButton("Fermer", null)
                .show();
    }

    private void copyToClipboard(String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Terabox", text));
        }
        showToast("Chemin copié");
    }

    private void openWeb(boolean webdavGuide, String shortcut) {
        Intent intent = new Intent(this, WebLibraryActivity.class);
        if (webdavGuide) {
            intent.putExtra(WebLibraryActivity.EXTRA_OPEN_WEBDAV_GUIDE, true);
        }
        if (!TextUtils.isEmpty(shortcut)) {
            intent.putExtra(WebLibraryActivity.EXTRA_SHORTCUT, shortcut);
        }
        startActivity(intent);
    }

    // ==================== Permissions (inchangé) ====================

    private void checkPermissions() {
        SharedDataHelper shared = SharedDataHelper.getInstance();
        if (shared.getBoolShareData(KEY_PERMISSION_PROMPTED, false)) {
            return;
        }
        shared.putSharedData(KEY_PERMISSION_PROMPTED, true);
        XXPermissions.with(this)
                .permission(Permission.POST_NOTIFICATIONS)
                .permission(Permission.MANAGE_EXTERNAL_STORAGE)
                .permission(Permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .request(new OnPermissionCallback() {
                    @Override
                    public void onGranted(@NonNull List<String> permissions, boolean allGranted) {
                        if (!allGranted) {
                            showToast("Certaines autorisations manquent, l'application peut être limitée");
                        }
                    }

                    @Override
                    public void onDenied(@NonNull List<String> permissions, boolean doNotAskAgain) {
                        if (doNotAskAgain) {
                            showToast("Accordez les autorisations manuellement dans les réglages");
                        }
                    }
                });
    }

    private void checkAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        if (Environment.isExternalStorageManager()) {
            allFilesAccessPrompted = false;
            return;
        }
        if (allFilesAccessPrompted) {
            return;
        }
        allFilesAccessPrompted = true;
        new AlertDialog.Builder(this)
                .setTitle("Accès aux fichiers requis")
                .setMessage("Activez « Accès à tous les fichiers » pour pouvoir "
                        + "télécharger et gérer vos fichiers locaux.")
                .setPositiveButton("Ouvrir les réglages", (d, w) -> {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                })
                .setNegativeButton("Plus tard", null)
                .show();
    }

    // ==================== Utilitaires ====================

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    void showToast(String msg) {
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }
}
