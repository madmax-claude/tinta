package com.octavio.tinta

import com.octavio.tinta.model.Keywords
import com.octavio.tinta.model.MapGraph
import com.octavio.tinta.model.MapLayout
import com.octavio.tinta.model.MapNode
import com.octavio.tinta.storage.MapStore
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor
import kotlin.math.hypot

class NodeMapTest {
    @get:Rule val tmp = TemporaryFolder()

    // --- Palabras clave ---

    @Test
    fun splitsOnDashAndSlash() {
        assertEquals(listOf("energía", "temperatura", "termodinámica"), Keywords.split("energía - temperatura / termodinámica"))
        assertEquals(listOf("energía", "temperatura"), Keywords.split("energía-temperatura"))
        assertEquals(listOf("calor", "trabajo", "gas ideal"), Keywords.split("calor, trabajo;  gas   ideal"))
    }

    @Test
    fun keepsNamesJoinedByDash() {
        assertEquals(listOf("Ley de Biot-Savart", "campo magnético"), Keywords.split("Ley de Biot-Savart - campo magnético"))
        assertEquals(listOf("Gram-Schmidt", "ortogonalidad"), Keywords.split("Gram-Schmidt/ortogonalidad"))
        // Con espacios es un separador aunque haya mayúsculas.
        assertEquals(listOf("Calor", "Energía"), Keywords.split("Calor - Energía"))
        // La segunda en minúscula: dos palabras.
        assertEquals(listOf("Energía", "temperatura"), Keywords.split("Energía-temperatura"))
    }

    @Test
    fun dropsEmptyAndRepeated() {
        assertEquals(listOf("Calor"), Keywords.split("  , Calor,, calor / CALÓR - "))
        assertEquals(emptyList<String>(), Keywords.split(" - / ,"))
    }

    @Test
    fun keyIgnoresCaseAccentsSpacesAndDashes() {
        assertEquals(Keywords.key("Biot-Savart"), Keywords.key("biot savart"))
        assertEquals("termodinamica", Keywords.key("Termodinámica"))
        assertEquals(Keywords.key("Calor latente"), Keywords.key("calorlatente"))
    }

    @Test
    fun replaceKeepsSeparatorsAndOtherWords() {
        val k = Keywords.key("Calor")
        assertEquals("Calor Q - cambio de fase / energía", Keywords.replace("Calor - cambio de fase / energía", k, "Calor Q"))
        assertEquals("energía/ Calor Q ", Keywords.replace("energía/ calor ", k, "Calor Q"))
        assertEquals("sin cambios", Keywords.replace("sin cambios", k, "Calor Q"))
        // Una palabra que sólo contiene el nombre no se toca.
        assertEquals("calor latente", Keywords.replace("calor latente", k, "Calor Q"))
    }

    // --- Grafo ---

    private fun graph(vararg nodes: Triple<String, String, String>) =
        MapGraph.build(nodes.map { MapNode(it.first, it.second, it.third) })

    @Test
    fun keywordLinksToNodeWithThatTitle() {
        val g = graph(
            Triple("a", "Calor", "energía"),
            Triple("b", "Calor latente", "calor / cambio de fase"),
            Triple("c", "Primer principio", "Calor - trabajo - energía interna"),
        )
        val calor = g.indexOf("a")
        // Calor: lo nombran b y c, y él nombra a «energía» (fantasma).
        assertEquals(setOf("b", "c"), g.backlinks(calor).map { g.vertices[it].id }.toSet())
        assertEquals(3, g.degree[calor])
        val energia = g.indexOf(MapGraph.ghostId("energia"))
        assertTrue(g.vertices[energia].ghost)
        assertEquals("energía", g.vertices[energia].label)
    }

    @Test
    fun sharedKeywordWithoutNodeMeetsAtOneGhost() {
        val g = graph(Triple("a", "Calor", "energía"), Triple("b", "Trabajo", "Energía"))
        val ghosts = g.vertices.filter { it.ghost }
        assertEquals(1, ghosts.size)
        val ge = g.indexOf(ghosts[0].id)
        assertEquals(2, g.degree[ge])
        assertEquals(2, g.edgeCount)
    }

    @Test
    fun ghostDisappearsWhenNodeIsCreated() {
        val g = graph(Triple("a", "Calor", "energía"), Triple("b", "Energía", ""))
        assertTrue(g.vertices.none { it.ghost })
        assertEquals(1, g.edgeCount)
        assertArrayEquals(intArrayOf(g.indexOf("b")), g.links(g.indexOf("a")))
    }

    @Test
    fun ownTitleAndMutualLinksDoNotRepeatEdges() {
        val g = graph(Triple("a", "Calor", "calor / Trabajo"), Triple("b", "Trabajo", "Calor"))
        assertEquals(1, g.edgeCount)
        assertEquals(1, g.degree[g.indexOf("a")])
        assertEquals(1, g.degree[g.indexOf("b")])
    }

    @Test
    fun repeatedTitlesAllGetTheLink() {
        val g = graph(Triple("a", "Calor", ""), Triple("b", "calor", ""), Triple("c", "Fase", "Calor"))
        assertEquals(2, g.links(g.indexOf("c")).size)
        // Dos con el mismo nombre no se vinculan solos entre ellos.
        assertEquals(2, g.edgeCount)
    }

    // --- Lugar en el mapa ---

    @Test
    fun biggerWithMoreNeighbors() {
        assertTrue(MapLayout.radiusFor(1) > MapLayout.radiusFor(0))
        assertTrue(MapLayout.radiusFor(9) > MapLayout.radiusFor(4))
        assertEquals(42f, MapLayout.radiusFor(10_000), 0f)
    }

