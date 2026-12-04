package com.octavio.tinta.model

/**
 * Las palabras clave de un nodo del mapa, como las escribió el usuario debajo del título:
 * "energía - temperatura / termodinámica". Cada una vincula el nodo con el que se llama así.
 */
object Keywords {
    /** Separan siempre. */
    private const val ALWAYS = "/,;|·•–—\n\r\t"

    /** Separan salvo entre dos palabras con mayúscula pegadas (Biot-Savart, Gram-Schmidt). */
    private const val DASHES = "-‐−"

    /** Más que esto no se lee: se corta. */
    const val MAX = 40
    const val MAX_LENGTH = 60

    /**
     * Las palabras de `raw`, en orden y sin repetir (dos que se escriben igual sin contar mayúsculas,
     * tildes ni espacios son la misma). `/`, `,`, `;` separan siempre; el guion también, salvo
     * cuando une dos nombres con mayúscula sin espacios: "Ley de Biot-Savart" es una sola.
     */
    fun split(raw: String): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (r in spans(raw)) {
            val word = raw.substring(r).replace(SPACES, " ").take(MAX_LENGTH).trim()
            val k = key(word)
            if (k.isEmpty() || !seen.add(k) || out.size >= MAX) continue
            out.add(word)
        }
        return out
    }

    /**
     * `raw` con las palabras que se comparan igual que `oldKey` cambiadas por `name`, sin tocar
     * los separadores ni lo demás (cuando un nodo cambia de nombre, los que lo nombraban lo siguen).
     */
    fun replace(raw: String, oldKey: String, name: String): String {
        val hits = spans(raw).filter { key(raw.substring(it)) == oldKey }
        if (hits.isEmpty()) return raw
        val out = StringBuilder(raw)
        for (r in hits.asReversed()) out.replace(r.first, r.last + 1, name)
        return out.toString()
    }

    /** Dónde está cada palabra de `raw`, sin los espacios de los costados (vacías no). */
    private fun spans(raw: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0
        fun flush(end: Int) {
            var a = start
            var b = end
            while (a < b && raw[a].isWhitespace()) a++
            while (b > a && raw[b - 1].isWhitespace()) b--
            if (a < b) out.add(a until b)
        }
        for (i in raw.indices) {
            val ch = raw[i]
            if (ch in ALWAYS || (ch in DASHES && !joinsNames(raw, i))) {
                flush(i)
                start = i + 1
            }
        }
        flush(raw.length)
        return out
    }

    /** Un guion entre dos palabras que empiezan con mayúscula, sin espacios alrededor. */
    private fun joinsNames(s: String, i: Int): Boolean {
        val before = s.getOrNull(i - 1) ?: return false
        val after = s.getOrNull(i + 1) ?: return false
        if (!before.isLetter() || !after.isUpperCase()) return false
        var start = i - 1
        while (start > 0 && s[start - 1].isLetter()) start--
        return s[start].isUpperCase()
    }

    /** Para comparar: minúsculas, sin tildes, sin espacios ni signos. "Biot-Savart" = "biot savart". */
    fun key(s: String): String = Find.normalize(s).filter { it.isLetterOrDigit() }

    private val SPACES = Regex("\\s+")
}

/** Un nodo del mapa: una nota chica con título y palabras clave (el texto tal como se escribió). */
data class MapNode(val id: String, val title: String, val keywords: String)

/**
 * El grafo que sale de los nodos. Cada palabra clave de un nodo lo une con los nodos que se llaman
 * así; si no hay ninguno, con un nodo fantasma de ese nombre (como un vínculo sin nota en Obsidian),
 * que se puede tocar para crearlo. Dos nodos con la misma palabra quedan juntos por ese nodo.
 * El tamaño de cada uno sale de cuántos vecinos tiene ([degree]).
 */
class MapGraph private constructor(
    val vertices: List<Vertex>,
    /** Pares (a, b) seguidos: la arista k va de `edges[2k]` a `edges[2k + 1]`. Sin repetir. */
    val edges: IntArray,
    private val outgoing: Array<IntArray>,
    private val incoming: Array<IntArray>,
) {
    /** [noteId] null: fantasma, la palabra todavía no tiene nodo. [id] es único y sirve para guardar el lugar. */
    class Vertex(val id: String, val label: String, val key: String, val noteId: String?) {
        val ghost get() = noteId == null
    }

    private val index = HashMap<String, Int>().apply { vertices.forEachIndexed { i, v -> put(v.id, i) } }

    val degree = IntArray(vertices.size)
    private val neighbors: Array<IntArray>

    init {
        val sets = Array(vertices.size) { LinkedHashSet<Int>() }
        for (k in 0 until edges.size / 2) {
            val a = edges[2 * k]
            val b = edges[2 * k + 1]
            sets[a].add(b)
            sets[b].add(a)
        }
        neighbors = Array(vertices.size) { sets[it].toIntArray() }
        for (i in vertices.indices) degree[i] = neighbors[i].size
    }

    val size get() = vertices.size
    val edgeCount get() = edges.size / 2

    fun indexOf(id: String): Int = index[id] ?: -1

    fun neighbors(i: Int): IntArray = neighbors[i]

    /** A dónde apunta el nodo `i` con sus palabras clave (nodos o fantasmas). */
    fun links(i: Int): IntArray = outgoing[i]

    /** Los nodos que tienen el nombre de `i` entre sus palabras clave. */
    fun backlinks(i: Int): IntArray = incoming[i]

    companion object {
        /** Prefijo del id de un fantasma: no choca con el de una nota (un UUID). */
        const val GHOST = "?"

        fun ghostId(key: String) = GHOST + key

        fun build(nodes: List<MapNode>): MapGraph {
            val vertices = ArrayList<Vertex>(nodes.size)
            val byTitle = HashMap<String, MutableList<Int>>()
            for (n in nodes) {
                val k = Keywords.key(n.title)
                byTitle.getOrPut(k) { ArrayList(1) }.add(vertices.size)
                vertices.add(Vertex(n.id, n.title, k, n.id))
            }
            val ghosts = HashMap<String, Int>()
            val out = Array(nodes.size) { LinkedHashSet<Int>() }
            val pairs = LinkedHashSet<Long>()
            nodes.forEachIndexed { i, n ->
                val own = vertices[i].key
                for (word in Keywords.split(n.keywords)) {
                    val k = Keywords.key(word)
                    if (k == own) continue // su propio nombre no lo vincula con nada
                    val targets = byTitle[k]?.filter { it != i }.orEmpty()
                    val to = targets.ifEmpty {
                        val g = ghosts.getOrPut(k) {
                            vertices.add(Vertex(ghostId(k), word, k, null))
                            vertices.size - 1
                        }
                        listOf(g)
                    }
                    for (t in to) {
                        out[i].add(t)
                        val a = minOf(i, t)
                        val b = maxOf(i, t)
                        pairs.add((a.toLong() shl 32) or b.toLong())
                    }
                }
            }
            val incoming = Array(vertices.size) { ArrayList<Int>() }
            for (i in out.indices) for (t in out[i]) incoming[t].add(i)
            val edges = IntArray(pairs.size * 2)
            var e = 0
            for (p in pairs) {
                edges[e++] = (p ushr 32).toInt()
                edges[e++] = p.toInt()
            }
            val outgoing = Array(vertices.size) { i -> if (i < out.size) out[i].toIntArray() else IntArray(0) }
            return MapGraph(vertices, edges, outgoing, Array(vertices.size) { incoming[it].toIntArray() })
        }
    }
}
