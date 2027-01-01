package com.leohao.android.alistlite.book;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Persistance TeraBook (SharedPreferences « terabook_store ») :
 * progression de lecture par livre, favoris, lectures récentes,
 * livres téléchargés hors-ligne et préférences du lecteur.
 * <p>
 * Sérialisation JSON via org.json (intégré à Android), aucune dépendance ajoutée.
 */
public final class BookStore {

    private static final String PREFS = "terabook_store";
    private static final String KEY_PROGRESS = "progress_json";
    private static final String KEY_FAVORITES = "favorite_paths_json";
    private static final String KEY_RECENTS = "recent_paths_json";
    private static final String KEY_DOWNLOADED = "downloaded_paths_json";
    private static final String KEY_FONT_SIZE = "reader_font_size";
    private static final String KEY_NIGHT = "reader_night";
    private static final int MAX_RECENTS = 30;

    private final SharedPreferences prefs;

    public BookStore(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- Progression ----------

    public static class Progress {
        public int index = 0;       // page (PDF) ou chapitre/bloc (EPUB/TXT)
        public int total = 0;
        public int percent = 0;
        public String name = "";
        public long updatedAt = 0;

        public int percent() {
            if (percent > 0) {
                return Math.min(100, percent);
            }
            if (total > 0) {
                return Math.min(100, Math.round(index * 100f / total));
            }
            return 0;
        }
    }

    public Progress getProgress(String path) {
        JSONObject all = readObject(KEY_PROGRESS);
        JSONObject item = all.optJSONObject(path);
        if (item == null) {
            return new Progress();
        }
        Progress p = new Progress();
        p.index = item.optInt("i", 0);
        p.total = item.optInt("t", 0);
        p.percent = item.optInt("p", 0);
        p.name = item.optString("n", "");
        p.updatedAt = item.optLong("u", 0);
        return p;
    }

    public void saveProgress(String path, String name, int index, int total) {
        JSONObject all = readObject(KEY_PROGRESS);
        JSONObject item = new JSONObject();
        try {
            item.put("i", Math.max(0, index));
            item.put("t", Math.max(0, total));
            item.put("p", total > 0 ? Math.min(100, Math.round(index * 100f / total)) : 0);
            item.put("n", name == null ? "" : name);
            item.put("u", System.currentTimeMillis());
            all.put(path, item);
        } catch (Exception ignored) {
        }
        prefs.edit().putString(KEY_PROGRESS, all.toString()).apply();
        addRecent(path);
    }

    /** Livre en cours de lecture le plus récent (pour la carte héro), ou null. */
    public String latestInProgressPath() {
        JSONObject all = readObject(KEY_PROGRESS);
        String best = null;
        long bestTime = -1;
        java.util.Iterator<String> keys = all.keys();
        while (keys.hasNext()) {
            String path = keys.next();
            JSONObject item = all.optJSONObject(path);
            if (item == null) {
                continue;
            }
            int percent = item.optInt("p", 0);
            long time = item.optLong("u", 0);
            if (percent > 0 && percent < 100 && time > bestTime) {
                bestTime = time;
                best = path;
            }
        }
        return best;
    }

    // ---------- Favoris ----------

    public boolean isFavorite(String path) {
        return readPathSet(KEY_FAVORITES).contains(path);
    }

    public boolean toggleFavorite(String path) {
        Set<String> set = readPathSet(KEY_FAVORITES);
        boolean added;
        if (set.contains(path)) {
            set.remove(path);
            added = false;
        } else {
            set.add(path);
            added = true;
        }
        writePathSet(KEY_FAVORITES, set);
        return added;
    }

    public Set<String> favoritePaths() {
        return readPathSet(KEY_FAVORITES);
    }

    // ---------- Lectures récentes ----------

    public void addRecent(String path) {
        List<String> list = readPathList(KEY_RECENTS);
        list.remove(path);
        list.add(0, path);
        while (list.size() > MAX_RECENTS) {
            list.remove(list.size() - 1);
        }
        writePathList(KEY_RECENTS, list);
    }

    public List<String> recents() {
        return readPathList(KEY_RECENTS);
    }

    // ---------- Hors-ligne ----------

    public void registerDownloaded(String path) {
        Set<String> set = readPathSet(KEY_DOWNLOADED);
        set.add(path);
        writePathSet(KEY_DOWNLOADED, set);
    }

    public boolean isDownloaded(String path) {
        return readPathSet(KEY_DOWNLOADED).contains(path);
    }

    public Set<String> downloadedPaths() {
        return readPathSet(KEY_DOWNLOADED);
    }

    // ---------- Préférences du lecteur ----------

    public float readerFontSizeSp() {
        return prefs.getFloat(KEY_FONT_SIZE, 19f);
    }

    public void setReaderFontSizeSp(float sp) {
        float clamped = Math.max(14f, Math.min(30f, sp));
        prefs.edit().putFloat(KEY_FONT_SIZE, clamped).apply();
    }

    public boolean readerNight() {
        return prefs.getBoolean(KEY_NIGHT, false);
    }

    public void setReaderNight(boolean night) {
        prefs.edit().putBoolean(KEY_NIGHT, night).apply();
    }

    // ---------- JSON helpers ----------

    private JSONObject readObject(String key) {
        String text = prefs.getString(key, null);
        if (text == null) {
            return new JSONObject();
        }
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private Set<String> readPathSet(String key) {
        Set<String> set = new HashSet<>();
        set.addAll(readPathList(key));
        return set;
    }

    private List<String> readPathList(String key) {
        List<String> list = new ArrayList<>();
        String text = prefs.getString(key, null);
        if (text == null) {
            return list;
        }
        try {
            JSONArray arr = new JSONArray(text);
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "");
                if (!v.isEmpty()) {
                    list.add(v);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private void writePathSet(String key, Set<String> set) {
        List<String> list = new ArrayList<>(set);
        Collections.sort(list);
        writePathList(key, list);
    }

    private void writePathList(String key, List<String> list) {
        JSONArray arr = new JSONArray();
        for (String v : list) {
            arr.put(v);
        }
        prefs.edit().putString(key, arr.toString()).apply();
    }
}
