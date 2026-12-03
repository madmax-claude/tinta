package com.octavio.tinta

import com.octavio.tinta.model.Background
import com.octavio.tinta.model.Note
import com.octavio.tinta.model.PageLayout
import com.octavio.tinta.model.PageSize
import com.octavio.tinta.model.Viewport
import com.octavio.tinta.storage.NoteFormat
import com.octavio.tinta.storage.NoteStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

class BackgroundTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun idsAreUniqueAndRoundTrip() {
        val ids = Background.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (bg in Background.entries) assertEquals(bg, Background.fromId(bg.id))
    }

    /** Lo que ya está guardado en las notas no puede cambiar de significado. */
    @Test
    fun storedIdsKeepTheirMeaning() {
        val stored = mapOf(
            0 to Background.GRID, 1 to Background.LINES, 2 to Background.DOTS, 3 to Background.BLANK,
            4 to Background.GRID_SMALL, 5 to Background.GRID_LARGE, 6 to Background.GRAPH, 7 to Background.LINES_WIDE,
            8 to Background.ISOMETRIC, 9 to Background.MUSIC, 10 to Background.DOTS_SMALL, 11 to Background.HEX,
            12 to Background.ERRORS, 13 to Background.LINES_MARGIN, 14 to Background.HANDWRITING, 15 to Background.TODO,
            16 to Background.COLUMNS, 17 to Background.CORNELL, 18 to Background.WEEK, 19 to Background.AXES,
            20 to Background.POLAR, 21 to Background.SEMILOG, 22 to Background.LOGLOG, 30 to Background.CUSTOM,
        )
        for ((id, bg) in stored) assertEquals(bg, Background.fromId(id))
        // Un id que esta versión no conoce (de una más nueva) se ve como cuadrícula.
        assertEquals(Background.GRID, Background.fromId(99))
    }

    @Test
    fun customIsNotAmongTheDrawnPatterns() {
        assertFalse(Background.CUSTOM in Background.patterns)
        assertEquals(Background.entries.size - 1, Background.patterns.size)
        assertTrue(Background.CUSTOM.perSheet)
    }

    @Test
    fun customDesignRoundTripsInHeaderAndSheets() {
        val pages = PageLayout(PageSize.A4, minPages = 3, papers = listOf(-1, Background.CUSTOM.id, Background.CORNELL.id))
        val header = NoteFormat.Header("Agenda", Background.CUSTOM, 1L, 2L, Viewport(), 0, pages, version = 12)
        val bytes = ByteArrayOutputStream().also { buf -> DataOutputStream(buf).use { NoteFormat.writeHeader(it, header) } }.toByteArray()
        val back = DataInputStream(ByteArrayInputStream(bytes)).use { NoteFormat.readHeader(it) }
        assertEquals(header, back)
        assertEquals(Background.CUSTOM, back.background)
        assertEquals(Background.CUSTOM, back.pages.paperOf(0, back.background))
        assertEquals(Background.CUSTOM, back.pages.paperOf(1, Background.GRID))
        assertEquals(Background.CORNELL, back.pages.paperOf(2, Background.GRID))
    }

    @Test
    fun theNoteDesignIsNeverCleanedUp() {
        val dir = tmp.newFolder("medios")
        File(dir, NoteStore.DESIGN).writeBytes(byteArrayOf(1))
        File(dir, "sobra.img").writeBytes(byteArrayOf(2))
        val unused = NoteStore.unusedMedia(Note("n", "t"), dir).map { it.name }
        assertEquals(listOf("sobra.img"), unused)
    }
}
