package com.leohao.android.alistlite.book;

import android.content.Context;

import java.io.File;

/**
 * Cache local des livres téléchargés depuis Terabox (hors-ligne).
 * Les fichiers vivent dans {@code cacheDir/books} et sont nommés
 * {@code <titre>-<hash du chemin>.<ext>} pour éviter toute collision.
 */
public final class BookCache {

    private BookCache() {
    }

    public static File rootDir(Context context) {
        File dir = new File(context.getCacheDir(), "books");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File fileFor(Context context, String openListPath) {
        String name = openListPath == null ? "livre" : openListPath;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        String clean = BookFormats.sanitizeFileName(name);
        // Insérer le hash AVANT l'extension pour garder un ".pdf"/".epub" exploitable
        int dot = clean.lastIndexOf('.');
        String suffix = "-" + Integer.toHexString(pathHash(openListPath == null ? "" : openListPath));
        String hashed = dot > 0
                ? clean.substring(0, dot) + suffix + clean.substring(dot)
                : clean + suffix;
        return new File(rootDir(context), hashed);
    }

    public static boolean hasLocalCopy(Context context, String openListPath) {
        File f = fileFor(context, openListPath);
        return f.exists() && f.length() > 0;
    }

    public static int pathHash(String path) {
        int h = 0;
        for (int i = 0; i < path.length(); i++) {
            h = h * 31 + path.charAt(i);
        }
        return Math.abs(h);
    }
}
