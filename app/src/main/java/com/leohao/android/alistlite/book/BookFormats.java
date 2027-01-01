package com.leohao.android.alistlite.book;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Formats de livres reconnus par TeraBook et helpers d'affichage.
 * Classe volontairement sans dépendance Android (testable en JVM pur).
 */
public final class BookFormats {

    /** PDF : lu page par page via {@code PdfRenderer}. */
    public static final Set<String> PDF = new HashSet<>(Arrays.asList("pdf"));
    /** EPUB : dézipé et rendu chapitre par chapitre. */
    public static final Set<String> EPUB = new HashSet<>(Arrays.asList("epub"));
    /** Texte brut : découpé en blocs. */
    public static final Set<String> TEXT = new HashSet<>(Arrays.asList("txt", "md"));
    /** Livres reconnus mais délégués à une application externe. */
    public static final Set<String> EXTERNAL = new HashSet<>(Arrays.asList(
            "mobi", "azw3", "azw", "cbz", "cbr", "djvu", "chm"));
    /**
     * Archives contenant des livres (ex. collections {@code books_part_*.zip}).
     * TeraBook les affiche comme des collections navigables et télécharge
     * les livres un par un depuis l'archive, sans rapatrier l'archive entière.
     */
    public static final Set<String> ARCHIVE_FILES = new HashSet<>(Arrays.asList(
            "zip", "rar", "7z"));

    private BookFormats() {
    }

    public static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isBookFile(String fileName) {
        String ext = extensionOf(fileName);
        return PDF.contains(ext) || EPUB.contains(ext) || TEXT.contains(ext)
                || EXTERNAL.contains(ext) || ARCHIVE_FILES.contains(ext);
    }

    /** True si le fichier est une archive de livres (ZIP/RAR/7z) navigable dans l'app. */
    public static boolean isArchiveFile(String fileName) {
        return ARCHIVE_FILES.contains(extensionOf(fileName));
    }

    public static boolean isNativeReadable(String fileName) {
        String ext = extensionOf(fileName);
        return PDF.contains(ext) || EPUB.contains(ext) || TEXT.contains(ext);
    }

    /** Étiquette courte affichée sur la couverture, ex. "PDF". */
    public static String formatLabel(String fileName) {
        String ext = extensionOf(fileName);
        return ext.toUpperCase(Locale.ROOT);
    }

    /**
     * Nom de fichier → titre lisible :
     * {@code Dune_-_Frank_Herbert.pdf} → {@code Dune - Frank Herbert}
     */
    public static String cleanTitle(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return "(sans titre)";
        }
        String ext = extensionOf(fileName);
        String base = ext.isEmpty() ? fileName : fileName.substring(0, fileName.length() - ext.length() - 1);
        base = base.replace('_', ' ').replaceAll("\\s+", " ").trim();
        base = base.replaceAll("(?i)^\\(\\d+\\)\\s*", "").trim();
        return base.isEmpty() ? fileName : base;
    }

    /** Initiales pour la couverture générée, ex. "Le Petit Prince" → "LP". */
    public static String initials(String title) {
        String clean = cleanTitle(title);
        StringBuilder sb = new StringBuilder();
        for (String word : clean.split("[^\\p{L}\\p{N}]+")) {
            if (word.isEmpty()) {
                continue;
            }
            if (sb.length() == 0 || sb.length() == 1) {
                sb.append(Character.toUpperCase(word.charAt(0)));
            }
            if (sb.length() >= 2) {
                break;
            }
        }
        if (sb.length() == 0) {
            String ext = extensionOf(title);
            return ext.isEmpty() ? "?" : ext.toUpperCase(Locale.ROOT);
        }
        return sb.toString();
    }

    /** Couleur de couverture déterministe (palette liseuse) dérivée du titre. */
    public static int coverColor(String title) {
        final int[] palette = {
                0xFF2F5D4A, 0xFF8A3324, 0xFF27435C, 0xFF6B4F9E,
                0xFF94592E, 0xFF1F6F6B, 0xFF7A2E4D, 0xFF3E4A2A,
                0xFF84403C, 0xFF31556B, 0xFF5C4A21, 0xFF503A63
        };
        int h = 0;
        String s = title == null ? "" : title;
        for (int i = 0; i < s.length(); i++) {
            h = h * 31 + s.charAt(i);
        }
        return palette[Math.abs(h % palette.length)];
    }

    /** Taille lisible : "12,4 Mo". */
    public static String humanSize(long bytes) {
        if (bytes < 0) {
            return "";
        }
        if (bytes < 1024) {
            return bytes + " o";
        }
        String[] units = {"Ko", "Mo", "Go"};
        double value = bytes / 1024.0;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.FRANCE, "%.1f %s", value, units[unit]);
    }

    /** Normalisation pour la recherche insensible aux accents et à la casse. */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String lowered = text.toLowerCase(Locale.ROOT);
        String decomposed = Normalizer.normalize(lowered, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{Mn}+", "").replace('_', ' ').replaceAll("\\s+", " ").trim();
    }

    /** Nom de fichier sûr pour le cache local. */
    public static String sanitizeFileName(String name) {
        if (name == null) {
            return "livre";
        }
        String clean = name.replaceAll("[^A-Za-z0-9._-]+", "_");
        clean = clean.replaceAll("^_+|_+$", "");
        if (clean.isEmpty()) {
            clean = "livre";
        }
        return clean.length() > 90 ? clean.substring(clean.length() - 90) : clean;
    }
}
