package com.leohao.android.alistlite.book;

import android.net.Uri;
import android.text.TextUtils;

import com.leohao.android.alistlite.util.AppLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;

/**
 * Client de l'API OpenList/AList embarquée (127.0.0.1), pensée pour TeraBook :
 * <ul>
 *   <li>détection du montage <b>Terabox</b> ({@code driver == "Terabox"}) ;</li>
 *   <li>navigation {@code POST /api/fs/list} et résolution {@code POST /api/fs/get}
 *       (URL de téléchargement directe du driver Terabox) ;</li>
 *   <li>balayage récursif de la bibliothèque pour ne garder que les livres ;</li>
 *   <li>téléchargement hors-ligne avec progression.</li>
 * </ul>
 * Authentification : login administrateur (mot de passe stocké par l'app, comme
 * l'ancien « un clic pour se connecter »), le token est gardé en mémoire.
 * Toutes les méthodes sont bloquantes : à appeler hors du thread UI.
 */
public class OpenListApi {

    private static final String TAG = "TeraBookApi";
    private static final int TIMEOUT_MS = 15000;
    private static final int DOWNLOAD_TIMEOUT_MS = 60000;
    /** Garde-fous du balayage bibliothèque. */
    private static final int MAX_SCAN_DIRS = 600;
    private static final int MAX_SCAN_BOOKS = 1500;
    private static final int MAX_SCAN_DEPTH = 6;

    public interface ProgressCallback {
        /** @param percent 0..100, ou -1 si indéterminé */
        void onProgress(int percent);
    }

    private final String baseUrl;
    private String token;

    public OpenListApi(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.baseUrl = base;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public boolean hasToken() {
        return !TextUtils.isEmpty(token);
    }

    /** Login administrateur ; le token est conservé pour les appels suivants. */
    public void login(String username, String password) throws Exception {
        JSONObject body = new JSONObject();
        body.put("username", TextUtils.isEmpty(username) ? "admin" : username);
        body.put("password", password == null ? "" : password);
        JSONObject resp = requestJson("POST", "/api/auth/login", body);
        checkOk(resp);
        JSONObject data = resp.optJSONObject("data");
        String t = data == null ? null : data.optString("token", null);
        if (TextUtils.isEmpty(t)) {
            throw new Exception("Terabox/OpenList : réponse de login sans token");
        }
        token = t;
    }

    /**
     * Cherche le premier montage Terabox actif.
     * @return chemin de montage (ex. {@code /terabox}) ou null si aucun Terabox n'est monté.
     */
    public String findTeraboxMount() throws Exception {
        JSONObject resp = requestJson("GET", "/api/admin/storage/list", null);
        checkOk(resp);
        JSONObject data = resp.optJSONObject("data");
        JSONArray arr = data == null ? null : data.optJSONArray("content");
        if (arr == null) {
            return null;
        }
        String fallback = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String driver = item.optString("driver", "");
            if (!"terabox".equalsIgnoreCase(driver)) {
                continue;
            }
            String mount = item.optString("mount_path", "");
            if (TextUtils.isEmpty(mount)) {
                continue;
            }
            boolean disabled = item.optBoolean("disabled", false);
            String status = item.optString("status", "");
            if (!disabled && (TextUtils.isEmpty(status) || "work".equals(status))) {
                return mount;
            }
            if (fallback == null) {
                fallback = mount;
            }
        }
        return fallback;
    }

