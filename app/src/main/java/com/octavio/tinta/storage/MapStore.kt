package com.octavio.tinta.storage

import com.octavio.tinta.model.Keywords
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executor

/**
 * El mapa de nodos, en `notes/mapa.json`. Cada nodo es una nota común (su `.tinta`, con el título
 * en la cabecera); acá están sólo las palabras clave de cada uno, tal como se escribieron, y el
 * lugar de cada punto en el mapa. Así el formato de las notas no cambia, y la copia en Drive lo
 * lleva junto con las notas.
 *
 * Los cambios se ven enseguida en memoria y se escriben en el hilo de disco ([io]), de a uno y con
 * el archivo entero (temporal, fsync, rename). Si el archivo no se puede leer, se aparta como
 * `mapa.json.danado-<fecha>` y se sigue con la copia `.bak`, o vacío: nunca se pisa sin guardarlo.
 */
class MapStore(private val file: File, private val io: Executor) {

    /** Palabras clave de un nodo y cuándo cambiaron (para juntar con una copia). */
    data class Entry(val keywords: String, val modified: Long)

    private val nodes = LinkedHashMap<String, Entry>()
    private val places = HashMap<String, FloatArray>()

    @Volatile private var pending = false

    init {
        val parsed = read(file) ?: if (file.exists()) {
            runCatching { file.renameTo(File(file.path + ".danado-" + System.currentTimeMillis())) }
            read(bak())
        } else {
            null
        }
        parsed?.let { (n, p) ->
            nodes.putAll(n)
            places.putAll(p)
        }
    }

    @Synchronized
    fun isNode(id: String) = nodes.containsKey(id)

    @Synchronized
    fun ids(): Set<String> = nodes.keys.toSet()

    @Synchronized
    fun keywords(id: String): String? = nodes[id]?.keywords

    @Synchronized
    fun entries(): Map<String, Entry> = LinkedHashMap(nodes)

    /** Lo hace nodo si no lo era. */
    fun setKeywords(id: String, keywords: String, now: Long = System.currentTimeMillis()) {
        synchronized(this) {
            val text = keywords.trim().take(MAX_TEXT)
            if (nodes[id]?.keywords == text) return
            nodes[id] = Entry(text, now)
        }
        save()
    }

    /**
     * Un nodo pasó a llamarse `newTitle`: las palabras clave que nombraban `oldTitle` pasan al
     * nombre nuevo, así los vínculos siguen (como Obsidian al renombrar). Quien llama se fija antes
     * de que no quede otro nodo con el nombre viejo. Devuelve cuántos nodos cambiaron.
     */
    fun retitle(oldTitle: String, newTitle: String, now: Long = System.currentTimeMillis()): Int {
        val oldKey = Keywords.key(oldTitle)
        val name = newTitle.trim()
        // Un nombre con separadores no se puede escribir como una sola palabra clave.
        if (oldKey.isEmpty() || oldKey == Keywords.key(name) || Keywords.split(name).size != 1) return 0
        var changed = 0
        synchronized(this) {
            for (id in nodes.keys.toList()) {
                val e = nodes[id] ?: continue
                val next = Keywords.replace(e.keywords, oldKey, name)
                if (next == e.keywords) continue
                nodes[id] = Entry(next.take(MAX_TEXT), now)
                changed++
            }
        }
        if (changed > 0) save()
        return changed
    }

    /** La nota se borró: deja de ser nodo. */
    fun forget(id: String) {
        synchronized(this) {
            val wasNode = nodes.remove(id) != null
            val hadPlace = places.remove(id) != null
            if (!wasNode && !hadPlace) return
        }
        save()
    }

    @Synchronized
    fun places(): Map<String, FloatArray> = places.mapValues { it.value.copyOf() }

    /**
     * Guarda dónde quedó cada punto (al salir del mapa). Los fantasmas también: si no, cada vez
     * aparecen en otro lado. Se olvidan los lugares de lo que ya no está en `keep`.
     */
    fun savePlaces(now: Map<String, FloatArray>, keep: Set<String>) {
        synchronized(this) {
            var changed = places.keys.retainAll(keep)
            for ((id, p) in now) {
                val old = places[id]
                if (old != null && kotlin.math.abs(old[0] - p[0]) < 0.5f && kotlin.math.abs(old[1] - p[1]) < 0.5f) continue
                places[id] = floatArrayOf(p[0], p[1])
                changed = true
            }
            if (!changed) return
        }
        save()
    }

    /**
     * Junta lo de una copia: los nodos que no están se suman; los que están se reemplazan si en la
     * copia cambiaron después. Nunca saca nada. Los lugares de la copia sólo para lo que no tiene.
     */
    fun applyBackup(o: JSONObject) {
        val (incoming, incomingPlaces) = parse(o)
        synchronized(this) {
            var changed = false
            for ((id, e) in incoming) {
                val local = nodes[id]
                if (local == null || e.modified > local.modified) {
                    nodes[id] = e
                    changed = true
                }
            }
            for ((id, p) in incomingPlaces) if (!places.containsKey(id)) {
                places[id] = p
                changed = true
            }
            if (!changed) return
        }
        save()
    }

    /** Espera a que se escriba lo pendiente. Para las pruebas. */
    internal fun flushForTest() = write()

    private fun save() {
        if (pending) return
        pending = true
        io.execute {
            pending = false
            runCatching { write() }
        }
    }

    private fun write() {
        val text = synchronized(this) { toJson().toString(1) }
        val bytes = text.toByteArray(Charsets.UTF_8)
        // El anterior, si se leía bien, queda como .bak.
        if (file.isFile && read(file) != null) runCatching { file.copyTo(bak(), overwrite = true) }
        AtomicFile.write(file) { it.write(bytes) }
    }

    private fun toJson(): JSONObject {
        val o = JSONObject().put("version", 1)
        val n = JSONObject()
        for ((id, e) in nodes) n.put(id, JSONObject().put("claves", e.keywords).put("mod", e.modified))
        o.put("nodos", n)
        val p = JSONObject()
        for ((id, xy) in places) p.put(id, JSONArray().put(round(xy[0])).put(round(xy[1])))
        o.put("lugares", p)
        return o
    }

    private fun round(v: Float) = Math.round(v * 10) / 10.0

    private fun bak() = File(file.path + ".bak")

    companion object {
        const val FILE = "mapa.json"
        private const val MAX_TEXT = 1000

        private fun read(f: File): Pair<Map<String, Entry>, Map<String, FloatArray>>? {
            if (!f.isFile) return null
            val text = runCatching { f.readText() }.getOrNull() ?: return null
            if (text.isBlank()) return null
            return runCatching { parse(JSONObject(text)) }.getOrNull()
        }

        internal fun parse(o: JSONObject): Pair<Map<String, Entry>, Map<String, FloatArray>> {
            val nodes = LinkedHashMap<String, Entry>()
            val n = o.optJSONObject("nodos") ?: JSONObject()
            for (id in n.keys()) {
                val e = n.getJSONObject(id)
                nodes[id] = Entry(e.optString("claves"), e.optLong("mod"))
            }
            val places = HashMap<String, FloatArray>()
            val p = o.optJSONObject("lugares") ?: JSONObject()
            for (id in p.keys()) {
                val a = p.optJSONArray(id) ?: continue
                val x = a.optDouble(0)
                val y = a.optDouble(1)
                if (x.isNaN() || y.isNaN()) continue
                places[id] = floatArrayOf(x.toFloat(), y.toFloat())
            }
            return nodes to places
        }
    }
}
