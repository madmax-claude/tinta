package com.octavio.tinta

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro corto en `files/diag.txt` de lo que manda el lápiz (botones, teclas) y de los cuadros
 * lentos del editor, para poder ver después de una prueba qué pasó en cada tablet. El de Android se
 * pierde enseguida entre mensajes del sistema. Queda sólo en la tablet y se recorta solo a unos 512 KB.
 */
object Diag {
    private var file: File? = null
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)

    fun init(context: Context) {
        if (file == null) file = File(context.filesDir, "diag.txt")
    }

    /** En su propio hilo: escribir el archivo no traba la pantalla. */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "tinta-diag").apply { isDaemon = true } }

    fun log(message: String) {
        val f = file ?: return
        val line = "${synchronized(time) { time.format(Date()) }} $message\n"
        android.util.Log.d("Tinta", message)
        writer.execute {
            runCatching {
                if (f.length() > MAX_BYTES) {
                    val tail = f.readText().takeLast(MAX_BYTES.toInt() / 2)
                    f.writeText(tail)
                }
                f.appendText(line)
            }
        }
    }

    /**
     * Anota cada tarea del hilo principal que tarda más de [SLOW_TASK_MS]: es la «espera» de los
     * cuadros lentos (el cuadro no puede empezar hasta que termina la tarea anterior).
     */
    fun watchMainThread() {
        if (watching) return
        watching = true
        var start = 0L
        var what: String? = null
        android.os.Looper.getMainLooper().setMessageLogging { line ->
            if (line.startsWith(">")) {
                start = android.os.SystemClock.uptimeMillis()
                what = line
            } else if (start != 0L) {
                val ms = android.os.SystemClock.uptimeMillis() - start
                start = 0L
                if (ms >= SLOW_TASK_MS) log("tarea lenta $ms ms: ${what?.substringAfter("Dispatching to ")?.take(160)}")
            }
        }
    }

    private var watching = false
    private const val SLOW_TASK_MS = 100L
    private const val MAX_BYTES = 512 * 1024L
}