    /**
     * Liste un dossier du montage.
     * @param refresh force le rechargement côté Terabox (pull-to-refresh)
     */
    public List<BookItem> list(String path, boolean refresh) throws Exception {
        JSONObject body = new JSONObject();
        body.put("path", path);
        body.put("password", "");
        body.put("page", 1);
        body.put("per_page", 0);
        body.put("refresh", refresh);
        JSONObject resp = requestJson("POST", "/api/fs/list", body);
        checkOk(resp);
        JSONObject data = resp.optJSONObject("data");
        JSONArray arr = data == null ? null : data.optJSONArray("content");
        List<BookItem> items = new ArrayList<>();
        if (arr == null) {
            return items;
        }
        String parent = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) {
                continue;
            }
            String name = obj.optString("name", "");
            if (TextUtils.isEmpty(name)) {
                continue;
            }
            items.add(new BookItem(
                    joinPath(parent, name),
                    name,
                    obj.optBoolean("is_dir", false),
                    obj.optLong("size", 0),
                    parseModified(obj.optString("modified", "")),
                    obj.optString("thumb", "")));
        }
        sortForDisplay(items);
        return items;
    }

    /** Résout l'URL de téléchargement directe d'un fichier (driver Terabox). */
    public String getRawUrl(String path) throws Exception {
        JSONObject body = new JSONObject();
        body.put("path", path);
        body.put("password", "");
        JSONObject resp = requestJson("POST", "/api/fs/get", body);
        checkOk(resp);
        JSONObject data = resp.optJSONObject("data");
        if (data == null) {
            throw new Exception("Fichier introuvable : " + path);
        }
        String raw = data.optString("raw_url", "");
        if (TextUtils.isEmpty(raw)) {
            throw new Exception("URL de téléchargement indisponible pour ce fichier");
        }
        if (raw.startsWith("/")) {
            return baseUrl + raw;
        }
        return raw;
    }

    /**
     * Liste un dossier <b>à l'intérieur d'une archive</b> (ZIP/RAR/7z) via
     * {@code POST /api/fs/archive/list}. Les entrées portent un chemin logique
     * {@code <archive>!/<entrée>} et les références archive/intérieur.
     * Seuls les dossiers et les fichiers livres/archives sont retournés.
     */
    public List<BookItem> listArchive(String archivePath, String innerPath, boolean refresh)
            throws Exception {
        String inner = normalizeInnerPath(innerPath);
        JSONObject body = new JSONObject();
        body.put("path", archivePath);
        body.put("inner_path", inner);
        body.put("password", "");
        body.put("archive_pass", "");
        body.put("page", 1);
        body.put("per_page", 0);
        body.put("refresh", refresh);
        JSONObject resp = requestJson("POST", "/api/fs/archive/list", body);
        checkOk(resp);
        JSONObject data = resp.optJSONObject("data");
        JSONArray arr = data == null ? null : data.optJSONArray("content");
        List<BookItem> items = new ArrayList<>();
        if (arr == null) {
            return items;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) {
                continue;
            }
            String name = obj.optString("name", "");
            if (TextUtils.isEmpty(name)) {
                continue;
            }
            boolean isDir = obj.optBoolean("is_dir", false);
            if (!isDir && !BookFormats.isBookFile(name)) {
                continue;
            }
            String childInner = joinInner(inner, name);
            items.add(new BookItem(
                    archivePath + "!" + childInner,
                    name,
                    isDir,
                    obj.optLong("size", 0),
                    parseModified(obj.optString("modified", "")),
                    "",
                    archivePath,
                    childInner));
        }
        sortForDisplay(items);
        return items;
    }

    /**
     * Signature d'accès directe à une archive ({@code POST /api/fs/archive/meta}).
     * Vide sauf si le dossier est protégé par mot de passe ou si le serveur
     * exige une signature globale — auquel cas {@code /ae} la requiert.
     */
    public String getArchiveSign(String archivePath) throws Exception {
        JSONObject body = new JSONObject();
        body.put("path", archivePath);
        body.put("password", "");
        body.put("refresh", false);
        JSONObject resp = requestJson("POST", "/api/fs/archive/meta", body);
        checkOk(resp);
        JSONObject data = resp.optJSONObject("data");
        return data == null ? "" : data.optString("sign", "");
    }

    /** Normalise un chemin intérieur : "" = racine, sinon "/a/b" sans slash final. */
    static String normalizeInnerPath(String innerPath) {
        if (innerPath == null) {
            return "";
        }
        String p = innerPath.trim();
        if (p.isEmpty() || "/".equals(p)) {
            return "";
        }
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    static String joinInner(String baseInner, String name) {
        String base = normalizeInnerPath(baseInner);
        return base.isEmpty() ? "/" + name : base + "/" + name;
    }

    /**
     * Balayage récursif (BFS borné) du montage Terabox : collect uniquement
     * les fichiers livres (PDF/EPUB/TXT/MOBI…), dossiers exclus.
     */
    public List<BookItem> scanBooks(String mountPath) {
        List<BookItem> books = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        queue.add(mountPath);
        int dirsSeen = 0;
        while (!queue.isEmpty() && books.size() < MAX_SCAN_BOOKS && dirsSeen < MAX_SCAN_DIRS) {
            String dir = queue.poll();
            if (dir == null || !visited.add(dir)) {
                continue;
            }
            dirsSeen++;
            int depth = depthOf(dir, mountPath);
            List<BookItem> children;
            try {
                children = list(dir, false);
            } catch (Exception e) {
                AppLog.w(TAG, "scan: listage impossible pour " + dir + " : " + e.getMessage());
                continue;
            }
            for (BookItem child : children) {
                if (child.isDir) {
                    if (depth < MAX_SCAN_DEPTH) {
                        queue.add(child.path);
                    }
                } else if (child.isBook()) {
                    books.add(child);
                }
            }
        }
        sortForDisplay(books);
        return books;
    }

    /**
     * Télécharge un livre Terabox vers {@code dest} (via l'URL directe du driver).
     * Le fichier partiel est supprimé en cas d'échec.
     */
    public void download(String path, File dest, ProgressCallback callback) throws Exception {
        downloadUrl(getRawUrl(path), dest, callback);
    }

    /**
     * Télécharge <b>un seul fichier</b> depuis une archive (ZIP/RAR/7z) vers
     * {@code dest}, via l'endpoint d'extraction interne du serveur
     * ({@code GET /ae/<archive>?inner=<entrée>&sign=<sign>}). Le serveur ne
     * transmet que les octets de ce fichier : une archive de plusieurs Go
     * ({@code books_part_*.zip}) n'est jamais rapatriée en entier.
     */
    public void downloadArchiveEntry(String archivePath, String innerPath, File dest,
                                     ProgressCallback callback) throws Exception {
        String sign = "";
        try {
            sign = getArchiveSign(archivePath);
        } catch (Exception ignored) {
            // Signature seulement requise pour les dossiers protégés : on tente sans.
            sign = "";
        }
        StringBuilder url = new StringBuilder(baseUrl);
        url.append("/ae").append(Uri.encode(archivePath, "/"));
        url.append("?inner=").append(Uri.encode(normalizeInnerPath(innerPath), "/"));
        if (!TextUtils.isEmpty(sign)) {
            url.append("&sign=").append(Uri.encode(sign));
        }
        downloadUrl(url.toString(), dest, callback);
    }

    private void downloadUrl(String urlText, File dest, ProgressCallback callback) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        OutputStream out = null;
        try {
            URL url = new URL(urlText);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(DOWNLOAD_TIMEOUT_MS);
            conn.setReadTimeout(DOWNLOAD_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "*/*");
            if (!TextUtils.isEmpty(token) && urlText.startsWith(baseUrl)) {
                conn.setRequestProperty("Authorization", token);
            }
            int status = conn.getResponseCode();
            if (status >= 400) {
                throw new Exception("Téléchargement Terabox impossible (HTTP " + status + ")");
            }
            long total = conn.getContentLengthLong();
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            in = conn.getInputStream();
            out = new FileOutputStream(dest);
            byte[] buffer = new byte[64 * 1024];
            long done = 0;
            int lastPercent = -1;
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                done += read;
                if (callback != null && total > 0) {
                    int percent = (int) Math.min(100, done * 100 / total);
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        callback.onProgress(percent);
                    }
                }
            }
            out.flush();
            if (callback != null && lastPercent < 100) {
                callback.onProgress(100);
            }
        } catch (Exception e) {
            if (dest.exists()) {
                dest.delete();
            }
            throw e;
        } finally {
            closeQuietly(in);
            closeQuietly(out);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    // ---------- Internes ----------

    static String joinPath(String parent, String name) {
        if (TextUtils.isEmpty(parent) || "/".equals(parent)) {
            return "/" + name;
        }
        return parent + "/" + name;
    }

    private static int depthOf(String path, String mount) {
        String rel = path;
        if (mount != null && rel.startsWith(mount)) {
            rel = rel.substring(mount.length());
        }
        int depth = 0;
        for (int i = 0; i < rel.length(); i++) {
            if (rel.charAt(i) == '/') {
                depth++;
            }
        }
        return depth;
    }

    private static void sortForDisplay(List<BookItem> items) {
        Collections.sort(items, new Comparator<BookItem>() {
            @Override
            public int compare(BookItem a, BookItem b) {
                if (a.isDir != b.isDir) {
                    return a.isDir ? -1 : 1;
                }
                return BookFormats.normalize(a.displayTitle())
                        .compareTo(BookFormats.normalize(b.displayTitle()));
            }
        });
    }

    private static long parseModified(String text) {
        if (TextUtils.isEmpty(text)) {
            return 0;
        }
        String[] patterns = {"yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd"};
        for (String pattern : patterns) {
            try {
                SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.ROOT);
                Date date = format.parse(text);
                if (date != null) {
                    return date.getTime();
                }
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private void checkOk(JSONObject resp) throws Exception {
        int code = resp.optInt("code", -1);
        if (code != 200) {
            throw new Exception(resp.optString("message", "Erreur OpenList (" + code + ")"));
        }
    }

    private JSONObject requestJson(String method, String path, JSONObject body) throws Exception {
        String text = requestRaw(method, path, body == null ? null : body.toString());
        return new JSONObject(text);
    }

    private String requestRaw(String method, String path, String bodyText) throws Exception {
        if (TextUtils.isEmpty(baseUrl)) {
            throw new Exception("Adresse du service vide");
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(baseUrl + path).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json");
            if (!TextUtils.isEmpty(token)) {
                conn.setRequestProperty("Authorization", token);
            }
            if (bodyText != null) {
                byte[] bytes = bodyText.getBytes("UTF-8");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(bytes.length);
                OutputStream os = conn.getOutputStream();
                try {
                    os.write(bytes);
                } finally {
                    os.close();
                }
            }
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (stream == null) {
                stream = conn.getInputStream();
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(stream, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            reader.close();
            String text = sb.toString();
            AppLog.d(TAG, method + " " + path + " → " + status);
            if (TextUtils.isEmpty(text)) {
                throw new Exception("Réponse vide du service (HTTP " + status + ")");
            }
            return text;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
            }
        }
    }
}
