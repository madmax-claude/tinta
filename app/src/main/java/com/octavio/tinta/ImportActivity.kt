package com.octavio.tinta

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat

/**
 * Recibe un PDF, un .Jnotes o una nota de Tinta abiertos o compartidos desde otra app y se los pasa
 * a la lista de notas de la tarea propia de Tinta; no se ve.
 *
 * Si la lista recibiera esos intents directamente, Android la abriría dentro de la tarea de la otra
 * app: esa app pasaba a mostrarse como Tinta, convivían dos Tintas que se pisaban las ventanas de
 * las notas ("ya está abierta en la otra mitad") y no se podía volver a abrir la app sin cerrarla.
 */
class ImportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            // El mismo intent que el ícono de la app (los extras no cuentan al compararlos): así, si la
            // tarea de Tinta nace acá, tocar el ícono después la trae en vez de abrir otra lista encima.
            val forward = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(this, MainActivity::class.java)
                .putParcelableArrayListExtra(MainActivity.EXTRA_IMPORT, ArrayList(uris))
            // El permiso de leer los archivos pasa con el intent (por el ClipData).
            forward.clipData = ClipData.newRawUri("", uris[0]).apply { for (u in uris.drop(1)) addItem(ClipData.Item(u)) }
            // La tarea de Tinta (la que empieza en la lista), arriba de todo, con la lista recibiendo
            // los archivos en onNewIntent.
            forward.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION
            startActivity(forward)
        }
        finish()
    }
}