    @Test
    fun linkedNodesEndCloserThanUnlinked() {
        // Dos racimos: a-b-c y d-e, sin nada entre ellos.
        val g = graph(
            Triple("a", "A", "B / C"),
            Triple("b", "B", ""),
            Triple("c", "C", ""),
            Triple("d", "D", "E"),
            Triple("e", "E", ""),
        )
        val l = MapLayout(g.size)
        l.setRadii(g.degree)
        l.placeMissing(BooleanArray(g.size)) { g.neighbors(it) }
        repeat(400) { l.step(g.edges, g.degree) }
        assertTrue(l.settled)
        fun d(p: String, q: String): Double {
            val i = g.indexOf(p)
            val j = g.indexOf(q)
            return hypot((l.x[i] - l.x[j]).toDouble(), (l.y[i] - l.y[j]).toDouble())
        }
        assertTrue(d("a", "b") < d("a", "d"))
        assertTrue(d("d", "e") < d("b", "e"))
        // Nadie encima de nadie.
        for (i in 0 until g.size) for (j in i + 1 until g.size) {
            val min = l.radius[i] + l.radius[j]
            assertTrue(hypot((l.x[i] - l.x[j]).toDouble(), (l.y[i] - l.y[j]).toDouble()) > min)
        }
    }

    @Test
    fun newNodeAppearsNextToWhatItNames() {
        val g = graph(Triple("a", "Calor", ""), Triple("b", "Nuevo", "Calor"))
        val l = MapLayout(g.size)
        val a = g.indexOf("a")
        l.x[a] = 500f
        l.y[a] = -300f
        val placed = BooleanArray(g.size).also { it[a] = true }
        l.placeMissing(placed) { g.neighbors(it) }
        val b = g.indexOf("b")
        assertTrue(hypot((l.x[b] - 500f).toDouble(), (l.y[b] + 300f).toDouble()) < MapLayout.LINK * 1.3)
    }

    @Test
    fun hitFindsTheNodeUnderTheFinger() {
        val l = MapLayout(2)
        l.radius[0] = 10f
        l.radius[1] = 10f
        l.x[1] = 100f
        assertEquals(1, l.hit(105f, 3f, 4f))
        assertEquals(-1, l.hit(50f, 0f, 4f))
    }

    // --- mapa.json ---

    private val now = Executor { it.run() }

    @Test
    fun keywordsAndPlacesSurviveReload() {
        val f = File(tmp.root, MapStore.FILE)
        val m = MapStore(f, now)
        m.setKeywords("n1", "energía - temperatura", now = 10)
        m.savePlaces(mapOf("n1" to floatArrayOf(12.34f, -5f), "?energia" to floatArrayOf(1f, 2f)), keep = setOf("n1", "?energia"))
        val again = MapStore(f, now)
        assertTrue(again.isNode("n1"))
        assertFalse(again.isNode("n2"))
        assertEquals("energía - temperatura", again.keywords("n1"))
        assertEquals(12.3f, again.places()["n1"]!![0], 0.01f)
        assertEquals(2f, again.places()["?energia"]!![1], 0.01f)
        again.forget("n1")
        assertNull(MapStore(f, now).keywords("n1"))
    }

    @Test
    fun renamingANodeMovesTheKeywordsThatNamedIt() {
        val m = MapStore(File(tmp.root, MapStore.FILE), now)
        m.setKeywords("a", "energía", now = 1)
        m.setKeywords("b", "Calor - cambio de fase", now = 1)
        m.setKeywords("c", "calor/trabajo", now = 1)
        assertEquals(2, m.retitle("Calor", "Calor sensible", now = 5))
        assertEquals("Calor sensible - cambio de fase", m.keywords("b"))
        assertEquals("Calor sensible/trabajo", m.keywords("c"))
        assertEquals("energía", m.keywords("a"))
        // Un nombre con separadores no se puede nombrar: no se toca nada.
        assertEquals(0, m.retitle("Calor sensible", "Calor / frío"))
    }

    @Test
    fun damagedFileIsKeptAsideAndBakIsUsed() {
        val f = File(tmp.root, MapStore.FILE)
        val m = MapStore(f, now)
        m.setKeywords("n1", "uno", now = 1)
        m.setKeywords("n1", "dos", now = 2) // el .bak tiene "uno"
        f.writeText("{ roto")
        val again = MapStore(f, now)
        assertEquals("uno", again.keywords("n1"))
        assertTrue(tmp.root.listFiles()!!.any { it.name.startsWith("mapa.json.danado-") })
    }

    @Test
    fun backupAddsAndKeepsNewest() {
        val f = File(tmp.root, MapStore.FILE)
        val m = MapStore(f, now)
        m.setKeywords("local", "acá", now = 100)
        m.setKeywords("both", "nuevo acá", now = 300)
        m.setKeywords("old", "viejo acá", now = 100)
        val copy = JSONObject(
            """
            {"version":1,"nodos":{
              "remote":{"claves":"de la copia","mod":50},
              "both":{"claves":"viejo de la copia","mod":200},
              "old":{"claves":"nuevo de la copia","mod":400}},
             "lugares":{"remote":[3,4],"local":[9,9]}}
            """.trimIndent(),
        )
        m.applyBackup(copy)
        assertEquals("acá", m.keywords("local"))
        assertEquals("de la copia", m.keywords("remote"))
        assertEquals("nuevo acá", m.keywords("both"))
        assertEquals("nuevo de la copia", m.keywords("old"))
        assertEquals(3f, MapStore(f, now).places()["remote"]!![0], 0f)
    }
}
