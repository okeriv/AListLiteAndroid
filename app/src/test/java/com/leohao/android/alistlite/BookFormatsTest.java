package com.leohao.android.alistlite;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.leohao.android.alistlite.book.BookFormats;

import org.junit.Test;

/**
 * Tests JVM purs de la bibliothèque TeraBook (formats, titres, recherche).
 */
public class BookFormatsTest {

    @Test
    public void bookExtensionsAreRecognized() {
        assertTrue(BookFormats.isBookFile("Dune.pdf"));
        assertTrue(BookFormats.isBookFile("Roman.EPUB"));
        assertTrue(BookFormats.isBookFile("notes.txt"));
        assertTrue(BookFormats.isBookFile("livre.mobi"));
        assertTrue(BookFormats.isBookFile("bd.cbz"));
        assertFalse(BookFormats.isBookFile("photo.jpg"));
        assertFalse(BookFormats.isBookFile("film.mkv"));
        assertFalse(BookFormats.isBookFile("archive.tar"));
        assertFalse(BookFormats.isBookFile("sans-extension"));
        // Les archives de livres (ex. books_part_1.zip) sont des collections navigables.
        assertTrue(BookFormats.isBookFile("books_part_1.zip"));
        assertTrue(BookFormats.isBookFile("collection.RAR"));
        assertTrue(BookFormats.isBookFile("collection.7z"));
    }

    @Test
    public void archiveFilesAreDetected() {
        assertTrue(BookFormats.isArchiveFile("books_part_1.zip"));
        assertTrue(BookFormats.isArchiveFile("livres.7z"));
        assertFalse(BookFormats.isArchiveFile("Dune.pdf"));
        assertFalse(BookFormats.isArchiveFile("archive.tar"));
    }

    @Test
    public void nativeReadableFormats() {
        assertTrue(BookFormats.isNativeReadable("a.pdf"));
        assertTrue(BookFormats.isNativeReadable("a.epub"));
        assertTrue(BookFormats.isNativeReadable("a.txt"));
        assertFalse(BookFormats.isNativeReadable("a.mobi"));
        assertFalse(BookFormats.isNativeReadable("a.azw3"));
    }

    @Test
    public void cleanTitleStripsExtensionAndUnderscores() {
        assertEquals("Dune - Frank Herbert",
                BookFormats.cleanTitle("Dune_-_Frank_Herbert.pdf"));
        assertEquals("Le Petit Prince", BookFormats.cleanTitle("Le_Petit_Prince.epub"));
        assertEquals("roman", BookFormats.cleanTitle("(1) roman.mobi"));
    }

    @Test
    public void initialsAndCoverAreStable() {
        assertEquals("LP", BookFormats.initials("Le_Petit_Prince.epub"));
        assertEquals("D", BookFormats.initials("Dune.pdf"));
        int colorA = BookFormats.coverColor("Dune");
        int colorB = BookFormats.coverColor("Dune");
        assertEquals(colorA, colorB);
    }

    @Test
    public void normalizeIgnoresAccentsCaseAndUnderscores() {
        assertEquals("l'etrange", BookFormats.normalize("L'ÉTRANGE"));
        assertTrue(BookFormats.normalize("Bibliothèque Terabox")
                .contains(BookFormats.normalize("bibliotheque")));
        assertEquals("a b", BookFormats.normalize("a_b"));
    }

    @Test
    public void humanSizeFormats() {
        assertEquals("512 o", BookFormats.humanSize(512));
        assertEquals("1,0 Ko", BookFormats.humanSize(1024));
        assertEquals("1,0 Mo", BookFormats.humanSize(1024 * 1024));
        assertEquals("1,5 Go", BookFormats.humanSize(1536L * 1024 * 1024));
    }

    @Test
    public void sanitizeKeepsExtension() {
        String clean = BookFormats.sanitizeFileName("Mon livre (tome 1).pdf");
        assertTrue(clean.endsWith(".pdf"));
        assertFalse(clean.contains(" "));
        assertFalse(clean.contains("("));
    }
}
