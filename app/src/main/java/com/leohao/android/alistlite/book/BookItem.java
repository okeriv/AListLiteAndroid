package com.leohao.android.alistlite.book;

/**
 * Un élément de la bibliothèque TeraBook : dossier ou fichier livre
 * provenant du montage Terabox (API OpenList {@code /api/fs/list}).
 */
public class BookItem {
    /**
     * Chemin logique unique. Pour un fichier du stockage :
     * {@code /terabox/Livres/Dune.pdf}. Pour un fichier <b>dans une archive</b> :
     * {@code /terabox/Livres/books_part_1.zip!/Dune.pdf} (séparateur {@code "!/"}).
     */
    public final String path;
    public final String name;
    public final boolean isDir;
    public final long size;
    /** Date de modification (epoch ms), 0 si inconnue */
    public final long modified;
    public final String thumb;
    /** Chemin de l'archive conteneur (ex. {@code /terabox/Livres/books_part_1.zip}), null si fichier du stockage. */
    public final String archivePath;
    /** Chemin intérieur à l'archive (ex. {@code /Romans/Dune.pdf}), "" si fichier du stockage. */
    public final String innerPath;

    public BookItem(String path, String name, boolean isDir, long size, long modified, String thumb) {
        this(path, name, isDir, size, modified, thumb, null, "");
    }

    public BookItem(String path, String name, boolean isDir, long size, long modified,
                    String thumb, String archivePath, String innerPath) {
        this.path = path == null ? "" : path;
        this.name = name == null ? "" : name;
        this.isDir = isDir;
        this.size = size;
        this.modified = modified;
        this.thumb = thumb == null ? "" : thumb;
        this.archivePath = archivePath;
        this.innerPath = innerPath == null ? "" : innerPath;
    }

    /** Reconstruit l'item depuis un chemin logique (progression/favoris stockés). */
    public static BookItem fromLogicalPath(String logicalPath, String name) {
        String p = logicalPath == null ? "" : logicalPath;
        int sep = p.indexOf("!/");
        if (sep >= 0) {
            String archive = p.substring(0, sep);
            String inner = p.substring(sep + 1); // commence par "/"
            return new BookItem(p, name, false, 0, 0, "", archive, inner);
        }
        return new BookItem(p, name, false, 0, 0, "");
    }

    public boolean isInArchive() {
        return archivePath != null;
    }

    /** Archive (ZIP/RAR/7z) affichée comme une collection navigable. */
    public boolean isArchiveFile() {
        return !isDir && BookFormats.isArchiveFile(name);
    }

    /** Chemin du fichier sur le stockage (l'archive elle-même si entrée d'archive). */
    public String storagePath() {
        return archivePath != null ? archivePath : path;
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
