package com.leohao.android.alistlite.book;

/**
 * Un élément de la bibliothèque TeraBook : dossier ou fichier livre
 * provenant du montage Terabox (API OpenList {@code /api/fs/list}).
 */
public class BookItem {
    /** Chemin OpenList complet, ex. {@code /terabox/Livres/Dune.pdf} */
    public final String path;
    public final String name;
    public final boolean isDir;
    public final long size;
    /** Date de modification (epoch ms), 0 si inconnue */
    public final long modified;
    public final String thumb;

    public BookItem(String path, String name, boolean isDir, long size, long modified, String thumb) {
        this.path = path == null ? "" : path;
        this.name = name == null ? "" : name;
        this.isDir = isDir;
        this.size = size;
        this.modified = modified;
        this.thumb = thumb == null ? "" : thumb;
    }

    /** Extension en minuscules sans le point, "" si aucune. */
    public String extension() {
        return BookFormats.extensionOf(name);
    }

    /** Titre affichable : nom de fichier nettoyé (sans extension ni underscores). */
    public String displayTitle() {
        return BookFormats.cleanTitle(name);
    }

    public boolean isBook() {
        return !isDir && BookFormats.isBookFile(name);
    }

    /** Chemin parent OpenList ("" pour la racine). */
    public String parentPath() {
        int idx = path.lastIndexOf('/');
        return idx <= 0 ? "" : path.substring(0, idx);
    }
}
