package com.leohao.android.alistlite;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.Html;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.leohao.android.alistlite.book.BookCache;
import com.leohao.android.alistlite.book.BookFormats;
import com.leohao.android.alistlite.book.BookStore;
import com.leohao.android.alistlite.book.OpenListApi;
import com.leohao.android.alistlite.model.Alist;
import com.leohao.android.alistlite.util.AppLog;
import com.leohao.android.alistlite.util.Constants;
import com.leohao.android.alistlite.util.SharedDataHelper;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Lecteur TeraBook intégré.
 * <ul>
 *   <li><b>PDF</b> : uniquement via l'option explicite « Lecteur rapide intégré »
 *       du menu long-presse — rendu page par page ({@code PdfRenderer}), tap gauche/droite,
 *       curseur de pagination, reprise à la page sauvegardée. Par défaut, les PDF
 *       s'ouvrent dans la visionneuse d'origine d'OpenList (WebView, toutes
 *       ses fonctionnalités : zoom, recherche, vignettes, plein écran…),
 *       exactement comme dans l'ancienne interface.</li>
 *   <li><b>EPUB</b> : décompression + lecture de l'OPF (spine), chapitres défilants.</li>
 *   <li><b>TXT/MD</b> : découpage en blocs défilants.</li>
 *   <li><b>MOBI/AZW3/CBZ…</b> : téléchargement puis ouverture externe / partage.</li>
 * </ul>
 * Le livre est d'abord cherché dans le cache local ; sinon il est téléchargé
 * depuis le montage Terabox (OpenList) avec progression, puis mis en cache.
 * Entrées : {@link #EXTRA_PATH} (chemin OpenList), {@link #EXTRA_TITLE}.
 */
public class ReaderActivity extends AppCompatActivity {

    public static final String EXTRA_PATH = "book_path";
    public static final String EXTRA_TITLE = "book_title";
    /** Archive conteneur si le livre est une entrée d'archive (ZIP/RAR/7z). */
    public static final String EXTRA_ARCHIVE_PATH = "archive_path";
    /** Chemin intérieur à l'archive si le livre est une entrée d'archive. */
    public static final String EXTRA_INNER_PATH = "inner_path";

    private static final String TAG = "TeraBookReader";
    private static final int READER_DAY_BG = 0xFFFAF5EC;
    private static final int READER_NIGHT_BG = 0xFF171310;
    private static final int READER_DAY_BAR = 0xFFFFFFFF;
    private static final int READER_NIGHT_BAR = 0xFF241D18;
    private static final int READER_DAY_TEXT = 0xFF211A13;
    private static final int READER_NIGHT_TEXT = 0xFFF3EAD9;

    private enum Mode {PDF, TEXT, UNSUPPORTED}

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String bookPath;
    private String bookTitle;
    private String archivePath;
    private String innerPath;
    private File localFile;
    private BookStore store;
    private Mode mode = Mode.UNSUPPORTED;

    // PDF
    private PdfRenderer pdfRenderer;
    private ParcelFileDescriptor pdfDescriptor;
    private int pdfPageCount = 0;
    private int pdfPage = 0;
    private Bitmap pdfBitmap;

    // Texte (EPUB / TXT)
    private final List<String> units = new ArrayList<>();
    private final List<String> unitTitles = new ArrayList<>();
    private int unitIndex = 0;

    // Vues
    private TextView tvTitle;
    private ScrollView svText;
    private TextView tvText;
    private View pdfContainer;
    private ImageView ivPdfPage;
    private LinearLayout llUnsupported;
    private TextView tvUnsupportedMsg;
    private LinearLayout llDownloading;
    private ProgressBar pbDownload;
    private TextView tvDownloadPercent;
    private TextView tvDownloadTitle;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private SeekBar seekPage;
    private TextView tvPageLabel;
    private ImageButton btnPrev;
    private ImageButton btnNext;

    private boolean updatingSeek = false;
    private boolean chromeVisible = true;
    private final Runnable hideChromeRunnable = () -> setChromeVisible(false);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_reader);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        bookPath = getIntent().getStringExtra(EXTRA_PATH);
        bookTitle = getIntent().getStringExtra(EXTRA_TITLE);
        archivePath = getIntent().getStringExtra(EXTRA_ARCHIVE_PATH);
        innerPath = getIntent().getStringExtra(EXTRA_INNER_PATH);
        if (TextUtils.isEmpty(bookPath)) {
            Toast.makeText(this, "Livre introuvable", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (TextUtils.isEmpty(bookTitle)) {
            String fileName = bookPath.substring(bookPath.lastIndexOf('/') + 1);
            bookTitle = BookFormats.cleanTitle(fileName);
        }
        store = new BookStore(this);

        bindViews();
        tvTitle.setText(bookTitle);
        tvDownloadTitle.setText(bookTitle);
        applyReaderPrefs();
        wireControls();

        localFile = BookCache.fileFor(this, bookPath);
        if (BookCache.hasLocalCopy(this, bookPath)) {
            bg.execute(() -> openLocalFile());
        } else {
            downloadThenOpen();
        }
    }

    private void bindViews() {
        tvTitle = findViewById(R.id.tv_reader_title);
        svText = findViewById(R.id.sv_text);
        tvText = findViewById(R.id.tv_text);
        pdfContainer = findViewById(R.id.pdf_container);
        ivPdfPage = findViewById(R.id.iv_pdf_page);
        llUnsupported = findViewById(R.id.ll_unsupported);
        tvUnsupportedMsg = findViewById(R.id.tv_unsupported_msg);
        llDownloading = findViewById(R.id.ll_downloading);
        pbDownload = findViewById(R.id.pb_download);
        tvDownloadPercent = findViewById(R.id.tv_download_percent);
        tvDownloadTitle = findViewById(R.id.tv_download_title);
        topBar = findViewById(R.id.reader_top_bar);
        bottomBar = findViewById(R.id.reader_bottom_bar);
        seekPage = findViewById(R.id.seek_page);
        tvPageLabel = findViewById(R.id.tv_page_label);
        btnPrev = findViewById(R.id.btn_page_prev);
        btnNext = findViewById(R.id.btn_page_next);
    }

    private void wireControls() {
        findViewById(R.id.btn_reader_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_reader_toc).setOnClickListener(v -> showSommaire());
        findViewById(R.id.btn_reader_night).setOnClickListener(v -> {
            store.setReaderNight(!store.readerNight());
            applyReaderPrefs();
        });
        findViewById(R.id.btn_reader_font_minus).setOnClickListener(v ->
                setFontSize(store.readerFontSizeSp() - 2f));
        findViewById(R.id.btn_reader_font_plus).setOnClickListener(v ->
                setFontSize(store.readerFontSizeSp() + 2f));
        btnPrev.setOnClickListener(v -> goTo(currentIndex() - 1));
        btnNext.setOnClickListener(v -> goTo(currentIndex() + 1));
        findViewById(R.id.tap_zone_prev).setOnClickListener(v -> goTo(currentIndex() - 1));
        findViewById(R.id.tap_zone_next).setOnClickListener(v -> goTo(currentIndex() + 1));
        findViewById(R.id.tap_zone_center).setOnClickListener(v -> toggleChrome());
        findViewById(R.id.btn_open_external).setOnClickListener(v -> openExternal());
        findViewById(R.id.btn_share_file).setOnClickListener(v -> shareFile());
        seekPage.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && !updatingSeek) {
                    tvPageLabel.setText(progressLabel(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                ui.removeCallbacks(hideChromeRunnable);
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                goTo(seekBar.getProgress());
                scheduleHideChrome();
            }
        });
    }

    // ==================== Chargement ====================

    private void downloadThenOpen() {
        ui.post(() -> {
            llDownloading.setVisibility(View.VISIBLE);
            svText.setVisibility(View.GONE);
            pdfContainer.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
        });
        bg.execute(() -> {
            try {
                Alist alist = Alist.getInstance();
                if (alist == null || !alist.hasRunning()) {
                    throw new Exception("Le service Terabox n'est pas démarré");
                }
                OpenListApi api = new OpenListApi(alist.getServerAddress());
                String password = SharedDataHelper.getInstance()
                        .getStringShareData(Constants.ANDROID_SHARED_DATA_KEY_ADMIN_PASSWORD);
                if (TextUtils.isEmpty(password)) {
                    password = Constants.ALIST_DEFAULT_PASSWORD;
                }
                String username = "admin";
                try {
                    username = alist.getAdminUser();
                } catch (Exception ignored) {
                }
                api.login(username, password);
                OpenListApi.ProgressCallback callback = percent -> ui.post(() -> {
                    if (percent >= 0) {
                        pbDownload.setProgress(percent);
                        tvDownloadPercent.setText(percent + " %");
                    } else {
                        tvDownloadPercent.setText("…");
                    }
                });
                if (!TextUtils.isEmpty(archivePath)) {
                    // Livre dans une archive : seul ce fichier est extrait,
                    // jamais l'archive entière (plusieurs Go).
                    api.downloadArchiveEntry(archivePath, innerPath, localFile, callback);
                } else {
                    api.download(bookPath, localFile, callback);
                }
                store.registerDownloaded(bookPath);
                ui.post(() -> llDownloading.setVisibility(View.GONE));
                openLocalFile();
            } catch (Exception e) {
                AppLog.e(TAG, "download failed", e);
                ui.post(() -> {
                    llDownloading.setVisibility(View.GONE);
                    showUnsupported("Impossible de récupérer ce livre depuis Terabox.\n\n"
                            + e.getMessage());
                });
            }
        });
    }

    /** Ouvre le fichier local selon son format. À appeler sur thread background. */
    private void openLocalFile() {
        try {
            String ext = BookFormats.extensionOf(localFile.getName());
            if (BookFormats.PDF.contains(ext)) {
                initPdf();
                ui.post(() -> {
                    if (!TextUtils.isEmpty(archivePath) && tryOpenExternalSilent()) {
                        // PDF d'archive : visionneuse système complète (zoom, recherche…)
                        // quand elle existe ; sinon repli sur le lecteur intégré ci-dessous.
                        finish();
                        return;
                    }
                    mode = Mode.PDF;
                    svText.setVisibility(View.GONE);
                    pdfContainer.setVisibility(View.VISIBLE);
                    bottomBar.setVisibility(View.VISIBLE);
                    int saved = clampIndex(store.getProgress(bookPath).index, pdfPageCount);
                    renderPdfPage(saved);
                });
            } else if (BookFormats.EPUB.contains(ext)) {
                parseEpub(localFile);
                showTextMode();
            } else if (BookFormats.TEXT.contains(ext)) {
                parseTextFile(localFile);
                showTextMode();
            } else {
                ui.post(() -> showUnsupported(
                        "Le format « " + ext.toUpperCase(Locale.ROOT) + " » n'est pas lu nativement "
                                + "par TeraBook. Le fichier est téléchargé : ouvrez-le avec votre "
                                + "liseuse habituelle (Librera, Moon+ Reader, OfficeReader…)."));
            }
        } catch (Exception e) {
            AppLog.e(TAG, "open local file failed", e);
            ui.post(() -> showUnsupported("Ce livre n'a pas pu être ouvert.\n\n" + e.getMessage()));
        }
    }

    private void showTextMode() {
        int saved = clampIndex(store.getProgress(bookPath).index, units.size());
        ui.post(() -> {
            mode = Mode.TEXT;
            svText.setVisibility(View.VISIBLE);
            pdfContainer.setVisibility(View.GONE);
            bottomBar.setVisibility(View.VISIBLE);
            llUnsupported.setVisibility(View.GONE);
            showUnit(saved);
        });
    }

    // ==================== PDF ====================

    private void initPdf() throws Exception {
        pdfDescriptor = ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY);
        pdfRenderer = new PdfRenderer(pdfDescriptor);
        pdfPageCount = pdfRenderer.getPageCount();
        if (pdfPageCount <= 0) {
            throw new Exception("PDF sans page");
        }
    }

    private void renderPdfPage(int page) {
        if (pdfRenderer == null) {
            return;
        }
        page = clampIndex(page, pdfPageCount);
        PdfRenderer.Page currentPage = null;
        try {
            currentPage = pdfRenderer.openPage(page);
            int targetWidth = pdfContainer.getWidth();
            if (targetWidth <= 0) {
                targetWidth = getResources().getDisplayMetrics().widthPixels;
            }
            targetWidth = Math.min(1600, targetWidth * 2);
            float scale = targetWidth / (float) currentPage.getWidth();
            int width = Math.max(1, Math.round(currentPage.getWidth() * scale));
            int height = Math.max(1, Math.round(currentPage.getHeight() * scale));
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint white = new Paint();
            white.setColor(Color.WHITE);
            canvas.drawRect(0, 0, width, height, white);
            currentPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            if (pdfBitmap != null && !pdfBitmap.isRecycled()) {
                pdfBitmap.recycle();
            }
            pdfBitmap = bitmap;
            pdfPage = page;
            ivPdfPage.setImageBitmap(bitmap);
            updateBottomBar(page, pdfPageCount);
            saveProgress();
        } catch (Exception e) {
            AppLog.e(TAG, "renderPdfPage failed", e);
            Toast.makeText(this, "Page illisible", Toast.LENGTH_SHORT).show();
        } finally {
            if (currentPage != null) {
                currentPage.close();
            }
        }
    }

    // ==================== EPUB / TXT ====================

    private void parseTextFile(File file) throws Exception {
        byte[] bytes = readAll(file);
        String text = new String(bytes, Charset.forName("UTF-8"));
        units.clear();
        unitTitles.clear();
        final int chunkSize = 4500;
        int start = 0;
        int number = 1;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + chunkSize);
            if (end < text.length()) {
                int cut = Math.max(text.lastIndexOf("\n\n", end), text.lastIndexOf('\n', end));
                if (cut > start + chunkSize / 2) {
                    end = cut;
                }
            }
            String chunk = text.substring(start, end).trim();
            if (!chunk.isEmpty()) {
                units.add(chunk);
                unitTitles.add("Bloc " + number);
                number++;
            }
            start = end;
        }
        if (units.isEmpty()) {
            throw new Exception("Fichier texte vide");
        }
    }

    private void parseEpub(File file) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        ZipInputStream zin = new ZipInputStream(new FileInputStream(file), Charset.forName("UTF-8"));
        ZipEntry entry;
        byte[] buffer = new byte[16 * 1024];
        while ((entry = zin.getNextEntry()) != null) {
            if (entry.isDirectory()) {
                continue;
            }
            String name = entry.getName();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml")
                    || lower.endsWith(".xml") || lower.endsWith(".opf")) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                int read;
                while ((read = zin.read(buffer)) != -1) {
                    baos.write(buffer, 0, read);
                }
                entries.put(name, baos.toByteArray());
            }
            zin.closeEntry();
        }
        zin.close();

        byte[] containerBytes = entries.get("META-INF/container.xml");
        if (containerBytes == null) {
            throw new Exception("EPUB invalide (container.xml absent)");
        }
        Document container = parseXml(containerBytes);
        NodeList roots = container.getElementsByTagName("rootfile");
        if (roots.getLength() == 0) {
            throw new Exception("EPUB invalide (fichier OPF introuvable)");
        }
        String opfPath = ((Element) roots.item(0)).getAttribute("full-path");
        byte[] opfBytes = entries.get(opfPath);
        if (opfBytes == null) {
            throw new Exception("EPUB invalide (OPF absent)");
        }
        String opfDir = "";
        int slash = opfPath.lastIndexOf('/');
        if (slash >= 0) {
            opfDir = opfPath.substring(0, slash + 1);
        }
        Document opf = parseXml(opfBytes);
        Map<String, String> manifest = new HashMap<>();
        NodeList items = opf.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            manifest.put(item.getAttribute("id"), item.getAttribute("href"));
        }
        NodeList spineRefs = opf.getElementsByTagName("itemref");

        units.clear();
        unitTitles.clear();
        for (int i = 0; i < spineRefs.getLength(); i++) {
            Element ref = (Element) spineRefs.item(i);
            String href = manifest.get(ref.getAttribute("idref"));
            if (href == null) {
                continue;
            }
            String entryPath = opfDir + Uri.decode(href);
            byte[] htmlBytes = entries.get(entryPath);
            if (htmlBytes == null) {
                // Tolérance : recherche insensible à la casse / préfixe "./"
                htmlBytes = findEntry(entries, entryPath);
            }
            if (htmlBytes == null) {
                continue;
            }
            String html = new String(htmlBytes, Charset.forName("UTF-8"));
            String text = htmlToText(html);
            if (text.length() < 40) {
                continue; // page de titre / crédits quasi vide
            }
            units.add(text);
            unitTitles.add(chapterTitle(html, units.size() + 1));
        }
        if (units.isEmpty()) {
            throw new Exception("EPUB sans contenu lisible");
        }
    }

    private static byte[] findEntry(Map<String, byte[]> entries, String path) {
        String wanted = path.replace("./", "");
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            if (e.getKey().replace("./", "").equalsIgnoreCase(wanted)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Document parseXml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setExpandEntityReferences(false);
        try {
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        } catch (Exception ignored) {
        }
        return factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(bytes));
    }

    static String htmlToText(String html) {
        String t = html == null ? "" : html;
        t = t.replaceAll("(?is)<script.*?</script>|<style.*?</style>", " ");
        t = t.replaceAll("(?i)<br[^>]*>", "\n");
        t = t.replaceAll("(?i)</(p|div|h[1-6]|li|tr|blockquote)>", "\n");
        t = t.replaceAll("(?i)<li[^>]*>", "\n• ");
        t = t.replaceAll("(?i)<img[^>]*>", " ");
        t = t.replaceAll("<[^>]+>", " ");
        String decoded = Html.fromHtml(t).toString();
        decoded = decoded.replaceAll("[ \\t\\x0B\\f]+", " ");
        decoded = decoded.replaceAll("\\s*\n\\s*", "\n");
        decoded = decoded.replaceAll("\n{3,}", "\n\n");
        return decoded.trim();
    }

    private static String chapterTitle(String html, int fallbackNumber) {
        String title = extractTag(html, "title");
        if (title.isEmpty()) {
            title = extractTag(html, "h1");
        }
        if (title.isEmpty()) {
            title = extractTag(html, "h2");
        }
        title = htmlToText(title).replace("\n", " ").trim();
        if (title.length() > 60) {
            title = title.substring(0, 60).trim() + "…";
        }
        return title.isEmpty() ? "Chapitre " + fallbackNumber : title;
    }

    private static String extractTag(String html, String tag) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?is)<" + tag + "[^>]*>(.*?)</" + tag + ">")
                .matcher(html == null ? "" : html);
        return m.find() ? m.group(1) : "";
    }

    private static byte[] readAll(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                baos.write(buffer, 0, read);
            }
            return baos.toByteArray();
        } finally {
            in.close();
        }
    }

    // ==================== Navigation ====================

    private int currentIndex() {
        return mode == Mode.PDF ? pdfPage : unitIndex;
    }

    private int totalUnits() {
        return mode == Mode.PDF ? pdfPageCount : units.size();
    }

    private void goTo(int index) {
        if (mode == Mode.PDF) {
            int target = clampIndex(index, pdfPageCount);
            if (target == pdfPage) {
                return;
            }
            renderPdfPage(target);
        } else if (mode == Mode.TEXT) {
            int target = clampIndex(index, units.size());
            if (target == unitIndex) {
                return;
            }
            showUnit(target);
        }
        scheduleHideChrome();
    }

    private void showUnit(int index) {
        if (units.isEmpty()) {
            return;
        }
        unitIndex = clampIndex(index, units.size());
        tvText.setText(units.get(unitIndex));
        svText.scrollTo(0, 0);
        updateBottomBar(unitIndex, units.size());
        saveProgress();
    }

    private String progressLabel(int index) {
        return (index + 1) + " / " + Math.max(1, totalUnits());
    }

    private void updateBottomBar(int index, int total) {
        updatingSeek = true;
        seekPage.setMax(Math.max(0, total - 1));
        seekPage.setProgress(index);
        updatingSeek = false;
        tvPageLabel.setText(progressLabel(index));
        btnPrev.setEnabled(index > 0);
        btnNext.setEnabled(index < total - 1);
    }

    private void saveProgress() {
        if (store == null || totalUnits() <= 0) {
            return;
        }
        store.saveProgress(bookPath, bookTitle, currentIndex(), totalUnits());
    }

    private static int clampIndex(int index, int total) {
        if (total <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(total - 1, index));
    }

    private void showSommaire() {
        if (mode == Mode.PDF) {
            showGoToPageDialog();
        } else if (mode == Mode.TEXT && !unitTitles.isEmpty()) {
            String[] titles = unitTitles.toArray(new String[0]);
            new AlertDialog.Builder(this)
                    .setTitle("Sommaire")
                    .setItems(titles, (dialog, which) -> goTo(which))
                    .setNegativeButton("Fermer", null)
                    .show();
        }
    }

    private void showGoToPageDialog() {
        EditText input = new EditText(this);
        input.setHint("Numéro de page (1-" + pdfPageCount + ")");
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(this)
                .setTitle("Aller à la page")
                .setView(input)
                .setPositiveButton("Aller", (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    if (!text.isEmpty()) {
                        goTo(Integer.parseInt(text) - 1);
                    }
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    // ==================== Apparence ====================

    private void applyReaderPrefs() {
        boolean night = store != null && store.readerNight();
        int bg = night ? READER_NIGHT_BG : READER_DAY_BG;
        int bar = night ? READER_NIGHT_BAR : READER_DAY_BAR;
        int textColor = night ? READER_NIGHT_TEXT : READER_DAY_TEXT;
        View readerRoot = findViewById(R.id.reader_root);
        if (readerRoot != null) {
            readerRoot.setBackgroundColor(bg);
        }
        getWindow().setBackgroundDrawableResource(night ? android.R.color.black : android.R.color.white);
        topBar.setBackgroundColor(bar);
        bottomBar.setBackgroundColor(bar);
        svText.setBackgroundColor(bg);
        tvText.setTextColor(textColor);
        tvText.setTextSize(store != null ? store.readerFontSizeSp() : 19f);
    }

    private void setFontSize(float sp) {
        if (store == null) {
            return;
        }
        store.setReaderFontSizeSp(sp);
        tvText.setTextSize(store.readerFontSizeSp());
        if (mode == Mode.PDF) {
            Toast.makeText(this, "Taille de police (textes EPUB/TXT)", Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleChrome() {
        setChromeVisible(!chromeVisible);
        if (chromeVisible) {
            scheduleHideChrome();
        }
    }

    private void setChromeVisible(boolean visible) {
        chromeVisible = visible;
        topBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (totalUnits() > 0) {
            bottomBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    private void scheduleHideChrome() {
        ui.removeCallbacks(hideChromeRunnable);
        ui.postDelayed(hideChromeRunnable, 3500);
    }

    private void showUnsupported(String message) {
        mode = Mode.UNSUPPORTED;
        llDownloading.setVisibility(View.GONE);
        svText.setVisibility(View.GONE);
        pdfContainer.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        tvUnsupportedMsg.setText(message);
        llUnsupported.setVisibility(View.VISIBLE);
    }

    // ==================== Externe / partage ====================

    private Uri localFileUri() {
        return FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", localFile);
    }

    /** Tente d'ouvrir le fichier local dans une application externe. @return true si une app a répondu. */
    private boolean tryOpenExternalSilent() {
        try {
            String ext = BookFormats.extensionOf(localFile.getName());
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(localFileUri(), mimeFor(ext));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void openExternal() {
        if (localFile == null || !localFile.exists()) {
            Toast.makeText(this, "Fichier non téléchargé", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!tryOpenExternalSilent()) {
            Toast.makeText(this, "Aucune application de lecture trouvée. "
                    + "Installez Librera ou Moon+ Reader.", Toast.LENGTH_LONG).show();
        }
    }

    private void shareFile() {
        if (localFile == null || !localFile.exists()) {
            Toast.makeText(this, "Fichier non téléchargé", Toast.LENGTH_SHORT).show();
            return;
        }
        String ext = BookFormats.extensionOf(localFile.getName());
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(mimeFor(ext));
        intent.putExtra(Intent.EXTRA_STREAM, localFileUri());
        intent.putExtra(Intent.EXTRA_TITLE, bookTitle);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, "Partager le livre"));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Aucune application de partage", Toast.LENGTH_SHORT).show();
        }
    }

    static String mimeFor(String ext) {
        if ("pdf".equals(ext)) return "application/pdf";
        if ("epub".equals(ext)) return "application/epub+zip";
        if ("mobi".equals(ext)) return "application/x-mobipocket-ebook";
        if ("azw3".equals(ext) || "azw".equals(ext)) return "application/vnd.amazon.ebook";
        if ("cbz".equals(ext)) return "application/x-cbz";
        if ("cbr".equals(ext)) return "application/x-cbr";
        if ("djvu".equals(ext)) return "image/vnd.djvu";
        if ("txt".equals(ext)) return "text/plain";
        if ("md".equals(ext)) return "text/markdown";
        return "*/*";
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveProgress();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(hideChromeRunnable);
        bg.shutdownNow();
        if (pdfBitmap != null && !pdfBitmap.isRecycled()) {
            pdfBitmap.recycle();
        }
        if (pdfRenderer != null) {
            try {
                pdfRenderer.close();
            } catch (Exception ignored) {
            }
        }
        if (pdfDescriptor != null) {
            try {
                pdfDescriptor.close();
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            goTo(currentIndex() + 1);
            return true;
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
            goTo(currentIndex() - 1);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
